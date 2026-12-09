package net.coreprotect.database;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.model.action.LookupActions;

/**
 * Selects the rows that one /co purge removes on the relational backends (SQLite, MySQL, DuckDB).
 *
 * <p>
 * co_entity has no world or type column: each row belongs to the co_block kill row whose data column holds its
 * rowid. The statements built here remove co_entity rows through those kill rows, so a scoped purge never leaves
 * entity data behind without the kill row that references it. Player kills also use the kill action, but they
 * store type 0 and a user id in data, so they are never treated as co_entity references.
 */
public final class PurgeFilter {

    private final long timeStart;
    private final long timeEnd;
    private final int worldId;
    private final Integer[] radius;
    private final List<Integer> blockTypes;
    private final List<Integer> entityTypes;
    private final List<Integer> excludedEntityTypes;
    private final boolean killsOnly;

    /**
     * @param timeStart
     *            the oldest time (inclusive) to purge
     * @param timeEnd
     *            the newest time (exclusive) to purge
     * @param worldId
     *            the world to purge, or 0 for every world
     * @param radius
     *            the area to purge, as returned by CommandParser.parseRadius, or null for the whole world. It limits
     *            co_block rows only, so it counts as a restriction that leaves the other tables untouched.
     * @param blockTypes
     *            material ids (i:) that restrict the purge to those co_block rows, or an empty list
     * @param entityTypes
     *            entity type ids (i:) that restrict the purge to kills of those types, or an empty list
     * @param excludedEntityTypes
     *            entity type ids (e:) whose kills the purge keeps, or an empty list
     * @param killsOnly
     *            true (a:kill) to restrict the purge to kill rows
     */
    public PurgeFilter(long timeStart, long timeEnd, int worldId, Integer[] radius, List<Integer> blockTypes, List<Integer> entityTypes, List<Integer> excludedEntityTypes, boolean killsOnly) {
        this.timeStart = timeStart;
        this.timeEnd = timeEnd;
        this.worldId = worldId;
        this.radius = radius == null ? null : radius.clone();
        this.blockTypes = List.copyOf(blockTypes);
        this.entityTypes = List.copyOf(entityTypes);
        this.excludedEntityTypes = List.copyOf(excludedEntityTypes);
        this.killsOnly = killsOnly;
    }

    public long startTime() {
        return timeStart;
    }

    public long endTime() {
        return timeEnd;
    }

    public int worldId() {
        return worldId;
    }

    public List<Integer> blockTypes() {
        return blockTypes;
    }

    /**
     * Returns whether the purge is limited to selected co_block rows, which leaves the other tables untouched.
     */
    private boolean restrictsTables() {
        return radius != null || !blockTypes.isEmpty() || !entityTypes.isEmpty() || !excludedEntityTypes.isEmpty() || killsOnly;
    }

    /**
     * Returns whether the purge removes co_block kill rows. A restriction to materials alone keeps every kill row.
     */
    public boolean removesKills() {
        return blockTypes.isEmpty() || !entityTypes.isEmpty() || killsOnly;
    }

    /**
     * Returns whether co_entity rows can be removed by time alone. This holds when every kill row in the time range
     * is purged, because a co_entity row always has the same time as its kill row.
     */
    public boolean purgesEntitiesByTime() {
        return worldId <= 0 && !restrictsTables();
    }

    /**
     * Builds the condition that matches the rows this purge removes from a table.
     *
     * @param table
     *            the table name without prefix
     * @return the SQL condition, or null when the purge keeps every row of the table
     */
    public String deleteCondition(String table) {
        return deleteCondition(table, ConfigHandler.prefix);
    }

    public String deleteCondition(String table, String prefix) {
        String safePrefix = safePrefix(prefix);
        if (table.equals("block")) {
            return blockCondition("", safePrefix);
        }
        if (table.equals("entity")) {
            if (!purgesEntitiesByTime()) {
                return null;
            }
            return timeCondition("") + " AND " + activeEntityNotExists(safePrefix, safePrefix + "entity.rowid");
        }
        if (!PurgePolicy.isPurgeable(table) || restrictsTables()) {
            return null;
        }
        if (worldId <= 0) {
            return timeCondition("");
        }
        if (!PurgePolicy.isWorldScoped(table)) {
            return null;
        }
        return timeCondition("") + " AND wid = " + worldId;
    }

    /**
     * Builds the SQLite rebuild copy condition that keeps rows not removed by this purge while guarding NULL column
     * values and avoiding subquery evaluation on rows outside the purge time range.
     *
     * @param table
     *            the table name without prefix
     * @param prefix
     *            the table prefix for entity_spawn active-tracking retention
     * @return the SQL retention condition, or null when the purge keeps every row of the table
     */
    public String retainCondition(String table, String prefix) {
        String safePrefix = safePrefix(prefix);
        if (table.equals("block")) {
            return "CASE WHEN " + timeCondition("") + " THEN NOT COALESCE((" + blockExtraConditions("", safePrefix) + "), 0) ELSE 1 END";
        }
        if (table.equals("entity")) {
            if (!purgesEntitiesByTime()) {
                return null;
            }
            return "CASE WHEN " + timeCondition("") + " THEN NOT COALESCE((" + activeEntityNotExists(safePrefix, safePrefix + "entity.rowid") + "), 0) ELSE 1 END";
        }
        if (!PurgePolicy.isPurgeable(table) || restrictsTables()) {
            return null;
        }
        if (worldId <= 0) {
            return "NOT COALESCE((" + timeCondition("") + "), 0)";
        }
        if (!PurgePolicy.isWorldScoped(table)) {
            return null;
        }
        return "CASE WHEN " + timeCondition("") + " THEN NOT COALESCE((wid = " + worldId + "), 0) ELSE 1 END";
    }

    public String unreferencedSpawnCondition(String prefix) {
        String safePrefix = safePrefix(prefix);
        String spawn = safePrefix + "entity_spawn";
        return timeCondition("") + (worldId > 0 ? " AND wid = " + worldId : "")
                + " AND removed=1 AND block_rowid IS NULL AND kill_rowid IS NULL"
                + " AND NOT EXISTS (SELECT 1 FROM " + safePrefix + "entity_container WHERE entity_spawn_rowid=" + spawn + ".rowid)"
                + " AND NOT EXISTS (SELECT 1 FROM " + safePrefix + "entity_interaction WHERE entity_spawn_rowid=" + spawn + ".rowid)";
    }

    /**
     * Builds the condition that matches the co_block rows this purge removes.
     *
     * @param qualifier
     *            the table alias to prefix each column with, such as "b.", or an empty string
     * @param prefix
     *            the table prefix for entity_spawn active-tracking retention
     * @return the SQL condition
     */
    private String blockCondition(String qualifier, String prefix) {
        String safePrefix = safePrefix(prefix);
        return timeCondition(qualifier) + " AND " + blockExtraConditions(qualifier, safePrefix);
    }

    private String blockExtraConditions(String qualifier, String safePrefix) {
        String blockRef = qualifier.isEmpty() ? safePrefix + "block." : qualifier;
        StringBuilder condition = new StringBuilder();
        if (worldId > 0) {
            appendAnd(condition, qualifier + "wid = " + worldId);
        }
        if (radius != null) {
            appendAnd(condition, qualifier + "x >= " + radius[1] + " AND " + qualifier + "x <= " + radius[2]);
            if (radius[3] != null) {
                appendAnd(condition, qualifier + "y >= " + radius[3] + " AND " + qualifier + "y <= " + radius[4]);
            }
            appendAnd(condition, qualifier + "z >= " + radius[5] + " AND " + qualifier + "z <= " + radius[6]);
        }

        List<String> restrictions = new ArrayList<>();
        if (!blockTypes.isEmpty()) {
            restrictions.add("(" + qualifier + "action NOT IN(" + LookupActions.ENTITY_KILL + "," + LookupActions.ENTITY_SPAWN + ") AND " + qualifier + "type IN(" + joinIds(blockTypes) + "))");
        }
        if (!entityTypes.isEmpty()) {
            restrictions.add("(" + qualifier + "action = " + LookupActions.ENTITY_KILL + " AND " + qualifier + "type IN(" + joinIds(entityTypes) + "))");
        }
        else if (killsOnly) {
            restrictions.add(qualifier + "action = " + LookupActions.ENTITY_KILL);
        }
        if (!restrictions.isEmpty()) {
            appendAnd(condition, "(" + String.join(" OR ", restrictions) + ")");
        }

        if (!excludedEntityTypes.isEmpty()) {
            appendAnd(condition, "NOT (" + qualifier + "action = " + LookupActions.ENTITY_KILL + " AND " + qualifier + "type IN(" + joinIds(excludedEntityTypes) + "))");
        }
        appendAnd(condition, activeBlockNotExists(safePrefix, blockRef));
        return condition.toString();
    }

    private static void appendAnd(StringBuilder condition, String clause) {
        if (condition.length() > 0) {
            condition.append(" AND ");
        }
        condition.append(clause);
    }

    /**
     * Builds the MySQL or DuckDB statement that deletes the co_entity rows of the kill rows this purge removes. Run it
     * before the co_block delete, while those kill rows still exist.
     *
     * @param databaseType
     *            the MySQL or DuckDB backend
     * @param prefix
     *            the table prefix
     * @return the SQL statement
     */
    public String deleteEntitiesOfPurgedKills(DatabaseType databaseType, String prefix) {
        String safePrefix = safePrefix(prefix);
        if (databaseType.isMySQL()) {
            // The join form avoids a dependent subquery on MySQL 5.7 and MariaDB.
            return "DELETE e FROM " + safePrefix + "entity AS e INNER JOIN " + safePrefix + "block AS b ON b.data = e.rowid WHERE "
                    + killReference("b.") + " AND " + blockCondition("b.", safePrefix);
        }
        return "DELETE FROM " + safePrefix + "entity WHERE rowid IN(SELECT data FROM " + safePrefix + "block WHERE "
                + killReference("") + " AND " + blockCondition("", safePrefix) + ")";
    }

    /**
     * Builds the SQLite copy condition that keeps the co_entity rows outside the purge time range, and those inside it
     * that a retained kill row or active tracked entity still references.
     *
     * @param retainedBlockTable
     *            the co_block table that holds the rows the purge keeps
     * @return the SQL condition
     */
    public String entityRetainCondition(String retainedBlockTable) {
        return entityRetainCondition(retainedBlockTable, ConfigHandler.prefix);
    }

    /**
     * Builds the SQLite copy condition that keeps the co_entity rows outside the purge time range, and those inside it
     * that a retained kill row or active tracked entity still references.
     *
     * @param retainedBlockTable
     *            the co_block table that holds the rows the purge keeps
     * @param entitySpawnPrefix
     *            the table prefix for entity_spawn active-tracking retention
     * @return the SQL condition
     */
    public String entityRetainCondition(String retainedBlockTable, String entitySpawnPrefix) {
        String safePrefix = safePrefix(entitySpawnPrefix);
        return "NOT (" + timeCondition("") + ") OR rowid IN(" + killReferences(retainedBlockTable)
                + ") OR EXISTS (SELECT 1 FROM " + safePrefix + "entity_spawn AS es WHERE es.removed = 0 AND es.kill_rowid = "
                + safePrefix + "entity.rowid)";
    }

    /**
     * Builds the statement that deletes co_entity rows inside the purge time range that no kill row or active tracked
     * entity references.
     *
     * @param entityTable
     *            the co_entity table to clean
     * @param blockTable
     *            the co_block table that holds the kill rows
     * @return the SQL statement
     */
    public String deleteUnreferencedEntities(String entityTable, String blockTable) {
        return deleteUnreferencedEntities(entityTable, blockTable, ConfigHandler.prefix);
    }

    /**
     * Builds the statement that deletes co_entity rows inside the purge time range that no kill row or active tracked
     * entity references.
     *
     * @param entityTable
     *            the co_entity table to clean
     * @param blockTable
     *            the co_block table that holds the kill rows
     * @param entitySpawnPrefix
     *            the table prefix for entity_spawn active-tracking retention
     * @return the SQL statement
     */
    public String deleteUnreferencedEntities(String entityTable, String blockTable, String entitySpawnPrefix) {
        String safePrefix = safePrefix(entitySpawnPrefix);
        return "DELETE FROM " + entityTable + " WHERE " + timeCondition("") + " AND rowid NOT IN("
                + killReferences(blockTable) + ") AND " + activeEntityNotExists(safePrefix, entityTable + ".rowid");
    }

    /**
     * Builds the MySQL statements that prepare an orphan sweep: a temporary table of the co_entity ids that kill rows
     * or active tracked entities reference. The table avoids an anti-join on the unindexed co_block.data column.
     *
     * @param prefix
     *            the table prefix
     * @return the SQL statements, in order
     */
    public static List<String> mysqlOrphanSweepSetup(String prefix) {
        String safePrefix = safePrefix(prefix);
        String keepTable = safePrefix + "entity_keep";
        List<String> statements = new ArrayList<>();
        statements.add("DROP TEMPORARY TABLE IF EXISTS " + keepTable);
        statements.add("CREATE TEMPORARY TABLE " + keepTable + " (rowid INT NOT NULL PRIMARY KEY) ENGINE=InnoDB");
        statements.add("INSERT IGNORE INTO " + keepTable + " (rowid) " + killReferences(safePrefix + "block"));
        statements.add("INSERT IGNORE INTO " + keepTable + " (rowid) SELECT kill_rowid FROM " + safePrefix + "entity_spawn WHERE removed = 0 AND kill_rowid IS NOT NULL");
        return statements;
    }

    /**
     * Builds the MySQL statement that deletes co_entity rows no kill row references, such as rows left by earlier
     * world purges. Run {@link #mysqlOrphanSweepSetup(String)} first.
     *
     * <p>
     * Only rows inside the purge time range are deleted. Another installation sharing the database can write a kill
     * after the setup snapshot, but its co_entity row gets the current time, which is always newer than the range.
     *
     * @param prefix
     *            the table prefix
     * @return the SQL statement
     */
    public String mysqlOrphanSweepDelete(String prefix) {
        String safePrefix = safePrefix(prefix);
        return "DELETE e FROM " + safePrefix + "entity AS e LEFT JOIN " + safePrefix + "entity_keep AS k ON k.rowid = e.rowid WHERE k.rowid IS NULL AND " + timeCondition("e.");
    }

    /**
     * Builds the MySQL statement that drops the temporary table of an orphan sweep.
     *
     * @param prefix
     *            the table prefix
     * @return the SQL statement
     */
    public static String mysqlOrphanSweepTeardown(String prefix) {
        return "DROP TEMPORARY TABLE IF EXISTS " + safePrefix(prefix) + "entity_keep";
    }

    private static String safePrefix(String prefix) {
        return prefix == null ? "" : prefix;
    }

    private static String activeBlockNotExists(String prefix, String blockRef) {
        return "NOT EXISTS (SELECT 1 FROM " + prefix + "entity_spawn AS es WHERE es.removed = 0 AND es.block_rowid = "
                + blockRef + "rowid) AND NOT EXISTS (SELECT 1 FROM " + prefix + "entity_spawn AS es WHERE es.removed = 0 AND "
                + blockRef + "action = " + LookupActions.ENTITY_KILL + " AND " + blockRef
                + "type <> 0 AND es.kill_rowid = " + blockRef + "data)";
    }

    private static String activeEntityNotExists(String prefix, String entityRowIdRef) {
        return "NOT EXISTS (SELECT 1 FROM " + prefix + "entity_spawn AS es WHERE es.removed = 0 AND es.kill_rowid = "
                + entityRowIdRef + ")";
    }

    private String timeCondition(String qualifier) {
        return qualifier + "time < " + timeEnd + " AND " + qualifier + "time >= " + timeStart;
    }

    private static String killReferences(String blockTable) {
        return "SELECT data FROM " + blockTable + " WHERE " + killReference("") + " AND data IS NOT NULL";
    }

    private static String killReference(String qualifier) {
        return qualifier + "action = " + LookupActions.ENTITY_KILL + " AND " + qualifier + "type <> 0";
    }

    private static String joinIds(List<Integer> ids) {
        StringJoiner joiner = new StringJoiner(",");
        for (Integer id : ids) {
            joiner.add(String.valueOf(id));
        }
        return joiner.toString();
    }
}
