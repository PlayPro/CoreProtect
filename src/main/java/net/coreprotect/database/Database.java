package net.coreprotect.database;

import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.sqlite.Function;
import org.sqlite.SQLiteConnection;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.ConsumerBatch;
import net.coreprotect.consumer.Queue;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.clickhouse.ClickHouseConsumerWriteBatch;
import net.coreprotect.database.clickhouse.ClickHouseDatabase;
import net.coreprotect.database.clickhouse.ClickHouseJdbcConfig;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.model.rollback.RollbackUpdateTargets;
import net.coreprotect.patch.Patch;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Throwables;
import net.coreprotect.utility.VersionUtils;

public class Database extends Queue {

    public static final int SIGN = 0;
    public static final int BLOCK = 1;
    public static final int SKULL = 2;
    public static final int CONTAINER = 3;
    public static final int WORLD = 4;
    public static final int CHAT = 5;
    public static final int COMMAND = 6;
    public static final int SESSION = 7;
    public static final int ENTITY = 8;
    public static final int MATERIAL = 9;
    public static final int ART = 10;
    public static final int ENTITY_MAP = 11;
    public static final int BLOCKDATA = 12;
    public static final int ITEM = 13;
    public static final int ENTITY_CONTAINER = 15;
    public static final int ENTITY_INTERACTION = 16;

    public static final int DATABASE_LOCK_INACTIVE = 0;
    public static final int DATABASE_LOCK_ACTIVE = 1;
    public static final int DATABASE_LOCK_MIGRATION_INCOMPLETE = 2;
    public static final int DUCKDB_BLOCK_SIZE = 128 * 1024;
    public static final String DUCKDB_WAL_AUTOCHECKPOINT = "64MiB";

    public enum LockClaimOutcome {
        CLAIMED,
        DISABLED
    }

    private static final int ROLLED_BACK_UPDATE_BATCH_SIZE = 1000;
    private static final int DUCKDB_ROLLED_BACK_UPDATE_BATCH_SIZE = 5000;
    private static final long CLICKHOUSE_CONNECTION_ERROR_INTERVAL_NANOS = 30_000_000_000L;

    private static final Map<Integer, String> SQL_QUERIES = new HashMap<>();
    private static final Set<Connection> ACTIVE_CONNECTIONS = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final ThreadLocal<Boolean> TRANSACTION_ROLLBACK_ONLY = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Boolean> TRANSACTION_ROLLBACK_ACKNOWLEDGED = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Connection> BOUND_LOCK_CONNECTION = new ThreadLocal<>();
    private static final List<String> SPATIAL_INDEX_COLUMNS = List.of("wid", "x", "y", "z", "time");
    private static final DatabaseMappingCache MAPPING_CACHE = new DatabaseMappingCache();
    private static volatile ClickHouseDatabase clickHouseDatabase;
    private static volatile RelationalDatabaseLock activeRelationalLock;
    private static volatile boolean migrationLeaseActive;
    private static long nextClickHouseConnectionErrorReport;

    static {
        // Initialize SQL queries for different table types
        SQL_QUERIES.put(SIGN, "INSERT INTO %sprefix%sign (time, %user%, wid, x, y, z, action, color, color_secondary, data, waxed, face, line_1, line_2, line_3, line_4, line_5, line_6, line_7, line_8) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(BLOCK, "INSERT INTO %sprefix%block (time, %user%, wid, x, y, z, type, data, meta, blockdata, action, rolled_back) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(SKULL, "INSERT INTO %sprefix%skull (time, owner, skin) VALUES (?, ?, ?)");
        SQL_QUERIES.put(CONTAINER, "INSERT INTO %sprefix%container (time, %user%, wid, x, y, z, type, data, amount, metadata, action, rolled_back) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(ITEM, "INSERT INTO %sprefix%item (time, %user%, wid, x, y, z, type, data, amount, action, rolled_back) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(WORLD, "INSERT INTO %sprefix%world (id, world) VALUES (?, ?)");
        SQL_QUERIES.put(CHAT, "INSERT INTO %sprefix%chat (time, %user%, wid, x, y, z, message) VALUES (?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(COMMAND, "INSERT INTO %sprefix%command (time, %user%, wid, x, y, z, message) VALUES (?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(SESSION, "INSERT INTO %sprefix%session (time, %user%, wid, x, y, z, action) VALUES (?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(ENTITY, "INSERT INTO %sprefix%entity (time, data) VALUES (?, ?)");
        SQL_QUERIES.put(MATERIAL, "INSERT INTO %sprefix%material_map (id, material) VALUES (?, ?)");
        SQL_QUERIES.put(ART, "INSERT INTO %sprefix%art_map (id, art) VALUES (?, ?)");
        SQL_QUERIES.put(ENTITY_MAP, "INSERT INTO %sprefix%entity_map (id, entity) VALUES (?, ?)");
        SQL_QUERIES.put(BLOCKDATA, "INSERT INTO %sprefix%blockdata_map (id, data_hash, data) VALUES (?, ?, ?)");
        SQL_QUERIES.put(ENTITY_CONTAINER, "INSERT INTO %sprefix%entity_container (time, %user%, entity_spawn_rowid, wid, x, y, z, type, data, amount, metadata, action, rolled_back) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        SQL_QUERIES.put(ENTITY_INTERACTION, "INSERT INTO %sprefix%entity_interaction (time, %user%, entity_spawn_rowid, wid, x, y, z, type, action, metadata, rolled_back) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
    }

    @Deprecated
    public static void beginTransaction(Statement statement, boolean isMySQL) throws SQLException {
        beginTransaction(statement, isMySQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
    }

    public static void beginTransaction(Statement statement, DatabaseType databaseType) throws SQLException {
        rejectClickHouseTransaction(databaseType);
        Consumer.transacting = true;
        TRANSACTION_ROLLBACK_ONLY.set(false);
        TRANSACTION_ROLLBACK_ACKNOWLEDGED.set(false);
        boolean started = false;
        try {
            if (databaseType.isDuckDB()) {
                statement.getConnection().setAutoCommit(false);
                try (ResultSet ignored = statement.executeQuery("SELECT 1")) {
                    // DuckDB starts JDBC transactions lazily.
                }
            }
            else if (databaseType.isMySQL()) {
                statement.executeUpdate("START TRANSACTION");
            }
            else {
                statement.executeUpdate("BEGIN TRANSACTION");
            }
            started = true;
        }
        finally {
            if (!started) {
                clearTransactionState();
            }
        }
    }

    @Deprecated
    public static void commitTransaction(Statement statement, boolean isMySQL) throws TransactionCommitException {
        commitTransaction(statement, isMySQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
    }

    public static void commitTransaction(Statement statement, DatabaseType databaseType) throws TransactionCommitException {
        boolean rollbackOnly = isTransactionRollbackOnly();
        Exception failure = null;
        try {
            if (commitTransactionChecked(statement, databaseType)) {
                return;
            }
        }
        catch (SQLException | InterruptedException exception) {
            failure = exception;
        }
        try {
            if (!rollbackOnly && !databaseType.isClickHouse()) {
                rollbackTransaction(statement, databaseType);
            }
        }
        finally {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
        throw new TransactionCommitException(failure);
    }

    @Deprecated
    public static boolean commitTransactionChecked(Statement statement, boolean isMySQL) throws SQLException, InterruptedException {
        return commitTransactionChecked(statement, isMySQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
    }

    public static boolean commitTransactionChecked(Statement statement, DatabaseType databaseType) throws SQLException, InterruptedException {
        return commitTransactionChecked(statement, databaseType, null);
    }

    public static boolean commitTransactionChecked(Statement statement, DatabaseType databaseType, Runnable onCommitAttempt) throws SQLException, InterruptedException {
        return commitTransactionChecked(statement, databaseType, onCommitAttempt, null);
    }

    public static boolean commitTransactionChecked(Statement statement, DatabaseType databaseType, Runnable onCommitAttempt, AtomicReference<Exception> failureOut) throws SQLException, InterruptedException {
        rejectClickHouseTransaction(databaseType);
        if (failureOut != null) {
            failureOut.set(null);
        }
        if (TRANSACTION_ROLLBACK_ONLY.get()) {
            boolean acknowledged = databaseType.isDuckDB() && TRANSACTION_ROLLBACK_ACKNOWLEDGED.get();
            boolean rolledBack = rollbackTransaction(statement, databaseType);
            return acknowledged && rolledBack;
        }

        int attempt = 0;

        try {
            while (true) {
                try {
                    if (databaseType.isDuckDB()) {
                        Connection connection = statement.getConnection();
                        if (onCommitAttempt != null) {
                            onCommitAttempt.run();
                        }
                        connection.commit();
                        try {
                            connection.setAutoCommit(true);
                        }
                        catch (Exception cleanupException) {
                            reportDatabaseFailure(cleanupException);
                            try {
                                connection.close();
                            }
                            catch (Exception closeException) {
                                reportDatabaseFailure(closeException);
                            }
                        }
                    }
                    else {
                        if (onCommitAttempt != null) {
                            onCommitAttempt.run();
                        }
                        statement.executeUpdate(databaseType.isMySQL() ? "COMMIT" : "COMMIT TRANSACTION");
                    }
                    return true;
                }
                catch (Exception e) {
                    if (databaseType != null && databaseType.isSQLite() && Process.isSqliteBusy(e)) {
                        attempt++;
                        if (attempt < ConsumerBatch.SQLITE_BUSY_MAX_ATTEMPTS
                                && !Consumer.isShutdownDrainStopped()
                                && !Thread.currentThread().isInterrupted()) {
                            long sleepMillis = ConsumerBatch.computeBusyBackoffMillis(attempt, 0L, 0L);
                            if (sleepMillis > 0L) {
                                try {
                                    Thread.sleep(sleepMillis);
                                }
                                catch (InterruptedException ie) {
                                    if (ie.getCause() == null) {
                                        ie.initCause(e);
                                    }
                                    else {
                                        ie.addSuppressed(e);
                                    }
                                    throw ie;
                                }
                            }
                            continue;
                        }
                    }
                    if (failureOut != null) {
                        failureOut.set(e);
                    }
                    reportDatabaseFailure(e);
                    return false;
                }
            }
        }
        finally {
            clearTransactionState();
        }
    }

    @Deprecated
    public static boolean rollbackTransaction(Statement statement, boolean isMySQL) {
        return rollbackTransaction(statement, isMySQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
    }

    public static boolean rollbackTransaction(Statement statement, DatabaseType databaseType) {
        if (databaseType.isClickHouse()) {
            throw new UnsupportedOperationException("ClickHouse writes use immutable consumer batches, not JDBC transactions");
        }
        boolean rolledBack = false;
        try {
            if (databaseType.isDuckDB()) {
                Connection connection = statement.getConnection();
                connection.rollback();
                rolledBack = true;
                try {
                    connection.setAutoCommit(true);
                }
                catch (Exception cleanupException) {
                    reportDatabaseFailure(cleanupException);
                    try {
                        connection.close();
                    }
                    catch (Exception closeException) {
                        reportDatabaseFailure(closeException);
                    }
                }
            }
            else {
                statement.executeUpdate(databaseType.isMySQL() ? "ROLLBACK" : "ROLLBACK TRANSACTION");
                rolledBack = true;
            }
        }
        catch (Exception e) {
            reportDatabaseFailure(e);
        }
        finally {
            clearTransactionState();
        }
        return rolledBack;
    }

    private static void clearTransactionState() {
        Consumer.transacting = false;
        Consumer.interrupt = false;
        TRANSACTION_ROLLBACK_ONLY.remove();
        TRANSACTION_ROLLBACK_ACKNOWLEDGED.remove();
    }

    public static void acknowledgeRollbackOnlyTransaction() {
        if (TRANSACTION_ROLLBACK_ONLY.get()) {
            TRANSACTION_ROLLBACK_ACKNOWLEDGED.set(true);
        }
    }

    static boolean isTransactionRollbackOnly() {
        return TRANSACTION_ROLLBACK_ONLY.get();
    }

    static boolean isRollbackOnlyTransactionAcknowledged() {
        return TRANSACTION_ROLLBACK_ONLY.get() && TRANSACTION_ROLLBACK_ACKNOWLEDGED.get();
    }

    public static void executeSavepoint(Statement statement, String name, SavepointOperation operation) throws Exception {
        rejectClickHouseTransaction(ConfigHandler.databaseType);
        if (ConfigHandler.databaseType.isDuckDB()) {
            try {
                operation.execute();
            }
            catch (Exception e) {
                TRANSACTION_ROLLBACK_ONLY.set(true);
                throw e;
            }
            return;
        }

        statement.execute("SAVEPOINT " + name);
        try {
            operation.execute();
            statement.execute("RELEASE SAVEPOINT " + name);
        }
        catch (Exception e) {
            try {
                statement.execute("ROLLBACK TO SAVEPOINT " + name);
            }
            catch (Exception rollbackException) {
                TRANSACTION_ROLLBACK_ONLY.set(true);
                e.addSuppressed(rollbackException);
            }
            try {
                statement.execute("RELEASE SAVEPOINT " + name);
            }
            catch (Exception releaseException) {
                TRANSACTION_ROLLBACK_ONLY.set(true);
                e.addSuppressed(releaseException);
            }
            throw e;
        }
    }

    @Deprecated
    public static void performCheckpoint(Statement statement, boolean isMySQL) throws SQLException {
        performCheckpoint(statement, isMySQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
    }

    public static void performCheckpoint(Statement statement, DatabaseType databaseType) throws SQLException {
        if (databaseType.isSQLite()) {
            statement.executeUpdate("PRAGMA wal_checkpoint(TRUNCATE)");
        }
    }

    public static void setMultiInt(PreparedStatement statement, int value, int count) {
        try {
            for (int i = 1; i <= count; i++) {
                statement.setInt(i, value);
            }
        }
        catch (Exception e) {
            reportDatabaseFailure(e);
        }
    }

    public static boolean hasReturningKeys() {
        return hasReturningKeys(ConfigHandler.databaseType);
    }

    static boolean hasReturningKeys(DatabaseType databaseType) {
        DatabaseType resolved = databaseType != null ? databaseType : DatabaseType.SQLITE;
        return resolved.isDuckDB() || (resolved.isSQLite() && ConfigHandler.SERVER_VERSION >= 20);
    }

    static DatabaseType resolveDatabaseType(Connection connection) {
        if (connection != null) {
            try {
                DatabaseMetaData metadata = connection.getMetaData();
                if (metadata != null) {
                    DatabaseType matched = matchDatabaseType(metadata.getDatabaseProductName());
                    if (matched != null) {
                        return matched;
                    }
                    matched = matchDatabaseType(metadata.getURL());
                    if (matched != null) {
                        return matched;
                    }
                    matched = matchDatabaseType(metadata.getDriverName());
                    if (matched != null) {
                        return matched;
                    }
                }
            }
            catch (SQLException ignored) {
            }
        }
        return ConfigHandler.databaseType != null ? ConfigHandler.databaseType : DatabaseType.SQLITE;
    }

    private static DatabaseType matchDatabaseType(String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) {
            return null;
        }
        String lower = descriptor.toLowerCase(Locale.ROOT);
        if (lower.contains("duckdb")) {
            return DatabaseType.DUCKDB;
        }
        if (lower.contains("clickhouse")) {
            return DatabaseType.CLICKHOUSE;
        }
        if (lower.contains("sqlite")) {
            return DatabaseType.SQLITE;
        }
        if (lower.contains("mysql") || lower.contains("mariadb")) {
            return DatabaseType.MYSQL;
        }
        return null;
    }

    public static void handleWriteFailure(Exception exception) {
        boolean columnar = ConfigHandler.databaseType != null && ConfigHandler.databaseType.isColumnar();
        if (columnar || Process.isConsumerWriteFailurePropagationActive()) {
            if (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isDuckDB()) {
                DuckDBRecovery.request(exception);
            }
            if (exception instanceof DatabaseWriteException) {
                throw (DatabaseWriteException) exception;
            }
            throw new DatabaseWriteException(exception);
        }
        ErrorReporter.report(exception);
    }

    public static void reportDatabaseFailure(Throwable failure) {
        if (!DuckDBRecovery.request(failure)) {
            ErrorReporter.report(failure);
        }
    }

    public static void containerBreakCheck(String user, Material type, Object container, ItemStack[] contents, Location location) {
        if (type != null && BlockGroup.CONTAINERS.contains(type) && location != null) {
            Config config = Config.getConfig(location.getWorld());
            boolean itemTransaction = type == Material.ARMOR_STAND || ItemUtils.isItemFrame(type);
            if (config != null && (itemTransaction ? config.ITEM_TRANSACTIONS : config.CONTAINER_TRANSACTIONS)) {
                try {
                    if (contents == null) {
                        contents = ItemUtils.getContainerContents(type, container, location);
                    }
                    if (contents != null) {
                        if (BlockGroup.SHULKER_BOXES.contains(type)) {
                            InventoryChangeListener.flushPendingContainer(location, contents);
                        }
                        else {
                            InventoryChangeListener.queueContainerBreak(user, location, type, contents);
                        }
                    }
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        }
    }

    public static Connection getConnection(boolean onlyCheckTransacting) {
        // Previously 250ms; long consumer commit time may be due to batching (investigate removing batching for SQLite connections)
        return getConnection(false, false, onlyCheckTransacting, 1000);
    }

    public static Connection getConnection(boolean force, int waitTime) {
        return getConnection(force, false, false, waitTime);
    }

    public static Connection getConnection(boolean force, boolean startup, boolean onlyCheckTransacting, int waitTime) {
        if (!databaseAccessAllowed(force)) {
            return null;
        }
        interruptConsumerIfTransacting(onlyCheckTransacting);
        try {
            long started = System.nanoTime();
            long waitNanos = waitTime > 0 ? (long) waitTime * 1_000_000L : 0L;
            boolean[] pausedAbort = new boolean[1];
            while (true) {
                while (sqlitePaused(force, onlyCheckTransacting)) {
                    interruptConsumerIfTransacting(onlyCheckTransacting);
                    if (!databaseAccessAllowed(force) || System.nanoTime() - started >= waitNanos) {
                        return null;
                    }
                    Thread.sleep(1L);
                }
                pausedAbort[0] = false;
                Connection connection = openRegisteredConnection(force, onlyCheckTransacting, true, pausedAbort);
                if (connection != null || !pausedAbort[0]) {
                    return connection;
                }
                if (!databaseAccessAllowed(force) || waitTime <= 0 || System.nanoTime() - started >= waitNanos) {
                    return null;
                }
                interruptConsumerIfTransacting(onlyCheckTransacting);
                Thread.sleep(1L);
            }
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        catch (Exception exception) {
            DatabaseType databaseType = ConfigHandler.databaseType;
            if (databaseType.isMySQL() || databaseType.isColumnar()) {
                ConfigHandler.databaseReachable = false;
            }
            if (databaseType.isMySQL()) {
                Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.MYSQL_UNAVAILABLE));
            }
            boolean recoveryRequested = databaseType.isDuckDB() && DuckDBRecovery.request(exception);
            if (!recoveryRequested && (!databaseType.isClickHouse() || shouldReportClickHouseConnectionError())) {
                ErrorReporter.report(exception);
            }
        }
        return null;
    }

    private static void interruptConsumerIfTransacting(boolean onlyCheckTransacting) {
        if (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite() && Consumer.transacting && onlyCheckTransacting) {
            Consumer.interrupt = true;
        }
    }

    private static boolean databaseAccessAllowed(boolean force) {
        return !Consumer.isDatabaseReloadBlocked() && (force || (!ConfigHandler.converterRunning && !ConfigHandler.purgeRunning));
    }

    static boolean sqlitePaused(boolean force, boolean onlyCheckTransacting) {
        return !force && ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite() && Consumer.isPaused && (Consumer.transacting || !onlyCheckTransacting);
    }

    private static Connection openRegisteredConnection(boolean force, boolean onlyCheckTransacting, boolean publishReachability) throws Exception {
        return openRegisteredConnection(force, onlyCheckTransacting, publishReachability, null);
    }

    private static Connection openRegisteredConnection(boolean force, boolean onlyCheckTransacting, boolean publishReachability, boolean[] pausedAbort) throws Exception {
        Consumer.lockDatabaseAccess();
        try {
            if (!databaseAccessAllowed(force)) {
                return null;
            }
            if (sqlitePaused(force, onlyCheckTransacting)) {
                interruptConsumerIfTransacting(onlyCheckTransacting);
                if (pausedAbort != null) {
                    pausedAbort[0] = true;
                }
                return null;
            }
            DatabaseType databaseType = ConfigHandler.databaseType;
            Connection connection;
            if (databaseType.isMySQL()) {
                var dataSource = ConfigHandler.hikariDataSource;
                if (dataSource == null) {
                    throw new SQLException("The CoreProtect MySQL connection pool is unavailable");
                }
                connection = dataSource.getConnection();
            }
            else if (databaseType.isDuckDB()) {
                connection = DuckDBDatabase.getConnection();
            }
            else if (databaseType.isClickHouse()) {
                connection = requireClickHouseDatabase().openConnection();
            }
            else {
                Properties properties = new Properties();
                properties.setProperty("busy_timeout", "5000");
                connection = DriverManager.getConnection("jdbc:sqlite:" + ConfigHandler.path + ConfigHandler.sqlite, properties);
                if (connection != null) {
                    try {
                        registerSqliteFunctions(connection);
                    }
                    catch (SQLException | RuntimeException | Error exception) {
                        try {
                            connection.close();
                        }
                        catch (SQLException closeFailure) {
                            exception.addSuppressed(closeFailure);
                        }
                        throw exception;
                    }
                }
            }
            if (connection != null) {
                registerConnection(connection);
                if (publishReachability) {
                    ConfigHandler.databaseReachable = true;
                }
            }
            return connection;
        }
        finally {
            Consumer.unlockDatabaseAccess();
        }
    }

    public static void registerSqliteFunctions(Connection connection) throws SQLException {
        if (connection == null) {
            return;
        }
        SQLiteConnection sqliteConnection = null;
        if (connection instanceof SQLiteConnection) {
            sqliteConnection = (SQLiteConnection) connection;
        }
        else if (connection.isWrapperFor(SQLiteConnection.class)) {
            sqliteConnection = connection.unwrap(SQLiteConnection.class);
        }
        if (sqliteConnection == null) {
            return;
        }

        Function.create(sqliteConnection, MessageFilterSql.SQLITE_LOWER_FUNCTION, new Function() {
            @Override
            protected void xFunc() throws SQLException {
                String value = value_text(0);
                if (value == null) {
                    result();
                }
                else {
                    result(MessageFilterSql.lower(value));
                }
            }
        }, 1, Function.FLAG_DETERMINISTIC);
    }

    public static boolean awaitConnectionDrain(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (hasActiveConnections()) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            Thread.sleep(10L);
        }
        return true;
    }

    private static void registerConnection(Connection connection) {
        synchronized (ACTIVE_CONNECTIONS) {
            removeClosedConnections(false);
            ACTIVE_CONNECTIONS.add(connection);
        }
    }

    private static boolean hasActiveConnections() {
        synchronized (ACTIVE_CONNECTIONS) {
            removeClosedConnections(true);
            return !ACTIVE_CONNECTIONS.isEmpty();
        }
    }

    private static boolean hasActiveConnectionsForLock() {
        synchronized (ACTIVE_CONNECTIONS) {
            removeClosedConnections(false);
            return !ACTIVE_CONNECTIONS.isEmpty();
        }
    }

    private static void removeClosedConnections(boolean draining) {
        Iterator<Connection> iterator = ACTIVE_CONNECTIONS.iterator();
        while (iterator.hasNext()) {
            Connection connection = iterator.next();
            try {
                if (connection.isClosed()) {
                    iterator.remove();
                }
            }
            catch (SQLException exception) {
                if (draining) {
                    try {
                        connection.close();
                    }
                    catch (SQLException closeException) {
                        exception.addSuppressed(closeException);
                    }
                    iterator.remove();
                    reportDatabaseFailure(exception);
                }
            }
        }
    }

    private static synchronized boolean shouldReportClickHouseConnectionError() {
        long now = System.nanoTime();
        if (now < nextClickHouseConnectionErrorReport) {
            return false;
        }
        nextClickHouseConnectionErrorReport = now + CLICKHOUSE_CONNECTION_ERROR_INTERVAL_NANOS;
        return true;
    }

    public static DatabaseMappingCache mappingCache() {
        return MAPPING_CACHE;
    }

    public static boolean isActiveDatabaseOpen() {
        if (ConfigHandler.hikariDataSource != null && !ConfigHandler.hikariDataSource.isClosed()) {
            return true;
        }
        if (clickHouseDatabase != null) {
            return true;
        }
        return DuckDBDatabase.isOpen();
    }

    public static boolean hasConnection() {
        DatabaseType type = ConfigHandler.databaseType;
        if (type == null) {
            return false;
        }
        if (type.isClickHouse()) {
            return clickHouseDatabase != null;
        }
        if (type.isMySQL()) {
            return ConfigHandler.hikariDataSource != null && !ConfigHandler.hikariDataSource.isClosed();
        }
        if (type.isDuckDB()) {
            return DuckDBDatabase.isOpen();
        }
        if (ConfigHandler.path == null || ConfigHandler.path.isBlank() || ConfigHandler.sqlite == null || ConfigHandler.sqlite.isBlank()) {
            return false;
        }
        try {
            java.nio.file.Path sqlitePath = ConfigHandler.resolveDatabasePath(ConfigHandler.sqlite);
            return java.nio.file.Files.isRegularFile(sqlitePath) && java.nio.file.Files.size(sqlitePath) > 0L;
        }
        catch (Exception ignored) {
            return false;
        }
    }

    public static Connection openRelationalLockConnection() throws SQLException {
        if (ConfigHandler.databaseType == null || ConfigHandler.databaseType.isClickHouse()) {
            return null;
        }
        if (ConfigHandler.databaseType.isMySQL()) {
            Properties properties = ConfigHandler.mysqlConnectionProperties();
            if (ConfigHandler.username != null) {
                properties.setProperty("user", ConfigHandler.username);
            }
            if (ConfigHandler.password != null) {
                properties.setProperty("password", ConfigHandler.password);
            }
            properties.setProperty("connectTimeout", "5000");
            properties.setProperty("socketTimeout", "5000");
            properties.setProperty("sessionVariables", "innodb_lock_wait_timeout=4,lock_wait_timeout=4");
            return DriverManager.getConnection(ConfigHandler.mysqlJdbcUrl(), properties);
        }
        if (ConfigHandler.databaseType.isDuckDB()) {
            try {
                return DuckDBDatabase.getConnection();
            }
            catch (SQLException exception) {
                throw exception;
            }
            catch (Exception exception) {
                throw new SQLException("Unable to open DuckDB database lock connection", exception);
            }
        }
        Properties properties = new Properties();
        properties.setProperty("busy_timeout", "5000");
        return DriverManager.getConnection("jdbc:sqlite:" + ConfigHandler.path + ConfigHandler.sqlite, properties);
    }

    public static LockClaimOutcome claimRelationalDatabaseLock(boolean enabled, Long retainedTime, boolean wait) throws SQLException {
        if (ConfigHandler.databaseType == null || ConfigHandler.databaseType.isClickHouse()) {
            return null;
        }
        releaseRelationalLock(retainedTime == null);

        int configuredPoolSize = Math.max(1, ConfigHandler.maximumPoolSize);
        boolean mysql = ConfigHandler.databaseType.isMySQL();
        boolean usePoolForClaim = mysql && (!enabled || configuredPoolSize <= 1) && ConfigHandler.hikariDataSource != null;
        RelationalDatabaseLock.ConnectionFactory factory = usePoolForClaim
                ? () -> ConfigHandler.hikariDataSource.getConnection()
                : Database::openRelationalLockConnection;
        boolean pooledConnection = usePoolForClaim && enabled;
        BooleanSupplier connectionBusyCheck = pooledConnection ? Database::hasActiveConnectionsForLock : null;
        BooleanSupplier sqliteBusyDeferral = ConfigHandler.databaseType.isSQLite()
                ? () -> {
                    Config global = Config.getGlobal();
                    return global != null && global.DISABLE_WAL && hasActiveConnectionsForLock();
                }
                : null;

        RelationalDatabaseLock lock = RelationalDatabaseLock.claim(
                factory, ConfigHandler.prefix, enabled, retainedTime, wait, Consumer::haltPersistence,
                pooledConnection, connectionBusyCheck, sqliteBusyDeferral);
        if (!enabled) {
            return LockClaimOutcome.DISABLED;
        }
        if (lock == null) {
            return null;
        }
        activeRelationalLock = lock;
        return LockClaimOutcome.CLAIMED;
    }

    public static final class LockBinding implements AutoCloseable {

        private final Connection previous;

        private LockBinding(Connection previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (previous == null) {
                BOUND_LOCK_CONNECTION.remove();
            }
            else {
                BOUND_LOCK_CONNECTION.set(previous);
            }
        }
    }

    public static LockBinding bindLockConnection(Connection connection) {
        if (connection == null) {
            return null;
        }
        Connection previous = BOUND_LOCK_CONNECTION.get();
        BOUND_LOCK_CONNECTION.set(connection);
        return new LockBinding(previous);
    }

    public static RelationalDatabaseLock.LeaseScope beginInProcessLeaseWork() {
        RelationalDatabaseLock lock = activeRelationalLock;
        if (lock == null || (!lock.isPooledConnection()
                && (ConfigHandler.databaseType == null || !ConfigHandler.databaseType.isSQLite()))) {
            return null;
        }
        return lock.beginInProcessWork();
    }

    public static void renewRelationalLockOnConnection(Connection connection) {
        RelationalDatabaseLock lock = activeRelationalLock;
        if (lock == null) {
            return;
        }
        if (lock.isPooledConnection() || (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isSQLite())) {
            lock.renewOnConnection(connection);
        }
    }

    public static boolean hasActiveRelationalLock() {
        return activeRelationalLock != null;
    }

    public static boolean isRelationalLockLost() {
        RelationalDatabaseLock lock = activeRelationalLock;
        return Config.getGlobal().DATABASE_LOCK && lock != null && !lock.isOwned();
    }

    public static void revalidateRelationalDatabaseLock() {
        RelationalDatabaseLock lock = activeRelationalLock;
        if (lock != null) {
            Connection bound = BOUND_LOCK_CONNECTION.get();
            if (bound != null) {
                lock.renewOnConnection(bound);
            }
            else {
                lock.revalidate();
            }
        }
    }

    public static void runSchemaChange(Connection connection, SchemaChangeAction work) throws SQLException {
        Objects.requireNonNull(work, "work");
        runSchemaChange(connection, target -> {
            work.execute(target);
            return null;
        });
    }

    public static <T> T runSchemaChange(Connection connection, RelationalDatabaseLock.SchemaChangeWork<T> work) throws SQLException {
        Objects.requireNonNull(work, "work");
        RelationalDatabaseLock lock = activeRelationalLock;
        if (lock != null && resolveDatabaseType(connection).isSQLite()) {
            return lock.runSqliteSchemaChange(connection, work);
        }
        return work.execute(connection);
    }

    public static void suspendRelationalLock() {
        releaseRelationalLock(false);
    }

    public static void setMigrationLeaseActive(boolean active) {
        migrationLeaseActive = active;
    }

    public static boolean isMigrationLeaseActive() {
        return migrationLeaseActive;
    }

    public static boolean isLockOwnershipFailure(Throwable failure) {
        return Throwables.anyMatch(failure, RelationalDatabaseLock.DatabaseLockOwnershipException.class)
                || ClickHouseDatabase.isOwnershipFailure(failure);
    }

    private static void releaseRelationalLock(boolean releaseOwnership) {
        RelationalDatabaseLock lock = activeRelationalLock;
        activeRelationalLock = null;
        if (lock != null) {
            try {
                lock.close(releaseOwnership);
            }
            catch (Exception e) {
                reportDatabaseFailure(e);
            }
        }
    }

    public static void closeConnection() {
        releaseRelationalLock(true);
        if (ConfigHandler.hikariDataSource != null) {
            try {
                ConfigHandler.hikariDataSource.close();
            }
            catch (Exception e) {
                ErrorReporter.report(e);
            }
            finally {
                ConfigHandler.hikariDataSource = null;
            }
        }
        try {
            DuckDBDatabase.close();
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
        closeClickHouse();
        MAPPING_CACHE.clear();
    }

    public static synchronized void initializeClickHouse(ClickHouseJdbcConfig config, String prefix) throws SQLException {
        closeClickHouseChecked();
        boolean sharedAccess = !Config.getGlobal().DATABASE_LOCK;
        ClickHouseDatabase initialized = ClickHouseDatabase.initialize(config, prefix, Paths.get(ConfigHandler.path), sharedAccess);
        try {
            initialized.ensureCoreData(Patch.currentPluginBuildVersion().display());
            if (!sharedAccess && !isMigrationLeaseActive()) {
                initialized.updateDatabaseLockStatus(DATABASE_LOCK_ACTIVE);
            }
        }
        catch (SQLException | RuntimeException exception) {
            try {
                initialized.close();
            }
            catch (SQLException closeException) {
                exception.addSuppressed(closeException);
            }
            throw exception;
        }
        clickHouseDatabase = initialized;
        ConfigHandler.databaseTables.clear();
        ConfigHandler.databaseTables.addAll(DATABASE_TABLES);
    }

    public static boolean isClickHouseLockLost() {
        ClickHouseDatabase database = clickHouseDatabase;
        return ConfigHandler.databaseType != null
                && ConfigHandler.databaseType.isClickHouse()
                && database != null
                && database.hasLostWriteOwnership();
    }

    public static boolean hasActiveClickHouseLock() {
        ClickHouseDatabase database = clickHouseDatabase;
        return ConfigHandler.databaseType != null
                && ConfigHandler.databaseType.isClickHouse()
                && database != null
                && database.ownsDatabaseLock();
    }

    public static ClickHouseDatabase getActiveClickHouseDatabase() throws SQLException {
        return requireClickHouseDatabase();
    }

    public static synchronized ClickHouseDatabase detachClickHouseDatabase() throws SQLException {
        ClickHouseDatabase database = clickHouseDatabase;
        if (database == null) {
            throw new SQLException("ClickHouse is not initialized");
        }
        clickHouseDatabase = null;
        return database;
    }

    public static synchronized void installClickHouseDatabase(ClickHouseDatabase database) throws SQLException {
        if (database == null) {
            throw new IllegalArgumentException("ClickHouse database cannot be null");
        }
        if (clickHouseDatabase != database) {
            closeClickHouseChecked();
            clickHouseDatabase = database;
        }
        ConfigHandler.databaseTables.clear();
        ConfigHandler.databaseTables.addAll(DATABASE_TABLES);
    }

    public static boolean hasIncompleteMigrationMarker() throws SQLException {
        try (Connection connection = openRegisteredConnection(true, false, false)) {
            if (connection == null) {
                throw new SQLException("Unable to open the database to inspect its migration marker");
            }
            String sql = "SELECT 1 FROM " + ConfigHandler.prefix + "database_lock WHERE rowid=1 AND status=" + DATABASE_LOCK_MIGRATION_INCOMPLETE + " LIMIT 1";
            try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery(sql)) {
                return resultSet.next();
            }
        }
        catch (SQLException exception) {
            throw exception;
        }
        catch (Exception exception) {
            throw new SQLException("Unable to inspect the CoreProtect database migration marker", exception);
        }
    }

    public static ConsumerWriteBatch openConsumerWriteBatch(Connection connection) throws SQLException {
        if (ConfigHandler.databaseType.isClickHouse()) {
            return new ClickHouseConsumerWriteBatch(requireClickHouseDatabase(), ConfigHandler.prefix);
        }
        return new RelationalConsumerWriteBatch(connection, ConfigHandler.databaseType, activeRelationalLock);
    }

    public static void publishClickHouseIdentifiers(ConsumerWriteBatch.ReferenceKind kind, Map<Integer, String> identifiers) throws SQLException {
        requireClickHouseDatabase().publishIdentifiers(kind, identifiers);
    }

    public static int nextClickHouseIdentifierId(ConsumerWriteBatch.ReferenceKind kind, String value, int currentMaximum) throws SQLException {
        return requireClickHouseDatabase().nextIdentifierId(kind, value, currentMaximum);
    }

    public static String findClickHouseIdentifierValue(ConsumerWriteBatch.ReferenceKind kind, int id) throws SQLException {
        return requireClickHouseDatabase().findIdentifierValue(kind, id);
    }

    public static int findClickHouseIdentifierId(ConsumerWriteBatch.ReferenceKind kind, String value) throws SQLException {
        return requireClickHouseDatabase().findIdentifierId(kind, value);
    }

    public static void recordDatabaseVersion(Statement statement, String version) throws SQLException {
        if (ConfigHandler.databaseType.isClickHouse()) {
            requireClickHouseDatabase().updateCoreVersion(version);
            return;
        }
        int timestamp = (int) (System.currentTimeMillis() / 1000L);
        runSchemaChange(statement.getConnection(), connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + ConfigHandler.prefix + "version (time,version) VALUES (?,?)")) {
                insert.setInt(1, timestamp);
                insert.setString(2, version);
                insert.executeUpdate();
            }
        });
    }

    public static long purgeClickHouse(long startTime, long endTime, int worldId, List<Integer> blockTypes, boolean optimize) throws SQLException {
        if (!Config.getGlobal().DATABASE_LOCK) {
            throw new SQLException("ClickHouse purge requires database-lock to be enabled and every other CoreProtect installation sharing the database and prefix to be stopped");
        }
        return requireClickHouseDatabase().purgeExclusive(startTime, endTime, worldId, blockTypes, optimize);
    }

    public static void cancelClickHousePurge() {
        ClickHouseDatabase database = clickHouseDatabase;
        if (database != null) {
            database.cancelPurge();
        }
    }

    public static void performRolledBackUpdateChecked(Statement statement, int rolledBack, List<Long> rowIds, int table) throws SQLException {
        String tableName = getRolledBackTableName(table);
        int listSize = rowIds.size();
        int batchSize = getRolledBackUpdateBatchSize();
        for (int startIndex = 0; startIndex < listSize; startIndex += batchSize) {
            int endIndex = Math.min(startIndex + batchSize, listSize);
            StringBuilder rowIdsSql = new StringBuilder();
            for (int index = startIndex; index < endIndex; index++) {
                if (index > startIndex) {
                    rowIdsSql.append(',');
                }
                rowIdsSql.append(rowIds.get(index).longValue());
            }

            String where = "rowid IN(" + rowIdsSql + ")";
            int expected = endIndex - startIndex;
            int updated = statement.executeUpdate("UPDATE " + ConfigHandler.prefix + tableName + " SET rolled_back='" + rolledBack + "' WHERE " + where);
            if (updated == expected) {
                continue;
            }

            try (ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM " + ConfigHandler.prefix + tableName + " WHERE " + where + " AND rolled_back='" + rolledBack + "'")) {
                if (resultSet.next() && resultSet.getInt(1) == expected) {
                    continue;
                }
            }
            throw new SQLException("Expected " + expected + " rolled-back row updates in " + tableName + ", updated " + updated);
        }
    }

    private static int getRolledBackUpdateBatchSize() {
        return ConfigHandler.databaseType.isDuckDB() ? DUCKDB_ROLLED_BACK_UPDATE_BATCH_SIZE : ROLLED_BACK_UPDATE_BATCH_SIZE;
    }

    private static String getRolledBackTableName(int table) {
        if (table == RollbackUpdateTargets.SIGN) {
            return "sign";
        }
        if (table == RollbackUpdateTargets.ENTITY_CONTAINER) {
            return "entity_container";
        }
        if (RollbackUpdateTargets.updatesContainerTable(table)) {
            return "container";
        }
        if (RollbackUpdateTargets.updatesItemTable(table)) {
            return "item";
        }
        return "block";
    }

    public static PreparedStatement prepareStatement(Connection connection, int type, boolean keys) {
        PreparedStatement preparedStatement = null;
        try {
            String query = SQL_QUERIES.get(type);
            if (query != null) {
                DatabaseType databaseType = resolveDatabaseType(connection);
                query = query.replace("%sprefix%", ConfigHandler.prefix);
                query = query.replace("%user%", databaseType.getUserColumn());
                preparedStatement = prepareStatement(connection, query, keys);
            }
        }
        catch (Exception e) {
            reportDatabaseFailure(e);
        }

        return preparedStatement;
    }

    static PreparedStatement prepareStatement(Connection connection, String query, boolean keys) {
        PreparedStatement preparedStatement = null;
        try {
            if (query == null) {
                return null;
            }
            DatabaseType databaseType = resolveDatabaseType(connection);
            String rewrittenQuery = DatabaseSqlDialect.rewrite(query, databaseType);
            if (keys) {
                if (hasReturningKeys(databaseType)) {
                    preparedStatement = connection.prepareStatement(rewrittenQuery + " RETURNING rowid");
                }
                else {
                    preparedStatement = connection.prepareStatement(rewrittenQuery, Statement.RETURN_GENERATED_KEYS);
                }
            }
            else {
                preparedStatement = connection.prepareStatement(rewrittenQuery);
            }
        }
        catch (Exception e) {
            reportDatabaseFailure(e);
        }

        return preparedStatement;
    }

    public static Integer findBlockDataId(Connection connection, String prefix, String dataHash, String data) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        if (data == null) {
            return null;
        }
        String table = (prefix == null ? "" : prefix) + "blockdata_map";
        if (dataHash != null) {
            String hashedQuery = "SELECT id FROM " + table + " WHERE data_hash = ? AND data = ? ORDER BY id ASC LIMIT 1";
            try (PreparedStatement statement = connection.prepareStatement(hashedQuery)) {
                statement.setString(1, dataHash);
                statement.setString(2, data);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet != null && resultSet.next()) {
                        int id = resultSet.getInt(1);
                        if (!resultSet.wasNull() && id > 0) {
                            return id;
                        }
                    }
                }
            }
        }

        String legacyQuery = "SELECT id FROM " + table + " WHERE data_hash IS NULL AND data = ? ORDER BY id ASC LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(legacyQuery)) {
            statement.setString(1, data);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet != null && resultSet.next()) {
                    int id = resultSet.getInt(1);
                    if (!resultSet.wasNull() && id > 0) {
                        return id;
                    }
                }
            }
        }
        return null;
    }

    public static int insertBlockData(Connection connection, DatabaseType databaseType, String prefix, int id, String dataHash, String data) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(data, "data");
        if (id <= 0) {
            throw new IllegalArgumentException("blockdata_map id must be positive: " + id);
        }
        DatabaseType resolvedType = databaseType != null ? databaseType : resolveDatabaseType(connection);
        String resolvedPrefix = prefix == null ? "" : prefix;
        String table = resolvedPrefix + "blockdata_map";

        if (resolvedType.isDuckDB() || (resolvedType.isSQLite() && hasReturningKeys(resolvedType))) {
            String sql = "INSERT INTO " + table + " (id, data_hash, data) VALUES (?, ?, ?) ON CONFLICT (data_hash) DO NOTHING RETURNING rowid";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, id);
                statement.setString(2, dataHash);
                statement.setString(3, data);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet != null && resultSet.next()) {
                        return id;
                    }
                }
            }
        }
        else if (resolvedType.isSQLite()) {
            String sql = "INSERT OR IGNORE INTO " + table + " (id, data_hash, data) VALUES (?, ?, ?)";
            try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                statement.setInt(1, id);
                statement.setString(2, dataHash);
                statement.setString(3, data);
                if (statement.executeUpdate() > 0) {
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        if (keys != null) {
                            keys.next();
                        }
                    }
                    return id;
                }
            }
        }
        else {
            String sql = "INSERT INTO " + table + " (id, data_hash, data) VALUES (?, ?, ?)";
            try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                statement.setInt(1, id);
                statement.setString(2, dataHash);
                statement.setString(3, data);
                if (statement.executeUpdate() > 0) {
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        if (keys != null) {
                            keys.next();
                        }
                    }
                    return id;
                }
            }
            catch (SQLException exception) {
                if (!isUniqueConstraintViolation(exception)) {
                    throw exception;
                }
            }
        }

        Integer existing = findBlockDataId(connection, resolvedPrefix, dataHash, data);
        if (existing != null) {
            return existing.intValue();
        }
        throw new SQLException("Unable to resolve or insert blockdata_map row for hash " + dataHash);
    }

    public static int resolveOrInsertBlockDataId(Connection connection, DatabaseType databaseType, String prefix, String data, boolean create, IntSupplier idAllocator) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(data, "data");
        DatabaseType resolvedType = databaseType != null ? databaseType : resolveDatabaseType(connection);
        String resolvedPrefix = prefix == null ? "" : prefix;
        String dataHash = DatabaseMappingCache.sha256Hex(data);
        Integer existing = findBlockDataId(connection, resolvedPrefix, dataHash, data);
        if (existing != null) {
            return existing.intValue();
        }
        if (!create) {
            return -1;
        }
        Objects.requireNonNull(idAllocator, "idAllocator");
        int candidateId = idAllocator.getAsInt();
        return insertBlockData(connection, resolvedType, resolvedPrefix, candidateId, dataHash, data);
    }

    public static boolean isUniqueConstraintViolation(Throwable failure) {
        return Throwables.anyMatch(failure, current -> {
            if (current instanceof SQLIntegrityConstraintViolationException) {
                return true;
            }
            if (!(current instanceof SQLException)) {
                return false;
            }
            SQLException sqlException = (SQLException) current;
            String sqlState = sqlException.getSQLState();
            if (sqlState != null && sqlState.startsWith("23")) {
                return true;
            }
            int errorCode = sqlException.getErrorCode();
            if (errorCode == 1062 || errorCode == 1586) {
                return true;
            }
            String message = sqlException.getMessage();
            String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
            if ((errorCode == 19 || errorCode == 2067) && (lower.contains("unique") || lower.contains("constraint"))) {
                return true;
            }
            return lower.contains("violates unique constraint")
                    || lower.contains("unique constraint failed")
                    || lower.contains("duplicate key")
                    || lower.contains("duplicate entry");
        });
    }

    public static void ensureBlockDataHashSchema(Connection connection, DatabaseType databaseType, String prefix) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        DatabaseType resolvedType = databaseType != null ? databaseType : resolveDatabaseType(connection);
        String resolvedPrefix = prefix == null ? "" : prefix;
        if (resolvedType.isClickHouse()) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            if (resolvedType.isDuckDB()) {
                DuckDBDatabase.ensureBlockDataHashSchema(statement, resolvedPrefix);
            }
            else if (resolvedType.isMySQL()) {
                ensureMySQLBlockDataHashSchema(statement, resolvedPrefix);
            }
            else {
                int prefixStart = resolvedPrefix.lastIndexOf('.') + 1;
                String attachDatabase = resolvedPrefix.substring(0, prefixStart);
                String tablePrefix = resolvedPrefix.substring(prefixStart);
                ensureSQLiteBlockDataHashSchema(statement, attachDatabase, tablePrefix);
            }
        }
    }

    private static void initializeTables(String prefix, Statement statement, DatabaseType databaseType) throws SQLException {
        if (databaseType.isSQLite()) {
            applySqliteJournalMode(statement);
        }
        ensureDatabaseLockRow(prefix, statement);
    }

    private static void applySqliteJournalMode(Statement statement) throws SQLException {
        if (!Config.getGlobal().DISABLE_WAL) {
            statement.executeUpdate("PRAGMA journal_mode=WAL;");
        }
        else {
            statement.executeUpdate("PRAGMA journal_mode=DELETE;");
        }
    }

    private static void ensureDatabaseLockRow(String prefix, Statement statement) throws SQLException {
        boolean lockInitialized = false;
        String query = "SELECT rowid as id FROM " + prefix + "database_lock WHERE rowid='1' LIMIT 1";
        try (ResultSet resultSet = statement.executeQuery(query)) {
            lockInitialized = resultSet.next();
        }

        if (!lockInitialized) {
            int unixtimestamp = (int) (System.currentTimeMillis() / 1000L);
            statement.executeUpdate("INSERT INTO " + prefix + "database_lock (rowid, status, time) VALUES ('1', '0', '" + unixtimestamp + "')");
            Process.lastLockUpdate = 0;
        }
    }

    static final List<String> DATABASE_TABLES = Arrays.asList("art_map", "block", "chat", "command", "container", "entity_container", "entity_interaction", "item", "database_lock", "entity", "entity_spawn", "entity_map", "material_map", "blockdata_map", "session", "sign", "skull", "user", "username_log", "version", "world");

    public static void createDatabaseTables(String prefix, boolean forcePrefix, Connection forceConnection, boolean mySQL, boolean purge) {
        createDatabaseTables(prefix, forcePrefix, forceConnection, mySQL ? DatabaseType.MYSQL : DatabaseType.SQLITE, purge);
    }

    public static void createDatabaseTables(String prefix, boolean forcePrefix, Connection forceConnection, DatabaseType databaseType, boolean purge) {
        createDatabaseTablesInternal(prefix, forcePrefix, forceConnection, databaseType, purge, true);
    }

    public static void createDatabaseTables(String prefix, boolean forcePrefix, Connection forceConnection, DatabaseType databaseType, boolean purge, boolean createIndexes) {
        createDatabaseTablesInternal(prefix, forcePrefix, forceConnection, databaseType, purge, createIndexes);
    }

    private static void createDatabaseTablesInternal(String prefix, boolean forcePrefix, Connection forceConnection, DatabaseType databaseType, boolean purge, boolean createIndexes) {
        if (databaseType.isClickHouse()) {
            throw new UnsupportedOperationException("ClickHouse schema creation is managed by ClickHouseDatabase");
        }
        ConfigHandler.databaseTables.clear();
        ConfigHandler.databaseTables.addAll(DATABASE_TABLES);

        if (databaseType.isMySQL()) {
            createMySQLTables(prefix, forceConnection, purge, createIndexes);
        }
        else if (databaseType.isDuckDB()) {
            try {
                DuckDBDatabase.createTables(prefix, forceConnection, purge);
            }
            catch (Exception e) {
                ConfigHandler.databaseReachable = false;
                throw new IllegalStateException("Failed to initialize the DuckDB schema", e);
            }
        }
        else {
            createSQLiteTables(prefix, forceConnection, purge, createIndexes);
        }
    }

    public static void createDatabaseIndexes(String prefix, Connection forceConnection, DatabaseType databaseType, boolean purge) {
        if (databaseType == null || databaseType.isClickHouse() || databaseType.isDuckDB()) {
            return;
        }
        if (databaseType.isMySQL()) {
            try (Connection openedConnection = forceConnection == null ? Database.getConnection(true, true, true, 0) : null) {
                Connection connection = forceConnection == null ? openedConnection : forceConnection;
                if (connection == null) {
                    throw new SQLException("Unable to connect to MySQL while creating indexes");
                }
                boolean manageLock = forceConnection == null && !purge && activeRelationalLock != null;
                try (AutoCloseable boundLock = manageLock ? bindLockConnection(connection) : null;
                        RelationalDatabaseLock.LeaseScope leaseScope = manageLock ? beginInProcessLeaseWork() : null;
                        Statement statement = connection.createStatement()) {
                    createMySQLIndexes(prefix, statement, purge);
                    if (manageLock) {
                        renewRelationalLockOnConnection(connection);
                    }
                }
            }
            catch (Exception e) {
                if (Database.isLockOwnershipFailure(e)) {
                    if (e instanceof RuntimeException) {
                        throw (RuntimeException) e;
                    }
                    throw new IllegalStateException("Lost database lock ownership while creating MySQL indexes", e);
                }
                throw new IllegalStateException("Failed to create MySQL indexes", e);
            }
            return;
        }

        try (Connection openedConnection = forceConnection == null ? Database.getConnection(true, 0) : null) {
            Connection connection = forceConnection == null ? openedConnection : forceConnection;
            if (connection == null) {
                throw new SQLException("Unable to open SQLite while creating indexes");
            }
            int prefixStart = prefix.lastIndexOf('.') + 1;
            String attachDatabase = prefix.substring(0, prefixStart);
            String tablePrefix = prefix.substring(prefixStart);
            SchemaChangeAction indexWork = targetConnection -> {
                try (Statement statement = targetConnection.createStatement()) {
                    List<String> tableData = new ArrayList<>();
                    Map<String, String> indexData = new HashMap<>();
                    identifyExistingTablesAndIndexes(statement, attachDatabase, tableData, indexData);
                    createSQLiteIndexes(tablePrefix, statement, indexData, attachDatabase, purge, true, true, true);
                }
            };
            if (forceConnection == null && !purge && hasActiveRelationalLock()) {
                runSchemaChange(connection, indexWork);
                revalidateRelationalDatabaseLock();
            }
            else {
                indexWork.execute(connection);
            }
        }
        catch (Exception e) {
            if (Database.isLockOwnershipFailure(e)) {
                if (e instanceof RuntimeException) {
                    throw (RuntimeException) e;
                }
                throw new IllegalStateException("Lost database lock ownership while creating SQLite indexes", e);
            }
            throw new IllegalStateException("Failed to create SQLite indexes", e);
        }
    }

    private static void createMySQLTables(String prefix, Connection forceConnection, boolean purge, boolean createIndexes) {
        try (Connection openedConnection = forceConnection == null ? Database.getConnection(true, true, true, 0) : null) {
            Connection connection = forceConnection == null ? openedConnection : forceConnection;
            if (connection == null) {
                throw new SQLException("Unable to connect to MySQL while initializing the schema");
            }
            boolean manageLock = forceConnection == null && !purge && activeRelationalLock != null;
            try (AutoCloseable boundLock = manageLock ? bindLockConnection(connection) : null;
                    RelationalDatabaseLock.LeaseScope leaseScope = manageLock ? beginInProcessLeaseWork() : null;
                    Statement statement = connection.createStatement()) {
                createMySQLTableStructures(prefix, statement);
                ensureMySQLBlockDataHashSchema(statement, prefix);
                if (createIndexes) {
                    createMySQLIndexes(prefix, statement, purge);
                }
                if (!purge && forceConnection == null) {
                    initializeTables(prefix, statement, DatabaseType.MYSQL);
                }
                if (manageLock) {
                    renewRelationalLockOnConnection(connection);
                }
            }
        }
        catch (Exception e) {
            throw new IllegalStateException("Failed to initialize the MySQL schema", e);
        }
    }

    private static void createMySQLTableStructures(String prefix, Statement statement) throws SQLException {
        String index = "";

        // Art map
        index = ", INDEX(id)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "art_map(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),id int,art TEXT" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Block
        index = ", INDEX(wid,x,y,z,time), INDEX(user,time), INDEX(type,time), INDEX(rolled_back,time,action)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "block(rowid bigint NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, user int, wid int, x int, y int, z int, type int, data int, meta mediumblob, blockdata blob, action tinyint, rolled_back tinyint" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Chat
        index = ", INDEX(time), INDEX(user,time), INDEX(wid,x,y,z,time), INDEX message_prefix_index(message(16))";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "chat(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int, user int, wid int, x int, y int, z int, message varchar(16000)" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Command
        index = ", INDEX(time), INDEX(user,time), INDEX(wid,x,y,z,time), INDEX message_prefix_index(message(16))";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "command(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int, user int, wid int, x int, y int, z int, message varchar(16000)" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Container
        index = ", INDEX(wid,x,y,z,time), INDEX(user,time), INDEX(type,time), INDEX(rolled_back,time,action)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "container(rowid bigint NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, user int, wid int, x int, y int, z int, type int, data int, amount int, metadata mediumblob, action tinyint, rolled_back tinyint" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Entity container
        index = ", INDEX(wid,x,y,z,time), INDEX(entity_spawn_rowid,time), INDEX(user,time), INDEX(type,time), INDEX(rolled_back,time,action)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_container(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, user int, entity_spawn_rowid int NOT NULL, wid int, x int, y int, z int, type int, data int, amount int, metadata mediumblob, action tinyint, rolled_back tinyint" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Entity interaction
        index = ", INDEX(wid,x,y,z,time), INDEX(entity_spawn_rowid,time), INDEX(user,time), INDEX(type,time), INDEX(action,time)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_interaction(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, user int, entity_spawn_rowid int NOT NULL, wid int, x int, y int, z int, type int, action tinyint, metadata mediumblob, rolled_back tinyint" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Item
        index = ", INDEX(wid,x,y,z,time), INDEX(user,time), INDEX(type,time), INDEX(rolled_back,time,action)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "item(rowid bigint NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, user int, wid int, x int, y int, z int, type int, data mediumblob, amount int, action tinyint, rolled_back tinyint" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Database lock
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "database_lock(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),status tinyint,time int) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Entity
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, data mediumblob) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Entity spawn tracking
        index = ", UNIQUE INDEX(uuid), UNIQUE INDEX entity_spawn_kill_rowid_index(kill_rowid), INDEX entity_spawn_block_rowid_index(block_rowid,removed), INDEX(time), INDEX(wid), INDEX(current_wid,x,z)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_spawn(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int,block_rowid bigint,kill_rowid int,uuid varchar(36),wid int,current_wid int,origin_x double,origin_y double,origin_z double,x double,y double,z double,yaw float,pitch float,data mediumblob NULL,removed tinyint" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Entity map
        index = ", INDEX(id)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_map(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),id int,entity varchar(255)" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Material map
        index = ", INDEX(id)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "material_map(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),id int,material varchar(255)" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Blockdata map
        index = ", INDEX(id), UNIQUE INDEX(data_hash)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "blockdata_map(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),id int,data_hash char(64),data longtext" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Session
        index = ", INDEX(wid,x,z,time), INDEX(action,time), INDEX(user,time), INDEX(time)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "session(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int, user int, wid int, x int, y int, z int, action tinyint" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Sign
        index = ", INDEX(wid,x,y,z,time), INDEX(user,time), INDEX(time), INDEX(rolled_back,time,action), INDEX line_1_prefix_index(line_1(16)), INDEX line_2_prefix_index(line_2(16)), INDEX line_3_prefix_index(line_3(16)), INDEX line_4_prefix_index(line_4(16)), INDEX line_5_prefix_index(line_5(16)), INDEX line_6_prefix_index(line_6(16)), INDEX line_7_prefix_index(line_7(16)), INDEX line_8_prefix_index(line_8(16))";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "sign(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int, user int, wid int, x int, y int, z int, action tinyint, color int, color_secondary int, data tinyint, waxed tinyint, face tinyint, line_1 TEXT, line_2 TEXT, line_3 TEXT, line_4 TEXT, line_5 TEXT, line_6 TEXT, line_7 TEXT, line_8 TEXT, rolled_back tinyint DEFAULT 0" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Skull
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "skull(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, owner varchar(255), skin text) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // User
        index = ", INDEX(user), INDEX(uuid)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "user(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int,user varchar(100),uuid varchar(64)" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Username log
        index = ", INDEX(uuid,user)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "username_log(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int,uuid varchar(64),user varchar(100)" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // Version
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "version(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),time int,version varchar(16)) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");

        // World
        index = ", INDEX(id)";
        statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "world(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid),id int,world varchar(255)" + index + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");
    }

    private static void createMySQLIndexes(String prefix, Statement statement, boolean purge) {
        try {
            ensureMySQLSpatialIndex(statement, prefix + "block");
            ensureMySQLIndex(statement, prefix + "block", "user", "time");
            ensureMySQLIndex(statement, prefix + "block", "type", "time");
            ensureMySQLIndex(statement, prefix + "block", "rolled_back", "time", "action");
            ensureMySQLSpatialIndex(statement, prefix + "chat");
            ensureMySQLSpatialIndex(statement, prefix + "command");
            ensureMySQLSpatialIndex(statement, prefix + "container");
            ensureMySQLIndex(statement, prefix + "container", "user", "time");
            ensureMySQLIndex(statement, prefix + "container", "type", "time");
            ensureMySQLIndex(statement, prefix + "container", "rolled_back", "time", "action");
            ensureMySQLSpatialIndex(statement, prefix + "entity_container");
            ensureMySQLIndex(statement, prefix + "entity_container", "entity_spawn_rowid", "time");
            ensureMySQLIndex(statement, prefix + "entity_container", "user", "time");
            ensureMySQLIndex(statement, prefix + "entity_container", "type", "time");
            ensureMySQLIndex(statement, prefix + "entity_container", "rolled_back", "time", "action");
            ensureMySQLSpatialIndex(statement, prefix + "entity_interaction");
            ensureMySQLIndex(statement, prefix + "entity_interaction", "entity_spawn_rowid", "time");
            ensureMySQLIndex(statement, prefix + "entity_interaction", "user", "time");
            ensureMySQLIndex(statement, prefix + "entity_interaction", "type", "time");
            ensureMySQLIndex(statement, prefix + "entity_interaction", "action", "time");
            ensureMySQLIndex(statement, prefix + "entity_spawn", "block_rowid", "removed");
            ensureMySQLSpatialIndex(statement, prefix + "item");
            ensureMySQLIndex(statement, prefix + "item", "user", "time");
            ensureMySQLIndex(statement, prefix + "item", "type", "time");
            ensureMySQLIndex(statement, prefix + "item", "rolled_back", "time", "action");
            ensureMySQLSpatialIndex(statement, prefix + "sign");
            ensureMySQLIndex(statement, prefix + "sign", "rolled_back", "time", "action");
        }
        catch (Exception e) {
            Chat.console(Phrase.build(Phrase.DATABASE_INDEX_ERROR));
            if (purge) {
                ErrorReporter.report(e);
            }
        }
    }

    private static void ensureMySQLSpatialIndex(Statement statement, String tableName) throws SQLException {
        Map<String, TreeMap<Integer, String>> indexData = readMySQLIndexes(statement, tableName);
        if (hasMySQLIndex(indexData, "wid", "x", "y", "z", "time")
                || hasMySQLIndex(indexData, "wid", "x", "z", "time")) {
            return;
        }

        String indexName = !hasMySQLIndexKey(indexData, "wid")
                ? "wid"
                : createMySQLIndexName(tableName, "wid", "x", "y", "z", "time");
        statement.executeUpdate("CREATE INDEX " + indexName + " ON " + tableName + "(wid,x,y,z,time)");
    }

    private static void ensureMySQLIndex(Statement statement, String tableName, String... columns) throws SQLException {
        Map<String, TreeMap<Integer, String>> indexData = readMySQLIndexes(statement, tableName);
        if (hasMySQLIndex(indexData, columns)) {
            return;
        }

        String indexName = createMySQLIndexName(tableName, columns);
        String indexColumns = String.join(",", columns);
        statement.executeUpdate("CREATE INDEX " + indexName + " ON " + tableName + "(" + indexColumns + ")");
    }

    private static Map<String, TreeMap<Integer, String>> readMySQLIndexes(Statement statement, String tableName) {
        Map<String, TreeMap<Integer, String>> indexData = new HashMap<>();

        try (ResultSet resultSet = statement.executeQuery("SHOW INDEX FROM " + tableName)) {
            if (resultSet == null) {
                return indexData;
            }
            while (resultSet.next()) {
                String keyName = resultSet.getString("Key_name");
                int sequence = resultSet.getInt("Seq_in_index");
                String columnName = resultSet.getString("Column_name");
                if (keyName == null || columnName == null) {
                    continue;
                }

                indexData.computeIfAbsent(keyName, key -> new TreeMap<>()).put(sequence, columnName.toLowerCase(Locale.ROOT));
            }
        }
        catch (Exception e) {
            return indexData;
        }

        return indexData;
    }

    private static boolean hasMySQLIndexKey(Map<String, TreeMap<Integer, String>> indexData, String expectedKey) {
        for (String keyName : indexData.keySet()) {
            if (expectedKey.equalsIgnoreCase(keyName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMySQLIndex(Map<String, TreeMap<Integer, String>> indexData, String... columns) {
        List<String> expected = new ArrayList<>(columns.length);
        for (String column : columns) {
            expected.add(column.toLowerCase(Locale.ROOT));
        }

        for (TreeMap<Integer, String> indexColumns : indexData.values()) {
            if (indexColumns.size() < expected.size()) {
                continue;
            }

            boolean matchesPrefix = true;
            int position = 0;
            for (String column : indexColumns.values()) {
                if (!column.equals(expected.get(position))) {
                    matchesPrefix = false;
                    break;
                }
                position++;
                if (position == expected.size()) {
                    break;
                }
            }

            if (matchesPrefix && position == expected.size()) {
                return true;
            }
        }

        return false;
    }

    private static String createMySQLIndexName(String tableName, String... columns) {
        String normalizedTable = tableName.replaceAll("[^A-Za-z0-9_]", "_");
        String joinedColumns = String.join("_", columns);
        String candidate = normalizedTable + "_" + joinedColumns + "_idx";
        if (candidate.length() <= 64) {
            return candidate;
        }

        String hash = Integer.toHexString(candidate.hashCode());
        int maxPrefixLength = 64 - (hash.length() + 1);
        if (maxPrefixLength < 1) {
            maxPrefixLength = 1;
        }

        return candidate.substring(0, maxPrefixLength) + "_" + hash;
    }

    static void ensureMySQLBlockDataHashSchema(Statement statement, String prefix) throws SQLException {
        String tableName = prefix + "blockdata_map";
        boolean hasDataHash = false;
        String dataColumnType = null;
        try (ResultSet columns = statement.executeQuery("SHOW COLUMNS FROM " + tableName)) {
            if (columns == null) {
                return;
            }
            while (columns.next()) {
                String field = columns.getString("Field");
                if ("data_hash".equalsIgnoreCase(field)) {
                    hasDataHash = true;
                }
                else if ("data".equalsIgnoreCase(field)) {
                    dataColumnType = columns.getString("Type");
                }
            }
        }
        if (!hasDataHash) {
            try {
                statement.executeUpdate("ALTER TABLE " + tableName + " ADD COLUMN data_hash CHAR(64) NULL");
            }
            catch (SQLException exception) {
                if (exception.getErrorCode() != 1060) {
                    throw exception;
                }
            }
        }
        if (dataColumnType != null && !"longtext".equalsIgnoreCase(dataColumnType)) {
            statement.executeUpdate("ALTER TABLE " + tableName + " MODIFY COLUMN data LONGTEXT");
        }
        if (!hasMySQLUniqueSingleColumnIndex(statement, tableName, "data_hash")) {
            String indexName = createMySQLIndexName(tableName, "data_hash");
            try {
                statement.executeUpdate("CREATE UNIQUE INDEX " + indexName + " ON " + tableName + "(data_hash)");
            }
            catch (SQLException exception) {
                if (exception.getErrorCode() != 1061) {
                    throw exception;
                }
            }
        }
    }

    private static boolean hasMySQLUniqueSingleColumnIndex(Statement statement, String tableName, String expectedColumn) throws SQLException {
        Map<String, TreeMap<Integer, String>> uniqueIndexes = new HashMap<>();
        try (ResultSet resultSet = statement.executeQuery("SHOW INDEX FROM " + tableName)) {
            if (resultSet == null) {
                return false;
            }
            while (resultSet.next()) {
                if (resultSet.getInt("Non_unique") != 0) {
                    continue;
                }
                String keyName = resultSet.getString("Key_name");
                int sequence = resultSet.getInt("Seq_in_index");
                String columnName = resultSet.getString("Column_name");
                if (keyName == null || columnName == null) {
                    continue;
                }
                uniqueIndexes.computeIfAbsent(keyName, key -> new TreeMap<>()).put(sequence, columnName.toLowerCase(Locale.ROOT));
            }
        }
        String normalizedExpected = expectedColumn.toLowerCase(Locale.ROOT);
        for (TreeMap<Integer, String> columns : uniqueIndexes.values()) {
            if (columns.size() == 1 && normalizedExpected.equals(columns.firstEntry().getValue())) {
                return true;
            }
        }
        return false;
    }

    private static void createSQLiteTables(String prefix, Connection forceConnection, boolean purge, boolean createIndexes) {
        try (Connection openedConnection = forceConnection == null ? Database.getConnection(true, 0) : null) {
            Connection connection = forceConnection == null ? openedConnection : forceConnection;
            if (connection == null) {
                throw new SQLException("Unable to open SQLite while initializing the schema");
            }
            int prefixStart = prefix.lastIndexOf('.') + 1;
            String initialAttachDatabase = prefix.substring(0, prefixStart);
            String tablePrefix = prefix.substring(prefixStart);

            if (purge && forceConnection == null) {
                try (PreparedStatement preparedStatement = connection.prepareStatement("ATTACH DATABASE ? AS tmp_db")) {
                    preparedStatement.setString(1, ConfigHandler.path + ConfigHandler.sqlite + ".tmp");
                    preparedStatement.execute();
                }
                initialAttachDatabase = "tmp_db.";
            }

            final String attachDatabase = initialAttachDatabase;
            if (!purge && forceConnection == null) {
                try (Statement pragmaStatement = connection.createStatement()) {
                    applySqliteJournalMode(pragmaStatement);
                }
                SchemaChangeAction schemaWork = targetConnection -> {
                    try (Statement statement = targetConnection.createStatement()) {
                        List<String> tableData = new ArrayList<>();
                        Map<String, String> indexData = new HashMap<>();
                        identifyExistingTablesAndIndexes(statement, attachDatabase, tableData, indexData);
                        boolean createChatMessagePrefixIndex = !tableData.contains(tablePrefix + "chat");
                        boolean createCommandMessagePrefixIndex = !tableData.contains(tablePrefix + "command");
                        boolean createSignMessagePrefixIndexes = !tableData.contains(tablePrefix + "sign");
                        createSQLiteTableStructures(tablePrefix, attachDatabase, statement, tableData);
                        ensureSQLiteBlockDataHashSchema(statement, attachDatabase, tablePrefix);
                        if (createIndexes) {
                            createSQLiteIndexes(tablePrefix, statement, indexData, attachDatabase, purge, createChatMessagePrefixIndex, createCommandMessagePrefixIndex, createSignMessagePrefixIndexes);
                        }
                        ensureDatabaseLockRow(attachDatabase + tablePrefix, statement);
                    }
                };
                if (hasActiveRelationalLock()) {
                    runSchemaChange(connection, schemaWork);
                }
                else {
                    schemaWork.execute(connection);
                }
            }
            else {
                try (Statement statement = connection.createStatement()) {
                    List<String> tableData = new ArrayList<>();
                    Map<String, String> indexData = new HashMap<>();
                    identifyExistingTablesAndIndexes(statement, attachDatabase, tableData, indexData);
                    boolean createChatMessagePrefixIndex = !tableData.contains(tablePrefix + "chat");
                    boolean createCommandMessagePrefixIndex = !tableData.contains(tablePrefix + "command");
                    boolean createSignMessagePrefixIndexes = !tableData.contains(tablePrefix + "sign");
                    createSQLiteTableStructures(tablePrefix, attachDatabase, statement, tableData);
                    ensureSQLiteBlockDataHashSchema(statement, attachDatabase, tablePrefix);
                    if (createIndexes) {
                        createSQLiteIndexes(tablePrefix, statement, indexData, attachDatabase, purge, createChatMessagePrefixIndex, createCommandMessagePrefixIndex, createSignMessagePrefixIndexes);
                    }
                }
            }
        }
        catch (Exception e) {
            throw new IllegalStateException("Failed to initialize the SQLite schema", e);
        }
    }

    private static void identifyExistingTablesAndIndexes(Statement statement, String attachDatabase, List<String> tableData, Map<String, String> indexData) throws SQLException {
        String query = "SELECT type,name,tbl_name FROM " + attachDatabase + "sqlite_master WHERE type='table' OR type='index';";
        try (ResultSet result = statement.executeQuery(query)) {
            while (result.next()) {
                String type = result.getString("type");
                if (type.equalsIgnoreCase("table")) {
                    tableData.add(result.getString("name"));
                }
                else if (type.equalsIgnoreCase("index")) {
                    indexData.put(result.getString("name"), result.getString("tbl_name"));
                }
            }
        }
    }

    private static void createSQLiteTableStructures(String tablePrefix, String attachDatabase, Statement statement, List<String> tableData) throws SQLException {
        String prefix = attachDatabase + tablePrefix;
        if (!tableData.contains(tablePrefix + "art_map")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "art_map (id INTEGER, art TEXT);");
        }
        if (!tableData.contains(tablePrefix + "block")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "block (time INTEGER, user INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data INTEGER, meta BLOB, blockdata BLOB, action INTEGER, rolled_back INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "chat")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "chat (time INTEGER, user INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, message TEXT);");
        }
        if (!tableData.contains(tablePrefix + "command")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "command (time INTEGER, user INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, message TEXT);");
        }
        if (!tableData.contains(tablePrefix + "container")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "container (time INTEGER, user INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data INTEGER, amount INTEGER, metadata BLOB, action INTEGER, rolled_back INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "entity_container")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_container (time INTEGER, user INTEGER, entity_spawn_rowid INTEGER NOT NULL, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data INTEGER, amount INTEGER, metadata BLOB, action INTEGER, rolled_back INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "entity_interaction")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_interaction (time INTEGER, user INTEGER, entity_spawn_rowid INTEGER NOT NULL, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, action INTEGER, metadata BLOB, rolled_back INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "item")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "item (time INTEGER, user INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data BLOB, amount INTEGER, action INTEGER, rolled_back INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "database_lock")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "database_lock (status INTEGER, time INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "entity")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity (id INTEGER PRIMARY KEY ASC, time INTEGER, data BLOB);");
        }
        if (!tableData.contains(tablePrefix + "entity_spawn")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_spawn (id INTEGER PRIMARY KEY ASC, time INTEGER, block_rowid INTEGER, kill_rowid INTEGER, uuid TEXT UNIQUE, wid INTEGER, current_wid INTEGER, origin_x REAL, origin_y REAL, origin_z REAL, x REAL, y REAL, z REAL, yaw REAL, pitch REAL, data BLOB, removed INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "entity_map")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_map (id INTEGER, entity TEXT);");
        }
        if (!tableData.contains(tablePrefix + "material_map")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "material_map (id INTEGER, material TEXT);");
        }
        if (!tableData.contains(tablePrefix + "blockdata_map")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "blockdata_map (id INTEGER, data_hash TEXT, data TEXT);");
        }
        if (!tableData.contains(tablePrefix + "session")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "session (time INTEGER, user INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, action INTEGER);");
        }
        if (!tableData.contains(tablePrefix + "sign")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "sign (time INTEGER, user INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, action INTEGER, color INTEGER, color_secondary INTEGER, data INTEGER, waxed INTEGER, face INTEGER, line_1 TEXT, line_2 TEXT, line_3 TEXT, line_4 TEXT, line_5 TEXT, line_6 TEXT, line_7 TEXT, line_8 TEXT, rolled_back INTEGER DEFAULT 0);");
        }
        if (!tableData.contains(tablePrefix + "skull")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "skull (id INTEGER PRIMARY KEY ASC, time INTEGER, owner TEXT, skin TEXT);");
        }
        if (!tableData.contains(tablePrefix + "user")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "user (id INTEGER PRIMARY KEY ASC, time INTEGER, user TEXT, uuid TEXT);");
        }
        if (!tableData.contains(tablePrefix + "username_log")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "username_log (id INTEGER PRIMARY KEY ASC, time INTEGER, uuid TEXT, user TEXT);");
        }
        if (!tableData.contains(tablePrefix + "version")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "version (time INTEGER, version TEXT);");
        }
        if (!tableData.contains(tablePrefix + "world")) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "world (id INTEGER, world TEXT);");
        }
    }

    private static void createSQLiteIndexes(String prefix, Statement statement, Map<String, String> indexData, String attachDatabase, boolean purge, boolean createChatMessagePrefixIndex, boolean createCommandMessagePrefixIndex, boolean createSignMessagePrefixIndexes) {
        try {
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "art_map_id_index", prefix + "art_map(id)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "block_index", prefix + "block(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "block_user_index", prefix + "block(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "block_type_index", prefix + "block(type,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "block_rolled_back_index", prefix + "block(rolled_back,time,action)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "blockdata_map_id_index", prefix + "blockdata_map(id)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "blockdata_map_hash_index", prefix + "blockdata_map(data_hash)", true);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "chat_index", prefix + "chat(time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "chat_user_index", prefix + "chat(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "chat_wid_index", prefix + "chat(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "command_index", prefix + "command(time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "command_user_index", prefix + "command(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "command_wid_index", prefix + "command(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "container_index", prefix + "container(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "container_user_index", prefix + "container(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "container_type_index", prefix + "container(type,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "container_rolled_back_index", prefix + "container(rolled_back,time,action)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_container_index", prefix + "entity_container(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_container_spawn_index", prefix + "entity_container(entity_spawn_rowid,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_container_user_index", prefix + "entity_container(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_container_type_index", prefix + "entity_container(type,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_container_rolled_back_index", prefix + "entity_container(rolled_back,time,action)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_interaction_index", prefix + "entity_interaction(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_interaction_spawn_index", prefix + "entity_interaction(entity_spawn_rowid,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_interaction_user_index", prefix + "entity_interaction(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_interaction_type_index", prefix + "entity_interaction(type,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_interaction_action_index", prefix + "entity_interaction(action,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "item_index", prefix + "item(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "item_user_index", prefix + "item(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "item_type_index", prefix + "item(type,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "item_rolled_back_index", prefix + "item(rolled_back,time,action)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_map_id_index", prefix + "entity_map(id)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_spawn_time_index", prefix + "entity_spawn(time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_spawn_wid_index", prefix + "entity_spawn(wid)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_spawn_current_location_index", prefix + "entity_spawn(current_wid,x,z)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_spawn_kill_rowid_index", prefix + "entity_spawn(kill_rowid)", true);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "entity_spawn_block_rowid_index", prefix + "entity_spawn(block_rowid,removed)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "material_map_id_index", prefix + "material_map(id)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "session_index", prefix + "session(wid,x,z,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "session_action_index", prefix + "session(action,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "session_user_index", prefix + "session(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "session_time_index", prefix + "session(time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "sign_index", prefix + "sign(wid,x,y,z,time)", false, SPATIAL_INDEX_COLUMNS);
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "sign_user_index", prefix + "sign(user,time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "sign_time_index", prefix + "sign(time)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "sign_rolled_back_index", prefix + "sign(rolled_back,time,action)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "user_index", prefix + "user(user)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "uuid_index", prefix + "user(uuid)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "username_log_uuid_index", prefix + "username_log(uuid,user)");
            createSQLiteIndex(statement, indexData, attachDatabase, prefix, "world_id_index", prefix + "world(id)");
            if (createChatMessagePrefixIndex) {
                createSQLiteIndex(statement, indexData, attachDatabase, prefix, "chat_message_prefix_index", prefix + "chat(substr(message,1,16) COLLATE NOCASE)");
            }
            if (createCommandMessagePrefixIndex) {
                createSQLiteIndex(statement, indexData, attachDatabase, prefix, "command_message_prefix_index", prefix + "command(substr(message,1,16) COLLATE NOCASE)");
            }
            if (createSignMessagePrefixIndexes) {
                for (int line = 1; line <= 8; line++) {
                    createSQLiteIndex(statement, indexData, attachDatabase, prefix, "sign_line_" + line + "_prefix_index", prefix + "sign(substr(line_" + line + ",1,16) COLLATE NOCASE)");
                }
            }
        }
        catch (Exception e) {
            if (Database.isLockOwnershipFailure(e)) {
                if (e instanceof RuntimeException) {
                    throw (RuntimeException) e;
                }
                throw new IllegalStateException("Lost database lock ownership while creating SQLite indexes", e);
            }
            Chat.console(Phrase.build(Phrase.DATABASE_INDEX_ERROR));
            if (purge) {
                ErrorReporter.report(e);
            }
        }
    }

    static void ensureSQLiteBlockDataHashSchema(Statement statement, String attachDatabase, String tablePrefix) throws SQLException {
        String attach = attachDatabase == null ? "" : attachDatabase;
        String prefix = tablePrefix == null ? "" : tablePrefix;
        String tableName = prefix + "blockdata_map";
        boolean tableExists = false;
        boolean hasDataHash = false;
        try (ResultSet columns = statement.executeQuery("PRAGMA " + attach + "table_info('" + tableName + "')")) {
            while (columns.next()) {
                tableExists = true;
                if ("data_hash".equalsIgnoreCase(columns.getString("name"))) {
                    hasDataHash = true;
                }
            }
        }
        if (!tableExists) {
            return;
        }
        if (!hasDataHash) {
            statement.executeUpdate("ALTER TABLE " + attach + tableName + " ADD COLUMN data_hash TEXT;");
        }
        if (!hasSQLiteUniqueSingleColumnIndex(statement, attach, tableName, "data_hash")) {
            String scopedName = ("co_".equalsIgnoreCase(prefix) ? "" : prefix) + "blockdata_map_hash_index";
            statement.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS " + attach + scopedName + " ON " + tableName + "(data_hash);");
        }
    }

    private static boolean hasSQLiteUniqueSingleColumnIndex(Statement statement, String attachDatabase, String tableName, String expectedColumn) throws SQLException {
        List<String> uniqueIndexNames = new ArrayList<>();
        try (ResultSet indexes = statement.executeQuery("PRAGMA " + attachDatabase + "index_list('" + tableName + "')")) {
            while (indexes.next()) {
                if (indexes.getInt("unique") == 1) {
                    String name = indexes.getString("name");
                    if (name != null) {
                        uniqueIndexNames.add(name);
                    }
                }
            }
        }
        for (String indexName : uniqueIndexNames) {
            int columnCount = 0;
            String singleColumn = null;
            String escapedIndex = indexName.replace("'", "''");
            try (ResultSet info = statement.executeQuery("PRAGMA " + attachDatabase + "index_info('" + escapedIndex + "')")) {
                while (info.next()) {
                    columnCount++;
                    singleColumn = info.getString("name");
                }
            }
            if (columnCount == 1 && expectedColumn.equalsIgnoreCase(singleColumn)) {
                return true;
            }
        }
        return false;
    }

    private static void createSQLiteIndex(Statement statement, Map<String, String> indexData, String attachDatabase, String tablePrefix,
            String indexName, String indexColumns) throws SQLException {
        createSQLiteIndex(statement, indexData, attachDatabase, tablePrefix, indexName, indexColumns, false, null);
    }

    private static void createSQLiteIndex(Statement statement, Map<String, String> indexData, String attachDatabase, String tablePrefix,
            String indexName, String indexColumns, boolean unique) throws SQLException {
        createSQLiteIndex(statement, indexData, attachDatabase, tablePrefix, indexName, indexColumns, unique, null);
    }

    private static void createSQLiteIndex(Statement statement, Map<String, String> indexData, String attachDatabase, String tablePrefix,
            String indexName, String indexColumns, boolean unique, List<String> expectedColumns) throws SQLException {
        String tableName = indexColumns.substring(0, indexColumns.indexOf('('));
        String legacyTable = indexData.get(indexName);
        String scopedName = ("co_".equalsIgnoreCase(tablePrefix) && legacyTable == null ? "" : tablePrefix) + indexName;
        String existingName = null;
        if (tableName.equalsIgnoreCase(legacyTable)) {
            existingName = indexName;
        }
        else if (tableName.equalsIgnoreCase(indexData.get(scopedName))) {
            existingName = scopedName;
        }
        if (existingName != null) {
            if (expectedColumns != null && !sqliteIndexMatchesColumns(statement, attachDatabase, existingName, expectedColumns)) {
                statement.executeUpdate("DROP INDEX IF EXISTS " + attachDatabase + existingName + ";");
                statement.executeUpdate("CREATE " + (unique ? "UNIQUE " : "") + "INDEX IF NOT EXISTS " + attachDatabase + existingName + " ON " + indexColumns + ";");
            }
            return;
        }
        if (!indexData.containsKey(scopedName)) {
            statement.executeUpdate("CREATE " + (unique ? "UNIQUE " : "") + "INDEX IF NOT EXISTS " + attachDatabase + scopedName + " ON " + indexColumns + ";");
        }
    }

    private static boolean sqliteIndexMatchesColumns(Statement statement, String attachDatabase, String indexName, List<String> expectedColumns) throws SQLException {
        TreeMap<Integer, String> orderedColumns = new TreeMap<>();
        String escapedIndex = indexName.replace("'", "''");
        try (ResultSet info = statement.executeQuery("PRAGMA " + attachDatabase + "index_info('" + escapedIndex + "')")) {
            while (info.next()) {
                int seqno = info.getInt("seqno");
                String name = info.getString("name");
                orderedColumns.put(seqno, name == null ? "" : name.toLowerCase(Locale.ROOT));
            }
        }
        if (orderedColumns.size() != expectedColumns.size()) {
            return false;
        }
        int position = 0;
        for (String actual : orderedColumns.values()) {
            if (!actual.equals(expectedColumns.get(position++).toLowerCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    @FunctionalInterface
    public interface SchemaChangeAction {

        void execute(Connection connection) throws SQLException;
    }

    @FunctionalInterface
    public interface SavepointOperation {

        void execute() throws Exception;
    }

    private static ClickHouseDatabase requireClickHouseDatabase() throws SQLException {
        ClickHouseDatabase database = clickHouseDatabase;
        if (database == null) {
            throw new SQLException("ClickHouse is not initialized");
        }
        return database;
    }

    private static void closeClickHouse() {
        try {
            closeClickHouseChecked();
        }
        catch (SQLException exception) {
            ErrorReporter.report(exception);
        }
    }

    private static synchronized void closeClickHouseChecked() throws SQLException {
        ClickHouseDatabase database = clickHouseDatabase;
        clickHouseDatabase = null;
        UserStatement.clearClickHouseCaches();
        MAPPING_CACHE.clear();
        if (database != null) {
            database.close();
        }
    }

    private static void rejectClickHouseTransaction(DatabaseType databaseType) throws SQLException {
        if (databaseType.isClickHouse()) {
            throw new SQLException("ClickHouse writes use immutable consumer batches, not JDBC transactions");
        }
    }

    public static final class TransactionCommitException extends SQLException {

        private static final long serialVersionUID = 1L;

        private TransactionCommitException(Exception cause) {
            super("Unable to commit database transaction", cause);
        }
    }

    private static final class DatabaseWriteException extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        private DatabaseWriteException(Exception cause) {
            super("Unable to map or bind database write data", cause);
        }
    }

}
