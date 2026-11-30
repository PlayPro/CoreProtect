package net.coreprotect.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import net.coreprotect.consumer.process.Process;
import net.coreprotect.language.Phrase;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Throwables;

public final class RelationalDatabaseLock implements AutoCloseable {

    public static final int INACTIVE = Database.DATABASE_LOCK_INACTIVE;
    public static final int ACTIVE = Database.DATABASE_LOCK_ACTIVE;
    public static final int MIGRATION_INCOMPLETE = Database.DATABASE_LOCK_MIGRATION_INCOMPLETE;
    public static final long EXPIRY_SECONDS = 15L;
    public static final long REFRESH_SECONDS = 4L;

    private static final long STARTUP_WAIT_NANOS = TimeUnit.SECONDS.toNanos(EXPIRY_SECONDS + 1L);
    private static final long STARTUP_RETRY_NANOS = TimeUnit.SECONDS.toNanos(1L);

    @FunctionalInterface
    public interface ConnectionFactory {
        Connection open() throws SQLException;
    }

    @FunctionalInterface
    public interface SchemaChangeWork<T> {
        T execute(Connection connection) throws SQLException;
    }

    public static final class DatabaseLockOwnershipException extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        public DatabaseLockOwnershipException(String message) {
            super(message);
        }

        public DatabaseLockOwnershipException(Throwable cause) {
            super("The CoreProtect database lock lease is no longer owned", cause);
        }
    }

    public static final class DatabaseMigrationIncompleteException extends SQLException {

        private static final long serialVersionUID = 1L;

        public DatabaseMigrationIncompleteException() {
            super("The selected CoreProtect database contains an incomplete CoreProtect migration and cannot be activated.");
        }

        public DatabaseMigrationIncompleteException(String message) {
            super(message);
        }
    }

    public static final class DatabaseLockMissingRowException extends SQLException {

        private static final long serialVersionUID = 1L;

        public DatabaseLockMissingRowException(String message) {
            super(message);
        }
    }

    public static final class DatabaseLockClaimException extends SQLException {

        private static final long serialVersionUID = 1L;
        private final int currentStatus;

        public DatabaseLockClaimException(int currentStatus, String message) {
            super(message);
            this.currentStatus = currentStatus;
        }

        public int getCurrentStatus() {
            return currentStatus;
        }
    }

    public final class LeaseScope implements AutoCloseable {

        private final AtomicBoolean released = new AtomicBoolean(false);

        @Override
        public void close() {
            close(null);
        }

        public void close(Connection idleConnection) {
            if (released.compareAndSet(false, true)) {
                endInProcessWork(idleConnection);
            }
        }
    }

    private final ConnectionFactory factory;
    private final String updateSql;
    private final Runnable onLockLost;
    private final LongSupplier epochSeconds;
    private final ScheduledExecutorService heartbeat;
    private final boolean pooledConnection;
    private final BooleanSupplier connectionBusyCheck;
    private final BooleanSupplier sqliteBusyDeferral;
    private final Object pooledUpdateLock = new Object();

    private Connection connection;
    private volatile boolean owned;
    private volatile boolean closed;
    private volatile long ownedTime;
    private volatile int ownedStatus = ACTIVE;
    private volatile SQLException refreshFailure;
    private volatile int activeInProcessWork;
    private volatile boolean busyDeferred;
    private boolean lockLostNotified;

    private RelationalDatabaseLock(ConnectionFactory factory, Connection connection, String updateSql, long ownedTime,
            Runnable onLockLost, LongSupplier epochSeconds, long refreshMillis,
            boolean pooledConnection, BooleanSupplier connectionBusyCheck, BooleanSupplier sqliteBusyDeferral) {
        this.factory = factory;
        this.connection = connection;
        this.updateSql = updateSql;
        this.ownedTime = ownedTime;
        this.owned = true;
        this.onLockLost = onLockLost;
        this.epochSeconds = epochSeconds;
        this.pooledConnection = pooledConnection;
        this.connectionBusyCheck = connectionBusyCheck;
        this.sqliteBusyDeferral = sqliteBusyDeferral;
        this.heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "CoreProtect-Database-Lease");
            thread.setDaemon(true);
            return thread;
        });
        if (refreshMillis > 0L) {
            this.heartbeat.scheduleWithFixedDelay(this::heartbeat, refreshMillis, refreshMillis, TimeUnit.MILLISECONDS);
        }
    }

    public static RelationalDatabaseLock claim(ConnectionFactory factory, String prefix, boolean enabled,
            Long retainedTime, boolean wait, Runnable onLockLost) throws SQLException {
        return claim(factory, prefix, enabled, retainedTime, wait, onLockLost,
                false, null, null);
    }

    static RelationalDatabaseLock claim(ConnectionFactory factory, String prefix, boolean enabled,
            Long retainedTime, boolean wait, Runnable onLockLost,
            boolean pooledConnection, BooleanSupplier connectionBusyCheck, BooleanSupplier sqliteBusyDeferral) throws SQLException {
        return claim(factory, prefix, enabled, retainedTime, wait, onLockLost,
                () -> System.currentTimeMillis() / 1000L,
                STARTUP_WAIT_NANOS, STARTUP_RETRY_NANOS, REFRESH_SECONDS * 1000L,
                pooledConnection, connectionBusyCheck, sqliteBusyDeferral);
    }

    static RelationalDatabaseLock claim(ConnectionFactory factory, String prefix, boolean enabled,
            Long retainedTime, boolean wait, Runnable onLockLost, LongSupplier epochSeconds,
            long waitNanos, long retryNanos, long refreshMillis) throws SQLException {
        return claim(factory, prefix, enabled, retainedTime, wait, onLockLost, epochSeconds,
                waitNanos, retryNanos, refreshMillis, false, null, null);
    }

    static RelationalDatabaseLock claim(ConnectionFactory factory, String prefix, boolean enabled,
            Long retainedTime, boolean wait, Runnable onLockLost, LongSupplier epochSeconds,
            long waitNanos, long retryNanos, long refreshMillis,
            boolean pooledConnection, BooleanSupplier connectionBusyCheck, BooleanSupplier sqliteBusyDeferral) throws SQLException {
        Connection initialConnection = factory.open();
        if (initialConnection == null) {
            return null;
        }

        String table = (prefix == null ? "" : prefix) + "database_lock";
        String updateSql = "UPDATE " + table + " SET status=?,time=? WHERE rowid=1";

        if (!enabled) {
            try {
                Integer status = readStatus(initialConnection, table);
                if (status != null && status == MIGRATION_INCOMPLETE) {
                    throw new DatabaseMigrationIncompleteException();
                }
                return null;
            }
            finally {
                closeQuietly(initialConnection, null);
            }
        }

        boolean acquired = false;
        try {
            String claimSql = updateSql + " AND (status=? OR (status=? AND "
                    + (retainedTime == null ? "time<?" : "(time<? OR time=?)") + "))";
            long deadline = System.nanoTime() + Math.max(0L, waitNanos);
            boolean reportedWait = false;
            for (;;) {
                long now = epochSeconds.getAsLong();
                boolean claimed;
                try (PreparedStatement statement = initialConnection.prepareStatement(claimSql)) {
                    statement.setInt(1, ACTIVE);
                    statement.setLong(2, now);
                    statement.setInt(3, INACTIVE);
                    statement.setInt(4, ACTIVE);
                    statement.setLong(5, now - EXPIRY_SECONDS);
                    if (retainedTime != null) {
                        statement.setLong(6, retainedTime);
                    }
                    claimed = statement.executeUpdate() == 1;
                }
                if (claimed) {
                    Process.lastLockUpdate = (int) now;
                    if (pooledConnection) {
                        closeQuietly(initialConnection, null);
                        acquired = true;
                    }
                    RelationalDatabaseLock lock = new RelationalDatabaseLock(
                            factory, pooledConnection ? null : initialConnection, updateSql, now, onLockLost,
                            epochSeconds, refreshMillis, pooledConnection, connectionBusyCheck, sqliteBusyDeferral);
                    acquired = true;
                    return lock;
                }

                Integer status = readStatus(initialConnection, table);
                if (status != null && status == MIGRATION_INCOMPLETE) {
                    throw new DatabaseMigrationIncompleteException();
                }
                if (status == null) {
                    throw new DatabaseLockMissingRowException(
                            "The selected CoreProtect database is missing its database lock row.");
                }
                if (status != ACTIVE && status != INACTIVE) {
                    throw new SQLException("The selected CoreProtect database has an invalid database lock row.");
                }

                long remaining = deadline - System.nanoTime();
                if (!wait || remaining <= 0L) {
                    if (wait) {
                        Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_2));
                        Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_3));
                        Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_4));
                    }
                    throw new DatabaseLockClaimException(status,
                            status == ACTIVE ? "The selected CoreProtect database is locked by another instance."
                                    : "Unable to acquire the CoreProtect database lock");
                }

                if (!reportedWait) {
                    Chat.sendConsoleMessage("[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_1));
                    reportedWait = true;
                }

                long sleepNanos = retryNanos > 0L ? Math.min(remaining, retryNanos) : remaining;
                try {
                    TimeUnit.NANOSECONDS.sleep(sleepNanos);
                }
                catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Interrupted while waiting for the CoreProtect database lock", exception);
                }
            }
        }
        finally {
            if (!acquired) {
                closeQuietly(initialConnection, null);
            }
        }
    }

    public boolean isPooledConnection() {
        return pooledConnection;
    }

    public boolean isOwned() {
        return !closed && owned && (activeInProcessWork > 0
                || busyDeferred
                || isConnectionBusyLocked()
                || (epochSeconds.getAsLong() - ownedTime) <= EXPIRY_SECONDS);
    }

    public long ownedTime() {
        return ownedTime;
    }

    public void requireCurrent() {
        if (!isOwned()) {
            throw new DatabaseLockOwnershipException(refreshFailure);
        }
    }

    public LeaseScope beginInProcessWork() {
        LeaseScope scope = tryBeginInProcessWork();
        if (scope != null) {
            return scope;
        }
        boolean notifyLost;
        SQLException failureCause;
        synchronized (this) {
            notifyLost = markLostLocked();
            failureCause = refreshFailure;
        }
        notifyLockLost(notifyLost);
        throw ownershipLostException(failureCause);
    }

    LeaseScope tryBeginInProcessWork() {
        synchronized (this) {
            long now = epochSeconds.getAsLong();
            if (closed || !owned || (activeInProcessWork == 0 && !busyDeferred && !isConnectionBusyLocked() && isExpired(now))) {
                return null;
            }
            activeInProcessWork++;
            return new LeaseScope();
        }
    }

    public long prepareCommitRenewal(Connection target) throws SQLException {
        if (target == null) {
            throw new IllegalArgumentException("Commit connection cannot be null");
        }
        boolean notifyLost = false;
        SQLException failureCause = null;
        synchronized (this) {
            long now = epochSeconds.getAsLong();
            if (closed || !owned || (activeInProcessWork == 0 && !busyDeferred && !isConnectionBusyLocked() && isExpired(now))) {
                notifyLost = markLostLocked();
                failureCause = refreshFailure;
            }
            else {
                int updated = executeOwnedUpdate(target, ownedStatus, now, ownedStatus, ownedTime);
                if (updated == 1) {
                    return now;
                }
                notifyLost = markLostLocked();
            }
        }
        notifyLockLost(notifyLost);
        throw ownershipLostException(failureCause);
    }

    public void completeCommitRenewal(long renewedTime) {
        synchronized (this) {
            if (!closed && owned && renewedTime >= ownedTime) {
                ownedTime = renewedTime;
                refreshFailure = null;
                busyDeferred = false;
                Process.lastLockUpdate = (int) renewedTime;
            }
        }
    }

    public void renewOnConnection(Connection target) {
        if (target == null) {
            revalidate();
            return;
        }
        boolean notifyLost = false;
        boolean failed = false;
        SQLException failureCause = null;

        synchronized (this) {
            long now = epochSeconds.getAsLong();
            if (closed || !owned || (activeInProcessWork == 0 && !busyDeferred && !isConnectionBusyLocked() && isExpired(now))) {
                notifyLost = markLostLocked();
                failed = true;
                failureCause = refreshFailure;
            }
            else {
                try {
                    int updated = executeOwnedUpdate(target, ownedStatus, now, ownedStatus, ownedTime);
                    if (updated == 1) {
                        ownedTime = now;
                        refreshFailure = null;
                        busyDeferred = false;
                        Process.lastLockUpdate = (int) now;
                    }
                    else {
                        notifyLost = markLostLocked();
                        failed = true;
                        failureCause = refreshFailure;
                    }
                }
                catch (SQLException exception) {
                    refreshFailure = exception;
                    failureCause = exception;
                    if (Process.isSqliteBusy(exception) && sqliteBusyDeferral != null && sqliteBusyDeferral.getAsBoolean()) {
                        busyDeferred = true;
                    }
                    else {
                        failed = true;
                        if (isExpired(epochSeconds.getAsLong())) {
                            busyDeferred = false;
                            notifyLost = markLostLocked();
                        }
                    }
                }
            }
        }

        notifyLockLost(notifyLost);
        if (failed) {
            throw ownershipLostException(failureCause);
        }
    }

    public void revalidate() {
        if (pooledConnection) {
            revalidatePooled();
            return;
        }

        boolean notifyLost = false;
        boolean failed = false;
        SQLException failureCause = null;

        synchronized (this) {
            long now = epochSeconds.getAsLong();
            if (closed || !owned || (!busyDeferred && isExpired(now))) {
                notifyLost = markLostLocked();
                failed = true;
                failureCause = refreshFailure;
            }
            else {
                try {
                    int updated = executeRevalidateUpdateWithRetry(now);
                    if (updated == 1) {
                        long renewedTime = epochSeconds.getAsLong();
                        ownedTime = now;
                        refreshFailure = null;
                        busyDeferred = false;
                        Process.lastLockUpdate = (int) now;
                        if (isExpired(renewedTime)) {
                            notifyLost = markLostLocked();
                            failed = true;
                        }
                    }
                    else {
                        notifyLost = markLostLocked();
                        failed = true;
                        failureCause = refreshFailure;
                    }
                }
                catch (SQLException exception) {
                    refreshFailure = exception;
                    failureCause = exception;
                    if (Process.isSqliteBusy(exception) && sqliteBusyDeferral != null && sqliteBusyDeferral.getAsBoolean()) {
                        busyDeferred = true;
                    }
                    else {
                        failed = true;
                        if (isExpired(epochSeconds.getAsLong())) {
                            busyDeferred = false;
                            notifyLost = markLostLocked();
                        }
                    }
                }
            }
        }

        notifyLockLost(notifyLost);
        if (failed) {
            throw ownershipLostException(failureCause);
        }
    }

    public <T> T runSqliteSchemaChange(Connection schemaConnection, SchemaChangeWork<T> work) throws SQLException {
        Objects.requireNonNull(work, "work");
        if (schemaConnection == null) {
            throw new IllegalArgumentException("SQLite schema connection cannot be null");
        }
        if (schemaConnection.isReadOnly()) {
            throw new IllegalArgumentException("SQLite schema connection cannot be read-only");
        }
        if (!schemaConnection.getAutoCommit()) {
            throw new IllegalStateException("SQLite schema changes must own their transaction");
        }

        boolean notifyLost = false;
        try {
            synchronized (this) {
                long now = epochSeconds.getAsLong();
                if (closed || !owned || isExpired(now)) {
                    notifyLost = markLostLocked();
                    throw ownershipLostException(refreshFailure);
                }

                long expectedTime = ownedTime;
                int expectedStatus = ownedStatus;
                boolean restoreAutoCommit = false;
                Throwable primaryFailure = null;
                try {
                    schemaConnection.setAutoCommit(false);
                    restoreAutoCommit = true;

                    if (isExpired(epochSeconds.getAsLong())
                            || executeOwnedUpdate(schemaConnection, expectedStatus, expectedTime, expectedStatus, expectedTime) != 1
                            || isExpired(epochSeconds.getAsLong())) {
                        notifyLost = markLostLocked();
                        throw ownershipLostException(refreshFailure);
                    }

                    T result = work.execute(schemaConnection);

                    long renewedTime = epochSeconds.getAsLong();
                    if (executeOwnedUpdate(schemaConnection, expectedStatus, renewedTime, expectedStatus, expectedTime) != 1) {
                        notifyLost = markLostLocked();
                        throw ownershipLostException(null);
                    }

                    schemaConnection.commit();
                    ownedTime = renewedTime;
                    refreshFailure = null;
                    Process.lastLockUpdate = (int) renewedTime;
                    return result;
                }
                catch (Throwable failure) {
                    primaryFailure = failure;
                    try {
                        schemaConnection.rollback();
                    }
                    catch (Throwable rollbackFailure) {
                        failure.addSuppressed(rollbackFailure);
                    }
                    if (failure instanceof SQLException) {
                        throw (SQLException) failure;
                    }
                    if (failure instanceof RuntimeException) {
                        throw (RuntimeException) failure;
                    }
                    if (failure instanceof Error) {
                        throw (Error) failure;
                    }
                    throw new SQLException("SQLite schema change failed", failure);
                }
                finally {
                    if (restoreAutoCommit) {
                        try {
                            schemaConnection.setAutoCommit(true);
                        }
                        catch (Throwable restoreFailure) {
                            if (primaryFailure != null) {
                                primaryFailure.addSuppressed(restoreFailure);
                            }
                            else if (restoreFailure instanceof SQLException) {
                                throw (SQLException) restoreFailure;
                            }
                            else if (restoreFailure instanceof RuntimeException) {
                                throw (RuntimeException) restoreFailure;
                            }
                            else if (restoreFailure instanceof Error) {
                                throw (Error) restoreFailure;
                            }
                            else {
                                throw new SQLException("Unable to restore auto-commit after SQLite schema change", restoreFailure);
                            }
                        }
                    }
                }
            }
        }
        finally {
            notifyLockLost(notifyLost);
        }
    }

    private int executeRevalidateUpdateWithRetry(long now) throws SQLException {
        if (connection == null) {
            openLeaseConnection();
        }
        try {
            return executeOwnedUpdate(connection, ownedStatus, now, ownedStatus, ownedTime);
        }
        catch (SQLException exception) {
            if (!isConnectionError(exception)) {
                throw exception;
            }
            Connection broken = connection;
            connection = null;
            closeQuietly(broken, exception);
            if (factory == null) {
                throw exception;
            }
            try {
                openLeaseConnection();
                return executeOwnedUpdate(connection, ownedStatus, now, ownedStatus, ownedTime);
            }
            catch (SQLException retryException) {
                retryException.addSuppressed(exception);
                if (isConnectionError(retryException)) {
                    Connection retryBroken = connection;
                    connection = null;
                    closeQuietly(retryBroken, retryException);
                }
                throw retryException;
            }
        }
    }

    private void openLeaseConnection() throws SQLException {
        if (factory == null) {
            throw new SQLException("Unable to reopen the CoreProtect database lock connection");
        }
        connection = factory.open();
        if (connection == null) {
            throw new SQLException("Unable to reopen the CoreProtect database lock connection");
        }
    }

    private void endInProcessWork(Connection idleConnection) {
        boolean notifyLost = false;
        boolean needsPooledRenew = false;
        long pooledNow = 0L;
        int pooledStatus = 0;
        long pooledExpectedTime = 0L;

        synchronized (this) {
            activeInProcessWork = Math.max(0, activeInProcessWork - 1);
            if (activeInProcessWork > 0 || closed || !owned) {
                return;
            }
            long now = epochSeconds.getAsLong();
            if (!busyDeferred && !isExpired(now)) {
                return;
            }
            if (isUsableIdleConnection(idleConnection)) {
                try {
                    int updated = executeOwnedUpdate(idleConnection, ownedStatus, now, ownedStatus, ownedTime);
                    if (updated == 1) {
                        ownedTime = now;
                        refreshFailure = null;
                        busyDeferred = false;
                        Process.lastLockUpdate = (int) now;
                    }
                    else {
                        notifyLost = markLostLocked();
                    }
                }
                catch (SQLException exception) {
                    refreshFailure = exception;
                    if (Process.isSqliteBusy(exception) && sqliteBusyDeferral != null && sqliteBusyDeferral.getAsBoolean()) {
                        busyDeferred = true;
                    }
                    else if (pooledConnection && isConnectionBusyLocked()) {
                        busyDeferred = true;
                    }
                    else if (isExpired(epochSeconds.getAsLong()) && !isConnectionBusyLocked()) {
                        busyDeferred = false;
                        notifyLost = markLostLocked();
                    }
                }
            }
            else if (!pooledConnection) {
                try {
                    int updated = executeRevalidateUpdateWithRetry(now);
                    if (updated == 1) {
                        ownedTime = now;
                        refreshFailure = null;
                        busyDeferred = false;
                        Process.lastLockUpdate = (int) now;
                    }
                    else {
                        notifyLost = markLostLocked();
                    }
                }
                catch (SQLException exception) {
                    refreshFailure = exception;
                    if (Process.isSqliteBusy(exception) && sqliteBusyDeferral != null && sqliteBusyDeferral.getAsBoolean()) {
                        busyDeferred = true;
                    }
                    else if (isExpired(epochSeconds.getAsLong())) {
                        busyDeferred = false;
                        notifyLost = markLostLocked();
                    }
                }
            }
            else if (!isConnectionBusyLocked()) {
                needsPooledRenew = true;
                pooledNow = now;
                pooledStatus = ownedStatus;
                pooledExpectedTime = ownedTime;
            }
            else {
                busyDeferred = true;
            }
        }

        if (needsPooledRenew) {
            PooledUpdateOutcome outcome = executePooledUpdateOutsideMonitor(pooledNow, pooledStatus, pooledExpectedTime, false);
            notifyLost = outcome.notifyLost;
        }
        notifyLockLost(notifyLost);
    }

    private void revalidatePooled() {
        long now;
        int expectedStatus = 0;
        long expectedTime = 0L;
        boolean notifyLost = false;
        SQLException failureCause = null;
        boolean failedPreCheck = false;

        synchronized (this) {
            now = epochSeconds.getAsLong();
            if (closed || !owned || (!busyDeferred && !isConnectionBusyLocked() && isExpired(now))) {
                notifyLost = markLostLocked();
                failureCause = refreshFailure;
                failedPreCheck = true;
            }
            else {
                expectedStatus = ownedStatus;
                expectedTime = ownedTime;
            }
        }
        if (failedPreCheck) {
            notifyLockLost(notifyLost);
            throw ownershipLostException(failureCause);
        }

        PooledUpdateOutcome outcome = executePooledUpdateOutsideMonitor(now, expectedStatus, expectedTime, true);
        notifyLockLost(outcome.notifyLost);
        if (outcome.failed) {
            throw ownershipLostException(outcome.failureCause);
        }
    }

    private PooledUpdateOutcome executePooledUpdateOutsideMonitor(long now, int expectedStatus, long expectedTime, boolean failOnException) {
        synchronized (pooledUpdateLock) {
            synchronized (this) {
                if (closed || !owned) {
                    return new PooledUpdateOutcome(false, failOnException, refreshFailure);
                }
                long currentNow = epochSeconds.getAsLong();
                if (ownedTime != expectedTime) {
                    if (!busyDeferred && !isExpired(currentNow)) {
                        return new PooledUpdateOutcome(false, false, null);
                    }
                    expectedTime = ownedTime;
                    expectedStatus = ownedStatus;
                }
                now = Math.max(now, currentNow);
            }

            int updated = 0;
            SQLException failure = null;
            Connection temp = null;
            try {
                try {
                    temp = factory != null ? factory.open() : null;
                    if (temp == null) {
                        throw new SQLException("Unable to open pooled database lock connection");
                    }
                    now = Math.max(now, epochSeconds.getAsLong());
                    updated = executeOwnedUpdate(temp, expectedStatus, now, expectedStatus, expectedTime);
                }
                catch (SQLException exception) {
                    failure = exception;
                }

                synchronized (this) {
                    if (!owned) {
                        return new PooledUpdateOutcome(false, failOnException, refreshFailure);
                    }
                    if (ownedTime != expectedTime) {
                        return new PooledUpdateOutcome(false, false, null);
                    }
                    if (updated == 1) {
                        ownedTime = now;
                        refreshFailure = null;
                        busyDeferred = false;
                        Process.lastLockUpdate = (int) now;
                        if (closed || activeInProcessWork > 0) {
                            return new PooledUpdateOutcome(false, false, null);
                        }
                        if (failOnException && isExpired(epochSeconds.getAsLong())) {
                            return new PooledUpdateOutcome(markLostLocked(), true, null);
                        }
                        return new PooledUpdateOutcome(false, false, null);
                    }
                    if (closed) {
                        return new PooledUpdateOutcome(false, failOnException, refreshFailure);
                    }
                    if (activeInProcessWork > 0) {
                        return new PooledUpdateOutcome(false, false, null);
                    }
                    if (failure != null) {
                        refreshFailure = failure;
                        boolean busyNow = isConnectionBusyLocked();
                        boolean expiredNow = isExpired(epochSeconds.getAsLong());
                        if (expiredNow && !busyNow) {
                            busyDeferred = false;
                            return new PooledUpdateOutcome(markLostLocked(), failOnException, failure);
                        }
                        if (busyNow) {
                            busyDeferred = true;
                        }
                        return new PooledUpdateOutcome(false, failOnException, failure);
                    }
                    return new PooledUpdateOutcome(markLostLocked(), true, refreshFailure);
                }
            }
            finally {
                closeQuietly(temp, null);
            }
        }
    }

    private static final class PooledUpdateOutcome {
        private final boolean notifyLost;
        private final boolean failed;
        private final SQLException failureCause;

        private PooledUpdateOutcome(boolean notifyLost, boolean failed, SQLException failureCause) {
            this.notifyLost = notifyLost;
            this.failed = failed;
            this.failureCause = failureCause;
        }
    }

    private boolean isConnectionBusyLocked() {
        return connectionBusyCheck != null && connectionBusyCheck.getAsBoolean();
    }

    private static boolean isUsableIdleConnection(Connection idleConnection) {
        if (idleConnection == null) {
            return false;
        }
        try {
            return !idleConnection.isClosed() && idleConnection.getAutoCommit();
        }
        catch (SQLException ignored) {
            return false;
        }
    }

    private boolean isExpired(long now) {
        return (now - ownedTime) > EXPIRY_SECONDS;
    }

    private boolean markLostLocked() {
        if (closed) {
            return false;
        }
        owned = false;
        heartbeat.shutdown();
        if (!lockLostNotified) {
            lockLostNotified = true;
            return true;
        }
        return false;
    }

    private void notifyLockLost(boolean notifyLost) {
        if (notifyLost && onLockLost != null) {
            onLockLost.run();
        }
    }

    private static DatabaseLockOwnershipException ownershipLostException(SQLException cause) {
        return cause != null
                ? new DatabaseLockOwnershipException(cause)
                : new DatabaseLockOwnershipException("The CoreProtect database lock lease is no longer owned");
    }

    void heartbeat() {
        if (pooledConnection) {
            long now;
            int expectedStatus;
            long expectedTime;
            boolean notifyLost = false;
            synchronized (this) {
                if (closed || !owned || activeInProcessWork > 0) {
                    return;
                }
                if (isConnectionBusyLocked()) {
                    busyDeferred = true;
                    return;
                }
                now = epochSeconds.getAsLong();
                if (!busyDeferred && isExpired(now)) {
                    notifyLost = markLostLocked();
                    expectedStatus = 0;
                    expectedTime = 0;
                }
                else {
                    expectedStatus = ownedStatus;
                    expectedTime = ownedTime;
                }
            }
            if (notifyLost) {
                notifyLockLost(true);
                return;
            }
            PooledUpdateOutcome outcome = executePooledUpdateOutsideMonitor(now, expectedStatus, expectedTime, false);
            notifyLockLost(outcome.notifyLost);
            return;
        }

        boolean notifyLost = false;
        synchronized (this) {
            if (closed || !owned || activeInProcessWork > 0) {
                return;
            }
            boolean sqliteBusyActive = sqliteBusyDeferral != null && sqliteBusyDeferral.getAsBoolean();
            if (busyDeferred && sqliteBusyActive) {
                return;
            }
            long now = epochSeconds.getAsLong();
            if (!busyDeferred && !sqliteBusyActive && isExpired(now)) {
                notifyLost = markLostLocked();
            }
            else {
                try {
                    if (connection == null) {
                        connection = factory.open();
                        if (connection == null) {
                            throw new SQLException("Unable to reopen the CoreProtect database lock connection");
                        }
                    }
                    int updated = executeOwnedUpdate(connection, ownedStatus, now, ownedStatus, ownedTime);
                    if (updated == 1) {
                        ownedTime = now;
                        refreshFailure = null;
                        busyDeferred = false;
                        Process.lastLockUpdate = (int) now;
                    }
                    else {
                        notifyLost = markLostLocked();
                    }
                }
                catch (SQLException exception) {
                    refreshFailure = exception;
                    if (isConnectionError(exception)) {
                        Connection broken = connection;
                        connection = null;
                        closeQuietly(broken, exception);
                    }
                    if (Process.isSqliteBusy(exception) && sqliteBusyDeferral != null && sqliteBusyDeferral.getAsBoolean()) {
                        busyDeferred = true;
                    }
                    else if ((epochSeconds.getAsLong() - ownedTime) > EXPIRY_SECONDS) {
                        busyDeferred = false;
                        notifyLost = markLostLocked();
                    }
                }
            }
        }
        notifyLockLost(notifyLost);
    }

    public void close(boolean releaseOwnership) throws SQLException {
        Connection connectionToClose;
        boolean shouldRelease;
        long expectedTime;
        int expectedStatus;
        synchronized (this) {
            if (closed) {
                return;
            }
            shouldRelease = releaseOwnership && ownedStatus == ACTIVE && (pooledConnection ? owned : isOwned());
            expectedTime = ownedTime;
            expectedStatus = ownedStatus;
            closed = true;
            lockLostNotified = true;
            if (!pooledConnection || !shouldRelease) {
                owned = false;
            }
            heartbeat.shutdown();
            connectionToClose = connection;
            connection = null;
        }

        if (pooledConnection) {
            closeQuietly(connectionToClose, null);
            if (!shouldRelease) {
                return;
            }
            synchronized (pooledUpdateLock) {
                synchronized (this) {
                    expectedStatus = ownedStatus;
                    expectedTime = ownedTime;
                    owned = false;
                }
                Connection closeable = factory != null ? factory.open() : null;
                if (closeable != null) {
                    try (Connection target = closeable) {
                        executeOwnedUpdate(target, INACTIVE, epochSeconds.getAsLong(), expectedStatus, expectedTime);
                    }
                }
            }
            return;
        }

        Connection target = connectionToClose != null ? connectionToClose : (shouldRelease ? factory.open() : null);
        if (target != null) {
            try (Connection closeable = target) {
                if (shouldRelease) {
                    executeOwnedUpdate(closeable, INACTIVE, epochSeconds.getAsLong(), expectedStatus, expectedTime);
                }
            }
        }
    }

    @Override
    public void close() throws SQLException {
        close(true);
    }

    private int executeOwnedUpdate(Connection target, int nextStatus, long nextTime, int expectedStatus, long expectedTime)
            throws SQLException {
        try (PreparedStatement statement = target.prepareStatement(updateSql + " AND status=? AND time=?")) {
            statement.setInt(1, nextStatus);
            statement.setLong(2, nextTime);
            statement.setInt(3, expectedStatus);
            statement.setLong(4, expectedTime);
            return statement.executeUpdate();
        }
    }

    private static Integer readStatus(Connection connection, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT status FROM " + table + " WHERE rowid=1");
                ResultSet resultSet = statement.executeQuery()) {
            if (!resultSet.next()) {
                return null;
            }
            int value = resultSet.getInt(1);
            return resultSet.wasNull() ? null : Integer.valueOf(value);
        }
    }

    private static boolean isConnectionError(SQLException root) {
        return Throwables.anyMatch(root, current -> {
            if (!(current instanceof SQLException)) {
                return false;
            }
            String state = ((SQLException) current).getSQLState();
            return state != null && state.startsWith("08");
        });
    }

    private static void closeQuietly(Connection connection, Throwable primaryFailure) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        }
        catch (SQLException closeFailure) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(closeFailure);
            }
        }
    }
}
