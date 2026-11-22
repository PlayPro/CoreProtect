package net.coreprotect.consumer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.utility.ErrorReporter;

public final class ConsumerBatch<T extends BatchEntry> {

    public static final int SQLITE_BUSY_MAX_ATTEMPTS = 30;
    public static final int MAX_FAILURE_ATTEMPTS = 3;

    @FunctionalInterface
    public interface BatchProcessor<T> {
        void process(List<T> entries) throws Exception;
    }

    @FunctionalInterface
    public interface DiscardHandler<T> {
        void onDiscard(T entry, Throwable failure);
    }

    @FunctionalInterface
    public interface BusySleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final Map<UUID, Integer> preparationFailures = new HashMap<>();
    private final Map<UUID, Integer> transactionFailures = new HashMap<>();
    private final BatchQueue<T> queue;
    private final Supplier<DatabaseType> databaseTypeSupplier;
    private final BatchProcessor<T> processor;
    private final DiscardHandler<T> discardHandler;
    private final java.util.function.Consumer<Throwable> errorReporter;
    private final Predicate<Throwable> sqliteBusyDetector;
    private final Predicate<Throwable> lockOwnershipDetector;
    private final Predicate<Throwable> recoveryRequester;
    private final BooleanSupplier recoveryPending;
    private final BooleanSupplier persistenceHalted;
    private final BusySleeper busySleeper;
    private int retryBatchLimit;

    public ConsumerBatch(BatchQueue<T> queue, DatabaseType databaseType, BatchProcessor<T> processor) {
        this(queue, databaseType, processor, null);
    }

    public ConsumerBatch(BatchQueue<T> queue, DatabaseType databaseType, BatchProcessor<T> processor,
            DiscardHandler<T> discardHandler) {
        this(queue, () -> databaseType, processor, discardHandler, null, null, null, null);
    }

    public ConsumerBatch(BatchQueue<T> queue, Supplier<DatabaseType> databaseTypeSupplier, BatchProcessor<T> processor,
            DiscardHandler<T> discardHandler, java.util.function.Consumer<Throwable> errorReporter,
            Predicate<Throwable> sqliteBusyDetector, BusySleeper busySleeper, BooleanSupplier persistenceHalted) {
        this(queue, databaseTypeSupplier, processor, discardHandler, errorReporter, sqliteBusyDetector,
                Database::isLockOwnershipFailure, DuckDBRecovery::request, DuckDBRecovery::isPending,
                persistenceHalted, busySleeper);
    }

    public ConsumerBatch(BatchQueue<T> queue, Supplier<DatabaseType> databaseTypeSupplier, BatchProcessor<T> processor,
            DiscardHandler<T> discardHandler, java.util.function.Consumer<Throwable> errorReporter,
            Predicate<Throwable> sqliteBusyDetector, Predicate<Throwable> lockOwnershipDetector,
            Predicate<Throwable> recoveryRequester, BooleanSupplier recoveryPending,
            BooleanSupplier persistenceHalted, BusySleeper busySleeper) {
        this.queue = Objects.requireNonNull(queue, "queue");
        this.databaseTypeSupplier = Objects.requireNonNull(databaseTypeSupplier, "databaseTypeSupplier");
        this.processor = Objects.requireNonNull(processor, "processor");
        this.discardHandler = discardHandler != null ? discardHandler : (entry, failure) -> {};
        this.errorReporter = errorReporter != null ? errorReporter : failure -> ErrorReporter.report(failure, false);
        this.sqliteBusyDetector = sqliteBusyDetector != null
                ? sqliteBusyDetector
                : failure -> effectiveDatabaseType() == DatabaseType.SQLITE && Process.isSqliteBusy(failure);
        this.lockOwnershipDetector = lockOwnershipDetector != null ? lockOwnershipDetector : failure -> false;
        this.recoveryRequester = recoveryRequester != null ? recoveryRequester : failure -> false;
        this.recoveryPending = recoveryPending != null ? recoveryPending : () -> false;
        this.persistenceHalted = persistenceHalted != null ? persistenceHalted : Consumer::isPersistenceHalted;
        this.busySleeper = busySleeper != null ? busySleeper : Thread::sleep;
    }

    public int flush(List<T> buffer, int maxBatchSize) {
        return flush(buffer, maxBatchSize, 0L, Consumer::isShutdownDrainStopped);
    }

    public int flush(List<T> buffer, int maxBatchSize, long shutdownDeadlineMillis, BooleanSupplier stopRequested) {
        Objects.requireNonNull(buffer, "buffer");
        buffer.clear();
        int limit = retryBatchLimit == 0 ? maxBatchSize : Math.min(maxBatchSize, retryBatchLimit);
        if (limit <= 0) {
            return 0;
        }
        int drained = queue.drainUpTo(buffer, limit);
        if (drained <= 0) {
            return 0;
        }

        for (int attempt = 1; attempt <= SQLITE_BUSY_MAX_ATTEMPTS && canAttempt(stopRequested, shutdownDeadlineMillis); attempt++) {
            try {
                processor.process(buffer);
                retryBatchLimit = 0;
                clearFailureTracking(buffer);
                return drained;
            }
            catch (Exception e) {
                boolean sqliteBusy = sqliteBusyDetector.test(e);
                if (sqliteBusy) {
                    if (!canAttempt(stopRequested, shutdownDeadlineMillis)) {
                        break;
                    }
                    if (attempt < SQLITE_BUSY_MAX_ATTEMPTS) {
                        sleepWithBackoff(attempt, shutdownDeadlineMillis);
                        continue;
                    }
                }
                boolean recoveryRequested = recoveryRequester.test(e);
                boolean lockLost = lockOwnershipDetector.test(e);
                boolean canCountFailure = !sqliteBusy && !lockLost && !recoveryRequested
                        && !recoveryPending.getAsBoolean() && !persistenceHalted.getAsBoolean();
                if (canCountFailure) {
                    DatabaseType databaseType = effectiveDatabaseType();
                    if (!discardFailedPreparation(buffer, e)
                            && (databaseType == null || !databaseType.isClickHouse())
                            && EventPreparationException.shouldLimitRetries(e, databaseType)) {
                        discardFailedTransaction(buffer, e);
                    }
                }
                if (buffer.isEmpty()) {
                    return drained;
                }
                queue.prepend(buffer);
                if (!recoveryRequested) {
                    if (sqliteBusy) {
                        errorReporter.accept(new IllegalStateException(
                                "CoreProtect consumer exceeded SQLite busy retry budget while flushing (drained=" + drained + ").", e));
                    }
                    else {
                        errorReporter.accept(e);
                    }
                }
                return -1;
            }
        }

        queue.prepend(buffer);
        if (!Thread.currentThread().isInterrupted()
                && (stopRequested == null || !stopRequested.getAsBoolean())
                && shutdownDeadlineMillis > 0L
                && System.currentTimeMillis() >= shutdownDeadlineMillis) {
            errorReporter.accept(new IllegalStateException(
                    "CoreProtect consumer shutdown flush budget expired with " + drained + " entries remaining."));
        }
        return -1;
    }

    public void clearFailureTracking() {
        preparationFailures.clear();
        transactionFailures.clear();
        retryBatchLimit = 0;
    }

    int retryBatchLimit() {
        return retryBatchLimit;
    }

    int preparationFailureCount(UUID token) {
        Integer count = preparationFailures.get(token);
        return count == null ? 0 : count.intValue();
    }

    int transactionFailureCount(UUID token) {
        Integer count = transactionFailures.get(token);
        return count == null ? 0 : count.intValue();
    }

    private DatabaseType effectiveDatabaseType() {
        return databaseTypeSupplier.get();
    }

    private void clearFailureTracking(List<T> entries) {
        for (T entry : entries) {
            UUID token = entry.storageToken();
            if (token != null) {
                preparationFailures.remove(token);
                transactionFailures.remove(token);
            }
        }
    }

    boolean discardFailedPreparation(List<T> entries, Exception failure) {
        EventPreparationException preparation = EventPreparationException.find(failure);
        if (preparation == null || !preparation.isPermanent(effectiveDatabaseType())
                || !(preparation.entry() instanceof BatchEntry)) {
            return false;
        }
        BatchEntry failed = (BatchEntry) preparation.entry();
        UUID token = failed.storageToken();
        if (token == null) {
            return false;
        }
        boolean present = false;
        for (T entry : entries) {
            if (token.equals(entry.storageToken())) {
                present = true;
                break;
            }
        }
        if (!present) {
            return false;
        }
        if (preparationFailures.merge(token, 1, Integer::sum) >= MAX_FAILURE_ATTEMPTS) {
            Throwable reason = preparation.getCause() != null ? preparation.getCause() : failure;
            Iterator<T> iterator = entries.iterator();
            while (iterator.hasNext()) {
                T entry = iterator.next();
                if (token.equals(entry.storageToken())) {
                    iterator.remove();
                    discardHandler.onDiscard(entry, reason);
                }
            }
            preparationFailures.remove(token);
            transactionFailures.remove(token);
            errorReporter.accept(new IllegalStateException(
                    "Discarded a consumer entry after three permanent preparation failures.", failure));
        }
        return true;
    }

    boolean discardFailedTransaction(List<T> entries, Exception failure) {
        if (entries.isEmpty()) {
            return false;
        }
        if (entries.size() > 1) {
            retryBatchLimit = Math.max(1, entries.size() / 2);
            return false;
        }
        T isolated = entries.get(0);
        UUID token = isolated.storageToken();
        if (token == null) {
            return false;
        }
        if (transactionFailures.merge(token, 1, Integer::sum) < MAX_FAILURE_ATTEMPTS) {
            return false;
        }
        clearFailureTracking(entries);
        entries.clear();
        retryBatchLimit = 0;
        discardHandler.onDiscard(isolated, failure);
        errorReporter.accept(new IllegalStateException(
                "Discarded an isolated consumer entry after three permanent transaction failures.", failure));
        return true;
    }

    private void sleepWithBackoff(int attempt, long shutdownDeadlineMillis) {
        long sleepMillis = computeBusyBackoffMillis(attempt, shutdownDeadlineMillis, System.currentTimeMillis());
        if (sleepMillis <= 0L) {
            return;
        }
        try {
            busySleeper.sleep(sleepMillis);
        }
        catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    public static boolean canAttempt(BooleanSupplier stopRequested, long shutdownDeadlineMillis) {
        if (Thread.currentThread().isInterrupted()) {
            return false;
        }
        if (stopRequested != null && stopRequested.getAsBoolean()) {
            return false;
        }
        return shutdownDeadlineMillis <= 0L || System.currentTimeMillis() < shutdownDeadlineMillis;
    }

    public static long computeBusyBackoffMillis(int attempt, long shutdownDeadlineMillis, long nowMillis) {
        long clampedAttempt = Math.min(10L, Math.max(1L, (long) attempt));
        long sleepMillis = Math.min(1_000L, 10L * clampedAttempt * clampedAttempt);
        if (shutdownDeadlineMillis > 0L) {
            long remaining = shutdownDeadlineMillis - nowMillis;
            if (remaining <= 0L) {
                return 0L;
            }
            sleepMillis = Math.min(sleepMillis, remaining);
        }
        return sleepMillis;
    }

    public static void sleepBusyBackoff(int attempt, long shutdownDeadlineMillis) {
        long sleepMillis = computeBusyBackoffMillis(attempt, shutdownDeadlineMillis, System.currentTimeMillis());
        if (sleepMillis <= 0L) {
            return;
        }
        try {
            Thread.sleep(sleepMillis);
        }
        catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
