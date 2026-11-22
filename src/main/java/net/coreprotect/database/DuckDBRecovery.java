package net.coreprotect.database;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Throwables;

public final class DuckDBRecovery {

    private static final int MAXIMUM_RECOVERY_ATTEMPTS = 3;
    private static final long CONNECTION_DRAIN_TIMEOUT_MILLIS = 60_000L;
    private static final long SHUTDOWN_POLL_INTERVAL_MILLIS = 250L;
    private static final long RETRY_DELAY_NANOS = 5_000_000_000L;
    private static final long BUSY_RETRY_DELAY_NANOS = 250_000_000L;
    private static final Object STATE_LOCK = new Object();
    private static final RecoveryTarget LEGACY_TARGET = new LegacyRecoveryTarget();

    private static RecoveryTarget target;
    private static State state = State.HEALTHY;
    private static int recoveryAttempts;
    private static long nextAttemptNanos;
    private static long recoveryGeneration;
    private static boolean reloadInFlight;
    private static long inFlightGeneration;

    private DuckDBRecovery() {
        throw new IllegalStateException("Database class");
    }

    public static void install(CoreProtectRuntime runtime) {
        Objects.requireNonNull(runtime, "runtime");
        synchronized (STATE_LOCK) {
            target = new RuntimeRecoveryTarget(runtime);
            resetState();
        }
    }

    public static void shutdown(CoreProtectRuntime runtime) {
        if (runtime == null) {
            return;
        }
        synchronized (STATE_LOCK) {
            if (target instanceof RuntimeRecoveryTarget && ((RuntimeRecoveryTarget) target).runtime == runtime) {
                target = null;
                resetState();
            }
        }
    }

    public static boolean request(Throwable failure) {
        RecoveryTarget activeTarget;
        synchronized (STATE_LOCK) {
            activeTarget = activeTargetLocked();
        }
        if (activeTarget == null || !activeTarget.isDuckDB() || !requiresRestart(failure)) {
            return false;
        }

        boolean reportFailure = false;
        boolean recoveryExhausted = false;
        synchronized (STATE_LOCK) {
            if (activeTarget != activeTargetLocked()) {
                return false;
            }
            if (state == State.HALTED) {
                return true;
            }
            if (state == State.HEALTHY || state == State.RECOVERING) {
                reportFailure = true;
                recoveryGeneration++;
                if (recoveryAttempts >= MAXIMUM_RECOVERY_ATTEMPTS && !reloadInFlight) {
                    state = State.HALTED;
                    recoveryExhausted = true;
                }
                else {
                    state = State.REQUESTED;
                    nextAttemptNanos = 0L;
                }
                activeTarget.fence(failure);
            }
        }

        if (reportFailure) {
            ErrorReporter.report(failure);
            if (recoveryExhausted) {
                activeTarget.logFailed(failure, true);
                activeTarget.halt();
            }
            else {
                activeTarget.logStarted();
                if (activeTarget.schedulesAutomaticRetries()) {
                    scheduleRetry(BUSY_RETRY_DELAY_NANOS);
                }
            }
        }
        return true;
    }

    public static boolean isPending() {
        synchronized (STATE_LOCK) {
            return state == State.REQUESTED || state == State.RECOVERING;
        }
    }

    public static boolean isHalted() {
        synchronized (STATE_LOCK) {
            return state == State.HALTED;
        }
    }

    public static boolean hasPendingWork() {
        RecoveryTarget activeTarget;
        synchronized (STATE_LOCK) {
            activeTarget = activeTargetLocked();
        }
        return activeTarget != null && activeTarget.isDuckDB() && activeTarget.hasPendingWork();
    }

    public static void recoverIfRequested() {
        RecoveryTarget activeTarget;
        long attemptGeneration = 0L;
        boolean exhausted = false;
        synchronized (STATE_LOCK) {
            if (state != State.REQUESTED || System.nanoTime() < nextAttemptNanos || reloadInFlight) {
                return;
            }
            activeTarget = activeTargetLocked();
            if (activeTarget == null) {
                resetState();
                return;
            }
            if (recoveryAttempts >= MAXIMUM_RECOVERY_ATTEMPTS) {
                state = State.HALTED;
                exhausted = true;
            }
            else {
                state = State.RECOVERING;
                recoveryAttempts++;
                attemptGeneration = ++recoveryGeneration;
                reloadInFlight = true;
                inFlightGeneration = attemptGeneration;
            }
        }
        if (exhausted) {
            activeTarget.logFailed(null, true);
            activeTarget.halt();
            return;
        }

        if (!activeTarget.isOperational()) {
            finishTerminal(activeTarget, "DuckDB recovery was cancelled during shutdown.", attemptGeneration);
            return;
        }

        CompletableFuture<CoreProtectRuntime.RecoveryReloadResult> reload;
        try {
            reload = activeTarget.recover();
        }
        catch (Throwable failure) {
            finishFailure(activeTarget, failure, attemptGeneration);
            return;
        }
        if (reload == null) {
            finishFailure(activeTarget, new IllegalStateException("CoreProtect returned no DuckDB recovery future"), attemptGeneration);
            return;
        }
        final long completedGeneration = attemptGeneration;
        reload.whenComplete((result, failure) -> {
            if (failure != null) {
                Throwable unwrapped = unwrapCompletionException(failure);
                if (unwrapped instanceof CancellationException || !activeTarget.isOperational()) {
                    finishTerminal(activeTarget, unwrapped.getMessage(), completedGeneration);
                }
                else {
                    finishFailure(activeTarget, unwrapped, completedGeneration);
                }
            }
            else if (result == CoreProtectRuntime.RecoveryReloadResult.SUCCESS) {
                finishSuccess(activeTarget, completedGeneration);
            }
            else if (!activeTarget.isOperational()) {
                finishTerminal(activeTarget, "DuckDB recovery was cancelled during shutdown.", completedGeneration);
            }
            else if (result == CoreProtectRuntime.RecoveryReloadResult.BUSY) {
                defer(activeTarget, completedGeneration);
            }
            else {
                finishFailure(activeTarget, null, completedGeneration);
            }
        });
    }

    public static void markHealthy() {
        synchronized (STATE_LOCK) {
            if (state == State.HEALTHY) {
                recoveryAttempts = 0;
                nextAttemptNanos = 0L;
            }
        }
    }

    public static void reset() {
        synchronized (STATE_LOCK) {
            resetState();
        }
    }

    public static boolean releaseRuntimeFence(boolean resetRecovery, FenceRelease release) {
        Objects.requireNonNull(release, "release");
        synchronized (STATE_LOCK) {
            return release.release(() -> {
                if (resetRecovery) {
                    resetState();
                }
            });
        }
    }

    static State state() {
        synchronized (STATE_LOCK) {
            return state;
        }
    }

    static int recoveryAttempts() {
        synchronized (STATE_LOCK) {
            return recoveryAttempts;
        }
    }

    static void installForTests(RecoveryTarget recoveryTarget) {
        synchronized (STATE_LOCK) {
            target = recoveryTarget;
            resetState();
        }
    }

    static void clearForTests() {
        synchronized (STATE_LOCK) {
            target = null;
            resetState();
        }
    }

    static boolean requiresRestart(Throwable failure) {
        return Throwables.anyMatch(failure, new Predicate<Throwable>() {
            @Override
            public boolean test(Throwable current) {
                return current instanceof SQLException && containsNativeFailureText(current.getMessage());
            }
        });
    }

    private static boolean containsNativeFailureText(String message) {
        if (message == null) {
            return false;
        }
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("database has been invalidated")
                || normalized.contains("database must be restarted")
                || normalized.contains("failed to rollback transaction")
                || normalized.contains("out of memory error")
                || normalized.contains("failed to pin block");
    }

    private static RecoveryTarget activeTargetLocked() {
        return target != null ? target : LEGACY_TARGET;
    }

    private static void finishSuccess(RecoveryTarget activeTarget, long attemptGeneration) {
        boolean succeeded = false;
        boolean exhausted = false;
        boolean shouldSchedule = false;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }
            if (state == State.HALTED) {
                return;
            }
            if (state != State.RECOVERING || recoveryGeneration != attemptGeneration) {
                if (recoveryAttempts >= MAXIMUM_RECOVERY_ATTEMPTS) {
                    state = State.HALTED;
                    exhausted = true;
                }
                else if (state == State.REQUESTED && activeTarget.schedulesAutomaticRetries()) {
                    shouldSchedule = true;
                }
            }
            else {
                state = State.HEALTHY;
                nextAttemptNanos = 0L;
                succeeded = true;
            }
        }
        if (exhausted) {
            activeTarget.logFailed(null, true);
            activeTarget.halt();
        }
        else if (shouldSchedule) {
            scheduleRetry(BUSY_RETRY_DELAY_NANOS);
        }
        else if (succeeded) {
            activeTarget.logSuccess();
        }
    }

    private static void finishFailure(RecoveryTarget activeTarget, Throwable failure, long attemptGeneration) {
        boolean exhausted = false;
        boolean logAttemptFailure = false;
        boolean shouldSchedule = false;
        long retryDelayNanos = RETRY_DELAY_NANOS;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }
            if (state == State.HALTED) {
                return;
            }
            if (state != State.RECOVERING || recoveryGeneration != attemptGeneration) {
                if (recoveryAttempts >= MAXIMUM_RECOVERY_ATTEMPTS) {
                    state = State.HALTED;
                    exhausted = true;
                    logAttemptFailure = true;
                }
                else if (state == State.REQUESTED && activeTarget.schedulesAutomaticRetries()) {
                    shouldSchedule = true;
                    retryDelayNanos = BUSY_RETRY_DELAY_NANOS;
                }
            }
            else {
                logAttemptFailure = true;
                if (recoveryAttempts >= MAXIMUM_RECOVERY_ATTEMPTS) {
                    state = State.HALTED;
                    exhausted = true;
                }
                else {
                    state = State.REQUESTED;
                    nextAttemptNanos = System.nanoTime() + RETRY_DELAY_NANOS;
                    exhausted = false;
                    shouldSchedule = activeTarget.schedulesAutomaticRetries();
                }
            }
        }
        if (logAttemptFailure) {
            if (failure != null) {
                ErrorReporter.report(failure);
            }
            activeTarget.logFailed(failure, exhausted);
        }
        if (exhausted) {
            activeTarget.halt();
        }
        else if (shouldSchedule) {
            scheduleRetry(retryDelayNanos);
        }
    }

    private static void defer(RecoveryTarget activeTarget, long attemptGeneration) {
        boolean shouldSchedule = false;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }
            recoveryAttempts = Math.max(0, recoveryAttempts - 1);
            if (state == State.HALTED) {
                return;
            }
            if (state == State.RECOVERING || state == State.REQUESTED) {
                state = State.REQUESTED;
                nextAttemptNanos = System.nanoTime() + BUSY_RETRY_DELAY_NANOS;
                shouldSchedule = activeTarget.schedulesAutomaticRetries();
            }
        }
        if (shouldSchedule) {
            scheduleRetry(BUSY_RETRY_DELAY_NANOS);
        }
    }

    private static void finishTerminal(RecoveryTarget activeTarget, String message, long attemptGeneration) {
        boolean shouldHalt = false;
        boolean shouldSchedule = false;
        synchronized (STATE_LOCK) {
            if (!finishInFlight(activeTarget, attemptGeneration)) {
                return;
            }
            if (state == State.HALTED) {
                return;
            }
            if ((state == State.RECOVERING && recoveryGeneration == attemptGeneration) || !activeTarget.isOperational()) {
                state = State.HALTED;
                shouldHalt = true;
            }
            else if (state == State.REQUESTED && activeTarget.schedulesAutomaticRetries()) {
                shouldSchedule = true;
            }
        }
        if (shouldHalt) {
            activeTarget.halt();
            activeTarget.logTerminal(message);
        }
        else if (shouldSchedule) {
            scheduleRetry(BUSY_RETRY_DELAY_NANOS);
        }
    }

    private static boolean finishInFlight(RecoveryTarget activeTarget, long attemptGeneration) {
        if (activeTarget == null || activeTarget != activeTargetLocked() || !reloadInFlight || inFlightGeneration != attemptGeneration) {
            return false;
        }
        reloadInFlight = false;
        return true;
    }

    private static void scheduleRetry(long delayNanos) {
        CompletableFuture.delayedExecutor(Math.max(0L, delayNanos), TimeUnit.NANOSECONDS)
                .execute(DuckDBRecovery::recoverIfRequested);
    }

    private static Throwable unwrapCompletionException(Throwable failure) {
        Throwable current = failure;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static void resetState() {
        state = State.HEALTHY;
        recoveryAttempts = 0;
        nextAttemptNanos = 0L;
        recoveryGeneration++;
        reloadInFlight = false;
        inFlightGeneration = 0L;
    }

    private static void validateConnection() throws Exception {
        try (Connection connection = Database.getConnection(true, 0)) {
            if (connection == null) {
                throw new SQLException("Unable to open DuckDB after database recovery");
            }
            try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery("SELECT 1")) {
                if (!resultSet.next() || resultSet.getInt(1) != 1) {
                    throw new SQLException("DuckDB recovery health check failed");
                }
            }
        }
    }

    private static long remainingMillis(long deadline) {
        return Math.max(0L, (deadline - System.nanoTime()) / 1_000_000L);
    }

    private static boolean lockDatabaseReload(long deadline, CompletableFuture<Void> shutdownSignal) throws InterruptedException {
        while (!shutdownSignal.isDone()) {
            long remaining = remainingMillis(deadline);
            if (remaining == 0L) {
                return false;
            }
            if (Consumer.lockDatabaseReload(Math.min(remaining, SHUTDOWN_POLL_INTERVAL_MILLIS))) {
                return true;
            }
        }
        return false;
    }

    private static boolean awaitConnectionDrain(long deadline, CompletableFuture<Void> shutdownSignal) throws InterruptedException {
        while (!shutdownSignal.isDone()) {
            long remaining = remainingMillis(deadline);
            if (remaining == 0L) {
                return false;
            }
            if (Database.awaitConnectionDrain(Math.min(remaining, SHUTDOWN_POLL_INTERVAL_MILLIS))) {
                return true;
            }
        }
        return false;
    }

    private static void reportRecoveryFailure() {
        Chat.sendConsoleMessage(Color.RED + "[CoreProtect] "
                + Phrase.build(Phrase.DATABASE_RECOVERY_FAILED, Integer.toString(MAXIMUM_RECOVERY_ATTEMPTS)));
    }

    enum State {
        HEALTHY,
        REQUESTED,
        RECOVERING,
        HALTED
    }

    @FunctionalInterface
    public interface FenceRelease {
        boolean release(Runnable beforeUnpause);
    }

    interface RecoveryTarget {
        boolean isDuckDB();

        boolean isOperational();

        default boolean hasPendingWork() {
            return false;
        }

        default boolean schedulesAutomaticRetries() {
            return true;
        }

        void fence(Throwable failure);

        CompletableFuture<CoreProtectRuntime.RecoveryReloadResult> recover();

        void halt();

        void logStarted();

        void logSuccess();

        void logFailed(Throwable failure, boolean exhausted);

        void logTerminal(String message);
    }

    private static final class RuntimeRecoveryTarget implements RecoveryTarget {
        private final CoreProtectRuntime runtime;

        private RuntimeRecoveryTarget(CoreProtectRuntime runtime) {
            this.runtime = runtime;
        }

        @Override
        public boolean isDuckDB() {
            return ConfigHandler.databaseType != null && ConfigHandler.databaseType.isDuckDB();
        }

        @Override
        public boolean isOperational() {
            return !runtime.isShuttingDown()
                    && runtime.isEnabled()
                    && !runtime.isPersistenceHalted()
                    && !Consumer.isPersistenceHalted()
                    && !ConfigHandler.shutdownDrainRunning
                    && !Consumer.databaseReloadShutdownSignal().isDone();
        }

        @Override
        public boolean hasPendingWork() {
            return runtime.hasPendingPersistenceWork();
        }

        @Override
        public void fence(Throwable failure) {
            ConfigHandler.databaseReachable = false;
            Consumer.requireDatabaseReload();
            if (CoreProtectRuntime.active() != runtime) {
                runtime.requireDatabaseReopen();
            }
            Config globalConfig = Config.getGlobal();
            if (ConfigHandler.duckdb != null
                    && !ConfigHandler.duckdb.trim().isEmpty()
                    && globalConfig != null
                    && globalConfig.DATABASE_LOCK
                    && Process.lastLockUpdate > 0) {
                runtime.captureRetainedLockTarget(
                        ConfigHandler.databaseType,
                        ConfigHandler.resolveDatabasePath(ConfigHandler.duckdb),
                        ConfigHandler.prefix,
                        (long) Process.lastLockUpdate);
            }
        }

        @Override
        public CompletableFuture<CoreProtectRuntime.RecoveryReloadResult> recover() {
            return runtime.reloadAfterDatabaseFailureAsync();
        }

        @Override
        public void halt() {
            Consumer.haltPersistence();
        }

        @Override
        public void logStarted() {
            Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_STARTED));
        }

        @Override
        public void logSuccess() {
            Chat.sendConsoleMessage(Color.GREEN + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_SUCCESS));
        }

        @Override
        public void logFailed(Throwable failure, boolean exhausted) {
            if (exhausted) {
                reportRecoveryFailure();
            }
        }

        @Override
        public void logTerminal(String message) {
        }
    }

    private static final class LegacyRecoveryTarget implements RecoveryTarget {

        @Override
        public boolean isDuckDB() {
            return ConfigHandler.databaseType != null && ConfigHandler.databaseType.isDuckDB();
        }

        @Override
        public boolean isOperational() {
            return !Consumer.isPersistenceHalted()
                    && !ConfigHandler.shutdownDrainRunning
                    && !Consumer.databaseReloadShutdownSignal().isDone();
        }

        @Override
        public boolean hasPendingWork() {
            return Consumer.hasPendingConsumerData();
        }

        @Override
        public boolean schedulesAutomaticRetries() {
            return false;
        }

        @Override
        public void fence(Throwable failure) {
            ConfigHandler.databaseReachable = false;
            Consumer.requireDatabaseReload();
            Config globalConfig = Config.getGlobal();
            if (ConfigHandler.duckdb != null
                    && !ConfigHandler.duckdb.trim().isEmpty()
                    && globalConfig != null
                    && globalConfig.DATABASE_LOCK
                    && Process.lastLockUpdate > 0) {
                CoreProtectRuntime.active().captureRetainedLockTarget(
                        ConfigHandler.databaseType,
                        ConfigHandler.resolveDatabasePath(ConfigHandler.duckdb),
                        ConfigHandler.prefix,
                        (long) Process.lastLockUpdate);
            }
        }

        @Override
        public CompletableFuture<CoreProtectRuntime.RecoveryReloadResult> recover() {
            Consumer.OperationStartResult startResult = Consumer.beginDatabaseRecovery();
            if (startResult != Consumer.OperationStartResult.STARTED) {
                if (startResult == Consumer.OperationStartResult.PERSISTENCE_HALTED
                        || startResult == Consumer.OperationStartResult.INTERRUPTED) {
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }
                return CompletableFuture.completedFuture(CoreProtectRuntime.RecoveryReloadResult.BUSY);
            }

            boolean recovered = false;
            boolean connectionsDrained = false;
            boolean abortedForShutdown = false;
            Throwable failure = null;
            long expectedFenceGeneration = CoreProtectRuntime.active().databaseFenceGeneration();
            long deadline = System.nanoTime() + CONNECTION_DRAIN_TIMEOUT_MILLIS * 1_000_000L;
            CompletableFuture<Void> shutdownSignal = Consumer.databaseReloadShutdownSignal();
            try {
                if (!lockDatabaseReload(deadline, shutdownSignal)) {
                    if (shutdownSignal.isDone()) {
                        abortedForShutdown = true;
                        return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                    }
                    throw new SQLException("Timed out waiting for DuckDB database recovery lock");
                }
                if (!awaitConnectionDrain(deadline, shutdownSignal)) {
                    if (shutdownSignal.isDone()) {
                        abortedForShutdown = true;
                        return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                    }
                    throw new SQLException("Timed out waiting for active DuckDB connections to close");
                }
                connectionsDrained = true;
                if (shutdownSignal.isDone()) {
                    abortedForShutdown = true;
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }
                ConfigHandler.loadDatabase();
                if (shutdownSignal.isDone()) {
                    abortedForShutdown = true;
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }
                validateConnection();
                if (shutdownSignal.isDone()) {
                    abortedForShutdown = true;
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }
                recovered = true;
            }
            catch (Exception exception) {
                failure = exception;
            }
            finally {
                try {
                    if (connectionsDrained && !recovered) {
                        Database.closeConnection();
                    }
                }
                finally {
                    synchronized (STATE_LOCK) {
                        boolean releaseAllowed = !abortedForShutdown
                                && recovered
                                && CoreProtectRuntime.canReleaseDatabaseFence(
                                        true, expectedFenceGeneration, CoreProtectRuntime.active().databaseFenceGeneration());
                        if (recovered && !releaseAllowed) {
                            recovered = false;
                        }
                        ConfigHandler.databaseReachable = recovered;
                        Consumer.endDatabaseReload(recovered);
                    }
                }
            }

            if (abortedForShutdown) {
                return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
            }
            if (failure != null) {
                return CompletableFuture.failedFuture(failure);
            }
            return CompletableFuture.completedFuture(
                    recovered ? CoreProtectRuntime.RecoveryReloadResult.SUCCESS : CoreProtectRuntime.RecoveryReloadResult.FAILED);
        }

        @Override
        public void halt() {
            Consumer.haltPersistence();
        }

        @Override
        public void logStarted() {
            Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_STARTED));
        }

        @Override
        public void logSuccess() {
            Chat.sendConsoleMessage(Color.GREEN + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_RECOVERY_SUCCESS));
        }

        @Override
        public void logFailed(Throwable failure, boolean exhausted) {
            if (exhausted) {
                reportRecoveryFailure();
            }
        }

        @Override
        public void logTerminal(String message) {
        }
    }
}
