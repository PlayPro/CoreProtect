package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.World;

import net.coreprotect.database.ConsumerEntitySpawnUpdates;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.EntitySpawnUpdateCoordinator;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.model.entity.EntitySpawnIdentity;
import net.coreprotect.utility.DatabaseUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.WorldUtils;

final class ClickHouseEntitySpawnUpdates implements ConsumerEntitySpawnUpdates {

    private static final String COLUMNS = "rowid,producer_id,if(block_rowid_present=1,block_rowid,NULL) AS block_rowid,if(kill_rowid_present=1,kill_rowid,NULL) AS kill_rowid,uuid,current_wid,current_x,current_y,current_z,yaw,pitch,"
            + ClickHouseSchema.binary("if(entity_data_present=1,entity_data,NULL)", "data")
            + ",removed,batch_sequence,batch_ordinal,time,wid,x AS key_x,z AS key_z";

    private final ClickHouseConsumerWriteBatch owner;
    private final String eventTable;
    private final UUID datasetId;
    private final UUID producerId;
    private final Map<Integer, ClickHouseEntityState> states = new LinkedHashMap<>();
    private final Set<Integer> loadedTrackingRowIds = new HashSet<>();
    private final Set<UUID> loadedUuids = new HashSet<>();
    private final Set<Integer> loadedKillRowIds = new HashSet<>();
    private final Map<Integer, Integer> pendingKillLinks = new LinkedHashMap<>();
    private final EntitySpawnUpdateCoordinator coordinator = new EntitySpawnUpdateCoordinator();
    private boolean closed;

    ClickHouseEntitySpawnUpdates(ClickHouseConsumerWriteBatch owner, String eventTable) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.eventTable = Objects.requireNonNull(eventTable, "eventTable");
        datasetId = owner.database().getDatasetId();
        UUID databaseProducerId = owner.database().getProducerId();
        producerId = databaseProducerId != null
                ? databaseProducerId
                : (datasetId == null ? null : ClickHouseStorageIdentity.producerIdFor(datasetId));
    }

    void beginBatch() {
        ensureOpen();
        clearStateCache();
    }

    void batchPublished() {
        clearStateCache();
    }

    void batchDiscarded() {
        clearStateCache();
    }

    void register(ClickHouseEntityState state) {
        ensureOpen();
        cacheState(state, true);
    }

    Map<Integer, EntitySpawnIdentity> prefetchIdentities(Set<UUID> uuids, Set<Integer> rowIds) throws Exception {
        ensureOpen();
        Map<Integer, EntitySpawnIdentity> identities = new LinkedHashMap<>();
        try {
            loadUuids(uuids, identities);
            loadTrackingRows(rowIds, identities);
        }
        catch (SQLDataException invalidState) {
            if (invalidState.getSuppressed().length != 0) {
                throw invalidState;
            }
            try (Connection connection = owner.openConnection()) {
                identities.clear();
                for (EntitySpawnIdentity identity : EntitySpawnStatement.loadIdentities(connection, uuids).values()) {
                    identities.put(identity.getRowId(), identity);
                }
                identities.putAll(EntitySpawnStatement.loadIdentitiesByRowIds(connection, rowIds));
            }
        }
        return identities;
    }

    @Override
    public void prefetch(List<EntitySpawnData> updates) throws Exception {
        ensureOpen();
        Set<Integer> rowIds = new LinkedHashSet<>();
        Set<UUID> uuids = new LinkedHashSet<>();
        Set<Integer> killRowIds = new LinkedHashSet<>();
        Set<Long> blockRowIds = new LinkedHashSet<>();
        for (EntitySpawnData data : updates) {
            if (data.getTrackingRowId() > 0) {
                rowIds.add(data.getTrackingRowId());
            }
            if (data.getUuid() != null) {
                uuids.add(data.getUuid());
            }
            if (data.getPreviousUuid() != null) {
                uuids.add(data.getPreviousUuid());
            }
            if (data.getKillRowId() > 0) {
                killRowIds.add(data.getKillRowId());
            }
            EntitySpawnData.Operation operation = data.getOperation();
            if (operation == null) {
                continue;
            }
            switch (operation) {
                case ROLLBACK:
                case RESTORE:
                case KILL_ROLLBACK:
                case KILL_RESTORE:
                    addPositive(blockRowIds, data.getBlockRowId());
                    break;
                case COMPOSITE_ROLLBACK:
                case COMPOSITE_RESTORE:
                    addPositive(blockRowIds, data.getBlockRowId());
                    addPositive(blockRowIds, data.getPairedBlockRowId());
                    break;
                default:
                    break;
            }
        }
        try {
            loadUuids(uuids, null);
            loadTrackingRows(rowIds, null);
            loadKillRowIds(killRowIds);
            owner.prefetchBlockTargets(blockRowIds);
        }
        catch (SQLDataException | SQLIntegrityConstraintViolationException exception) {
            if (exception.getSuppressed().length != 0) {
                throw exception;
            }
            // The individual event will handle the bad row without blocking the whole prefetch cohort.
        }
    }

    void linkBlock(int trackingRowId, long blockRowId) throws Exception {
        ClickHouseEntityState state = requireState(trackingRowId);
        if (state.getBlockRowId() != null) {
            throw new PermanentTransitionException("Entity spawn tracking row already has a block link");
        }
        append(trackingRowId, state.withBlockRowId(blockRowId));
    }

    void linkKill(UUID uuid, int killRowId) throws Exception {
        ClickHouseEntityState state = findByUuid(Objects.requireNonNull(uuid, "uuid"), null);
        if (state == null) {
            return;
        }
        int trackingRowId = toTrackingRowId(state.getPointer().getRowId());
        Integer ownerId = pendingKillLinks.putIfAbsent(killRowId, trackingRowId);
        if (ownerId != null && ownerId != trackingRowId) {
            throw new PermanentTransitionException("ClickHouse entity kill row " + killRowId + " already belongs to entity spawn row " + ownerId);
        }
        if (Objects.equals(state.getKillRowId(), killRowId)) {
            return;
        }
        append(trackingRowId, state.withKillRowId(killRowId));
    }

    void validateKillLinks() throws Exception {
        if (pendingKillLinks.isEmpty()) {
            return;
        }
        loadKillRowIds(pendingKillLinks.keySet());
        for (ClickHouseEntityState state : states.values()) {
            Integer ownerId = pendingKillLinks.get(state.getKillRowId());
            if (ownerId != null) {
                rejectDifferentOwner(state, ownerId, "entity kill row " + state.getKillRowId());
            }
        }
    }

    void requireAvailable(UUID uuid, Integer killRowId, Integer allowedTrackingRowId) throws Exception {
        Objects.requireNonNull(uuid, "uuid");
        rejectDifferentOwner(findByUuid(uuid, null), allowedTrackingRowId, "entity UUID " + uuid);
        if (killRowId != null) {
            rejectDifferentOwner(findByKillRowId(killRowId), allowedTrackingRowId, "entity kill row " + killRowId);
        }
    }

    boolean checkpointLocation(int trackingRowId, int worldId, double x, double y, double z, float yaw, float pitch) throws Exception {
        EntitySpawnStatement.requireFiniteCoordinates(x, y, z);
        ClickHouseEntityState state = requireState(trackingRowId);
        if (state.isRemoved()) {
            return false;
        }
        if (!sameBlock(state, worldId, x, y, z)) {
            append(trackingRowId, state.withLocation(worldId, x, y, z, yaw, pitch));
        }
        return true;
    }

    @Override
    public EntitySpawnIdentity apply(EntitySpawnData data) {
        Objects.requireNonNull(data, "data");
        ensureOpen();
        if (!coordinator.begin(data)) {
            return null;
        }
        EntitySpawnIdentity[] createdIdentity = new EntitySpawnIdentity[1];
        try {
            switch (data.getOperation()) {
                case VERIFY:
                    verify(data);
                    break;
                case LOCATION:
                    updateLocation(data);
                    break;
                case REMOVED:
                    owner.executeAtomically("entity_spawn_removal", () -> createdIdentity[0] = remove(data));
                    break;
                case REVIVED:
                    owner.executeAtomically("entity_spawn_revival", () -> revive(data));
                    break;
                default:
                    owner.executeAtomically("entity_spawn_transition", () -> applyTransition(data));
                    break;
            }
            coordinator.applied(data);
        }
        catch (SQLDataException | SQLIntegrityConstraintViolationException exception) {
            if (!data.isLifecycle()) {
                coordinator.permanentTransitionFailed(data, exception);
                ErrorReporter.report(exception);
            }
            else if (!coordinator.rejectedLifecycle(data, exception, DatabaseType.CLICKHOUSE)) {
                coordinator.failed(data);
                Database.handleWriteFailure(exception);
            }
        }
        catch (Exception exception) {
            coordinator.failed(data);
            Database.handleWriteFailure(exception);
        }
        return createdIdentity[0];
    }

    @Override
    public void applyCombined(EntityContainerRollbackUpdate update, Database.SavepointOperation rowUpdate) {
        Objects.requireNonNull(update, "update");
        Objects.requireNonNull(rowUpdate, "rowUpdate");
        EntitySpawnData data = update.getTransition();
        int trackingRowId = data.getTrackingRowId();
        coordinator.beginCombined(update);
        try {
            owner.executeAtomically("entity_container_transition", () -> {
                applyCombinedTransition(data);
                rowUpdate.execute();
            });
            coordinator.combinedApplied(trackingRowId);
        }
        catch (SQLDataException | SQLIntegrityConstraintViolationException exception) {
            coordinator.permanentCombinedFailed(data, exception);
            ErrorReporter.report(exception);
        }
        catch (Exception exception) {
            coordinator.combinedFailed(data);
            Database.handleWriteFailure(exception);
        }
    }

    @Override
    public void identityFound(UUID uuid) {
        coordinator.entityFound(uuid);
    }

    @Override
    public void afterCommit(boolean committed) {
        coordinator.afterCommit(committed);
        clearStateCache();
    }

    @Override
    public void afterRetain() {
        coordinator.afterRetain();
        clearStateCache();
    }

    @Override
    public void afterDiscard() {
        coordinator.afterDiscard();
        clearStateCache();
    }

    @Override
    public void close() {
        if (!closed) {
            afterCommit(false);
            closed = true;
        }
    }

    Checkpoint checkpoint() {
        ensureOpen();
        return new Checkpoint(this);
    }

    void restore(Checkpoint checkpoint) {
        ensureOpen();
        Objects.requireNonNull(checkpoint, "checkpoint");
        replace(states, checkpoint.states);
        replace(loadedTrackingRowIds, checkpoint.loadedTrackingRowIds);
        replace(loadedUuids, checkpoint.loadedUuids);
        replace(loadedKillRowIds, checkpoint.loadedKillRowIds);
        replace(pendingKillLinks, checkpoint.pendingKillLinks);
        coordinator.restore(checkpoint.coordinator);
    }

    private void verify(EntitySpawnData data) throws Exception {
        if (findByUuid(data.getUuid(), false) == null) {
            coordinator.verificationMissing(data);
        }
        else {
            coordinator.verificationFound(data);
        }
    }

    private void updateLocation(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = findByUuid(data.getUuid(), false);
        if (state == null) {
            coordinator.locationMissing(data);
            return;
        }
        ClickHouseEntityState updated = withLocation(state, data.getLocation());
        if (!sameBlock(state, updated.getWorldId(), updated.getX(), updated.getY(), updated.getZ())) {
            append(toTrackingRowId(state.getPointer().getRowId()), updated);
        }
        coordinator.locationFound(data);
    }

    private EntitySpawnIdentity remove(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = findByUuid(data.getUuid(), false);
        if (state != null) {
            append(toTrackingRowId(state.getPointer().getRowId()), withLocation(state, data.getLocation()).withData(null).withRemoved(true));
            return null;
        }
        if (findByUuid(data.getUuid(), true) != null) {
            return null;
        }
        return EntitySpawnStatement.insertTerminalIdentity(owner, data);
    }

    private void revive(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = findByUuid(data.getPreviousUuid(), true);
        if (state == null) {
            state = findByUuid(data.getPreviousUuid(), false);
        }
        if (state != null) {
            requireAvailable(data.getUuid(), null, toTrackingRowId(state.getPointer().getRowId()));
            ClickHouseEntityState revived = withLocation(state.withUuid(data.getUuid()), data.getLocation()).withData(null).withRemoved(false);
            append(toTrackingRowId(state.getPointer().getRowId()), revived);
            coordinator.entityFound(data.getUuid());
        }
        else if (findByUuid(data.getUuid(), false) == null) {
            coordinator.entityMissing(data.getUuid());
        }
        else {
            coordinator.entityFound(data.getUuid());
        }
    }

    private void applyTransition(EntitySpawnData data) throws Exception {
        switch (data.getOperation()) {
            case ROLLBACK:
                applyRollback(data);
                break;
            case RESTORE:
                applyRestore(data);
                break;
            case KILL_ROLLBACK:
                applyKillRollback(data);
                break;
            case KILL_RESTORE:
                applyKillRestore(data);
                break;
            case COMPOSITE_ROLLBACK:
                applyCompositeRollback(data);
                break;
            case COMPOSITE_RESTORE:
                applyCompositeRestore(data);
                break;
            case CLAIM_RELEASE:
                requireState(data.getTrackingRowId());
                coordinator.transitionApplied(data.getTrackingRowId());
                break;
            default:
                break;
        }
    }

    private void applyCombinedTransition(EntitySpawnData data) throws Exception {
        if (!isTransition(data)) {
            throw new PermanentTransitionException("Unsupported combined entity spawn transition " + data.getOperation());
        }
        applyTransition(data);
    }

    private void applyRollback(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = requireState(data.getTrackingRowId());
        ClickHouseEntityState updated = withLocation(state, data.getLocation()).withData(data.getState()).withKillRowId(null).withRemoved(true);
        updateBlockState(data.getBlockRowId(), data.getRolledBack(), LookupActions.ENTITY_SPAWN);
        append(data.getTrackingRowId(), updated);
        coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyRestore(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = requireState(data.getTrackingRowId());
        requireAvailable(data.getUuid(), null, data.getTrackingRowId());
        ClickHouseEntityState updated = withLocation(state.withUuid(data.getUuid()), data.getLocation()).withData(null).withKillRowId(null).withRemoved(false);
        updateBlockState(data.getBlockRowId(), data.getRolledBack(), LookupActions.ENTITY_SPAWN);
        append(data.getTrackingRowId(), updated);
        coordinator.entityFound(data.getUuid());
        coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyKillRollback(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = requireKillState(data);
        requireAvailable(data.getUuid(), null, data.getTrackingRowId());
        ClickHouseEntityState updated = withLocation(state.withUuid(data.getUuid()), data.getLocation()).withData(null).withRemoved(false);
        updateBlockState(data.getBlockRowId(), data.getRolledBack(), LookupActions.ENTITY_KILL);
        append(data.getTrackingRowId(), updated);
        coordinator.entityFound(data.getUuid());
        coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyKillRestore(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = requireKillState(data);
        ClickHouseEntityState updated = withLocation(state, data.getLocation()).withData(null).withRemoved(true);
        updateBlockState(data.getBlockRowId(), data.getRolledBack(), LookupActions.ENTITY_KILL);
        append(data.getTrackingRowId(), updated);
        coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyCompositeRollback(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = requireKillState(data);
        ClickHouseEntityState updated = withLocation(state, data.getLocation()).withData(data.getState()).withRemoved(true);
        updateBlockState(data.getBlockRowId(), 1, LookupActions.ENTITY_SPAWN);
        updateBlockState(data.getPairedBlockRowId(), 1, LookupActions.ENTITY_KILL);
        append(data.getTrackingRowId(), updated);
        coordinator.transitionApplied(data.getTrackingRowId());
    }

    private void applyCompositeRestore(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = requireKillState(data);
        ClickHouseEntityState updated = state.withData(null).withRemoved(true);
        updateBlockState(data.getBlockRowId(), 0, LookupActions.ENTITY_SPAWN);
        updateBlockState(data.getPairedBlockRowId(), 0, LookupActions.ENTITY_KILL);
        append(data.getTrackingRowId(), updated);
        coordinator.transitionApplied(data.getTrackingRowId());
    }

    private ClickHouseEntityState requireKillState(EntitySpawnData data) throws Exception {
        ClickHouseEntityState state = requireState(data.getTrackingRowId());
        if (state.getKillRowId() == null || state.getKillRowId() != data.getKillRowId()) {
            throw new PermanentTransitionException("Entity spawn tracking row does not match kill row " + data.getKillRowId());
        }
        return state;
    }

    private void updateBlockState(long rowId, int rolledBack, int expectedAction) throws Exception {
        if (!owner.updateBlockState(rowId, rolledBack, expectedAction)) {
            throw new PermanentTransitionException("ClickHouse block row " + rowId + " does not match action " + expectedAction);
        }
    }

    private ClickHouseEntityState requireState(int trackingRowId) throws Exception {
        ClickHouseEntityState state = findByRowId(trackingRowId);
        if (state == null) {
            throw new PermanentTransitionException("Missing entity spawn tracking row " + trackingRowId);
        }
        return state;
    }

    private ClickHouseEntityState findByRowId(int trackingRowId) throws Exception {
        if (!loadedTrackingRowIds.contains(trackingRowId)) {
            loadTrackingRows(Collections.singleton(trackingRowId), null);
        }
        return states.get(trackingRowId);
    }

    private ClickHouseEntityState findByUuid(UUID uuid, Boolean removed) throws Exception {
        Objects.requireNonNull(uuid, "uuid");
        if (!loadedUuids.contains(uuid)) {
            loadUuids(Collections.singleton(uuid), null);
        }
        ClickHouseEntityState match = null;
        for (ClickHouseEntityState state : states.values()) {
            if (matches(state, uuid, removed)) {
                if (match != null) {
                    throw new PermanentTransitionException("ClickHouse entity UUID resolves to multiple tracking rows: " + uuid);
                }
                match = state;
            }
        }
        return match;
    }

    private ClickHouseEntityState findByKillRowId(int killRowId) throws Exception {
        if (!loadedKillRowIds.contains(killRowId)) {
            loadKillRowIds(Collections.singleton(killRowId));
        }
        ClickHouseEntityState match = null;
        for (ClickHouseEntityState state : states.values()) {
            if (Objects.equals(state.getKillRowId(), killRowId)) {
                if (match != null) {
                    throw new PermanentTransitionException("ClickHouse kill row resolves to multiple entity spawn rows: " + killRowId);
                }
                match = state;
            }
        }
        return match;
    }

    private void loadTrackingRows(Set<Integer> rowIds, Map<Integer, EntitySpawnIdentity> identities) throws Exception {
        loadValues("rowid", missing(rowIds, loadedTrackingRowIds), "", identities);
        loadedTrackingRowIds.addAll(rowIds);
    }

    private void loadUuids(Set<UUID> uuids, Map<Integer, EntitySpawnIdentity> identities) throws Exception {
        List<UUID> missing = missing(uuids, loadedUuids);
        List<String> values = new ArrayList<>(missing.size());
        for (UUID uuid : missing) {
            values.add(uuid.toString());
        }
        loadValues("uuid", values, "", identities);
        loadedUuids.addAll(uuids);
    }

    private void loadKillRowIds(Set<Integer> killRowIds) throws Exception {
        loadValues("kill_rowid", missing(killRowIds, loadedKillRowIds), " AND kill_rowid_present=1", null);
        loadedKillRowIds.addAll(killRowIds);
    }

    private void loadValues(String column, List<?> values, String additionalFilter, Map<Integer, EntitySpawnIdentity> identities) throws Exception {
        if (values.isEmpty()) {
            return;
        }
        try (Connection connection = owner.openConnection()) {
            for (int offset = 0; offset < values.size(); offset += ClickHouseConsumerWriteBatch.ENTITY_BATCH_SIZE) {
                List<?> batch = values.subList(offset, Math.min(offset + ClickHouseConsumerWriteBatch.ENTITY_BATCH_SIZE, values.size()));
                StringJoiner placeholders = new StringJoiner(",");
                for (int ignored = 0; ignored < batch.size(); ignored++) {
                    placeholders.add("?");
                }
                String filter = column + " IN(" + placeholders + ")";
                boolean mutable = !column.equals("rowid");
                String sql = "SELECT " + COLUMNS + (identities == null ? "" : ",origin_x,origin_y,origin_z")
                        + " FROM " + eventTable + " FINAL"
                        + (mutable ? ClickHouseSchema.entitySpawnPrewhere(eventTable, filter) : "")
                        + " WHERE family=? AND lookup_kind=0 AND origin_x IS NOT NULL"
                        + " AND (dataset_id=toUUID(?) OR (dataset_id=toUUID('" + ClickHouseSchema.ZERO_UUID + "') AND write_version<" + ClickHouseSchema.VERSION + "))"
                        + " AND " + filter + additionalFilter;
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    int parameter = 1;
                    if (mutable) {
                        for (Object value : batch) {
                            statement.setObject(parameter++, value);
                        }
                    }
                    statement.setString(parameter++, ClickHouseFamily.ENTITY_SPAWN.getTableName());
                    statement.setString(parameter++, Objects.requireNonNull(datasetId, "datasetId").toString());
                    for (Object value : batch) {
                        statement.setObject(parameter++, value);
                    }
                    try (ResultSet resultSet = statement.executeQuery()) {
                        while (resultSet.next()) {
                            ClickHouseEntityState state = readState(resultSet);
                            cacheState(state, false);
                            if (identities != null) {
                                int id = toTrackingRowId(state.getPointer().getRowId());
                                identities.put(id, new EntitySpawnIdentity(id, state.getUuid(), state.getPointer().getWorldId(),
                                        resultSet.getDouble("origin_x"), resultSet.getDouble("origin_y"), resultSet.getDouble("origin_z"), state.getBlockRowId() != null));
                            }
                        }
                    }
                }
            }
        }
    }

    private static <T> List<T> missing(Set<T> requested, Set<T> loaded) {
        List<T> values = new ArrayList<>(requested.size());
        for (T value : requested) {
            if (!loaded.contains(value)) {
                values.add(value);
            }
        }
        return values;
    }

    private static void addPositive(Set<Long> values, long value) {
        if (value > 0) {
            values.add(value);
        }
    }

    private static void rejectDifferentOwner(ClickHouseEntityState owner, Integer allowedTrackingRowId, String identity) throws SQLException {
        if (owner == null) {
            return;
        }
        int ownerRowId = toTrackingRowId(owner.getPointer().getRowId());
        if (allowedTrackingRowId == null || ownerRowId != allowedTrackingRowId) {
            throw new PermanentTransitionException("ClickHouse " + identity + " already belongs to entity spawn row " + ownerRowId);
        }
    }

    private ClickHouseEntityState readState(ResultSet resultSet) throws Exception {
        int rowId;
        try {
            rowId = toTrackingRowId(resultSet.getLong("rowid"));
        }
        catch (IllegalStateException exception) {
            throw new SQLDataException("Invalid ClickHouse entity spawn row ID", exception);
        }
        ClickHouseEventPointer pointer;
        try {
            UUID resolvedProducerId = resolveProducerId(resultSet.getString("producer_id"));
            pointer = new ClickHouseEventPointer(datasetId, ClickHouseFamily.ENTITY_SPAWN, resolvedProducerId, resultSet.getLong("batch_sequence"), resultSet.getInt("batch_ordinal"), rowId, (int) resultSet.getLong("time"), resultSet.getInt("wid"), resultSet.getInt("key_x"), resultSet.getInt("key_z"));
        }
        catch (IllegalArgumentException exception) {
            throw new SQLDataException("Invalid ClickHouse entity spawn event pointer for row " + rowId, exception);
        }
        byte[] data = DatabaseUtils.getBytes(resultSet, "data");
        return new ClickHouseEntityState(pointer, nullableLong(resultSet, "block_rowid"), nullableInteger(resultSet, "kill_rowid"), UUID.fromString(resultSet.getString("uuid")), resultSet.getInt("current_wid"), resultSet.getDouble("current_x"), resultSet.getDouble("current_y"), resultSet.getDouble("current_z"), resultSet.getFloat("yaw"), resultSet.getFloat("pitch"), data, resultSet.getInt("removed") == 1);
    }

    private UUID resolveProducerId(String rawProducerId) {
        if (rawProducerId == null || rawProducerId.isEmpty() || ClickHouseSchema.ZERO_UUID.equals(rawProducerId)) {
            return Objects.requireNonNull(producerId, "producerId");
        }
        UUID parsed = UUID.fromString(rawProducerId);
        return parsed.getMostSignificantBits() == 0L && parsed.getLeastSignificantBits() == 0L
                ? Objects.requireNonNull(producerId, "producerId")
                : parsed;
    }

    private void append(int trackingRowId, ClickHouseEntityState state) throws SQLException {
        if (toTrackingRowId(state.getPointer().getRowId()) != trackingRowId) {
            throw new PermanentTransitionException("ClickHouse entity state does not match tracking row " + trackingRowId);
        }
        owner.requireBatch().addEntityState(state);
        cacheState(state, true);
    }


    private void cacheState(ClickHouseEntityState state, boolean replace) {
        int rowId = toTrackingRowId(state.getPointer().getRowId());
        if (replace) {
            states.put(rowId, state);
        }
        else {
            states.putIfAbsent(rowId, state);
        }
        loadedTrackingRowIds.add(rowId);
    }

    private void clearStateCache() {
        states.clear();
        loadedTrackingRowIds.clear();
        loadedUuids.clear();
        loadedKillRowIds.clear();
        pendingKillLinks.clear();
    }

    private static boolean isTransition(EntitySpawnData data) {
        EntitySpawnData.Operation operation = data.getOperation();
        return operation == EntitySpawnData.Operation.ROLLBACK || operation == EntitySpawnData.Operation.RESTORE || operation == EntitySpawnData.Operation.KILL_ROLLBACK || operation == EntitySpawnData.Operation.KILL_RESTORE || operation == EntitySpawnData.Operation.COMPOSITE_ROLLBACK || operation == EntitySpawnData.Operation.COMPOSITE_RESTORE || operation == EntitySpawnData.Operation.CLAIM_RELEASE;
    }

    private static boolean matches(ClickHouseEntityState state, UUID uuid, Boolean removed) {
        return state.getUuid().equals(uuid) && (removed == null || state.isRemoved() == removed);
    }

    private static ClickHouseEntityState withLocation(ClickHouseEntityState state, Location location) throws SQLDataException {
        if (location == null) {
            return state;
        }
        EntitySpawnStatement.requireFiniteCoordinates(location.getX(), location.getY(), location.getZ());
        World world;
        try {
            world = location.getWorld();
        }
        catch (IllegalArgumentException unloadedWorld) {
            return state;
        }
        return world == null ? state : state.withLocation(WorldUtils.getWorldId(world.getName()), location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch());
    }

    private static boolean sameBlock(ClickHouseEntityState state, int worldId, double x, double y, double z) {
        return state.getWorldId() == worldId && Math.floor(state.getX()) == Math.floor(x)
                && Math.floor(state.getY()) == Math.floor(y) && Math.floor(state.getZ()) == Math.floor(z);
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        Object value = resultSet.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    private static Integer nullableInteger(ResultSet resultSet, String column) throws SQLException {
        Object value = resultSet.getObject(column);
        return value == null ? null : ((Number) value).intValue();
    }

    private static int toTrackingRowId(long rowId) {
        if (rowId < 1 || rowId > Integer.MAX_VALUE) {
            throw new IllegalStateException("ClickHouse entity spawn row ID is outside CoreProtect's signed integer compatibility range");
        }
        return (int) rowId;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("ClickHouse entity spawn updates are closed");
        }
    }

    private static <K, V> void replace(Map<K, V> target, Map<K, V> source) {
        target.clear();
        target.putAll(source);
    }

    private static <E> void replace(Set<E> target, Set<E> source) {
        target.clear();
        target.addAll(source);
    }

    static final class Checkpoint {

        private final Map<Integer, ClickHouseEntityState> states;
        private final Set<Integer> loadedTrackingRowIds;
        private final Set<UUID> loadedUuids;
        private final Set<Integer> loadedKillRowIds;
        private final Map<Integer, Integer> pendingKillLinks;
        private final EntitySpawnUpdateCoordinator.Checkpoint coordinator;

        private Checkpoint(ClickHouseEntitySpawnUpdates updates) {
            states = new LinkedHashMap<>(updates.states);
            loadedTrackingRowIds = new HashSet<>(updates.loadedTrackingRowIds);
            loadedUuids = new HashSet<>(updates.loadedUuids);
            loadedKillRowIds = new HashSet<>(updates.loadedKillRowIds);
            pendingKillLinks = new LinkedHashMap<>(updates.pendingKillLinks);
            coordinator = updates.coordinator.checkpoint();
        }
    }

    private static final class PermanentTransitionException extends SQLIntegrityConstraintViolationException {

        private static final long serialVersionUID = 1L;

        private PermanentTransitionException(String message) {
            super(message);
        }
    }

}
