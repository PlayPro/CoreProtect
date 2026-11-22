package net.coreprotect.consumer.process;

import java.sql.Connection;
import java.sql.DataTruncation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLNonTransientException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.bukkit.Location;
import org.bukkit.Material;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Queue;
import net.coreprotect.consumer.QueuePayload;
import net.coreprotect.database.ConsumerEntitySpawnUpdates;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.database.logger.EntityInteractionLogger;
import net.coreprotect.database.rollback.EntitySpawnRollbackHandler;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntityContainerTransaction;
import net.coreprotect.model.entity.EntityInteraction;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnIdentity;
import net.coreprotect.model.rollback.RollbackUpdateTargets;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.HopperTransactionUtils;
import net.coreprotect.utility.StringUtils;

public class Process {

    public static final int BLOCK_BREAK = 0;
    public static final int BLOCK_PLACE = 1;
    public static final int SIGN_TEXT = 2;
    public static final int CONTAINER_BREAK = 3;
    public static final int PLAYER_INTERACTION = 4;
    public static final int CONTAINER_TRANSACTION = 5;
    public static final int STRUCTURE_GROWTH = 6;
    public static final int ROLLBACK_UPDATE = 7;
    public static final int CONTAINER_ROLLBACK_UPDATE = 8;
    public static final int WORLD_INSERT = 9;
    public static final int SIGN_UPDATE = 10;
    public static final int SKULL_UPDATE = 11;
    public static final int PLAYER_CHAT = 12;
    public static final int PLAYER_COMMAND = 13;
    public static final int PLAYER_LOGIN = 14;
    public static final int PLAYER_LOGOUT = 15;
    public static final int ENTITY_KILL = 16;
    public static final int ENTITY_SPAWN = 17;
    public static final int NATURAL_BLOCK_BREAK = 20;
    public static final int MATERIAL_INSERT = 21;
    public static final int ART_INSERT = 22;
    public static final int ENTITY_INSERT = 23;
    public static final int PLAYER_KILL = 24;
    public static final int BLOCKDATA_INSERT = 25;
    public static final int ITEM_TRANSACTION = 26;
    public static final int INVENTORY_ROLLBACK_UPDATE = 27;
    public static final int INVENTORY_CONTAINER_ROLLBACK_UPDATE = 28;
    public static final int BLOCK_INVENTORY_ROLLBACK_UPDATE = 29;
    public static final int ENTITY_SPAWN_LOG = 30;
    public static final int ENTITY_SPAWN_UPDATE = 31;
    public static final int ENTITY_CONTAINER_TRANSACTION = 32;
    public static final int ENTITY_CONTAINER_ROLLBACK_UPDATE = 33;
    public static final int ENTITY_CONTAINER_TRANSITION_UPDATE = 34;
    public static final int ENTITY_INTERACTION = 35;
    public static final int SIGN_ROLLBACK_UPDATE = 36;

    public static int lastLockUpdate = 0;
    private static volatile int currentConsumerSize = 0;
    private static final int MAX_EVENT_FAILURES = 3;
    private static final int MAX_TRANSACTION_FAILURES = 3;
    private static final int DUCKDB_ENTITY_BATCH_SIZE = 1000;
    private static final int DEFAULT_LOCK_UPDATE_INTERVAL_SECONDS = 15;
    private static final int CLICKHOUSE_LOCK_UPDATE_INTERVAL_SECONDS = 5;
    private static final int CLICKHOUSE_ACCESS_DENIED = 497;
    private static final int SQLITE_ERROR_BUSY = 5;
    private static final int SQLITE_ERROR_LOCKED = 6;
    private static final Object SQLITE_CHECKPOINT_LOCK = new Object();
    private static volatile long lastSqliteCheckpointNanos = 0L;
    private static volatile boolean sqliteCheckpointTimerInitialized = false;
    private static final Map<Object[], Integer> eventFailures = new IdentityHashMap<>();
    private static final Map<Object[], Integer> transactionFailures = new IdentityHashMap<>();

    private enum TransactionOutcome {
        COMMITTED,
        RETRY,
        RETAINED,
        DISCARDED
    }

    public static int getCurrentConsumerSize() {
        return currentConsumerSize;
    }

    protected static void resetPreparationFailures() {
        eventFailures.clear();
        transactionFailures.clear();
    }

    public static void resetSqliteCheckpointTimer() {
        synchronized (SQLITE_CHECKPOINT_LOCK) {
            sqliteCheckpointTimerInitialized = false;
            lastSqliteCheckpointNanos = 0L;
        }
    }

    public static void maybeCheckpointSqliteWal(Statement statement, boolean lastRun) {
        maybeCheckpointSqliteWal(statement, lastRun, System.nanoTime());
    }

    public static void maybeCheckpointSqliteWal(Statement statement, boolean lastRun, long nowNanos) {
        if (lastRun || statement == null || ConfigHandler.databaseType == null || !ConfigHandler.databaseType.isSQLite()) {
            return;
        }
        Config global = Config.getGlobal();
        if (global == null || global.DISABLE_WAL) {
            return;
        }
        int intervalSeconds = ConfigHandler.sqliteCheckpointIntervalSeconds;
        if (intervalSeconds <= 0) {
            return;
        }
        long intervalNanos = TimeUnit.SECONDS.toNanos(intervalSeconds);
        synchronized (SQLITE_CHECKPOINT_LOCK) {
            if (sqliteCheckpointTimerInitialized && (nowNanos - lastSqliteCheckpointNanos) < intervalNanos) {
                return;
            }
            lastSqliteCheckpointNanos = nowNanos;
            sqliteCheckpointTimerInitialized = true;
        }

        int previousBusyTimeout = 0;
        boolean busyTimeoutZeroed = false;
        try {
            try (ResultSet resultSet = statement.executeQuery("PRAGMA busy_timeout")) {
                if (resultSet != null && resultSet.next()) {
                    previousBusyTimeout = Math.max(0, resultSet.getInt(1));
                }
            }
            if (previousBusyTimeout > 0) {
                statement.executeUpdate("PRAGMA busy_timeout = 0");
                busyTimeoutZeroed = true;
            }
            Database.performCheckpoint(statement, ConfigHandler.databaseType);
        }
        catch (SQLException e) {
            if (!isSqliteBusy(e)) {
                ErrorReporter.report(e);
            }
        }
        finally {
            if (busyTimeoutZeroed) {
                try {
                    statement.executeUpdate("PRAGMA busy_timeout = " + previousBusyTimeout);
                }
                catch (SQLException restoreException) {
                    if (!isSqliteBusy(restoreException)) {
                        ErrorReporter.report(restoreException);
                    }
                }
            }
        }
    }

    private static boolean isSqliteBusy(Throwable failure) {
        Set<Throwable> visited = new HashSet<>();
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        if (failure != null) {
            pending.add(failure);
        }
        while (!pending.isEmpty()) {
            Throwable current = pending.removeLast();
            if (!visited.add(current)) {
                continue;
            }
            if (current instanceof SQLException) {
                SQLException sqlException = (SQLException) current;
                int primaryCode = sqlException.getErrorCode() & 0xff;
                if (primaryCode == SQLITE_ERROR_BUSY || primaryCode == SQLITE_ERROR_LOCKED) {
                    return true;
                }
                String message = sqlException.getMessage();
                if (message != null) {
                    String lower = message.toLowerCase(Locale.ROOT);
                    if (lower.contains("sqlite_busy") || lower.contains("sqlite_locked")
                            || lower.contains("database is locked") || lower.contains("database is busy")) {
                        return true;
                    }
                }
                SQLException next = sqlException.getNextException();
                if (next != null) {
                    pending.add(next);
                }
            }
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
        }
        return false;
    }

    public static int consumerDelay(boolean backlog) {
        return consumerDelay(backlog, false);
    }

    public static int consumerDelay(boolean backlog, boolean stalled) {
        if (backlog) {
            return stalled ? 500 : 0;
        }
        DatabaseType databaseType = ConfigHandler.databaseType;
        if (databaseType == null) {
            return 500;
        }
        Config global = Config.getGlobal();
        if (databaseType.isClickHouse()) {
            int delay = global != null ? global.CLICKHOUSE_CONSUMER_DELAY : 2500;
            return Math.min(5000, Math.max(250, delay));
        }
        if (databaseType.isDuckDB()) {
            int delay = global != null ? global.DUCKDB_CONSUMER_DELAY : 2500;
            return Math.min(5000, Math.max(500, delay));
        }
        return 500;
    }

    public static boolean isRollbackPublication(int action, Object object) {
        if (action == ROLLBACK_UPDATE || action == SIGN_ROLLBACK_UPDATE || action == CONTAINER_ROLLBACK_UPDATE || action == INVENTORY_ROLLBACK_UPDATE || action == INVENTORY_CONTAINER_ROLLBACK_UPDATE || action == BLOCK_INVENTORY_ROLLBACK_UPDATE || action == ENTITY_CONTAINER_ROLLBACK_UPDATE || action == ENTITY_CONTAINER_TRANSITION_UPDATE) {
            return true;
        }
        if (action != ENTITY_SPAWN_UPDATE || !(object instanceof EntitySpawnData)) {
            return false;
        }

        EntitySpawnData.Operation operation = ((EntitySpawnData) object).getOperation();
        return operation == EntitySpawnData.Operation.ROLLBACK || operation == EntitySpawnData.Operation.RESTORE || operation == EntitySpawnData.Operation.KILL_ROLLBACK || operation == EntitySpawnData.Operation.KILL_RESTORE || operation == EntitySpawnData.Operation.COMPOSITE_ROLLBACK || operation == EntitySpawnData.Operation.COMPOSITE_RESTORE || operation == EntitySpawnData.Operation.CLAIM_RELEASE;
    }

    private static boolean shouldSkipDatabaseLockUpdate() {
        if (ConfigHandler.databaseType == null) {
            return false;
        }
        if (!ConfigHandler.databaseType.isClickHouse()) {
            return Database.hasActiveRelationalLock();
        }
        Config global = Config.getGlobal();
        return (global != null && !global.DATABASE_LOCK) || Database.isMigrationLeaseActive();
    }

    private static int lockUpdateIntervalSeconds() {
        return ConfigHandler.databaseType != null && ConfigHandler.databaseType.isClickHouse()
                ? CLICKHOUSE_LOCK_UPDATE_INTERVAL_SECONDS
                : DEFAULT_LOCK_UPDATE_INTERVAL_SECONDS;
    }

    private static boolean isLockUpdateDue(boolean lastRun) {
        if (shouldSkipDatabaseLockUpdate()) {
            return false;
        }
        if (lastRun) {
            return true;
        }
        int unixTimestamp = (int) (System.currentTimeMillis() / 1000L);
        return unixTimestamp - lastLockUpdate >= lockUpdateIntervalSeconds();
    }

    protected static void updateLockTable(ConsumerWriteBatch batch, int locked) {
        if (shouldSkipDatabaseLockUpdate()) {
            return;
        }
        try {
            int unixTimestamp = (int) (System.currentTimeMillis() / 1000L);
            int timeSinceLastUpdate = unixTimestamp - lastLockUpdate;
            if (timeSinceLastUpdate >= lockUpdateIntervalSeconds() || locked == 0) {
                batch.updateDatabaseLock(locked, unixTimestamp);
                lastLockUpdate = unixTimestamp;
            }
        }
        catch (Exception e) {
            Database.handleWriteFailure(e);
        }
    }

    public static void processConsumer(int processId, boolean lastRun) {
        List<PendingEntitySpawnLog> pendingEntitySpawnLogs = new ArrayList<>();
        Map<UUID, EntitySpawnIdentity> entitySpawnIdentities = new LinkedHashMap<>();
        Map<UUID, Location> pendingEntityIdentityConfirmations = new LinkedHashMap<>();
        Set<UUID> invalidatedEntityIdentityConfirmations = new HashSet<>();
        Set<UUID> promotedEntityIdentities = new HashSet<>();
        List<PendingEntityContainerTransaction> pendingEntityContainerTransactions = new ArrayList<>();
        List<PendingEntityInteraction> pendingEntityInteractions = new ArrayList<>();
        List<EntityContainerRollbackRetry> pendingEntityContainerRollbacks = new ArrayList<>();
        ConsumerEntitySpawnUpdates entitySpawnUpdates = null;
        ArrayList<Object[]> consumerData = null;
        Map<Integer, String[]> users = null;
        Map<Integer, Object> consumerObject = null;
        ConsumerWriteBatch writeBatch = null;
        Connection connection = null;
        Statement statement = null;
        boolean pauseClaimed = false;
        boolean processingStarted = false;
        Object[] preparingEvent = null;
        boolean consumerDataCleared = false;
        boolean batchedDuckDBEntityEvent = false;
        int previousLockUpdate = lastLockUpdate;
        boolean lockUpdatePending = false;
        int processedThrough = 0;
        if (Database.isRelationalLockLost() || Database.isClickHouseLockLost()) {
            Consumer.haltPersistence();
            return;
        }
        consumerData = Consumer.consumer.get(processId);
        if (consumerData != null && consumerData.isEmpty() && ConfigHandler.databaseType.isDuckDB()
                && ConfigHandler.databaseReachable && !isLockUpdateDue(lastRun)) {
            currentConsumerSize = 0;
            Consumer.consumer_id.put(processId, new Integer[] { 0, 0 });
            if (!Consumer.hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                DuckDBRecovery.markHealthy();
            }
            return;
        }
        try {
            connection = Database.getConnection(false, 500);
            if (connection == null) {
                deferUnavailableColumnarDatabase(processId);
                return;
            }
            pauseClaimed = Consumer.tryClaimConsumerPause();
            if (!pauseClaimed) {
                return;
            }

            statement = connection.createStatement();
            maybeCheckpointSqliteWal(statement, lastRun);

            users = Consumer.consumerUsers.get(processId);
            consumerObject = Consumer.consumerObjects.get(processId);
            int consumerDataSize = consumerData.size();
            currentConsumerSize = consumerDataSize;

            if (currentConsumerSize == 0) { // No data, skip processing
                boolean shouldUpdateIdleLock = ConfigHandler.databaseType == null
                        || (!shouldSkipDatabaseLockUpdate()
                                && (!ConfigHandler.databaseType.isColumnar() || isLockUpdateDue(lastRun)));
                if (shouldUpdateIdleLock) {
                    writeBatch = Database.openConsumerWriteBatch(connection);
                    if (!beginConsumerTransaction(writeBatch)) {
                        deferConsumerRetry();
                        return;
                    }
                    previousLockUpdate = lastLockUpdate;
                    updateLockTable(writeBatch, (lastRun ? 0 : 1));
                    lockUpdatePending = lastLockUpdate != previousLockUpdate;
                    if (commit(writeBatch) != TransactionOutcome.COMMITTED) {
                        deferConsumerRetry();
                        return;
                    }
                    lockUpdatePending = false;
                }
                Consumer.consumer_id.put(processId, new Integer[] { 0, 0 });
                if (!Consumer.hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                    DuckDBRecovery.markHealthy();
                }
                return;
            }

            ConsumerWriteBatch batch = Database.openConsumerWriteBatch(connection);
            writeBatch = batch;

            boolean coalesceDuckDBPreflight = ConfigHandler.databaseType.isDuckDB();
            if (!coalesceDuckDBPreflight && !beginConsumerTransaction(writeBatch)) {
                deferConsumerRetry();
                return;
            }

            boolean hasUserPreflight = false;
            boolean hasEntitySpawnUpdates = false;
            boolean hasEntitySpawnLogs = false;
            boolean hasEntityContainerTransactions = false;
            boolean hasEntityInteractions = false;
            List<EntitySpawnData> entitySpawnUpdateData = new ArrayList<>();
            List<Integer> entitySpawnUpdateIndexes = new ArrayList<>();
            Set<UUID> entityIdentityUuids = new HashSet<>();
            Set<Integer> entityIdentityRowIds = new HashSet<>();
            for (int index = 0; index < consumerDataSize; index++) {
                Object[] data = consumerData.get(index);
                if (data == null) {
                    continue;
                }
                preparingEvent = data;
                if (coalesceDuckDBPreflight) {
                    hasUserPreflight |= needsUserPreflight(data, users);
                }
                else {
                    preflightUser(writeBatch, data, users);
                    if (ConfigHandler.databaseType.isClickHouse() && writeBatch.shouldCommit()) {
                        if (commit(writeBatch) != TransactionOutcome.COMMITTED) {
                            failConsumerBatch(consumerData, users, consumerObject, 0, 0);
                            return;
                        }
                        if (!beginConsumerTransaction(writeBatch)) {
                            deferConsumerRetry();
                            return;
                        }
                    }
                }
                int action = (int) data[1];
                hasEntitySpawnUpdates |= action == Process.ENTITY_SPAWN_UPDATE || action == Process.ENTITY_CONTAINER_TRANSITION_UPDATE;
                hasEntitySpawnLogs |= action == Process.ENTITY_SPAWN_LOG;
                hasEntityContainerTransactions |= action == Process.ENTITY_CONTAINER_TRANSACTION;
                hasEntityInteractions |= action == Process.ENTITY_INTERACTION;

                if (action == Process.ENTITY_CONTAINER_TRANSACTION) {
                    Object object = QueuePayload.primary(consumerObject.get((int) data[0]));
                    if (object instanceof EntityContainerTransaction) {
                        entityIdentityUuids.add(((EntityContainerTransaction) object).getEntityUuid());
                    }
                }
                else if (action == Process.ENTITY_INTERACTION) {
                    Object object = QueuePayload.primary(consumerObject.get((int) data[0]));
                    if (object instanceof EntityInteraction) {
                        entityIdentityUuids.add(((EntityInteraction) object).getEntityUuid());
                    }
                }
                else if (action == Process.ENTITY_SPAWN_LOG) {
                    Object object = QueuePayload.primary(consumerObject.get((int) data[0]));
                    if (object instanceof EntitySpawnData) {
                        UUID uuid = ((EntitySpawnData) object).getUuid();
                        if (uuid != null) {
                            entityIdentityUuids.add(uuid);
                        }
                    }
                }
                else if (action == Process.ENTITY_SPAWN_UPDATE || action == Process.ENTITY_CONTAINER_TRANSITION_UPDATE) {
                    Object object = QueuePayload.primary(consumerObject.get((int) data[0]));
                    EntitySpawnData spawnData = getEntitySpawnUpdate(object);
                    if (spawnData == null) {
                        continue;
                    }
                    entitySpawnUpdateData.add(spawnData);
                    entitySpawnUpdateIndexes.add(index);
                    if (spawnData.getPreviousUuid() != null) {
                        entityIdentityUuids.add(spawnData.getPreviousUuid());
                    }
                    if (spawnData.getTrackingRowId() > 0 && spawnData.getUuid() != null) {
                        entityIdentityRowIds.add(spawnData.getTrackingRowId());
                    }
                }
            }
            preparingEvent = null;

            if (!coalesceDuckDBPreflight || hasUserPreflight) {
                if (coalesceDuckDBPreflight) {
                    if (!beginConsumerTransaction(writeBatch)) {
                        deferConsumerRetry();
                        return;
                    }
                    for (int index = 0; index < consumerDataSize; index++) {
                        Object[] data = consumerData.get(index);
                        if (data == null) {
                            continue;
                        }
                        preparingEvent = data;
                        preflightUser(writeBatch, data, users);
                    }
                    preparingEvent = null;
                }
                previousLockUpdate = lastLockUpdate;
                updateLockTable(writeBatch, (lastRun ? 0 : 1));
                lockUpdatePending = lastLockUpdate != previousLockUpdate;
                if (commit(writeBatch) != TransactionOutcome.COMMITTED) {
                    failConsumerBatch(consumerData, users, consumerObject, 0, 0);
                    return;
                }
                lockUpdatePending = false;
            }
            if (hasEntityContainerTransactions || hasEntityInteractions || hasEntitySpawnLogs || !entityIdentityUuids.isEmpty() || !entityIdentityRowIds.isEmpty()) {
                entitySpawnIdentities.putAll(EntitySpawnStatement.loadIdentities(connection, entityIdentityUuids));
                Map<Integer, EntitySpawnIdentity> identitiesByRowId = EntitySpawnStatement.loadIdentitiesByRowIds(connection, entityIdentityRowIds);
                bindPendingEntitySpawnIdentities(consumerData, consumerObject, entitySpawnIdentities, identitiesByRowId);
            }

            // Scan through consumer data
            if (!beginConsumerTransaction(writeBatch)) {
                deferConsumerRetry();
                return;
            }
            if (coalesceDuckDBPreflight && !hasUserPreflight) {
                previousLockUpdate = lastLockUpdate;
                updateLockTable(writeBatch, (lastRun ? 0 : 1));
                lockUpdatePending = lastLockUpdate != previousLockUpdate;
            }
            entitySpawnUpdates = hasEntitySpawnUpdates ? writeBatch.entitySpawnUpdates() : null;
            if (entitySpawnUpdates != null) {
                entitySpawnUpdates.prefetch(entitySpawnUpdateData);
            }
            processingStarted = true;
            for (int i = 0; i < consumerDataSize; i++) {
                Object[] data = consumerData.get(i);
                if (data != null) {
                    preparingEvent = data;
                    int id = (int) data[0];
                    int action = (int) data[1];
                    Material blockType = (Material) data[2];
                    int blockData = (int) data[3];
                    Material replaceType = (Material) data[4];
                    int replaceData = (int) data[5];
                    int forceData = (int) data[6];
                    boolean isolatedTransaction = requiresIsolatedDuckDBTransaction(action, action == ENTITY_SPAWN_UPDATE ? consumerObject.get(id) : null, entitySpawnIdentities);
                    preparingEvent = null;

                    if (isolatedTransaction && i > processedThrough) {
                        TransactionOutcome outcome = commit(writeBatch, consumerData, processedThrough, i);
                        if (outcome == TransactionOutcome.COMMITTED) {
                            lockUpdatePending = false;
                            processedThrough = i;
                            batchedDuckDBEntityEvent = false;
                        }
                        completeTransactionState(entitySpawnUpdates, pendingEntityContainerTransactions, pendingEntityContainerRollbacks, pendingEntityInteractions, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations, promotedEntityIdentities, entitySpawnIdentities, pendingEntitySpawnLogs, outcome);
                        if (outcome != TransactionOutcome.COMMITTED) {
                            completeFailedConsumerBatch(consumerData, users, consumerObject, processedThrough, i, outcome == TransactionOutcome.RETAINED);
                            return;
                        }
                        if (!beginConsumerTransaction(writeBatch)) {
                            retryConsumerBatch(consumerData, users, consumerObject, processedThrough);
                            return;
                        }
                    }

                    preparingEvent = data;
                    Object payload = consumerObject.get(id);
                    if (users.get(id) != null && payload != null) {
                        String user = users.get(id)[0];
                        Object object = QueuePayload.primary(payload);

                        try {
                            switch (action) {
                                case Process.BLOCK_BREAK:
                                    BlockBreakProcess.process(writeBatch, writeBatch, i, processId, id, blockType, blockData, replaceType, forceData, user, object, (String) data[7]);
                                    break;
                                case Process.BLOCK_PLACE:
                                    BlockPlaceProcess.process(writeBatch, writeBatch, i, blockType, blockData, replaceType, replaceData, forceData, user, object, (String) data[7], (String) data[8]);
                                    break;
                                case Process.SIGN_TEXT:
                                    SignTextProcess.process(writeBatch, i, processId, id, forceData, user, object, replaceData, blockData);
                                    break;
                                case Process.CONTAINER_BREAK:
                                    ContainerBreakProcess.process(writeBatch, i, processId, id, blockType, user, object);
                                    break;
                                case Process.PLAYER_INTERACTION:
                                    PlayerInteractionProcess.process(writeBatch, i, user, object, blockType, (String) data[7]);
                                    break;
                                case Process.CONTAINER_TRANSACTION:
                                    ContainerTransactionProcess.process(writeBatch, writeBatch, i, processId, id, blockType, forceData, user, object);
                                    break;
                                case Process.ENTITY_CONTAINER_TRANSACTION:
                                    EntityContainerTransaction transaction = (EntityContainerTransaction) object;
                                    EntitySpawnIdentity identity = entitySpawnIdentities.get(transaction.getEntityUuid());
                                    boolean processedEntityContainerTransaction;
                                    try {
                                        processedEntityContainerTransaction = ContainerTransactionProcess.processEntity(writeBatch, i, user, transaction, identity);
                                    }
                                    catch (Exception e) {
                                        pendingEntityContainerTransactions.add(new PendingEntityContainerTransaction(user, transaction, true));
                                        throw e;
                                    }
                                    if (!processedEntityContainerTransaction) {
                                        pendingEntityContainerTransactions.add(new PendingEntityContainerTransaction(user, transaction, true));
                                    }
                                    else if (ConfigHandler.databaseType.isColumnar()) {
                                        pendingEntityContainerTransactions.add(new PendingEntityContainerTransaction(user, transaction, false));
                                    }
                                    break;
                                case Process.ENTITY_INTERACTION:
                                    EntityInteraction interaction = (EntityInteraction) object;
                                    EntityInteractionLogger.LogContext logContext = EntityInteractionLogger.prepare(user, interaction);
                                    if (logContext == null) {
                                        cancelEntityInteractionPromotion(interaction);
                                        break;
                                    }

                                    EntitySpawnIdentity existingIdentity = entitySpawnIdentities.get(interaction.getEntityUuid());
                                    EntitySpawnIdentity[] loggedIdentity = { existingIdentity };
                                    boolean[] identityActive = new boolean[1];
                                    try {
                                        logEntityInteraction(writeBatch, interaction, logContext, loggedIdentity, identityActive);
                                    }
                                    catch (Exception e) {
                                        pendingEntityInteractions.add(new PendingEntityInteraction(user, interaction, false, true));
                                        throw e;
                                    }

                                    entitySpawnIdentities.put(interaction.getEntityUuid(), loggedIdentity[0]);
                                    pendingEntityInteractions.add(new PendingEntityInteraction(user, interaction, identityActive[0], false));
                                    if (existingIdentity == null) {
                                        promotedEntityIdentities.add(interaction.getEntityUuid());
                                    }
                                    if (identityActive[0]) {
                                        pendingEntityIdentityConfirmations.put(interaction.getEntityUuid(), interaction.getCurrentLocation());
                                        if (entitySpawnUpdates != null) {
                                            entitySpawnUpdates.identityFound(interaction.getEntityUuid());
                                        }
                                    }
                                    break;
                                case Process.ITEM_TRANSACTION:
                                    ItemTransactionProcess.process(writeBatch, i, processId, id, forceData, replaceData, blockData, user, object, lastRun);
                                    break;
                                case Process.STRUCTURE_GROWTH:
                                    StructureGrowthProcess.process(statement, writeBatch, i, processId, id, user, object, forceData);
                                    break;
                                case Process.ROLLBACK_UPDATE:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, RollbackUpdateTargets.BLOCK);
                                    break;
                                case Process.SIGN_ROLLBACK_UPDATE:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, RollbackUpdateTargets.SIGN);
                                    break;
                                case Process.CONTAINER_ROLLBACK_UPDATE:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, RollbackUpdateTargets.CONTAINER);
                                    break;
                                case Process.INVENTORY_ROLLBACK_UPDATE:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, RollbackUpdateTargets.INVENTORY_ITEM);
                                    break;
                                case Process.INVENTORY_CONTAINER_ROLLBACK_UPDATE:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, RollbackUpdateTargets.INVENTORY_CONTAINER);
                                    break;
                                case Process.BLOCK_INVENTORY_ROLLBACK_UPDATE:
                                    RollbackUpdateProcess.process(writeBatch, processId, id, forceData, RollbackUpdateTargets.BLOCK_INVENTORY);
                                    break;
                                case Process.ENTITY_CONTAINER_ROLLBACK_UPDATE:
                                    List<Object[]> entityContainerRows = QueuePayload.detail(payload);
                                    if (entityContainerRows != null) {
                                        try {
                                            writeBatch.executeAtomically("entity_container_rollback", () -> RollbackUpdateProcess.processChecked(batch, entityContainerRows, forceData, RollbackUpdateTargets.ENTITY_CONTAINER, blockData == 1));
                                            pendingEntityContainerRollbacks.add(new EntityContainerRollbackRetry(user, object instanceof Location ? (Location) object : null, entityContainerRows, forceData, blockData == 1, false));
                                        }
                                        catch (Exception e) {
                                            pendingEntityContainerRollbacks.add(new EntityContainerRollbackRetry(user, object instanceof Location ? (Location) object : null, entityContainerRows, forceData, blockData == 1, true));
                                            throw e;
                                        }
                                    }
                                    break;
                                case Process.ENTITY_CONTAINER_TRANSITION_UPDATE:
                                    EntityContainerRollbackUpdate containerUpdate = (EntityContainerRollbackUpdate) object;
                                    entitySpawnUpdates.applyCombined(containerUpdate, () -> RollbackUpdateProcess.processChecked(batch, containerUpdate.getRows(), containerUpdate.getRollbackType(), RollbackUpdateTargets.ENTITY_CONTAINER, containerUpdate.isInventoryRollback()));
                                    break;
                                case Process.WORLD_INSERT:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.WORLD, i, object, forceData);
                                    break;
                                case Process.SIGN_UPDATE:
                                    SignUpdateProcess.process(connection, object, replaceData, blockData, forceData);
                                    break;
                                case Process.SKULL_UPDATE:
                                    SkullUpdateProcess.process(statement, object, forceData);
                                    break;
                                case Process.PLAYER_CHAT:
                                    PlayerMessageProcess.process(writeBatch, i, object, user, QueuePayload.detail(payload), false);
                                    break;
                                case Process.PLAYER_COMMAND:
                                    PlayerMessageProcess.process(writeBatch, i, object, user, QueuePayload.detail(payload), true);
                                    break;
                                case Process.PLAYER_LOGIN:
                                    PlayerLoginProcess.process(writeBatch, i, processId, id, object, blockData, replaceData, forceData, user);
                                    break;
                                case Process.PLAYER_LOGOUT:
                                    PlayerLogoutProcess.process(writeBatch, i, object, forceData, user);
                                    break;
                                case Process.ENTITY_KILL:
                                    EntityKillProcess.process(writeBatch, writeBatch, writeBatch, i, processId, id, object, user);
                                    break;
                                case Process.ENTITY_SPAWN:
                                    EntitySpawnProcess.process(statement, object, forceData);
                                    break;
                                case Process.NATURAL_BLOCK_BREAK:
                                    NaturalBlockBreakProcess.process(statement, writeBatch, i, processId, id, user, object, blockType, blockData, (String) data[7]);
                                    break;
                                case Process.MATERIAL_INSERT:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.MATERIAL, i, object, forceData);
                                    break;
                                case Process.ART_INSERT:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.ART, i, object, forceData);
                                    break;
                                case Process.ENTITY_INSERT:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.ENTITY, i, object, forceData);
                                    break;
                                case Process.PLAYER_KILL:
                                    PlayerKillProcess.process(writeBatch, i, id, object, user);
                                    break;
                                case Process.BLOCKDATA_INSERT:
                                    ConfigHandler.insertQueuedIdentifier(writeBatch, statement, ReferenceKind.BLOCK_DATA, i, object, forceData);
                                    break;
                                case Process.ENTITY_SPAWN_LOG:
                                    if (!(object instanceof EntitySpawnData)) {
                                        break;
                                    }
                                    EntitySpawnData spawnData = (EntitySpawnData) object;
                                    EntitySpawnIdentity existingSpawnIdentity = entitySpawnIdentities.get(spawnData.getUuid());
                                    EntitySpawnIdentity spawnIdentity;
                                    try {
                                        spawnIdentity = EntitySpawnLogProcess.process(writeBatch, spawnData, user, existingSpawnIdentity);
                                    }
                                    catch (Exception e) {
                                        if (ConfigHandler.databaseType.isColumnar()) {
                                            pendingEntitySpawnLogs.add(new PendingEntitySpawnLog(user, spawnData, false, true));
                                        }
                                        else if (existingSpawnIdentity == null) {
                                            EntitySpawnTracking.clearTracking(spawnData.getUuid());
                                        }
                                        throw e;
                                    }
                                    if (spawnIdentity != null) {
                                        entitySpawnIdentities.put(spawnData.getUuid(), spawnIdentity);
                                        if (existingSpawnIdentity == null) {
                                            pendingEntitySpawnLogs.add(new PendingEntitySpawnLog(user, spawnData, true, false));
                                            if (entitySpawnUpdates != null) {
                                                entitySpawnUpdates.identityFound(spawnData.getUuid());
                                            }
                                        }
                                    }
                                    else if (existingSpawnIdentity == null) {
                                        EntitySpawnTracking.clearTracking(spawnData.getUuid());
                                    }
                                    break;
                                case Process.ENTITY_SPAWN_UPDATE:
                                    if (object instanceof EntitySpawnData) {
                                        EntitySpawnData update = (EntitySpawnData) object;
                                        invalidateEntityInteractionIdentityConfirmation(update, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations);
                                        if (update.getPreviousUuid() != null) {
                                            EntitySpawnIdentity previousIdentity = entitySpawnIdentities.get(update.getPreviousUuid());
                                            if (previousIdentity != null) {
                                                entitySpawnIdentities.putIfAbsent(update.getUuid(), previousIdentity);
                                            }
                                        }
                                        EntitySpawnIdentity createdIdentity = entitySpawnUpdates.apply(update);
                                        if (createdIdentity != null) {
                                            entitySpawnIdentities.put(createdIdentity.getUuid(), createdIdentity);
                                            promotedEntityIdentities.add(createdIdentity.getUuid());
                                        }
                                    }
                                    break;
                            }
                            if (ConfigHandler.databaseType.isDuckDB() && !isolatedTransaction && isDuckDBEntityBatchAction(action)) {
                                batchedDuckDBEntityEvent = true;
                            }

                            preparingEvent = null;
                            // Commit full or interrupted batches before continuing.
                            boolean interrupted = Consumer.interrupt;
                            boolean batchLimitReached = writeBatch.shouldCommit()
                                    || (batchedDuckDBEntityEvent && i + 1 - processedThrough >= DUCKDB_ENTITY_BATCH_SIZE);
                            if ((interrupted || batchLimitReached) && !isolatedTransaction) {
                                int batchStart = processedThrough;
                                TransactionOutcome outcome = commit(writeBatch, consumerData, processedThrough, i + 1);
                                if (outcome == TransactionOutcome.COMMITTED) {
                                    lockUpdatePending = false;
                                    processedThrough = i + 1;
                                    batchedDuckDBEntityEvent = false;
                                }
                                completeTransactionState(entitySpawnUpdates, pendingEntityContainerTransactions, pendingEntityContainerRollbacks, pendingEntityInteractions, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations, promotedEntityIdentities, entitySpawnIdentities, pendingEntitySpawnLogs, outcome);
                                if (outcome != TransactionOutcome.COMMITTED) {
                                    completeFailedConsumerBatch(consumerData, users, consumerObject, processedThrough, i + 1, outcome == TransactionOutcome.RETAINED);
                                    return;
                                }
                                if (ConfigHandler.databaseType.isClickHouse()) {
                                    releaseProcessedConsumerData(consumerData, users, consumerObject, batchStart, processedThrough);
                                }
                                boolean backlog = batchLimitReached && ConfigHandler.databaseType.isClickHouse() && i + 1 < consumerDataSize;
                                int continuationDelay = interrupted ? consumerDelay(true, true) : (backlog ? consumerDelay(true) : 0);
                                if (continuationDelay > 0) {
                                    try {
                                        Thread.sleep(continuationDelay);
                                    }
                                    catch (InterruptedException exception) {
                                        Thread.currentThread().interrupt();
                                        retryConsumerBatch(consumerData, users, consumerObject, processedThrough);
                                        return;
                                    }
                                }
                                if (!beginConsumerTransaction(writeBatch)) {
                                    retryConsumerBatch(consumerData, users, consumerObject, processedThrough);
                                    return;
                                }
                                if (entitySpawnUpdates != null) {
                                    int firstRemaining = 0;
                                    while (firstRemaining < entitySpawnUpdateIndexes.size() && entitySpawnUpdateIndexes.get(firstRemaining) <= i) {
                                        firstRemaining++;
                                    }
                                    if (firstRemaining > 0) {
                                        entitySpawnUpdateIndexes.subList(0, firstRemaining).clear();
                                        entitySpawnUpdateData.subList(0, firstRemaining).clear();
                                    }
                                    if (!entitySpawnUpdateData.isEmpty()) {
                                        entitySpawnUpdates.prefetch(entitySpawnUpdateData);
                                    }
                                }
                            }
                        }
                        catch (Exception e) {
                            if (ConfigHandler.databaseType.isColumnar()) {
                                throw e;
                            }
                            ErrorReporter.report(e);
                        }

                        // If database connection goes missing, abort and roll back the transaction
                        if (statement.isClosed()) {
                            throw new IllegalStateException("Database connection closed during consumer processing");
                        }
                    }

                    preparingEvent = null;
                    if (isolatedTransaction) {
                        TransactionOutcome outcome = commit(writeBatch, consumerData, processedThrough, i + 1);
                        if (outcome == TransactionOutcome.COMMITTED) {
                            lockUpdatePending = false;
                            processedThrough = i + 1;
                            batchedDuckDBEntityEvent = false;
                        }
                        completeTransactionState(entitySpawnUpdates, pendingEntityContainerTransactions, pendingEntityContainerRollbacks, pendingEntityInteractions, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations, promotedEntityIdentities, entitySpawnIdentities, pendingEntitySpawnLogs, outcome);
                        if (outcome != TransactionOutcome.COMMITTED) {
                            completeFailedConsumerBatch(consumerData, users, consumerObject, processedThrough, i + 1, outcome == TransactionOutcome.RETAINED);
                            return;
                        }
                        if (!beginConsumerTransaction(writeBatch)) {
                            retryConsumerBatch(consumerData, users, consumerObject, processedThrough);
                            return;
                        }
                    }
                }
                currentConsumerSize--;
            }

            // commit data to database
            TransactionOutcome outcome = commit(writeBatch, consumerData, processedThrough, consumerData.size());
            if (outcome == TransactionOutcome.COMMITTED) {
                lockUpdatePending = false;
                processedThrough = consumerData.size();
            }
            completeTransactionState(entitySpawnUpdates, pendingEntityContainerTransactions, pendingEntityContainerRollbacks, pendingEntityInteractions, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations, promotedEntityIdentities, entitySpawnIdentities, pendingEntitySpawnLogs, outcome);
            if (outcome != TransactionOutcome.COMMITTED) {
                completeFailedConsumerBatch(consumerData, users, consumerObject, processedThrough, consumerData.size(), outcome == TransactionOutcome.RETAINED);
                return;
            }
            clearConsumerData(consumerData, users, consumerObject);
            consumerDataCleared = true;
        }
        catch (Exception e) {
            if (Database.isLockOwnershipFailure(e)) {
                Consumer.haltPersistence();
            }
            boolean recoveryRequested = DuckDBRecovery.request(e);
            if (writeBatch != null && Consumer.transacting) {
                writeBatch.rollback();
            }
            if (processingStarted && !consumerDataCleared && consumerData != null && users != null && consumerObject != null) {
                try {
                    completeTransactionState(entitySpawnUpdates, pendingEntityContainerTransactions, pendingEntityContainerRollbacks, pendingEntityInteractions, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations, promotedEntityIdentities, entitySpawnIdentities, pendingEntitySpawnLogs, TransactionOutcome.RETAINED);
                    discardProcessedConsumerData(consumerData, users, consumerObject, processedThrough);
                    consumerDataCleared = consumerData.isEmpty();
                }
                catch (Exception cleanupException) {
                    e.addSuppressed(cleanupException);
                }
            }
            if (!recoveryRequested) {
                if (!DuckDBRecovery.isPending() && !Consumer.isPersistenceHalted()
                        && preparingEvent != null && shouldLimitEventRetries(e)
                        && eventFailures.merge(preparingEvent, 1, Integer::sum) >= MAX_EVENT_FAILURES) {
                    try {
                        discardFailedConsumerData(processId, consumerData, users, consumerObject, preparingEvent, e);
                        consumerDataCleared = consumerData.isEmpty();
                        ErrorReporter.report(new IllegalStateException("Dropped consumer record after " + MAX_EVENT_FAILURES + " failed attempts", e));
                    }
                    catch (Exception cleanupException) {
                        e.addSuppressed(cleanupException);
                    }
                }
                Database.reportDatabaseFailure(e);
            }
        }
        finally {
            if (lockUpdatePending) {
                lastLockUpdate = previousLockUpdate;
            }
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
                Consumer.releaseOperationPause();
            }
        }
        TransactionOutcome cleanupOutcome = TransactionOutcome.RETRY;
        completeEntityInteractions(pendingEntityInteractions, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations, promotedEntityIdentities, entitySpawnIdentities, cleanupOutcome);
        completeEntitySpawnLogs(pendingEntitySpawnLogs, cleanupOutcome);

        if (consumerDataCleared) {
            currentConsumerSize = 0;
            Consumer.consumer_id.put(processId, new Integer[] { 0, 0 });
            if (!Consumer.hasPendingConsumerData() && !DuckDBRecovery.isPending() && !DuckDBRecovery.isHalted() && !DuckDBRecovery.hasPendingWork()) {
                DuckDBRecovery.markHealthy();
            }
        }
        else if (!Consumer.isPersistenceHalted()) {
            deferConsumerRetry();
        }
    }

    private static void bindPendingEntitySpawnIdentities(ArrayList<Object[]> consumerData, Map<Integer, Object> consumerObjects, Map<UUID, EntitySpawnIdentity> identities, Map<Integer, EntitySpawnIdentity> identitiesByRowId) {
        for (Object[] data : consumerData) {
            if (data == null || ((int) data[1] != Process.ENTITY_SPAWN_UPDATE && (int) data[1] != Process.ENTITY_CONTAINER_TRANSITION_UPDATE)) {
                continue;
            }

            Object object = QueuePayload.primary(consumerObjects.get((int) data[0]));
            EntitySpawnData spawnData = getEntitySpawnUpdate(object);
            if (spawnData == null) {
                continue;
            }
            UUID uuid = spawnData.getUuid();
            if (uuid == null) {
                continue;
            }

            EntitySpawnIdentity identity = null;
            if (spawnData.getPreviousUuid() != null) {
                identity = identities.get(spawnData.getPreviousUuid());
            }
            if (identity == null && spawnData.getTrackingRowId() > 0) {
                identity = identitiesByRowId.get(spawnData.getTrackingRowId());
            }
            if (identity != null) {
                identities.put(uuid, identity);
            }
        }
    }

    private static EntitySpawnData getEntitySpawnUpdate(Object object) {
        if (object instanceof EntitySpawnData) {
            return (EntitySpawnData) object;
        }
        if (object instanceof EntityContainerRollbackUpdate) {
            return ((EntityContainerRollbackUpdate) object).getTransition();
        }
        return null;
    }

    private static void retryEntityContainerTransaction(String user, EntityContainerTransaction transaction) {
        EntityContainerTransaction retry = transaction.retry();
        if (retry != null) {
            Queue.queueEntityContainerTransaction(user, retry);
        }
        else { // only print exception on development branch
            ErrorReporter.report(new IllegalStateException("Dropped entity container transaction without tracking row: " + transaction.getEntityUuid()), ConfigHandler.EDITION_BRANCH.contains("-dev"));
        }
    }

    private static void retryEntityInteraction(String user, EntityInteraction interaction) {
        EntityInteraction retry = interaction.retry();
        if (retry != null) {
            Queue.queueEntityInteraction(user, retry);
        }
        else {
            cancelEntityInteractionPromotion(interaction);
            ErrorReporter.report(new IllegalStateException("Dropped entity interaction after repeated persistence failures: " + interaction.getEntityUuid()), ConfigHandler.EDITION_BRANCH.contains("-dev"));
        }
    }

    private static void cancelEntityInteractionPromotion(EntityInteraction interaction) {
        if (interaction.hasIdentityPromotion()) {
            EntitySpawnTracking.cancelDatabaseIdentityPromotion(interaction.getEntityUuid(), interaction.getCurrentLocation());
        }
    }

    static void invalidateEntityInteractionIdentityConfirmation(EntitySpawnData data, Map<UUID, Location> identityConfirmations, Set<UUID> invalidatedIdentities) {
        if (data.getOperation() != EntitySpawnData.Operation.REMOVED || data.getUuid() == null) {
            return;
        }
        identityConfirmations.remove(data.getUuid());
        invalidatedIdentities.add(data.getUuid());
    }

    private static void completeEntityInteractions(List<PendingEntityInteraction> interactions, Map<UUID, Location> identityConfirmations, Set<UUID> invalidatedIdentities, Set<UUID> promotedIdentities, Map<UUID, EntitySpawnIdentity> identities, TransactionOutcome outcome) {
        if (outcome == TransactionOutcome.COMMITTED) {
            for (Map.Entry<UUID, Location> entry : identityConfirmations.entrySet()) {
                if (invalidatedIdentities.contains(entry.getKey())) {
                    continue;
                }
                try {
                    EntitySpawnTracking.confirmDatabaseIdentity(entry.getKey(), entry.getValue());
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
            Set<UUID> clearedIdentities = new HashSet<>(invalidatedIdentities);
            for (PendingEntityInteraction pending : interactions) {
                if (!pending.retryRequired && !pending.identityActive) {
                    clearedIdentities.add(pending.interaction.getEntityUuid());
                }
            }
            for (UUID uuid : clearedIdentities) {
                try {
                    EntitySpawnTracking.clearTracking(uuid);
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        }
        else if (outcome == TransactionOutcome.DISCARDED) {
            Set<UUID> verifiedIdentities = new HashSet<>();
            for (PendingEntityInteraction pending : interactions) {
                if (pending.retryRequired) {
                    cancelEntityInteractionPromotion(pending.interaction);
                    continue;
                }
                UUID uuid = pending.interaction.getEntityUuid();
                if (!verifiedIdentities.add(uuid)) {
                    continue;
                }
                try {
                    EntitySpawnTracking.verifyPendingDatabaseIdentity(uuid, pending.interaction.getCurrentLocation());
                }
                catch (Exception e) {
                    verifiedIdentities.remove(uuid);
                    ErrorReporter.report(e);
                }
            }
            for (PendingEntityInteraction pending : interactions) {
                if (!pending.retryRequired && verifiedIdentities.contains(pending.interaction.getEntityUuid())) {
                    cancelEntityInteractionPromotion(pending.interaction);
                }
            }
        }
        if (outcome == TransactionOutcome.COMMITTED || outcome == TransactionOutcome.RETRY) {
            for (PendingEntityInteraction pending : interactions) {
                if (outcome == TransactionOutcome.COMMITTED && !pending.retryRequired) {
                    continue;
                }
                try {
                    retryEntityInteraction(pending.user, pending.interaction);
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        }
        if (outcome != TransactionOutcome.COMMITTED) {
            for (UUID uuid : promotedIdentities) {
                identities.remove(uuid);
            }
        }
        interactions.clear();
        identityConfirmations.clear();
        invalidatedIdentities.clear();
        promotedIdentities.clear();
    }

    private static void retryEntityContainerRollbacks(List<EntityContainerRollbackRetry> updates, TransactionOutcome outcome) {
        if (outcome == TransactionOutcome.COMMITTED || outcome == TransactionOutcome.RETRY) {
            for (EntityContainerRollbackRetry update : updates) {
                if (outcome == TransactionOutcome.COMMITTED && !update.retryRequired) {
                    continue;
                }
                try {
                    Queue.queueEntityContainerRollbackUpdate(update.user, update.location, update.rows, update.rollbackType, update.inventoryRollback);
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        }
        updates.clear();
    }

    private static boolean beginConsumerTransaction(ConsumerWriteBatch batch) {
        try {
            batch.begin();
            return true;
        }
        catch (Exception e) {
            if (Database.isLockOwnershipFailure(e)) {
                Consumer.haltPersistence();
            }
            Database.reportDatabaseFailure(e);
            return false;
        }
    }

    private static boolean needsUserPreflight(Object[] data,
            Map<Integer, String[]> users) {
        String[] userData = users.get((int) data[0]);
        if (userData == null) {
            return false;
        }
        String user = StringUtils.normalizeUsername(userData[0]);
        String uuid = userData[1];
        boolean hasUuid = uuid != null && !uuid.isEmpty();
        if (!hasUuid && data.length > 1 && data[1] instanceof Integer && Config.getGlobal().API_ENABLED && resolvesUserAfterPreLog((Integer) data[1])) {
            return false;
        }
        return user != null && ((ConfigHandler.databaseType.isClickHouse() && hasUuid)
                || ConfigHandler.playerIdCache.get(user.toLowerCase(Locale.ROOT)) == null);
    }

    private static boolean resolvesUserAfterPreLog(int action) {
        switch (action) {
            case BLOCK_BREAK:
            case BLOCK_PLACE:
            case SIGN_TEXT:
            case CONTAINER_BREAK:
            case PLAYER_INTERACTION:
            case CONTAINER_TRANSACTION:
            case STRUCTURE_GROWTH:
            case PLAYER_CHAT:
            case PLAYER_COMMAND:
            case PLAYER_LOGOUT:
            case ENTITY_KILL:
            case NATURAL_BLOCK_BREAK:
            case PLAYER_KILL:
            case ITEM_TRANSACTION:
            case ENTITY_SPAWN_LOG:
            case ENTITY_CONTAINER_TRANSACTION:
            case ENTITY_INTERACTION:
                return true;
            default:
                return false;
        }
    }

    static void preflightUser(ConsumerWriteBatch batch, Object[] data,
            Map<Integer, String[]> users) throws Exception {
        if (needsUserPreflight(data, users)) {
            String[] userData = users.get((int) data[0]);
            batch.resolveUserId(StringUtils.normalizeUsername(userData[0]), userData[1]);
        }
    }

    private static void deferConsumerRetry() {
        currentConsumerSize = 0;
    }

    static void retryConsumerBatch(ArrayList<Object[]> consumerData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int processedThrough) {
        discardProcessedConsumerData(consumerData, users, consumerObject, processedThrough);
        deferConsumerRetry();
    }

    private static void deferUnavailableColumnarDatabase(int processId) {
        if (!ConfigHandler.databaseType.isColumnar()) {
            return;
        }
        ArrayList<Object[]> consumerData = Consumer.consumer.get(processId);
        if (consumerData != null) {
            currentConsumerSize = consumerData.size();
        }
    }

    static void failConsumerBatch(ArrayList<Object[]> consumerData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int processedThrough, int discardThrough) {
        discardProcessedConsumerData(consumerData, users, consumerObject, processedThrough);
        discardProcessedConsumerData(consumerData, users, consumerObject, Math.max(0, discardThrough - processedThrough));
        deferConsumerRetry();
    }

    static void completeFailedConsumerBatch(ArrayList<Object[]> consumerData, Map<Integer, String[]> users,
            Map<Integer, Object> consumerObject, int processedThrough, int attemptedThrough, boolean retainAttemptedRows) {
        if (retainAttemptedRows) {
            retryConsumerBatch(consumerData, users, consumerObject, processedThrough);
        }
        else {
            failConsumerBatch(consumerData, users, consumerObject, processedThrough, attemptedThrough);
        }
    }

    private static void discardProcessedConsumerData(ArrayList<Object[]> consumerData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int count) {
        int processed = Math.min(count, consumerData.size());
        releaseProcessedConsumerData(consumerData, users, consumerObject, 0, processed);
        synchronized (Queue.class) {
            consumerData.subList(0, processed).clear();
        }
    }

    private static void releaseProcessedConsumerData(ArrayList<Object[]> consumerData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject, int fromIndex, int toIndex) {
        for (int index = fromIndex; index < toIndex; index++) {
            Object[] data = consumerData.get(index);
            if (data == null) {
                continue;
            }
            eventFailures.remove(data);
            transactionFailures.remove(data);
            Integer id = (Integer) data[0];
            discardConsumerData(users, consumerObject, id, (int) data[1]);
            consumerData.set(index, null);
        }
    }

    private static void discardFailedConsumerData(int processId, ArrayList<Object[]> consumerData, Map<Integer, String[]> users,
            Map<Integer, Object> consumerObject, Object[] failedEvent, Exception failure) {
        int failedIndex = consumerData.indexOf(failedEvent);
        if (failedIndex == -1) {
            return;
        }
        synchronized (Queue.class) {
            consumerData.remove(failedIndex);
        }
        eventFailures.remove(failedEvent);
        transactionFailures.remove(failedEvent);
        Set<Integer> failedIds;
        if (failedEvent.length > 0 && failedEvent[0] instanceof Integer) {
            failedIds = Set.of((Integer) failedEvent[0]);
        }
        else {
            failedIds = new HashSet<>(users.keySet());
            failedIds.addAll(consumerObject.keySet());
            for (Object[] data : consumerData) {
                if (data != null && data.length > 0 && data[0] instanceof Integer) {
                    failedIds.remove((Integer) data[0]);
                }
            }
        }
        int action = failedEvent.length > 1 && failedEvent[1] instanceof Integer ? (int) failedEvent[1] : -1;
        for (int id : failedIds) {
            Object object = QueuePayload.primary(consumerObject.get(id));
            try {
                String[] userData = users.get(id);
                if (object instanceof Location && userData != null && userData.length > 0 && userData[0] != null
                        && failedEvent.length > 6 && failedEvent[6] instanceof Integer) {
                    if (action == CONTAINER_TRANSACTION) {
                        Material type = failedEvent[2] instanceof Material ? (Material) failedEvent[2] : null;
                        ContainerTransactionProcess.discard(processId, failedIndex, type, (int) failedEvent[6], userData[0], (Location) object);
                    }
                    else if (action == ITEM_TRANSACTION) {
                        ItemTransactionProcess.discard((int) failedEvent[6], userData[0], (Location) object);
                    }
                }
                if (object instanceof EntityInteraction) {
                    cancelEntityInteractionPromotion((EntityInteraction) object);
                }
                EntitySpawnData spawnData = getEntitySpawnUpdate(object);
                if (spawnData != null) {
                    int trackingRowId = spawnData.getTrackingRowId();
                    if (trackingRowId > 0 && !hasRetainedTrackingRow(consumerObject, failedIds, trackingRowId)) {
                        EntitySpawnRollbackHandler.releaseTrackingRow(trackingRowId);
                    }
                    if (spawnData.getOperation() == null) {
                        EntitySpawnTracking.reverifyDatabaseRow(spawnData.getUuid(), spawnData.getLocation());
                    }
                    else if (spawnData.getOperation() == EntitySpawnData.Operation.VERIFY) {
                        EntitySpawnTracking.abandonDatabaseIdentityVerification(spawnData.getUuid(), spawnData.getVerificationEpoch());
                    }
                }
            }
            catch (Exception cleanupException) {
                failure.addSuppressed(cleanupException);
            }
            finally {
                discardConsumerData(users, consumerObject, id, action);
            }
        }
    }

    static Integer inventoryTransactionGeneration(int processId, Object[] data, int action, String loggingId) {
        if (data == null || data.length < 7 || !(data[0] instanceof Integer) || !(data[1] instanceof Integer)
                || (int) data[1] != action || !(data[6] instanceof Integer)) {
            return null;
        }
        int id = (int) data[0];
        String[] userData = Consumer.consumerUsers.get(processId).get(id);
        Object object = QueuePayload.primary(Consumer.consumerObjects.get(processId).get(id));
        if (userData == null || userData.length == 0 || userData[0] == null || !(object instanceof Location)) {
            return null;
        }
        Location location = (Location) object;
        if (action == CONTAINER_TRANSACTION && location.getWorld() == null) {
            return null;
        }
        Material type = data[2] instanceof Material ? (Material) data[2] : null;
        String candidate = action == CONTAINER_TRANSACTION ? HopperTransactionUtils.getLoggingId(userData[0], type, location)
                : ItemTransactionProcess.getLoggingId(userData[0], location);
        return loggingId.equals(candidate) ? (Integer) data[6] : null;
    }

    private static boolean hasRetainedTrackingRow(Map<Integer, Object> consumerObject, Set<Integer> failedIds, int trackingRowId) {
        for (Map.Entry<Integer, Object> entry : consumerObject.entrySet()) {
            if (!failedIds.contains(entry.getKey())) {
                EntitySpawnData data = getEntitySpawnUpdate(entry.getValue());
                if (data != null && data.getTrackingRowId() == trackingRowId) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void discardConsumerData(Map<Integer, String[]> users, Map<Integer, Object> consumerObject, Integer id, int action) {
        Object object = QueuePayload.primary(consumerObject.get(id));
        if (action == -1) {
            if (object instanceof EntityContainerRollbackUpdate) {
                action = ENTITY_CONTAINER_TRANSITION_UPDATE;
            }
            else if (object instanceof EntitySpawnData) {
                action = ENTITY_SPAWN_UPDATE;
            }
        }
        if (isRollbackPublication(action, object)) {
            Consumer.completeRollbackPublications(1);
        }
        users.remove(id);
        consumerObject.remove(id);
    }

    private static boolean shouldLimitEventRetries(Throwable failure) {
        if (Database.isLockOwnershipFailure(failure)) {
            return false;
        }
        if (!ConfigHandler.databaseType.isDuckDB()) {
            return isPermanentPreparationFailure(failure);
        }
        Set<Throwable> visited = new HashSet<>();
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        if (failure != null) {
            pending.add(failure);
        }
        while (!pending.isEmpty()) {
            failure = pending.removeLast();
            if (!visited.add(failure)) {
                continue;
            }
            if (failure instanceof SQLNonTransientConnectionException || failure instanceof SQLTransientConnectionException
                    || failure instanceof SQLRecoverableException || failure instanceof InterruptedException) {
                return false;
            }
            if (failure instanceof SQLException) {
                String state = ((SQLException) failure).getSQLState();
                if (state != null && state.startsWith("08")) {
                    return false;
                }
                SQLException next = ((SQLException) failure).getNextException();
                if (next != null) {
                    pending.add(next);
                }
            }
            if (failure.getCause() != null) {
                pending.add(failure.getCause());
            }
        }
        return true;
    }

    private static boolean isPermanentPreparationFailure(Throwable failure) {
        Set<Throwable> visited = new HashSet<>();
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        if (failure != null) {
            pending.add(failure);
        }
        boolean sqlFailure = false;
        while (!pending.isEmpty()) {
            failure = pending.removeLast();
            if (!visited.add(failure)) {
                continue;
            }
            if (failure instanceof IllegalArgumentException || failure instanceof ClassCastException
                    || failure instanceof NullPointerException || failure instanceof IndexOutOfBoundsException
                    || failure instanceof ArithmeticException
                    || failure instanceof DataTruncation
                    || (failure instanceof SQLNonTransientException && !(failure instanceof SQLNonTransientConnectionException))
                    || (ConfigHandler.databaseType.isClickHouse() && failure instanceof SQLException
                            && ((SQLException) failure).getErrorCode() == CLICKHOUSE_ACCESS_DENIED)) {
                return true;
            }
            if (failure instanceof SQLException) {
                sqlFailure = true;
                SQLException next = ((SQLException) failure).getNextException();
                if (next != null) {
                    pending.add(next);
                }
            }
            if (failure.getCause() != null) {
                pending.add(failure.getCause());
            }
        }
        return !sqlFailure;
    }

    private static void logEntityInteraction(ConsumerWriteBatch batch,
            EntityInteraction interaction, EntityInteractionLogger.LogContext context,
            EntitySpawnIdentity[] identity, boolean[] active) throws Exception {
        batch.executeAtomically("entity_interaction_log", () -> {
            if (identity[0] == null) {
                identity[0] = EntitySpawnStatement.insertIdentity(batch, interaction.getTime(), interaction.getEntityUuid(), interaction.getOrigin(), interaction.getCurrentLocation());
            }
            active[0] = EntityInteractionLogger.log(batch, identity[0], interaction, context);
        });
    }

    private static void clearConsumerData(ArrayList<Object[]> consumerData, Map<Integer, String[]> users, Map<Integer, Object> consumerObject) {
        discardProcessedConsumerData(consumerData, users, consumerObject, consumerData.size());
        users.clear();
        consumerObject.clear();
    }

    private static void completeEntityContainerTransactions(List<PendingEntityContainerTransaction> transactions, TransactionOutcome outcome) {
        if (outcome == TransactionOutcome.COMMITTED || outcome == TransactionOutcome.RETRY) {
            for (PendingEntityContainerTransaction pending : transactions) {
                if (outcome == TransactionOutcome.COMMITTED && !pending.retryRequired) {
                    continue;
                }
                try {
                    retryEntityContainerTransaction(pending.user, pending.transaction);
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        }
        transactions.clear();
    }

    private static void completeEntitySpawnLogs(List<PendingEntitySpawnLog> pendingEntitySpawnLogs, TransactionOutcome outcome) {
        for (PendingEntitySpawnLog pending : pendingEntitySpawnLogs) {
            EntitySpawnData spawnData = pending.data;
            if (outcome == TransactionOutcome.COMMITTED) {
                if (pending.retryRequired) {
                    retryEntitySpawnLog(pending);
                }
                else {
                    try {
                        if (pending.confirmIdentity) {
                            EntitySpawnTracking.confirmDatabaseIdentity(spawnData.getUuid(), spawnData.getLocation());
                        }
                        else {
                            EntitySpawnTracking.clearTracking(spawnData.getUuid());
                        }
                    }
                    catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            }
            else if (outcome != TransactionOutcome.RETAINED) {
                try {
                    EntitySpawnTracking.reverifyDatabaseRow(spawnData.getUuid(), spawnData.getLocation());
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
        }
        pendingEntitySpawnLogs.clear();
    }

    private static void retryEntitySpawnLog(PendingEntitySpawnLog pending) {
        EntitySpawnData spawnData = pending.data;
        try {
            EntitySpawnData retry = spawnData.retryLog();
            if (retry != null) {
                Queue.queueEntitySpawnLog(pending.user, retry);
            }
            else {
                EntitySpawnTracking.clearTracking(spawnData.getUuid());
                ErrorReporter.report(new IllegalStateException("Dropped entity spawn log after repeated persistence failures: " + spawnData.getUuid()), ConfigHandler.EDITION_BRANCH.contains("-dev"));
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static boolean isDuckDBEntityBatchAction(int action) {
        return action == ENTITY_CONTAINER_TRANSACTION || action == ENTITY_INTERACTION || action == ENTITY_CONTAINER_ROLLBACK_UPDATE || action == ENTITY_SPAWN_LOG || action == ENTITY_SPAWN_UPDATE;
    }

    private static boolean requiresIsolatedDuckDBTransaction(int action, Object object, Map<UUID, EntitySpawnIdentity> identities) {
        if (!ConfigHandler.databaseType.isDuckDB()) {
            return false;
        }
        if (action == ENTITY_CONTAINER_TRANSITION_UPDATE) {
            return true;
        }
        if (action == ENTITY_SPAWN_UPDATE && object instanceof EntitySpawnData) {
            EntitySpawnData update = (EntitySpawnData) object;
            if (isRollbackPublication(action, update) || update.getOperation() == EntitySpawnData.Operation.REVIVED) {
                return true;
            }
            EntitySpawnIdentity identity = identities.get(update.getUuid());
            return update.getOperation() == EntitySpawnData.Operation.REMOVED && identity != null && !identity.getUuid().equals(update.getUuid());
        }
        return false;
    }

    private static TransactionOutcome failedCommitOutcome(ConsumerWriteBatch batch) {
        return !batch.wasCommitAttempted() || batch.wasCommitDefinitelyRejected() ? TransactionOutcome.RETAINED : TransactionOutcome.DISCARDED;
    }

    private static void completeTransactionState(ConsumerEntitySpawnUpdates entitySpawnUpdates, List<PendingEntityContainerTransaction> pendingEntityContainerTransactions, List<EntityContainerRollbackRetry> pendingEntityContainerRollbacks, List<PendingEntityInteraction> pendingEntityInteractions, Map<UUID, Location> pendingEntityIdentityConfirmations, Set<UUID> invalidatedEntityIdentityConfirmations, Set<UUID> promotedEntityIdentities, Map<UUID, EntitySpawnIdentity> entitySpawnIdentities, List<PendingEntitySpawnLog> pendingEntitySpawnLogs, TransactionOutcome outcome) {
        try {
            if (entitySpawnUpdates != null) {
                if (outcome == TransactionOutcome.RETAINED) {
                    entitySpawnUpdates.afterRetain();
                }
                else if (outcome == TransactionOutcome.DISCARDED) {
                    entitySpawnUpdates.afterDiscard();
                }
                else {
                    entitySpawnUpdates.afterCommit(outcome == TransactionOutcome.COMMITTED);
                }
            }
        }
        finally {
            try {
                completeEntityContainerTransactions(pendingEntityContainerTransactions, outcome);
            }
            finally {
                try {
                    retryEntityContainerRollbacks(pendingEntityContainerRollbacks, outcome);
                }
                finally {
                    try {
                        completeEntityInteractions(pendingEntityInteractions, pendingEntityIdentityConfirmations, invalidatedEntityIdentityConfirmations, promotedEntityIdentities, entitySpawnIdentities, outcome);
                    }
                    finally {
                        completeEntitySpawnLogs(pendingEntitySpawnLogs, outcome);
                    }
                }
            }
        }
    }

    private static TransactionOutcome commit(ConsumerWriteBatch batch) {
        try {
            boolean committed = batch.commit();
            if (committed) {
                return TransactionOutcome.COMMITTED;
            }
            if (Database.isLockOwnershipFailure(batch.getCommitFailure())) {
                Consumer.haltPersistence();
            }
            return failedCommitOutcome(batch);
        }
        catch (Exception e) {
            if (Database.isLockOwnershipFailure(e)) {
                Consumer.haltPersistence();
            }
            Database.reportDatabaseFailure(e);
            batch.rollback();
            return failedCommitOutcome(batch);
        }
    }

    private static TransactionOutcome commit(ConsumerWriteBatch batch, List<Object[]> data, int fromIndex, int toIndex) {
        TransactionOutcome outcome = commit(batch);
        if (outcome == TransactionOutcome.RETAINED && ConfigHandler.databaseType.isDuckDB() && !DuckDBRecovery.isPending()
                && !Consumer.isPersistenceHalted()
                && shouldLimitEventRetries(batch.getCommitFailure())) {
            for (int index = fromIndex; index < toIndex; index++) {
                Object[] event = data.get(index);
                if (event != null) {
                    if (transactionFailures.merge(event, 1, Integer::sum) >= MAX_TRANSACTION_FAILURES) {
                        ErrorReporter.report(new IllegalStateException("Dropped " + (toIndex - fromIndex)
                                + " consumer record(s) after " + MAX_TRANSACTION_FAILURES + " failed transaction attempts", batch.getCommitFailure()));
                        return TransactionOutcome.DISCARDED;
                    }
                    break;
                }
            }
        }
        return outcome;
    }

    private static final class PendingEntityContainerTransaction {

        private final String user;
        private final EntityContainerTransaction transaction;
        private final boolean retryRequired;

        private PendingEntityContainerTransaction(String user, EntityContainerTransaction transaction, boolean retryRequired) {
            this.user = user;
            this.transaction = transaction;
            this.retryRequired = retryRequired;
        }
    }

    private static final class EntityContainerRollbackRetry {

        private final String user;
        private final Location location;
        private final List<Object[]> rows;
        private final int rollbackType;
        private final boolean inventoryRollback;
        private final boolean retryRequired;

        private EntityContainerRollbackRetry(String user, Location location, List<Object[]> rows, int rollbackType, boolean inventoryRollback, boolean retryRequired) {
            this.user = user;
            this.location = location == null ? null : location.clone();
            this.rows = new ArrayList<>(rows.size());
            for (Object[] row : rows) {
                if (row != null && row.length > 9 && row[0] instanceof Long && row[9] instanceof Integer) {
                    Object[] copy = new Object[10];
                    copy[0] = row[0];
                    copy[9] = row[9];
                    this.rows.add(copy);
                }
            }
            this.rollbackType = rollbackType;
            this.inventoryRollback = inventoryRollback;
            this.retryRequired = retryRequired;
        }
    }

    private static final class PendingEntitySpawnLog {

        private final String user;
        private final EntitySpawnData data;
        private final boolean confirmIdentity;
        private final boolean retryRequired;

        private PendingEntitySpawnLog(String user, EntitySpawnData data, boolean confirmIdentity, boolean retryRequired) {
            this.user = user;
            this.data = data;
            this.confirmIdentity = confirmIdentity;
            this.retryRequired = retryRequired;
        }
    }

    private static final class PendingEntityInteraction {

        private final String user;
        private final EntityInteraction interaction;
        private final boolean identityActive;
        private final boolean retryRequired;

        private PendingEntityInteraction(String user, EntityInteraction interaction, boolean identityActive, boolean retryRequired) {
            this.user = user;
            this.interaction = interaction;
            this.identityActive = identityActive;
            this.retryRequired = retryRequired;
        }
    }
}
