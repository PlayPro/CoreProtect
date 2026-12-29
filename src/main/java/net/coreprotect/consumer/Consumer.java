package net.coreprotect.consumer;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import org.bukkit.Bukkit;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.database.clickhouse.ClickHouseConsumerWriteBatch;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.rollback.RollbackUpdateTargets;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;

public class Consumer extends Process implements Runnable, Thread.UncaughtExceptionHandler {

    public enum OperationStartResult {
        STARTED,
        PURGE_RUNNING,
        ROLLBACK_RUNNING,
        RELOAD_RUNNING,
        PERSISTENCE_HALTED,
        INTERRUPTED
    }

    private static Thread consumerThread = null;
    private static final Object pauseMonitor = new Object();
    private static final QueueMetrics queueMetrics = new QueueMetrics();
    private static boolean lookupPaused;
    private static boolean operationPaused = false;
    private static boolean maintenancePaused = false;
    private static final ReentrantReadWriteLock databaseLifecycle = new ReentrantReadWriteLock(true);
    private static final Object rollbackPurgeGate = new Object();
    private static final Map<String, Object> activeRollbackTokens = new HashMap<>();
    private static final ThreadLocal<RollbackClaim> LAST_CLAIMED_ROLLBACK = new ThreadLocal<>();
    private static final Object consumerDelayMonitor = new Object();
    private static volatile long consumerWakeSequence;
    private static long pendingRollbackPublications = 0;
    private static volatile boolean backgroundPurgeRunning = false;
    private static volatile boolean backgroundPurgePausesPersistence = false;
    private static volatile boolean databaseReloadPaused = false;
    private static volatile boolean databaseReloadRunning = false;
    private static volatile boolean databaseReloadBlockedForShutdown = false;
    private static CompletableFuture<Void> databaseReloadShutdownSignal = new CompletableFuture<>();
    public static volatile int currentConsumer = 0;
    public static volatile boolean isPaused = false;
    public static volatile boolean transacting = false;
    public static volatile boolean interrupt = false;
    protected static volatile boolean pausedSuccess = false;
    private static volatile boolean persistenceHalted = false;

    private static final int ROLLBACK_UPDATE_BATCH_SIZE = 1000;
    private static final int CLICKHOUSE_FLUSH_THRESHOLD = 1000;
    private static final Object rollbackQueueAdmissionLock = new Object();
    private static final ConcurrentHashMap<Integer, InMemoryBatchQueue<ConsumerRecord>> consumerQueues = new ConcurrentHashMap<>(4, 0.75f, 2);
    private static final ConcurrentHashMap<IdentityKey, ConsumerRecord> consumerRecordTokens = new ConcurrentHashMap<>();
    private static final Set<RollbackUpdateEntry> registeredTypedRollbackEntries = Collections.newSetFromMap(new IdentityHashMap<RollbackUpdateEntry, Boolean>());
    private static volatile boolean consumerStopped = false;
    private static volatile InMemoryRollbackUpdateQueue rollbackUpdateQueue = new InMemoryRollbackUpdateQueue();
    private static volatile ConsumerBatch<RollbackUpdateEntry> rollbackUpdateBatch = createRollbackUpdateBatch(rollbackUpdateQueue);

    public static ConcurrentHashMap<Integer, ArrayList<Object[]>> consumer = new ConcurrentHashMap<>(4, 0.75f, 2);
    // public static ConcurrentHashMap<Integer, Integer[]> consumer_id = new ConcurrentHashMap<>();
    public static Map<Integer, Integer[]> consumer_id = Collections.synchronizedMap(new HashMap<>());
    public static ConcurrentHashMap<Integer, Map<Integer, String[]>> consumerUsers = new ConcurrentHashMap<>(4, 0.75f, 2);
    public static ConcurrentHashMap<Integer, Map<Integer, Object>> consumerObjects = new ConcurrentHashMap<>(4, 0.75f, 2);

    private static void errorDelay() {
        try {
            Thread.sleep(30000); // 30 seconds
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    protected static long reserveConsumer() {
        return reserveConsumers(1);
    }

    protected static long reserveConsumers(int count) {
        synchronized (Consumer.consumer_id) {
            int consumer = Consumer.currentConsumer;
            Integer[] state = Consumer.consumer_id.get(consumer);
            int id = state[0];
            Consumer.consumer_id.put(consumer, new Integer[] { id + count, state[1] + count });
            return ((long) consumer << 32) | (id & 0xffffffffL);
        }
    }

    protected static void completeReservation(long reservation, int count) {
        int consumer = (int) (reservation >>> 32);
        synchronized (Consumer.consumer_id) {
            Integer[] state = Consumer.consumer_id.get(consumer);
            if (count <= 0 || state == null || state[1] < count) {
                throw new IllegalStateException("Invalid consumer reservation completion");
            }
            Consumer.consumer_id.put(consumer, new Integer[] { state[0], state[1] - count });
        }
    }

    public static long getPendingCount() {
        synchronized (Queue.class) {
            return (long) getConsumerSize(0) + getConsumerSize(1) + rollbackUpdateQueue.outstandingCount();
        }
    }

    public static void recordCommit() {
        queueMetrics.committed();
    }

    public static QueueMetrics.Snapshot queueStatus(boolean includesSenderCommand) {
        long events;
        long updates;
        synchronized (Queue.class) {
            events = (long) getConsumerSize(0) + getConsumerSize(1);
            updates = rollbackUpdateQueue.outstandingCount();
        }
        if (includesSenderCommand && events > 0) {
            events--;
        }
        return queueMetrics.sample(events, updates, queueState(events + updates));
    }

    private static Phrase queueState(long pending) {
        if (isPersistenceHalted() || DuckDBRecovery.isHalted()) {
            return Phrase.STATUS_QUEUE_HALTED;
        }
        if (databaseReloadPaused || ConfigHandler.migrationRunning || ConfigHandler.converterRunning || backgroundPurgePausesPersistence) {
            return Phrase.STATUS_QUEUE_MAINTENANCE;
        }
        if (ConfigHandler.pauseConsumer) {
            return Phrase.STATUS_QUEUE_PAUSED;
        }
        if (!ConfigHandler.databaseReachable) {
            return Phrase.STATUS_QUEUE_OFFLINE;
        }
        if (!isRunning()) {
            return Phrase.STATUS_NOT_RUNNING;
        }
        synchronized (pauseMonitor) {
            if (maintenancePaused) {
                return Phrase.STATUS_QUEUE_MAINTENANCE;
            }
            if (lookupPaused) {
                return Phrase.STATUS_QUEUE_READING;
            }
            if (operationPaused || transacting) {
                return Phrase.STATUS_QUEUE_WRITING;
            }
        }
        return pending == 0 ? Phrase.STATUS_QUEUE_IDLE : Phrase.STATUS_QUEUE_WAITING;
    }

    public static int getConsumerSize(int id) {
        if (id != 0 && id != 1) {
            return 0;
        }
        synchronized (Queue.class) {
            ArrayList<Object[]> records = consumer.get(id);
            return records == null ? 0 : pendingConsumerSize(id, records);
        }
    }

    public static InMemoryBatchQueue<ConsumerRecord> consumerQueue(int id) {
        if (id != 0 && id != 1) {
            return null;
        }
        return consumerQueues.get(id);
    }

    public static ConsumerRecord registerConsumerRecord(int processId, int id, Object[] data, String[] user, Object object, boolean first) {
        Objects.requireNonNull(data, "data");
        synchronized (Queue.class) {
            ConsumerRecord record = new ConsumerRecord(id, data, user, object);
            consumerRecordTokens.put(new IdentityKey(data), record);
            InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.computeIfAbsent(processId, ignored -> new InMemoryBatchQueue<ConsumerRecord>());
            if (first) {
                queue.prepend(Collections.singletonList(record));
            }
            else {
                queue.enqueue(record);
            }
            if (ConfigHandler.databaseType == DatabaseType.CLICKHOUSE && queue.size() == CLICKHOUSE_FLUSH_THRESHOLD) {
                wakeConsumer();
            }
            return record;
        }
    }

    public static void registerConsumerRecordsFirst(int processId, List<ConsumerRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        synchronized (Queue.class) {
            for (ConsumerRecord record : records) {
                if (record != null && record.data() != null) {
                    consumerRecordTokens.put(new IdentityKey(record.data()), record);
                }
            }
            consumerQueues.computeIfAbsent(processId, ignored -> new InMemoryBatchQueue<ConsumerRecord>()).prepend(records);
        }
    }

    public static void registerConsumerRecords(int processId, List<ConsumerRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        synchronized (Queue.class) {
            InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.computeIfAbsent(processId, ignored -> new InMemoryBatchQueue<ConsumerRecord>());
            for (ConsumerRecord record : records) {
                if (record != null) {
                    if (record.data() != null) {
                        consumerRecordTokens.put(new IdentityKey(record.data()), record);
                    }
                    queue.enqueue(record);
                }
            }
        }
    }

    public static void unregisterConsumerRecord(int processId, Object[] data) {
        removeConsumerRecordFromQueue(processId, data);
    }

    public static ConsumerRecord getConsumerRecord(Object[] data) {
        if (data == null) {
            return null;
        }
        return consumerRecordTokens.get(new IdentityKey(data));
    }

    public static UUID getStorageToken(Object[] data) {
        ConsumerRecord record = getConsumerRecord(data);
        return record != null ? record.storageToken() : null;
    }

    public static UUID releaseStorageToken(Object[] data) {
        return releaseStorageToken(-1, data);
    }

    public static UUID releaseStorageToken(int processId, Object[] data) {
        if (data == null) {
            return null;
        }
        ConsumerRecord removed = consumerRecordTokens.remove(new IdentityKey(data));
        if (removed != null && processId >= 0) {
            InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.get(processId);
            if (queue != null) {
                queue.remove(removed);
            }
        }
        return removed != null ? removed.storageToken() : null;
    }

    public static void pruneReleasedConsumerQueue(int processId) {
        synchronized (Queue.class) {
            InMemoryBatchQueue<ConsumerRecord> queue = consumerQueues.get(processId);
            if (queue == null || queue.size() <= 0) {
                return;
            }
            ArrayList<Object[]> legacyData = consumer.get(processId);
            boolean empty = legacyData != null && legacyData.isEmpty();
            queue.discardPrefix(record -> {
                if (empty && record.data() != null) {
                    consumerRecordTokens.remove(new IdentityKey(record.data()), record);
                }
                return empty || getConsumerRecord(record.data()) != record;
            });
        }
    }

    public static void removeConsumerRecordFromQueue(int processId, Object[] data) {
        synchronized (Queue.class) {
            releaseStorageToken(processId, data);
        }
    }

    public static int getPendingRollbackUpdateCount() {
        return rollbackUpdateQueue.size();
    }

    static InMemoryRollbackUpdateQueue rollbackUpdateQueue() {
        return rollbackUpdateQueue;
    }

    public static CompletableFuture<Void> queueRollbackUpdate(int table, List<Long> rowIds, int rolledBack) {
        return queueRollbackUpdate(table, rolledBack, rowIds, rolledBack);
    }

    public static CompletableFuture<Void> queueRollbackUpdate(int table, int action, List<Long> rowIds, int rolledBack) {
        if (rowIds == null || rowIds.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return queueRollbackUpdate(new RollbackUpdateEntry(table, action, rowIds, rolledBack));
    }

    public static CompletableFuture<Void> queueRollbackUpdate(RollbackUpdateEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (entry.rowIds().isEmpty()) {
            entry.complete();
            return entry.completionFuture();
        }
        boolean rejectedUnavailable = false;
        synchronized (rollbackQueueAdmissionLock) {
            if (isPersistenceHalted() || isShutdownDrainStopped() || consumerStopped) {
                entry.markTerminal();
                rejectedUnavailable = true;
            }
            else if (!entry.isTerminal() && !rollbackUpdateQueue.isOutstanding(entry)) {
                if (registeredTypedRollbackEntries.add(entry)) {
                    registerRollbackPublications(1);
                    try {
                        if (!rollbackUpdateQueue.enqueueIfAbsent(entry)) {
                            releaseTypedRollbackEntryLocked(entry);
                        }
                        else if (ConfigHandler.databaseType != DatabaseType.CLICKHOUSE) {
                            wakeConsumer();
                        }
                    }
                    catch (RuntimeException | Error failure) {
                        releaseTypedRollbackEntryLocked(entry);
                        throw failure;
                    }
                }
            }
        }
        if (rejectedUnavailable) {
            entry.completeExceptionally(new RollbackUpdateQueue.PersistencePendingException(
                    new IllegalStateException("CoreProtect persistence is unavailable")));
        }
        return entry.completionFuture();
    }

    public static void failPendingPublications(Throwable reason) {
        List<RollbackUpdateEntry> toFail;
        synchronized (rollbackQueueAdmissionLock) {
            toFail = drainPendingPublicationsLocked();
        }
        if (!toFail.isEmpty()) {
            Throwable failure = InMemoryRollbackUpdateQueue.failureOrDefault(reason);
            for (RollbackUpdateEntry entry : toFail) {
                entry.completeExceptionally(failure);
            }
        }
    }

    private static List<RollbackUpdateEntry> drainPendingPublicationsLocked() {
        InMemoryRollbackUpdateQueue queue = rollbackUpdateQueue;
        List<RollbackUpdateEntry> toFail = queue != null ? queue.drainPendingForFailure() : Collections.emptyList();
        int released = registeredTypedRollbackEntries.size();
        registeredTypedRollbackEntries.clear();
        if (released > 0) {
            completeRollbackPublications(released);
        }
        return toFail;
    }

    private static void releaseTypedRollbackEntry(RollbackUpdateEntry entry) {
        if (entry == null) {
            return;
        }
        synchronized (rollbackQueueAdmissionLock) {
            releaseTypedRollbackEntryLocked(entry);
        }
    }

    private static void releaseTypedRollbackEntries(List<RollbackUpdateEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        synchronized (rollbackQueueAdmissionLock) {
            int released = 0;
            for (RollbackUpdateEntry entry : entries) {
                if (entry != null && registeredTypedRollbackEntries.remove(entry)) {
                    released++;
                }
            }
            if (released > 0) {
                completeRollbackPublications(released);
            }
        }
    }

    private static void releaseTypedRollbackEntryLocked(RollbackUpdateEntry entry) {
        if (registeredTypedRollbackEntries.remove(entry)) {
            completeRollbackPublications(1);
        }
    }

    public static boolean hasPendingConsumerData() {
        synchronized (Queue.class) {
            synchronized (consumer_id) {
                for (int id = 0; id < 2; id++) {
                    Integer[] state = consumer_id.get(id);
                    ArrayList<Object[]> data = consumer.get(id);
                    if ((state != null && state[1] > 0) || (data != null && !data.isEmpty())) {
                        return true;
                    }
                }
            }
            InMemoryRollbackUpdateQueue queue = rollbackUpdateQueue;
            return queue != null && (queue.size() > 0 || queue.hasOutstandingUpdates());
        }
    }

    static boolean hasConsumerBacklog() {
        if (ConfigHandler.databaseType != DatabaseType.CLICKHOUSE) {
            return hasPendingConsumerData();
        }
        synchronized (rollbackPurgeGate) {
            if (pendingRollbackPublications > 0) {
                return true;
            }
        }
        return getConsumerSize(1 - currentConsumer) > 0 || getConsumerSize(currentConsumer) >= CLICKHOUSE_FLUSH_THRESHOLD;
    }

    public static void initialize() {
        synchronized (rollbackPurgeGate) {
            persistenceHalted = false;
            pendingRollbackPublications = 0;
            activeRollbackTokens.clear();
            LAST_CLAIMED_ROLLBACK.remove();
            databaseReloadBlockedForShutdown = false;
            databaseReloadShutdownSignal.complete(null);
            databaseReloadShutdownSignal = new CompletableFuture<>();
            rollbackPurgeGate.notifyAll();
        }
        synchronized (pauseMonitor) {
            queueMetrics.reset();
            lookupPaused = false;
            operationPaused = false;
            maintenancePaused = false;
            isPaused = false;
            pauseMonitor.notifyAll();
        }
        databaseReloadPaused = false;
        databaseReloadRunning = false;
        backgroundPurgeRunning = false;
        backgroundPurgePausesPersistence = false;
        CoreProtectRuntime.active().clearLegacyShutdownForInitialize();
        resetPreparationFailures();
        resetSqliteCheckpointTimer();
        DuckDBRecovery.reset();
        synchronized (Queue.class) {
            Consumer.consumer.put(0, new ArrayList<>());
            Consumer.consumer.put(1, new ArrayList<>());
            synchronized (Consumer.consumer_id) {
                Consumer.consumer_id.put(0, new Integer[] { 0, 0 });
                Consumer.consumer_id.put(1, new Integer[] { 0, 0 });
            }
            Consumer.consumerUsers.put(0, Collections.synchronizedMap(new HashMap<>()));
            Consumer.consumerUsers.put(1, Collections.synchronizedMap(new HashMap<>()));
            Consumer.consumerObjects.put(0, Collections.synchronizedMap(new HashMap<>()));
            Consumer.consumerObjects.put(1, Collections.synchronizedMap(new HashMap<>()));
            synchronized (rollbackQueueAdmissionLock) {
                consumerStopped = false;
                consumerQueues.put(0, new InMemoryBatchQueue<ConsumerRecord>());
                consumerQueues.put(1, new InMemoryBatchQueue<ConsumerRecord>());
                consumerRecordTokens.clear();
                registeredTypedRollbackEntries.clear();
                rollbackUpdateQueue = new InMemoryRollbackUpdateQueue();
                rollbackUpdateBatch = createRollbackUpdateBatch(rollbackUpdateQueue);
            }
        }
    }

    public static boolean isConsumerThread() {
        return Thread.currentThread() == consumerThread;
    }

    public static boolean isRunning() {
        return consumerThread != null && consumerThread.isAlive();
    }

    public static boolean isPersistenceHalted() {
        return persistenceHalted || CoreProtectRuntime.active().isPersistenceHalted();
    }

    public static boolean isLegacyPersistenceHalted() {
        return persistenceHalted;
    }

    public static boolean isLegacyDatabaseReloadPaused() {
        return databaseReloadPaused;
    }

    public static boolean isLegacyDatabaseReloadRunning() {
        return databaseReloadRunning;
    }

    public static boolean isLegacyBackgroundPurgeRunning() {
        return backgroundPurgeRunning;
    }

    public static void notifyConfigReloaded() {
        resetSqliteCheckpointTimer();
        wakeConsumer();
    }

    public static void wakeConsumer() {
        synchronized (consumerDelayMonitor) {
            consumerWakeSequence++;
            consumerDelayMonitor.notifyAll();
        }
    }

    public static boolean claimAggregatePause() throws InterruptedException {
        DatabaseType type = ConfigHandler.databaseType;
        Config global = Config.getGlobal();
        if (type == null || (type.isSQLite() && (global == null || global.DISABLE_WAL))) {
            return claimLookupPause();
        }
        synchronized (pauseMonitor) {
            while (maintenancePaused && !persistenceHalted) {
                pauseMonitor.wait();
            }
        }
        return false;
    }

    public static boolean claimLookupPause() throws InterruptedException {
        synchronized (pauseMonitor) {
            while (isPaused && !persistenceHalted) {
                pauseMonitor.wait(50L);
            }
            if (persistenceHalted) {
                return false;
            }
            lookupPaused = true;
            queueMetrics.beginLookup();
            operationPaused = true;
            isPaused = true;
            return true;
        }
    }

    public static boolean tryClaimConsumerPause() {
        synchronized (pauseMonitor) {
            if (isPaused || persistenceHalted) {
                return false;
            }
            operationPaused = true;
            isPaused = true;
            return true;
        }
    }

    public static void releaseOperationPause() {
        synchronized (pauseMonitor) {
            if (lookupPaused) {
                queueMetrics.endLookup();
                lookupPaused = false;
            }
            operationPaused = false;
            isPaused = maintenancePaused;
            pauseMonitor.notifyAll();
        }
    }

    public static void setMaintenancePaused(boolean paused) {
        synchronized (pauseMonitor) {
            maintenancePaused = paused;
            isPaused = operationPaused || maintenancePaused;
            pauseMonitor.notifyAll();
        }
    }

    public static boolean isPauseAcknowledged() {
        return pausedSuccess;
    }

    public static void lockDatabaseAccess() {
        databaseLifecycle.readLock().lock();
    }

    public static boolean tryLockDatabaseAccess() {
        if (isDatabaseReloadBlocked() || !databaseLifecycle.readLock().tryLock()) {
            return false;
        }
        if (isDatabaseReloadBlocked()) {
            unlockDatabaseAccess();
            return false;
        }
        return true;
    }

    public static void unlockDatabaseAccess() {
        databaseLifecycle.readLock().unlock();
    }

    public static void lockDatabaseMaintenance() {
        databaseLifecycle.writeLock().lock();
    }

    public static void lockDatabaseMaintenanceInterruptibly() throws InterruptedException {
        databaseLifecycle.writeLock().lockInterruptibly();
    }

    public static void unlockDatabaseMaintenance() {
        databaseLifecycle.writeLock().unlock();
    }

    public static boolean isDatabaseReloadBlocked() {
        return (databaseReloadPaused || CoreProtectRuntime.active().isLegacyReloadBlocked())
                && !databaseLifecycle.isWriteLockedByCurrentThread();
    }

    public static boolean isWriteLockedByCurrentThread() {
        return databaseLifecycle.isWriteLockedByCurrentThread();
    }

    public static boolean isDatabaseReloadPaused() {
        return databaseReloadPaused;
    }

    public static boolean isDatabaseReloadRunning() {
        return databaseReloadRunning || CoreProtectRuntime.active().isDatabaseReloadRunning();
    }

    public static boolean trySetManualPause(boolean paused) {
        synchronized (rollbackPurgeGate) {
            if (databaseReloadPaused || persistenceHalted || ConfigHandler.converterRunning || ConfigHandler.migrationRunning || ConfigHandler.purgeRunning) {
                return false;
            }
            if (!CoreProtectRuntime.active().trySetManualPause(paused)) {
                return false;
            }
            ConfigHandler.pauseConsumer = paused;
            return true;
        }
    }

    public static boolean isBackgroundPurgeRunning() {
        return backgroundPurgeRunning;
    }

    public static void requireDatabaseReload() {
        synchronized (rollbackPurgeGate) {
            databaseReloadPaused = true;
            CoreProtectRuntime.active().requireDatabaseReopen();
        }
    }

    public static void clearDatabaseReloadPause() {
        boolean notifyConsumer = false;
        synchronized (rollbackPurgeGate) {
            if (!isPersistenceHalted() && !CoreProtectRuntime.active().isDatabaseReopenRequired()) {
                databaseReloadPaused = false;
                if (!ConfigHandler.converterRunning) {
                    setMaintenancePaused(false);
                }
                notifyConsumer = true;
            }
        }
        if (notifyConsumer) {
            wakeConsumer();
        }
    }

    public static OperationStartResult beginDatabaseReload() {
        return beginDatabaseReload(false);
    }

    public static OperationStartResult beginDatabaseRecovery() {
        return beginDatabaseReload(true);
    }

    private static OperationStartResult beginDatabaseReload(boolean allowActiveRollbacks) {
        synchronized (rollbackPurgeGate) {
            if (databaseReloadBlockedForShutdown) {
                return OperationStartResult.INTERRUPTED;
            }
            if (persistenceHalted) {
                return OperationStartResult.PERSISTENCE_HALTED;
            }
            if (databaseReloadRunning) {
                return OperationStartResult.RELOAD_RUNNING;
            }
            if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                return OperationStartResult.PURGE_RUNNING;
            }
            if (!allowActiveRollbacks && ConfigHandler.activeRollbacks.isEmpty() && pendingRollbackPublications > 0 && isRunning()) {
                wakeConsumer();
                long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
                while (pendingRollbackPublications > 0 && ConfigHandler.activeRollbacks.isEmpty()
                        && !databaseReloadBlockedForShutdown && !persistenceHalted && !databaseReloadRunning
                        && !ConfigHandler.purgeRunning && !backgroundPurgeRunning && isRunning()) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        break;
                    }
                    long waitMillis = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                    try {
                        rollbackPurgeGate.wait(waitMillis);
                    }
                    catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        return OperationStartResult.INTERRUPTED;
                    }
                }
                if (databaseReloadBlockedForShutdown) {
                    return OperationStartResult.INTERRUPTED;
                }
                if (persistenceHalted) {
                    return OperationStartResult.PERSISTENCE_HALTED;
                }
                if (databaseReloadRunning) {
                    return OperationStartResult.RELOAD_RUNNING;
                }
                if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                    return OperationStartResult.PURGE_RUNNING;
                }
            }
            if (!allowActiveRollbacks && (!ConfigHandler.activeRollbacks.isEmpty() || pendingRollbackPublications > 0)) {
                return OperationStartResult.ROLLBACK_RUNNING;
            }
            OperationStartResult runtimeResult = CoreProtectRuntime.active().beginLegacyReload(allowActiveRollbacks);
            if (runtimeResult != OperationStartResult.STARTED) {
                return runtimeResult;
            }
            databaseReloadRunning = true;
            databaseReloadPaused = true;
        }
        return OperationStartResult.STARTED;
    }

    public static void blockDatabaseReloadForShutdown() {
        synchronized (rollbackPurgeGate) {
            databaseReloadBlockedForShutdown = true;
            databaseReloadShutdownSignal.complete(null);
            CoreProtectRuntime.active().beginShutdown();
            rollbackPurgeGate.notifyAll();
        }
    }

    public static CompletableFuture<Void> databaseReloadShutdownSignal() {
        synchronized (rollbackPurgeGate) {
            return databaseReloadShutdownSignal.copy();
        }
    }

    public static void lockDatabaseReload() {
        databaseLifecycle.writeLock().lock();
    }

    public static boolean lockDatabaseReload(long timeoutMillis) throws InterruptedException {
        return databaseLifecycle.writeLock().tryLock(Math.max(0L, timeoutMillis), java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    public static void endDatabaseReload(boolean resumePersistence) {
        try {
            if (databaseLifecycle.isWriteLockedByCurrentThread()) {
                databaseLifecycle.writeLock().unlock();
            }
        }
        finally {
            boolean notifyConsumer = false;
            synchronized (rollbackPurgeGate) {
                if (resumePersistence && !isPersistenceHalted()) {
                    databaseReloadPaused = false;
                    if (!ConfigHandler.converterRunning) {
                        setMaintenancePaused(false);
                    }
                    notifyConsumer = true;
                }
                databaseReloadRunning = false;
                CoreProtectRuntime.active().endLegacyReload(resumePersistence);
            }
            if (notifyConsumer) {
                wakeConsumer();
            }
        }
    }

    public static void haltPersistence() {
        synchronized (rollbackPurgeGate) {
            if (persistenceHalted) {
                return;
            }
            persistenceHalted = true;
            CoreProtectRuntime.active().haltPersistence();
            rollbackPurgeGate.notifyAll();
        }
        synchronized (pauseMonitor) {
            pauseMonitor.notifyAll();
        }
        failPendingPublications(new RollbackUpdateQueue.PersistencePendingException(
                new IllegalStateException("Database persistence halted before confirming rollback persistence")));
        ConfigHandler.databaseReachable = false;
        warnPersistenceHalted(Phrase.DATABASE_PERSISTENCE_HALTED);
        warnPersistenceHalted(Phrase.DATABASE_QUEUE_LOSS);
    }

    private static void warnPersistenceHalted(Phrase phrase) {
        String message = Phrase.build(phrase);
        try {
            Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + message);
        }
        catch (RuntimeException unavailable) {
            Logger.getLogger("CoreProtect").severe(message);
        }
    }

    public static OperationStartResult claimPurge() {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (true) {
            boolean waitForReadDrain = false;
            synchronized (rollbackPurgeGate) {
                if (databaseReloadBlockedForShutdown) {
                    return OperationStartResult.INTERRUPTED;
                }
                if (isPersistenceHalted()) {
                    return OperationStartResult.PERSISTENCE_HALTED;
                }
                if (databaseReloadPaused) {
                    return OperationStartResult.RELOAD_RUNNING;
                }
                if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                    return OperationStartResult.PURGE_RUNNING;
                }
                if (ConfigHandler.activeRollbacks.isEmpty() && pendingRollbackPublications > 0 && isRunning()
                        && !ConfigHandler.pauseConsumer && !isShutdownDrainStopped()) {
                    wakeConsumer();
                    while (pendingRollbackPublications > 0 && ConfigHandler.activeRollbacks.isEmpty()
                            && !databaseReloadBlockedForShutdown && !isPersistenceHalted() && !databaseReloadPaused
                            && !ConfigHandler.purgeRunning && !backgroundPurgeRunning
                            && !ConfigHandler.pauseConsumer && !isShutdownDrainStopped() && isRunning()) {
                        long remainingNanos = deadlineNanos - System.nanoTime();
                        if (remainingNanos <= 0L) {
                            break;
                        }
                        long waitMillis = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                        try {
                            rollbackPurgeGate.wait(waitMillis);
                        }
                        catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            return OperationStartResult.INTERRUPTED;
                        }
                    }
                    if (databaseReloadBlockedForShutdown) {
                        return OperationStartResult.INTERRUPTED;
                    }
                    if (isPersistenceHalted()) {
                        return OperationStartResult.PERSISTENCE_HALTED;
                    }
                    if (databaseReloadPaused) {
                        return OperationStartResult.RELOAD_RUNNING;
                    }
                    if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                        return OperationStartResult.PURGE_RUNNING;
                    }
                }
                if (!ConfigHandler.activeRollbacks.isEmpty() || pendingRollbackPublications > 0) {
                    return OperationStartResult.ROLLBACK_RUNNING;
                }
                CoreProtectRuntime runtime = CoreProtectRuntime.active();
                OperationStartResult runtimeResult = runtime.beginLegacyPurge(false, 0L);
                if (runtimeResult == OperationStartResult.STARTED) {
                    ConfigHandler.purgeRunning = true;
                    return OperationStartResult.STARTED;
                }
                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (runtimeResult == OperationStartResult.RELOAD_RUNNING
                        && remainingMillis > 0L
                        && runtime.isLegacyPurgeBlockedOnlyByReads()) {
                    waitForReadDrain = true;
                }
                else {
                    return runtimeResult;
                }
            }
            if (waitForReadDrain) {
                long remainingMillis = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                OperationStartResult drainResult = CoreProtectRuntime.active().awaitPurgeReadDrain(remainingMillis);
                if (drainResult != OperationStartResult.STARTED) {
                    return drainResult;
                }
            }
        }
    }

    public static void releasePurge() {
        synchronized (rollbackPurgeGate) {
            ConfigHandler.purgeRunning = false;
            CoreProtectRuntime.active().endLegacyPurge(false);
        }
    }

    public static OperationStartResult claimBackgroundPurge() {
        boolean pausePersistence;
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (true) {
            boolean waitForReadDrain = false;
            synchronized (rollbackPurgeGate) {
                pausePersistence = ConfigHandler.databaseType.isClickHouse();
                OperationStartResult result = beginBackgroundPurge(pausePersistence);
                if (result == OperationStartResult.STARTED) {
                    break;
                }
                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (result == OperationStartResult.RELOAD_RUNNING
                        && remainingMillis > 0L
                        && CoreProtectRuntime.active().isLegacyPurgeBlockedOnlyByReads()) {
                    waitForReadDrain = true;
                }
                else {
                    return result;
                }
            }
            if (waitForReadDrain) {
                long remainingMillis = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                OperationStartResult drainResult = CoreProtectRuntime.active().awaitPurgeReadDrain(remainingMillis);
                if (drainResult != OperationStartResult.STARTED) {
                    return drainResult;
                }
            }
        }
        return lockBackgroundPurge(pausePersistence);
    }

    public static OperationStartResult claimBackgroundPurge(boolean pausePersistence) {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (true) {
            boolean waitForReadDrain = false;
            synchronized (rollbackPurgeGate) {
                OperationStartResult result = beginBackgroundPurge(pausePersistence);
                if (result == OperationStartResult.STARTED) {
                    break;
                }
                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
                if (result == OperationStartResult.RELOAD_RUNNING
                        && remainingMillis > 0L
                        && CoreProtectRuntime.active().isLegacyPurgeBlockedOnlyByReads()) {
                    waitForReadDrain = true;
                }
                else {
                    return result;
                }
            }
            if (waitForReadDrain) {
                long remainingMillis = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
                OperationStartResult drainResult = CoreProtectRuntime.active().awaitPurgeReadDrain(remainingMillis);
                if (drainResult != OperationStartResult.STARTED) {
                    return drainResult;
                }
            }
        }
        return lockBackgroundPurge(pausePersistence);
    }

    private static OperationStartResult beginBackgroundPurge(boolean pausePersistence) {
        if (databaseReloadBlockedForShutdown) {
            return OperationStartResult.INTERRUPTED;
        }
        if (persistenceHalted) {
            return OperationStartResult.PERSISTENCE_HALTED;
        }
        if (databaseReloadPaused) {
            return OperationStartResult.RELOAD_RUNNING;
        }
        if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
            return OperationStartResult.PURGE_RUNNING;
        }
        if (!ConfigHandler.activeRollbacks.isEmpty() || pendingRollbackPublications > 0) {
            return OperationStartResult.ROLLBACK_RUNNING;
        }
        OperationStartResult runtimeResult = CoreProtectRuntime.active().beginLegacyPurge(true, 0L);
        if (runtimeResult != OperationStartResult.STARTED) {
            return runtimeResult;
        }
        backgroundPurgeRunning = true;
        backgroundPurgePausesPersistence = pausePersistence;
        return OperationStartResult.STARTED;
    }

    private static OperationStartResult lockBackgroundPurge(boolean pausePersistence) {
        if (pausePersistence) {
            try {
                databaseLifecycle.writeLock().lockInterruptibly();
            }
            catch (InterruptedException exception) {
                synchronized (rollbackPurgeGate) {
                    backgroundPurgePausesPersistence = false;
                    backgroundPurgeRunning = false;
                    CoreProtectRuntime.active().endLegacyPurge(true);
                }
                Thread.currentThread().interrupt();
                return OperationStartResult.INTERRUPTED;
            }
            synchronized (rollbackPurgeGate) {
                if (persistenceHalted) {
                    databaseLifecycle.writeLock().unlock();
                    backgroundPurgePausesPersistence = false;
                    backgroundPurgeRunning = false;
                    CoreProtectRuntime.active().endLegacyPurge(true);
                    return OperationStartResult.PERSISTENCE_HALTED;
                }
            }
        }
        return OperationStartResult.STARTED;
    }

    public static void releaseBackgroundPurge() {
        synchronized (rollbackPurgeGate) {
            if (!backgroundPurgeRunning) {
                return;
            }
            if (backgroundPurgePausesPersistence) {
                databaseLifecycle.writeLock().unlock();
            }
            backgroundPurgePausesPersistence = false;
            backgroundPurgeRunning = false;
            CoreProtectRuntime.active().endLegacyPurge(true);
        }
    }

    public static OperationStartResult claimRollback(String user) {
        return claimRollback(user, true);
    }

    public static OperationStartResult claimRollback(String user, boolean requiresPersistence) {
        synchronized (rollbackPurgeGate) {
            LAST_CLAIMED_ROLLBACK.remove();
            if (requiresPersistence && persistenceHalted) {
                return OperationStartResult.PERSISTENCE_HALTED;
            }
            if (databaseReloadPaused) {
                return OperationStartResult.RELOAD_RUNNING;
            }
            if (ConfigHandler.purgeRunning || backgroundPurgeRunning) {
                return OperationStartResult.PURGE_RUNNING;
            }
            if (ConfigHandler.activeRollbacks.containsKey(user)) {
                return OperationStartResult.ROLLBACK_RUNNING;
            }
            CoreProtectRuntime.ClaimOutcome runtimeOutcome = CoreProtectRuntime.active().claimLegacyRollback(user, requiresPersistence);
            if (!runtimeOutcome.isStarted()) {
                return runtimeOutcome.result();
            }
            Object token = new Object();
            activeRollbackTokens.put(user, token);
            ConfigHandler.activeRollbacks.put(user, true);
            LAST_CLAIMED_ROLLBACK.set(new RollbackClaim(user, token, runtimeOutcome.claim()));
            return OperationStartResult.STARTED;
        }
    }

    public static RollbackClaim consumeRollbackClaim(String user) {
        RollbackClaim claim = LAST_CLAIMED_ROLLBACK.get();
        LAST_CLAIMED_ROLLBACK.remove();
        if (claim != null && Objects.equals(claim.user, user)) {
            return claim;
        }
        return null;
    }

    public static RollbackClaim claimRollbackHandle(String user, boolean requiresPersistence) {
        OperationStartResult result = claimRollback(user, requiresPersistence);
        if (result != OperationStartResult.STARTED) {
            LAST_CLAIMED_ROLLBACK.remove();
            return null;
        }
        return consumeRollbackClaim(user);
    }

    public static void releaseRollback(String user) {
        synchronized (rollbackPurgeGate) {
            activeRollbackTokens.remove(user);
            ConfigHandler.activeRollbacks.remove(user);
            CoreProtectRuntime.active().endLegacyRollback(user);
            wakeForPendingRollbacks();
        }
    }

    public static final class RollbackClaim {

        private final String user;
        private final Object token;
        private final CoreProtectRuntime.OperationClaim runtimeClaim;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private RollbackClaim(String user, Object token, CoreProtectRuntime.OperationClaim runtimeClaim) {
            this.user = user;
            this.token = token;
            this.runtimeClaim = runtimeClaim;
        }

        public void release() {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            synchronized (rollbackPurgeGate) {
                if (activeRollbackTokens.get(user) == token) {
                    activeRollbackTokens.remove(user);
                    ConfigHandler.activeRollbacks.remove(user);
                }
                if (runtimeClaim != null) {
                    runtimeClaim.close();
                }
                else {
                    CoreProtectRuntime.active().endLegacyRollback(user);
                }
                wakeForPendingRollbacks();
            }
        }
    }

    private static void wakeForPendingRollbacks() {
        if (pendingRollbackPublications > 0) {
            wakeConsumer();
        }
    }

    public static void registerRollbackPublications(int count) {
        if (count <= 0) {
            return;
        }
        synchronized (rollbackPurgeGate) {
            pendingRollbackPublications += count;
            CoreProtectRuntime.active().registerRollbackPublications(count);
        }
        if (ConfigHandler.databaseType == DatabaseType.CLICKHOUSE) {
            wakeConsumer();
        }
    }

    public static void completeRollbackPublications(int count) {
        if (count <= 0) {
            return;
        }
        synchronized (rollbackPurgeGate) {
            if (pendingRollbackPublications < count) {
                throw new IllegalStateException("Invalid rollback publication completion");
            }
            pendingRollbackPublications -= count;
            CoreProtectRuntime.active().completeRollbackPublications(count);
            if (pendingRollbackPublications == 0) {
                rollbackPurgeGate.notifyAll();
            }
        }
    }

    public static boolean awaitPendingRollbackPublications(long timeoutMs, BooleanSupplier abortCheck) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
        synchronized (rollbackPurgeGate) {
            if (timeoutMs > 0L) {
                wakeForPendingRollbacks();
            }
            while (pendingRollbackPublications > 0) {
                if (isPersistenceHalted() || databaseReloadPaused || ConfigHandler.pauseConsumer || isShutdownDrainStopped()
                        || !isRunning() || (abortCheck != null && abortCheck.getAsBoolean())) {
                    return pendingRollbackPublications == 0;
                }
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    return false;
                }
                long waitMillis = Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                try {
                    rollbackPurgeGate.wait(waitMillis);
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    public static boolean isShutdownDrainStopped() {
        return databaseReloadBlockedForShutdown && !ConfigHandler.shutdownDrainRunning;
    }

    private static int rotateConsumer() {
        synchronized (consumer_id) {
            int processId = currentConsumer;
            currentConsumer = 1 - processId;
            return processId;
        }
    }

    private static boolean pauseConsumer(int process_id) throws InterruptedException {
        try {
            while (Consumer.consumer_id.get(process_id)[1] > 0 || Consumer.isPaused
                    || ((ConfigHandler.serverRunning || ConfigHandler.converterRunning || ConfigHandler.migrationRunning) && (ConfigHandler.pauseConsumer || ConfigHandler.purgeRunning))) {
                if (persistenceHalted || isShutdownDrainStopped()) {
                    return false;
                }
                pausedSuccess = true;
                Thread.sleep(100);
            }
            return !persistenceHalted && !isShutdownDrainStopped();
        }
        finally {
            pausedSuccess = false;
        }
    }

    private static boolean lockConsumerDatabase(Lock lock) throws InterruptedException {
        while (!persistenceHalted && !isShutdownDrainStopped()) {
            if (lock.tryLock(100L, TimeUnit.MILLISECONDS)) {
                return true;
            }
        }
        return false;
    }

    static void processConsumerBatch(int processId, boolean lastRun) throws InterruptedException {
        processConsumerBatchWithDeferredUntil(processId, lastRun);
    }

    private static long processConsumerBatchWithDeferredUntil(int processId, boolean lastRun) throws InterruptedException {
        Lock databaseLock = databaseLifecycle.readLock();
        if (!lockConsumerDatabase(databaseLock)) {
            return -1L;
        }
        long deferredReadyAtMillis = -1L;
        try {
            if (databaseReloadPaused || isPaused || persistenceHalted || isShutdownDrainStopped()) {
                return -1L;
            }
            deferredReadyAtMillis = Process.processConsumerWithDeferredUntil(processId, lastRun);
            if (!databaseReloadPaused && !isPaused && !isPersistenceHalted() && !isShutdownDrainStopped()) {
                flushRollbackUpdatesOnce();
            }
        }
        finally {
            if (databaseLock != null) {
                databaseLock.unlock();
            }
        }
        return deferredReadyAtMillis;
    }

    public static int flushRollbackUpdatesOnce() {
        return flushRollbackUpdatesOnce(ROLLBACK_UPDATE_BATCH_SIZE, 0L);
    }

    public static int flushRollbackUpdatesOnce(int maxBatchSize, long shutdownDeadlineMillis) {
        if (maxBatchSize <= 0 || isPersistenceHalted() || isShutdownDrainStopped() || databaseReloadPaused || isPaused) {
            return 0;
        }
        ConsumerBatch<RollbackUpdateEntry> batch = rollbackUpdateBatch;
        if (batch == null) {
            return 0;
        }
        return batch.flush(new ArrayList<RollbackUpdateEntry>(), maxBatchSize, shutdownDeadlineMillis, () -> isPersistenceHalted() || isShutdownDrainStopped());
    }

    private static ConsumerBatch<RollbackUpdateEntry> createRollbackUpdateBatch(RollbackUpdateQueue queue) {
        return new ConsumerBatch<>(
                queue,
                () -> ConfigHandler.databaseType,
                entries -> processRollbackUpdateEntries(queue, entries),
                (entry, failure) -> rejectRollbackUpdateEntry(queue, entry, failure),
                Consumer::reportRollbackUpdateFailure,
                failure -> !(failure instanceof CommitBusyExhaustedException)
                        && ConfigHandler.databaseType != null
                        && ConfigHandler.databaseType.isSQLite()
                        && Process.isSqliteBusy(failure),
                Database::isLockOwnershipFailure,
                DuckDBRecovery::request,
                DuckDBRecovery::isPending,
                Consumer::isPersistenceHalted,
                Thread::sleep);
    }

    private static void processRollbackUpdateEntries(RollbackUpdateQueue queue, List<RollbackUpdateEntry> entries) throws Exception {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        if (Database.isRelationalLockLost() || Database.isClickHouseLockLost()) {
            haltPersistence();
            throw new SQLException("Database lock ownership lost");
        }
        boolean pauseClaimed = false;
        Connection connection = null;
        Statement statement = null;
        ConsumerWriteBatch writeBatch = null;
        boolean committed = false;
        boolean handledAmbiguous = false;
        try {
            connection = Database.getConnection(false, 500);
            if (connection == null) {
                throw new SQLException("Database connection is unavailable");
            }
            pauseClaimed = tryClaimConsumerPause();
            if (!pauseClaimed) {
                throw new TransientPauseException();
            }
            statement = connection.createStatement();
            Process.maybeCheckpointSqliteWal(statement, !ConfigHandler.serverRunning && !ConfigHandler.converterRunning);
            writeBatch = Database.openConsumerWriteBatch(connection);
            writeBatch.begin();
            writeBatch.setRollbackBatching(true);
            int prefetchedUntil = 0;
            for (int index = 0; index < entries.size(); index++) {
                RollbackUpdateEntry entry = entries.get(index);
                if (entry == null || entry.rowIds().isEmpty()) {
                    continue;
                }
                if (writeBatch instanceof ClickHouseConsumerWriteBatch && index >= prefetchedUntil) {
                    prefetchedUntil = prefetchRollbackUpdates((ClickHouseConsumerWriteBatch) writeBatch, entries, index);
                }
                try {
                    int target = resolveRollbackTarget(entry.table());
                    writeBatch.updateRolledBack(target, entry.rolledBack(), entry.rowIds());
                }
                catch (Exception e) {
                    if (writeBatch.getDeferredFlushFailure() != null) {
                        throw e;
                    }
                    throw new EventPreparationException(entry, e);
                }
            }
            boolean batchCommitted = writeBatch.commit();
            if (batchCommitted) {
                recordCommit();
                committed = true;
                completeRollbackUpdateEntries(queue, entries);
                if (!hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                    DuckDBRecovery.markHealthy();
                }
                return;
            }
            Throwable failure = writeBatch.getCommitFailure();
            if (Database.isLockOwnershipFailure(failure)) {
                haltPersistence();
            }
            if (failure == null) {
                failure = new SQLException("Rollback update transaction commit failed");
            }
            if (writeBatch.wasCommitAttempted() && !writeBatch.wasCommitDefinitelyRejected()) {
                handledAmbiguous = true;
                for (RollbackUpdateEntry entry : new ArrayList<>(entries)) {
                    rejectRollbackUpdateEntry(queue, entry, failure);
                }
                entries.clear();
                reportRollbackUpdateFailure(failure);
                return;
            }
            if (writeBatch.wasCommitAttempted()
                    && ConfigHandler.databaseType != null
                    && ConfigHandler.databaseType.isSQLite()
                    && Process.isSqliteBusy(failure)) {
                throw new CommitBusyExhaustedException(failure);
            }
            if (failure instanceof Exception) {
                throw (Exception) failure;
            }
            throw new SQLException("Rollback update transaction commit failed", failure);
        }
        catch (Exception e) {
            if (!committed && !handledAmbiguous && writeBatch != null && transacting) {
                writeBatch.rollback();
            }
            if (Database.isLockOwnershipFailure(e)) {
                haltPersistence();
            }
            throw e;
        }
        finally {
            if (statement != null) {
                try {
                    statement.close();
                }
                catch (Exception e) {
                    Database.reportDatabaseFailure(e);
                }
            }
            if (writeBatch != null) {
                try {
                    writeBatch.close();
                }
                catch (Exception e) {
                    Database.reportDatabaseFailure(e);
                }
            }
            if (connection != null) {
                try {
                    connection.close();
                }
                catch (Exception e) {
                    Database.reportDatabaseFailure(e);
                }
            }
            if (pauseClaimed) {
                releaseOperationPause();
            }
        }
    }

    private static void completeRollbackUpdateEntries(RollbackUpdateQueue queue, List<RollbackUpdateEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        if (queue instanceof InMemoryRollbackUpdateQueue) {
            List<RollbackUpdateEntry> toComplete = ((InMemoryRollbackUpdateQueue) queue).markCompleted(entries);
            releaseTypedRollbackEntries(entries);
            for (RollbackUpdateEntry entry : toComplete) {
                entry.complete();
            }
            return;
        }
        releaseTypedRollbackEntries(entries);
        if (queue != null) {
            queue.complete(entries);
        }
    }

    private static void rejectRollbackUpdateEntry(RollbackUpdateQueue queue, RollbackUpdateEntry entry, Throwable failure) {
        if (entry == null) {
            return;
        }
        Throwable effectiveFailure = InMemoryRollbackUpdateQueue.failureOrDefault(failure);
        if (queue instanceof InMemoryRollbackUpdateQueue) {
            boolean shouldFail = ((InMemoryRollbackUpdateQueue) queue).markRejected(entry);
            releaseTypedRollbackEntry(entry);
            if (shouldFail) {
                entry.completeExceptionally(effectiveFailure);
            }
            return;
        }
        releaseTypedRollbackEntry(entry);
        if (queue != null) {
            queue.reject(entry, effectiveFailure);
        }
    }

    private static void reportRollbackUpdateFailure(Throwable failure) {
        if (failure != null && !(failure instanceof TransientPauseException)) {
            Database.reportDatabaseFailure(failure);
        }
    }

    private static int prefetchRollbackUpdates(ClickHouseConsumerWriteBatch batch, List<RollbackUpdateEntry> entries, int first) throws SQLException {
        Map<Integer, Set<Long>> targets = new HashMap<>();
        int remaining = ClickHouseConsumerWriteBatch.ROLLBACK_PREFETCH_ROWS;
        int index = first;
        for (; index < entries.size() && remaining > 0; index++) {
            RollbackUpdateEntry entry = entries.get(index);
            if (entry == null || entry.rowIds().isEmpty()) {
                continue;
            }
            if (entry.rowIds().size() > remaining) {
                break;
            }
            int target;
            try {
                target = resolveRollbackTarget(entry.table());
            }
            catch (IllegalArgumentException invalidEntry) {
                break;
            }
            targets.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).addAll(entry.rowIds());
            remaining -= entry.rowIds().size();
        }
        batch.prefetchRollbackTargets(targets);
        return Math.max(first + 1, index);
    }

    public static int resolveRollbackTarget(int table) {
        switch (table) {
            case RollbackUpdateTargets.BLOCK:
            case RollbackUpdateTargets.CONTAINER:
            case RollbackUpdateTargets.INVENTORY_ITEM:
            case RollbackUpdateTargets.INVENTORY_CONTAINER:
            case RollbackUpdateTargets.BLOCK_INVENTORY:
            case RollbackUpdateTargets.ENTITY_CONTAINER:
            case RollbackUpdateTargets.SIGN:
                return table;
            case Process.ROLLBACK_UPDATE:
                return RollbackUpdateTargets.BLOCK;
            case Process.CONTAINER_ROLLBACK_UPDATE:
                return RollbackUpdateTargets.CONTAINER;
            case Process.INVENTORY_ROLLBACK_UPDATE:
                return RollbackUpdateTargets.INVENTORY_ITEM;
            case Process.INVENTORY_CONTAINER_ROLLBACK_UPDATE:
                return RollbackUpdateTargets.INVENTORY_CONTAINER;
            case Process.BLOCK_INVENTORY_ROLLBACK_UPDATE:
                return RollbackUpdateTargets.BLOCK_INVENTORY;
            case Process.ENTITY_CONTAINER_ROLLBACK_UPDATE:
                return RollbackUpdateTargets.ENTITY_CONTAINER;
            case Process.SIGN_ROLLBACK_UPDATE:
                return RollbackUpdateTargets.SIGN;
            default:
                throw new IllegalArgumentException("Unsupported rollback update target: " + table);
        }
    }

    @Override
    public void run() {
        boolean lastRun = false;
        boolean[] drained = { true, true };
        boolean[] stalled = { false, false };
        long deferredReadyAtMillis = -1L;

        synchronized (rollbackQueueAdmissionLock) {
            if (!isPersistenceHalted() && !isShutdownDrainStopped()) {
                consumerStopped = false;
            }
        }

        try {
            while (!isShutdownDrainStopped()
                    && (ConfigHandler.serverRunning || ConfigHandler.converterRunning || !lastRun || hasPendingConsumerData())) {
                if (!ConfigHandler.serverRunning && !ConfigHandler.converterRunning) {
                    lastRun = true;
                }
                if (lastRun
                        && databaseReloadBlockedForShutdown
                        && !isDatabaseReloadRunning()
                        && (databaseReloadPaused || CoreProtectRuntime.active().isLegacyReloadBlocked())) {
                    haltPersistence();
                    break;
                }
                if (persistenceHalted) {
                    if (lastRun) {
                        break;
                    }
                    if (databaseReloadBlockedForShutdown) {
                        LockSupport.parkNanos(100_000_000L);
                    }
                    else {
                        errorDelay();
                    }
                    continue;
                }
                try {
                    if (DuckDBRecovery.isPending()) {
                        DuckDBRecovery.recoverIfRequested();
                        if (DuckDBRecovery.isPending()) {
                            Thread.sleep(500L);
                            continue;
                        }
                    }
                    long wakeSequence = consumerWakeSequence;
                    int process_id = ConfigHandler.databaseType == DatabaseType.CLICKHOUSE ? -1 : rotateConsumer();
                    boolean hasBacklog = lastRun || !drained[0] || !drained[1] || hasConsumerBacklog();
                    long delayMillis = consumerDelay(hasBacklog, stalled[0] || stalled[1]);
                    if (hasBacklog && deferredReadyAtMillis > 0L) {
                        long remainingMillis = deferredReadyAtMillis - System.currentTimeMillis();
                        long boundedDeferredDelay = remainingMillis <= 0L ? 0L : Math.min(delayMillis, remainingMillis + 5L);
                        delayMillis = Math.min(delayMillis, boundedDeferredDelay);
                    }
                    if (delayMillis > 0L) {
                        synchronized (consumerDelayMonitor) {
                            if (wakeSequence == consumerWakeSequence && !isShutdownDrainStopped() && !DuckDBRecovery.isPending()
                                    && (lastRun || ConfigHandler.serverRunning || ConfigHandler.converterRunning)) {
                                consumerDelayMonitor.wait(delayMillis);
                            }
                        }
                    }
                    if (process_id < 0) {
                        process_id = rotateConsumer();
                    }
                    if (!pauseConsumer(process_id)) {
                        continue;
                    }
                    int beforeSize = getConsumerSize(process_id);
                    int beforeRollbackSize = rollbackUpdateQueue.size();
                    long batchDeferredReadyAtMillis = -1L;
                    try {
                        batchDeferredReadyAtMillis = processConsumerBatchWithDeferredUntil(process_id, lastRun);
                    }
                    finally {
                        int afterSize = getConsumerSize(process_id);
                        int afterRollbackSize = rollbackUpdateQueue.size();
                        drained[process_id] = afterSize == 0 && afterRollbackSize == 0;
                        boolean deferredOnly = batchDeferredReadyAtMillis > 0L;
                        boolean batchMadeProgress = beforeSize > 0 && afterSize < beforeSize && !deferredOnly;
                        boolean rollbackMadeProgress = beforeRollbackSize > 0 && afterRollbackSize < beforeRollbackSize;
                        boolean madeProgress = batchMadeProgress || rollbackMadeProgress;
                        if (madeProgress) {
                            stalled[0] = false;
                            stalled[1] = false;
                            deferredReadyAtMillis = -1L;
                        }
                        else {
                            stalled[process_id] = (beforeSize > 0 && (afterSize >= beforeSize || deferredOnly))
                                    || (beforeRollbackSize > 0 && afterRollbackSize >= beforeRollbackSize);
                            deferredReadyAtMillis = deferredOnly ? batchDeferredReadyAtMillis : -1L;
                        }
                    }
                }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                    if (ConfigHandler.serverRunning || ConfigHandler.converterRunning) {
                        errorDelay();
                    }
                }
            }
        }
        finally {
            List<RollbackUpdateEntry> toFail = Collections.emptyList();
            synchronized (rollbackQueueAdmissionLock) {
                consumerStopped = true;
                InMemoryRollbackUpdateQueue queue = rollbackUpdateQueue;
                if ((queue != null && (queue.size() > 0 || queue.hasOutstandingUpdates()))
                        || !registeredTypedRollbackEntries.isEmpty()) {
                    toFail = drainPendingPublicationsLocked();
                }
            }
            if (!toFail.isEmpty()) {
                Throwable failure = new RollbackUpdateQueue.PersistencePendingException(
                        new IllegalStateException("CoreProtect stopped before confirming rollback persistence"));
                for (RollbackUpdateEntry entry : toFail) {
                    entry.completeExceptionally(failure);
                }
            }
        }
    }

    private static final class TransientPauseException extends SQLTransientException {

        private static final long serialVersionUID = 1L;

        private TransientPauseException() {
            super("Consumer paused while flushing rollback updates");
        }
    }

    private static final class CommitBusyExhaustedException extends SQLException {

        private static final long serialVersionUID = 1L;

        private CommitBusyExhaustedException(Throwable cause) {
            super("SQLite busy retry budget exhausted at commit", cause);
        }
    }

    private static final class IdentityKey {

        private final Object[] array;
        private final int hashCode;

        private IdentityKey(Object[] array) {
            this.array = array;
            this.hashCode = System.identityHashCode(array);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof IdentityKey)) {
                return false;
            }
            return this.array == ((IdentityKey) other).array;
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    @Override
    public void uncaughtException(Thread thread, Throwable e) {
        haltPersistence();
        ErrorReporter.report(e);
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin != null) {
            Scheduler.runTask(plugin, () -> Bukkit.getPluginManager().disablePlugin(plugin));
        }
    }

    public static void startConsumer() {
        if (!isRunning()) {
            synchronized (rollbackQueueAdmissionLock) {
                consumerStopped = false;
            }
            consumerThread = new Thread(new Consumer());
            consumerThread.setUncaughtExceptionHandler(new Consumer());
            consumerThread.start();
        }
    }
}
