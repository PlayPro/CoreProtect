package net.coreprotect.api;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

import org.bukkit.entity.EntityType;

import net.coreprotect.api.result.EntityResult;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.database.statement.EntityStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.entity.EntitySpawnIdentity;
import net.coreprotect.model.entity.EntitySpawnRecord;
import net.coreprotect.utility.WorldUtils;

/**
 * Provides API methods for looking up entity spawn and kill events.
 */
public class EntityAPI {

    private EntityAPI() {
        throw new IllegalStateException("API class");
    }

    /**
     * Performs a typed entity lookup, matching original or persisted current/final spawn locations.
     *
     * @param options
     *            Lookup options
     * @return List of entity results at their original event locations
     */
    public static List<EntityResult> performLookup(LookupOptions options) {
        return LookupFilter.execute(options, (connection, filter, selected, result) -> {
            boolean snapshot = filter.beginDuckDBSnapshot(connection);
            try {
                String userColumn = ConfigHandler.databaseType.getUserColumn();
                StringBuilder query = new StringBuilder("SELECT entity_rows.time AS time,entity_rows." + userColumn + " AS " + userColumn
                        + ",entity_rows.wid AS wid,entity_rows.x AS x,entity_rows.y AS y,entity_rows.z AS z,"
                        + "entity_rows.type AS type,entity_rows.action AS action,entity_rows.rolled_back AS rolled_back,entity_rows.data AS data FROM ");
                query.append(filter.entityTable(connection, "entity_rows"));
                query.append(' ');
                filter.appendEntityWhere(connection, query, "entity_rows");
                filter.appendRollbackWhere(query, "entity_rows", false);
                int[] actions = selected.getEntityActions().isEmpty()
                        ? new int[] { LookupActions.ENTITY_KILL, LookupActions.ENTITY_SPAWN }
                        : selected.getEntityActions().stream().mapToInt(EntityAction::id).toArray();
                LookupFilter.appendActionWhere(query, "entity_rows", actions);
                if (!selected.getIncludeEntities().isEmpty()) {
                    query.append(" AND ").append(entityPredicate(selected.getIncludeEntities()));
                }
                if (!selected.getExcludeEntities().isEmpty()) {
                    query.append(" AND NOT ").append(entityPredicate(selected.getExcludeEntities()));
                }
                appendVictimFilters(connection, query, selected);
                query.append(" ORDER BY ").append(ConfigHandler.getDescendingEventOrder().replace("time", "entity_rows.time").replace("rowid", "entity_rows.rowid"));
                filter.appendLimit(query);

                List<EntityRow> rows = new ArrayList<>();
                Set<Integer> spawnRowIds = new LinkedHashSet<>();
                Set<Integer> killRowIds = new LinkedHashSet<>();
                try (PreparedStatement statement = connection.prepareStatement(query.toString())) {
                    filter.bindTrackedEntity(statement, 1);
                    try (ResultSet results = statement.executeQuery()) {
                        while (results.next()) {
                            int type = results.getInt("type");
                            boolean typeNull = results.wasNull();
                            int action = results.getInt("action");
                            long rawData = results.getLong("data");
                            int dataId = !results.wasNull() && rawData > 0 && rawData <= Integer.MAX_VALUE ? (int) rawData : 0;
                            rows.add(new EntityRow(
                                    results.getLong("time"),
                                    UserStatement.getName(connection, results.getInt("user")),
                                    WorldUtils.getWorldName(results.getInt("wid")),
                                    results.getInt("x"),
                                    results.getInt("y"),
                                    results.getInt("z"),
                                    type,
                                    typeNull,
                                    action,
                                    results.getInt("rolled_back"),
                                    dataId
                            ));
                            if (dataId > 0) {
                                if (action == LookupActions.ENTITY_SPAWN) {
                                    spawnRowIds.add(dataId);
                                }
                                else if (action == LookupActions.ENTITY_KILL && !typeNull && type > 0) {
                                    killRowIds.add(dataId);
                                }
                            }
                        }
                    }
                }

                Map<Integer, EntitySpawnIdentity> spawnIdentities = spawnRowIds.isEmpty()
                        ? Collections.emptyMap()
                        : EntitySpawnStatement.loadIdentitiesByRowIds(connection, spawnRowIds);
                Map<Integer, EntitySpawnRecord> killRecords = killRowIds.isEmpty()
                        ? Collections.emptyMap()
                        : EntitySpawnStatement.loadRecordsByKillRowIds(connection, killRowIds);
                Set<Integer> unlinkedKillRowIds = new LinkedHashSet<>();
                for (Integer killRowId : killRowIds) {
                    if (!killRecords.containsKey(killRowId)) {
                        unlinkedKillRowIds.add(killRowId);
                    }
                }
                Map<Integer, List<Object>> killData = unlinkedKillRowIds.isEmpty()
                        ? Collections.emptyMap()
                        : EntityStatement.loadData(connection, unlinkedKillRowIds);

                for (EntityRow row : rows) {
                    UUID entityId = resolveEntityId(row, spawnIdentities, killRecords, killData);
                    String victim = resolveVictim(connection, row);
                    result.add(new EntityResult(
                            row.time, row.username, row.worldName, row.x, row.y, row.z,
                            row.type, row.action, row.rolledBack, entityId, victim
                    ));
                }
            }
            finally {
                filter.endDuckDBSnapshot(connection, snapshot);
            }
        });
    }

    private static String resolveVictim(Connection connection, EntityRow row) {
        if (row.action != LookupActions.ENTITY_KILL || row.typeNull || row.type != 0 || row.dataId <= 0) {
            return null;
        }
        String name = UserStatement.getName(connection, row.dataId);
        return name == null || name.isEmpty() ? null : name;
    }

    private static void appendVictimFilters(Connection connection, StringBuilder query, LookupOptions options) throws SQLException {
        if (!options.getVictims().isEmpty()) {
            String ids = victimIds(connection, options.getVictims());
            if (ids.isEmpty()) {
                query.append(" AND 1 = 0");
            }
            else {
                query.append(" AND entity_rows.action=").append(LookupActions.ENTITY_KILL)
                        .append(" AND entity_rows.type=0 AND entity_rows.data IN (").append(ids).append(')');
            }
        }
        if (!options.getExcludeVictims().isEmpty()) {
            String ids = victimIds(connection, options.getExcludeVictims());
            if (!ids.isEmpty()) {
                query.append(" AND NOT (COALESCE(entity_rows.action,0)=").append(LookupActions.ENTITY_KILL)
                        .append(" AND COALESCE(entity_rows.type,1)=0 AND COALESCE(entity_rows.data,0) IN (").append(ids).append("))");
            }
        }
    }

    private static String victimIds(Connection connection, List<String> names) throws SQLException {
        Set<Integer> resolved = new LinkedHashSet<>();
        for (String name : names) {
            int id = UserStatement.findId(connection, name);
            if (id > 0) {
                resolved.add(id);
            }
        }
        StringJoiner ids = new StringJoiner(",");
        for (Integer id : resolved) {
            ids.add(Integer.toString(id));
        }
        return ids.toString();
    }

    private static UUID resolveEntityId(EntityRow row, Map<Integer, EntitySpawnIdentity> spawnIdentities,
                                        Map<Integer, EntitySpawnRecord> killRecords, Map<Integer, List<Object>> killData) {
        if (row.dataId <= 0) {
            return null;
        }
        if (row.action == LookupActions.ENTITY_SPAWN) {
            EntitySpawnIdentity identity = spawnIdentities.get(row.dataId);
            return identity == null ? null : identity.getUuid();
        }
        if (row.action == LookupActions.ENTITY_KILL && !row.typeNull && row.type > 0) {
            EntitySpawnRecord record = killRecords.get(row.dataId);
            if (record != null) {
                return record.getUuid();
            }
            return parseEntityUuid(killData.get(row.dataId));
        }
        return null;
    }

    private static UUID parseEntityUuid(List<Object> data) {
        if (data == null || data.size() <= 7 || !(data.get(7) instanceof String)) {
            return null;
        }
        try {
            return UUID.fromString((String) data.get(7));
        }
        catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static final class EntityRow {
        private final long time;
        private final String username;
        private final String worldName;
        private final int x;
        private final int y;
        private final int z;
        private final int type;
        private final boolean typeNull;
        private final int action;
        private final int rolledBack;
        private final int dataId;

        private EntityRow(long time, String username, String worldName, int x, int y, int z, int type, boolean typeNull, int action, int rolledBack, int dataId) {
            this.time = time;
            this.username = username;
            this.worldName = worldName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.type = type;
            this.typeNull = typeNull;
            this.action = action;
            this.rolledBack = rolledBack;
            this.dataId = dataId;
        }
    }

    private static String entityPredicate(List<EntityType> entities) {
        StringJoiner names = new StringJoiner(",");
        for (EntityType entity : entities) {
            String name = entity.name().toLowerCase(Locale.ROOT);
            names.add("'" + name + "'");
            names.add("'minecraft:" + name + "'");
        }
        String predicate = "entity_rows.type IN (SELECT id FROM " + ConfigHandler.prefix + "entity_map WHERE LOWER(entity) IN (" + names + "))";
        if (entities.contains(EntityType.PLAYER)) {
            predicate += " OR (entity_rows.action=" + LookupActions.ENTITY_KILL + " AND entity_rows.type=0)";
        }
        return "(" + predicate + ")";
    }
}
