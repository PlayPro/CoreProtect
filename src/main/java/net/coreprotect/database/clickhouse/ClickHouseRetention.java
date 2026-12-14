package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

import net.coreprotect.database.PurgePolicy;
import net.coreprotect.model.action.LookupActions;

final class ClickHouseRetention {

    private static final String MUTATION_SETTINGS = " SETTINGS mutations_sync=2,allow_nondeterministic_mutations=1";

    private final ClickHouseJdbc jdbc;
    private final UUID datasetId;
    private final UUID producerId;
    private final UUID owner;
    private final ClickHouseWriterRegistration writerRegistration;
    private final String eventTable;
    private final String highWaterTable;
    private final String prefix;
    private final String databaseName;
    private final String eventTableName;
    private volatile PurgeAttempt activePurge;

    ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID owner) {
        this(jdbc, database, prefix, Objects.requireNonNull(owner, "owner"),
                ClickHouseStorageIdentity.producerIdFor(owner), owner, null, false);
    }

    ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID owner, ClickHouseWriterRegistration writerRegistration) {
        this(jdbc, database, prefix, Objects.requireNonNull(owner, "owner"),
                ClickHouseStorageIdentity.producerIdFor(owner), owner,
                Objects.requireNonNull(writerRegistration, "writerRegistration"), true);
    }

    ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID datasetId, UUID producerId, UUID owner) {
        this(jdbc, database, prefix, datasetId, producerId, owner, null, false);
    }

    ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID datasetId, UUID producerId,
            UUID owner, ClickHouseWriterRegistration writerRegistration) {
        this(jdbc, database, prefix, datasetId, producerId, owner,
                Objects.requireNonNull(writerRegistration, "writerRegistration"), true);
    }

    private ClickHouseRetention(ClickHouseJdbc jdbc, String database, String prefix, UUID datasetId, UUID producerId,
            UUID owner, ClickHouseWriterRegistration writerRegistration, boolean unused) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.producerId = Objects.requireNonNull(producerId, "producerId");
        this.owner = Objects.requireNonNull(owner, "owner");
        this.writerRegistration = writerRegistration;
        databaseName = ClickHouseIdentifiers.requireIdentifier(database, "ClickHouse database");
        this.prefix = ClickHouseIdentifiers.requirePrefix(prefix);
        eventTableName = this.prefix + "event_data";
        eventTable = table("event_data");
        highWaterTable = table("retention_high_water");
    }

    void cancelPurge() {
        PurgeAttempt attempt = activePurge;
        if (attempt == null) {
            return;
        }
        attempt.cancelled = true;
        Thread worker = attempt.worker;
        if (worker != null && worker != Thread.currentThread()) {
            worker.interrupt();
        }
        Connection connection = attempt.connection;
        if (connection == null) {
            return;
        }
        try {
            connection.abort(Runnable::run);
        }
        catch (Exception ignored) {
            try {
                connection.close();
            }
            catch (Exception closeIgnored) {
            }
        }
    }

    synchronized long purge(long startTime, long endTime, int worldId, List<Integer> blockTypes, boolean optimize, boolean exclusive) throws SQLException {
        if (startTime < 0 || endTime <= startTime || endTime > 0xffff_ffffL) {
            throw new IllegalArgumentException("Invalid ClickHouse purge time range");
        }
        if (worldId < 0) {
            throw new IllegalArgumentException("ClickHouse purge world ID cannot be negative");
        }
        List<Integer> restrictedBlockTypes = blockTypes == null ? Collections.emptyList() : new ArrayList<>(blockTypes);
        boolean directTimePurge = worldId == 0 && restrictedBlockTypes.isEmpty();
        String targetSuffix = "purge_targets_" + UUID.randomUUID().toString().replace("-", "");
        String targetTableName = prefix + targetSuffix;
        String targetTable = table(targetSuffix);

        PurgeAttempt attempt = new PurgeAttempt(Thread.currentThread());
        activePurge = attempt;
        boolean recoverLookupGate = false;
        Throwable failure = null;
        try {
            requirePurgeNotCancelled();
            try (Connection connection = jdbc.openMaintenanceConnection()) {
                attempt.connection = connection;
                requirePurgeNotCancelled();
                verifyWriteOwnership(connection);
                cleanupAbandonedTargets(connection);
                if (hasPendingMutation(connection, "")) {
                    throw new SQLException("ClickHouse purge requires earlier mutations to finish first");
                }
                if (exclusive) {
                    if (writerRegistration != null) {
                        ClickHouseLookupIndex.recoverStale(connection, databaseName, prefix, datasetId, producerId, writerRegistration);
                    }
                    else {
                        ClickHouseLookupIndex.recoverStale(connection, databaseName, prefix, datasetId, producerId);
                    }
                }
                snapshotHighWaterMarks(connection);
                requirePurgeNotCancelled();
                verifyWriteOwnership(connection);
                recoverLookupGate = true;
                ClickHouseLookupIndex.setReady(connection, eventTable, datasetId, producerId, owner, false);
                boolean completed = false;
                Throwable targetFailure = null;
                try {
                    createTargets(connection, targetTable);
                    long removed;
                    if (directTimePurge) {
                        ProtectedPartitions protectedPartitions = findProtectedPartitions(connection, startTime, endTime);
                        if (!protectedPartitions.hasProtectedRows()) {
                            removed = countPrimaryRows(connection, startTime, endTime);
                            dropCoveredPartitions(connection, startTime, endTime);
                            deletePrimaryRows(connection, startTime, endTime);
                        }
                        else {
                            removed = dropUnprotectedCoveredPartitions(connection, startTime, endTime, protectedPartitions);
                            selectPrimaryTargets(connection, targetTable, startTime, endTime, worldId, restrictedBlockTypes);
                            removed += countTargets(connection, targetTable);
                            deleteTargets(connection, targetTable);
                        }
                    }
                    else {
                        selectPrimaryTargets(connection, targetTable, startTime, endTime, worldId, restrictedBlockTypes);
                        removed = countTargets(connection, targetTable);
                        deleteTargets(connection, targetTable);
                    }
                    removed += cleanupEntityData(connection, targetTable, startTime, endTime, worldId);

                    if (optimize) {
                        execute(connection, "OPTIMIZE TABLE " + eventTable + " FINAL");
                    }
                    requirePurgeNotCancelled();
                    verifyWriteOwnership(connection);
                    ClickHouseLookupIndex.setReady(connection, eventTable, datasetId, producerId, owner, true);
                    recoverLookupGate = false;
                    completed = true;
                    return removed;
                }
                catch (SQLException | RuntimeException | Error exception) {
                    targetFailure = exception;
                    throw exception;
                }
                finally {
                    try {
                        if (!hasLostOwnership() && (completed || !hasPendingMutation(connection, targetTableName))) {
                            dropTargets(connection, targetTable);
                        }
                    }
                    catch (SQLException cleanupFailure) {
                        if (targetFailure == null) {
                            throw cleanupFailure;
                        }
                        if (targetFailure != cleanupFailure) {
                            targetFailure.addSuppressed(cleanupFailure);
                        }
                    }
                }
            }
        }
        catch (SQLException | RuntimeException | Error exception) {
            failure = exception;
            throw exception;
        }
        finally {
            activePurge = null;
            if (recoverLookupGate && !hasLostOwnership()) {
                try (Connection connection = jdbc.openAuxiliaryConnection()) {
                    verifyWriteOwnership(connection);
                    ClickHouseLookupIndex.recover(connection, databaseName, prefix, datasetId, producerId, owner);
                }
                catch (SQLException | RuntimeException recoveryFailure) {
                    if (failure == null) {
                        throw recoveryFailure;
                    }
                    if (failure != recoveryFailure) {
                        failure.addSuppressed(recoveryFailure);
                    }
                }
            }
        }
    }

    private void verifyWriteOwnership(Connection connection) throws SQLException {
        if (writerRegistration != null) {
            writerRegistration.verifyWriteOwnership(connection);
        }
    }

    private boolean hasLostOwnership() {
        return writerRegistration != null && (writerRegistration.catalogOwnershipLost() || writerRegistration.ownershipLost());
    }

    private void requirePurgeNotCancelled() throws SQLException {
        PurgeAttempt attempt = activePurge;
        if ((attempt != null && attempt.cancelled) || Thread.currentThread().isInterrupted()) {
            throw new SQLException("ClickHouse purge cancelled during shutdown");
        }
    }

    private static final class PurgeAttempt {
        private final Thread worker;
        private volatile boolean cancelled;
        private volatile Connection connection;

        private PurgeAttempt(Thread worker) {
            this.worker = worker;
        }
    }

    private void cleanupAbandonedTargets(Connection connection) throws SQLException {
        String targetPrefix = prefix + "purge_targets_";
        String sql = "SELECT name FROM system.tables WHERE database=? AND startsWith(name,?)";
        List<String> candidates = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, databaseName);
            statement.setString(2, targetPrefix);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String tableName = resultSet.getString(1);
                    String suffix = tableName.substring(targetPrefix.length());
                    if (suffix.matches("[0-9a-f]{32}")) {
                        candidates.add(tableName);
                    }
                }
            }
        }
        for (String candidate : candidates) {
            if (!hasPendingMutation(connection, candidate)) {
                dropTargets(connection, ClickHouseIdentifiers.qualified(databaseName, candidate));
            }
        }
    }

    private boolean hasPendingMutation(Connection connection, String targetTableName) throws SQLException {
        String sql = "SELECT 1 FROM system.mutations WHERE database=? AND table=? AND is_done=0 AND position(command,?)>0 LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, databaseName);
            statement.setString(2, eventTableName);
            statement.setString(3, targetTableName);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private void snapshotHighWaterMarks(Connection connection) throws SQLException {
        String sql = "INSERT INTO " + highWaterTable
                + " (dataset_id,producer_id,batch_sequence,family,rowid,recorded_at)"
                + " SELECT toUUID('" + datasetId + "'),toUUID('" + producerId + "'),max(batch_sequence),family,max(rowid),now64(3, 'UTC')"
                + " FROM " + eventTable
                + " WHERE family!='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND lookup_kind<3 AND " + ownedEventDataPredicate()
                + " GROUP BY family";
        verifyWriteOwnership(connection);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private void createTargets(Connection connection, String targetTable) throws SQLException {
        execute(connection, "CREATE TABLE " + targetTable
                + " (family LowCardinality(String),rowid UInt64) ENGINE = MergeTree ORDER BY (family,rowid)"
                + " SETTINGS fsync_after_insert=1,fsync_part_directory=1");
    }

    private void dropTargets(Connection connection, String targetTable) throws SQLException {
        execute(connection, "DROP TABLE IF EXISTS " + targetTable);
    }

    private void clearTargets(Connection connection, String targetTable) throws SQLException {
        execute(connection, "TRUNCATE TABLE " + targetTable);
    }

    void selectPrimaryTargets(Connection connection, String targetTable, long startTime, long endTime, int worldId, List<Integer> blockTypes) throws SQLException {
        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            requirePurgeNotCancelled();
            if (!family.isPurgeable()) {
                continue;
            }
            if (!blockTypes.isEmpty() && !PurgePolicy.supportsBlockRestriction(family.getTableName())) {
                continue;
            }
            if (worldId > 0 && !family.isWorldScoped()) {
                continue;
            }

            StringBuilder sql = new StringBuilder("INSERT INTO ").append(targetTable)
                    .append(" SELECT '").append(family.getTableName()).append("',rowid FROM ").append(table(family.getTableName()))
                    .append(" WHERE time>=? AND time<?");
            List<Integer> integerParameters = new ArrayList<>();

            if (PurgePolicy.supportsBlockRestriction(family.getTableName()) && !blockTypes.isEmpty()) {
                sql.append(" AND action NOT IN(").append(LookupActions.ENTITY_KILL).append(',').append(LookupActions.ENTITY_SPAWN).append(") AND type IN(");
                StringJoiner placeholders = new StringJoiner(",");
                for (Integer blockType : blockTypes) {
                    placeholders.add("?");
                    integerParameters.add(Objects.requireNonNull(blockType, "block type"));
                }
                sql.append(placeholders).append(')');
            }

            if (family == ClickHouseFamily.BLOCK) {
                sql.append(" AND rowid NOT IN(SELECT assumeNotNull(block_rowid) FROM ").append(table("entity_spawn"))
                        .append(" WHERE removed=0 AND block_rowid IS NOT NULL)")
                        .append(" AND NOT (action=").append(LookupActions.ENTITY_KILL)
                        .append(" AND ifNull(type,0)>0 AND ifNull(data,0)>0 AND ifNull(data,0) IN(SELECT assumeNotNull(kill_rowid) FROM ")
                        .append(table("entity_spawn")).append(" WHERE removed=0 AND kill_rowid IS NOT NULL))");
            }
            else if (family == ClickHouseFamily.ENTITY) {
                sql.append(" AND rowid NOT IN(SELECT assumeNotNull(kill_rowid) FROM ").append(table("entity_spawn"))
                        .append(" WHERE removed=0 AND kill_rowid IS NOT NULL)");
            }

            if (worldId > 0) {
                sql.append(" AND wid IS NOT NULL AND _key_wid=?");
                integerParameters.add(worldId);
            }

            verifyWriteOwnership(connection);
            try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                statement.setLong(1, startTime);
                statement.setLong(2, endTime);
                for (int index = 0; index < integerParameters.size(); index++) {
                    statement.setInt(index + 3, integerParameters.get(index));
                }
                statement.execute();
            }
        }

        if (!blockTypes.isEmpty()) {
            return;
        }
        String blockTargets = "SELECT rowid FROM " + targetTable + " WHERE family='block'";
        String killReferences = "SELECT assumeNotNull(data) FROM " + table("block")
                + " WHERE action=" + LookupActions.ENTITY_KILL + " AND type>0 AND data>0 AND rowid";
        execute(connection, "INSERT INTO " + targetTable + " SELECT 'entity',rowid FROM " + table("entity")
                + " WHERE rowid IN(" + killReferences + " IN(" + blockTargets + "))"
                + " AND rowid NOT IN(" + killReferences + " NOT IN(" + blockTargets + "))"
                + " AND rowid NOT IN(SELECT rowid FROM " + targetTable + " WHERE family='entity')"
                + " AND rowid NOT IN(SELECT assumeNotNull(kill_rowid) FROM " + table("entity_spawn")
                + " WHERE removed=0 AND kill_rowid IS NOT NULL)");
    }

    private ProtectedPartitions findProtectedPartitions(Connection connection, long startTime, long endTime) throws SQLException {
        String entitySpawnTable = table("entity_spawn");
        ProtectedPartitions protectedPartitions = new ProtectedPartitions();
        String blockSql = "SELECT DISTINCT toString(toYYYYMM(toDateTime(time,'UTC'))) FROM " + table("block")
                + " WHERE time>=? AND time<?"
                + " AND (rowid IN(SELECT assumeNotNull(block_rowid) FROM " + entitySpawnTable
                + " WHERE removed=0 AND block_rowid IS NOT NULL)"
                + " OR (action=" + LookupActions.ENTITY_KILL
                + " AND ifNull(type,0)>0 AND ifNull(data,0)>0 AND ifNull(data,0) IN(SELECT assumeNotNull(kill_rowid) FROM "
                + entitySpawnTable + " WHERE removed=0 AND kill_rowid IS NOT NULL)))";
        collectProtectedPartitions(connection, blockSql, startTime, endTime, protectedPartitions);
        if (!protectedPartitions.unknownPartition) {
            String entitySql = "SELECT DISTINCT toString(toYYYYMM(toDateTime(time,'UTC'))) FROM " + table("entity")
                    + " WHERE time>=? AND time<?"
                    + " AND rowid IN(SELECT assumeNotNull(kill_rowid) FROM " + entitySpawnTable
                    + " WHERE removed=0 AND kill_rowid IS NOT NULL)";
            collectProtectedPartitions(connection, entitySql, startTime, endTime, protectedPartitions);
        }
        return protectedPartitions;
    }

    private void collectProtectedPartitions(Connection connection, String sql, long startTime, long endTime,
            ProtectedPartitions protectedPartitions) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, startTime);
            statement.setLong(2, endTime);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    protectedPartitions.add(resultSet.getString(1));
                }
            }
        }
    }

    private long countPrimaryRows(Connection connection, long startTime, long endTime) throws SQLException {
        return countPrimaryRows(connection, startTime, endTime, "");
    }

    private long countPrimaryRowsInPartitions(Connection connection, long startTime, long endTime, List<String> partitions) throws SQLException {
        StringJoiner partitionList = new StringJoiner(",");
        for (String partition : partitions) {
            partitionList.add(partition);
        }
        return countPrimaryRows(connection, startTime, endTime, " AND toYYYYMM(toDateTime(time,'UTC')) IN(" + partitionList + ")");
    }

    private long countPrimaryRows(Connection connection, long startTime, long endTime, String extraPredicate) throws SQLException {
        long count = 0;
        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            requirePurgeNotCancelled();
            if (!family.isPurgeable()) {
                continue;
            }
            String sql = "SELECT count() FROM " + table(family.getTableName()) + " WHERE time>=? AND time<?" + extraPredicate;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, startTime);
                statement.setLong(2, endTime);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        throw new SQLException("ClickHouse did not return a purge row count");
                    }
                    count += resultSet.getLong(1);
                }
            }
        }
        return count;
    }

    private void deletePrimaryRows(Connection connection, long startTime, long endTime) throws SQLException {
        String sql = "ALTER TABLE " + eventTable + " DELETE WHERE " + ownedEventDataPredicate()
                + " AND family IN(" + ClickHouseSchema.PURGEABLE_FAMILIES + ") AND time>=" + startTime + " AND time<" + endTime
                + MUTATION_SETTINGS;
        execute(connection, sql);
    }

    private long cleanupEntityData(Connection connection, String targetTable, long startTime, long endTime, int worldId) throws SQLException {
        clearMissingReference(connection, "block_rowid", "block_rowid_present", "block");
        clearMissingReference(connection, "kill_rowid", "kill_rowid_present", "entity");

        clearTargets(connection, targetTable);
        String orphanSpawns = "INSERT INTO " + targetTable
                + " SELECT 'entity_spawn',rowid FROM " + table("entity_spawn")
                + " WHERE time>=" + startTime + " AND time<" + endTime + (worldId > 0 ? " AND wid=" + worldId : "")
                + " AND removed=1 AND block_rowid IS NULL AND kill_rowid IS NULL"
                + " AND rowid NOT IN(SELECT assumeNotNull(entity_spawn_rowid) FROM " + table("entity_container") + " WHERE entity_spawn_rowid IS NOT NULL)"
                + " AND rowid NOT IN(SELECT assumeNotNull(entity_spawn_rowid) FROM " + table("entity_interaction") + " WHERE entity_spawn_rowid IS NOT NULL)";
        execute(connection, orphanSpawns);
        long removed = countTargets(connection, targetTable);
        deleteTargets(connection, targetTable);
        return removed;
    }

    private void clearMissingReference(Connection connection, String valueColumn, String presenceColumn, String referencedFamily) throws SQLException {
        String sql = "ALTER TABLE " + eventTable + " UPDATE " + valueColumn + "=NULL," + presenceColumn + "=0"
                + " WHERE family='entity_spawn' AND " + presenceColumn + "=1"
                + " AND " + ownedEventDataPredicate()
                + " AND " + valueColumn + " IS NOT NULL AND " + valueColumn + " NOT IN(SELECT rowid FROM " + table(referencedFamily) + ")"
                + MUTATION_SETTINGS;
        execute(connection, sql);
    }

    private long countTargets(Connection connection, String targetTable) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery("SELECT count() FROM " + targetTable)) {
            if (!resultSet.next()) {
                throw new SQLException("ClickHouse did not return a purge target count");
            }
            return resultSet.getLong(1);
        }
    }

    private void deleteTargets(Connection connection, String targetTable) throws SQLException {
        if (countTargets(connection, targetTable) == 0) {
            return;
        }
        String sql = "ALTER TABLE " + eventTable + " DELETE WHERE " + ownedEventDataPredicate()
                + " AND (family,rowid) IN(SELECT family,rowid FROM " + targetTable + ")" + MUTATION_SETTINGS;
        execute(connection, sql);
    }

    private List<String> findCoveredPartitions(Connection connection, long startTime, long endTime) throws SQLException {
        String sql = "SELECT DISTINCT _partition_id FROM " + eventTable
                + " WHERE family IN(" + ClickHouseSchema.PURGEABLE_FAMILIES + ") AND time>=? AND time<? AND " + ownedEventDataPredicate();
        List<String> partitions = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, startTime);
            statement.setLong(2, endTime);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String partition = resultSet.getString(1);
                    if (coversPartitionMonth(partition, startTime, endTime)) {
                        partitions.add(partition);
                    }
                }
            }
        }
        return partitions;
    }

    private void dropCoveredPartitions(Connection connection, long startTime, long endTime) throws SQLException {
        for (String partition : findCoveredPartitions(connection, startTime, endTime)) {
            if (!hasForeignPartitionRows(connection, partition)) {
                execute(connection, "ALTER TABLE " + eventTable + " DROP PARTITION ID '" + partition + "'");
            }
        }
    }

    private long dropUnprotectedCoveredPartitions(Connection connection, long startTime, long endTime,
            ProtectedPartitions protectedPartitions) throws SQLException {
        if (protectedPartitions.unknownPartition) {
            return 0L;
        }
        List<String> droppable = new ArrayList<>();
        for (String partition : findCoveredPartitions(connection, startTime, endTime)) {
            if (!protectedPartitions.blocks(partition) && !hasForeignPartitionRows(connection, partition)) {
                droppable.add(partition);
            }
        }
        if (droppable.isEmpty()) {
            return 0L;
        }
        long droppedRows = countPrimaryRowsInPartitions(connection, startTime, endTime, droppable);
        for (String partition : droppable) {
            execute(connection, "ALTER TABLE " + eventTable + " DROP PARTITION ID '" + partition + "'");
        }
        return droppedRows;
    }

    private static final class ProtectedPartitions {
        private final Set<String> partitionIds = new HashSet<>();
        private boolean anyProtected;
        private boolean unknownPartition;

        private void add(String partitionId) {
            anyProtected = true;
            if (partitionId != null && partitionId.matches("[0-9]{6}")) {
                partitionIds.add(partitionId);
            }
            else {
                unknownPartition = true;
            }
        }

        private boolean hasProtectedRows() {
            return anyProtected;
        }

        private boolean blocks(String partitionId) {
            return unknownPartition || partitionIds.contains(partitionId);
        }
    }

    private boolean hasForeignPartitionRows(Connection connection, String partitionId) throws SQLException {
        String sql = "SELECT 1 FROM " + eventTable + " WHERE _partition_id=? AND NOT " + ownedEventDataPredicate() + " LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, partitionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private String ownedEventDataPredicate() {
        return "((dataset_id=toUUID('" + datasetId + "') AND producer_id=toUUID('" + producerId + "'))"
                + " OR (dataset_id=toUUID('" + ClickHouseSchema.ZERO_UUID + "') AND write_version<" + ClickHouseSchema.VERSION + "))";
    }

    static boolean coversPartitionMonth(String partitionId, long startTime, long endTime) {
        if (partitionId == null || !partitionId.matches("[0-9]{6}")) {
            return false;
        }
        int year = Integer.parseInt(partitionId.substring(0, 4));
        int month = Integer.parseInt(partitionId.substring(4));
        if (year < 1970 || month < 1 || month > 12) {
            return false;
        }
        YearMonth partitionMonth = YearMonth.of(year, month);
        long monthStart = partitionMonth.atDay(1).atStartOfDay().toEpochSecond(ZoneOffset.UTC);
        long nextMonthStart = partitionMonth.plusMonths(1).atDay(1).atStartOfDay().toEpochSecond(ZoneOffset.UTC);
        return monthStart >= startTime && nextMonthStart <= endTime;
    }

    private void execute(Connection connection, String sql) throws SQLException {
        requirePurgeNotCancelled();
        verifyWriteOwnership(connection);
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private String table(String suffix) {
        return ClickHouseIdentifiers.qualified(databaseName, prefix, suffix);
    }

}
