package net.coreprotect.database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;

import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.clickhouse.ClickHouseLookup;
import net.coreprotect.database.lookup.SignLookupText;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.database.statement.SignStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.listener.channel.PluginChannelHandshakeListener;
import net.coreprotect.model.SignState;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.action.SignActions;
import net.coreprotect.model.item.InventorySources;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.model.lookup.EntityLookupContext;
import net.coreprotect.model.lookup.LookupCursor;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.rollback.RollbackRowSnapshot;
import net.coreprotect.model.rollback.SignRollbackChange;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.EntityUtils;
import net.coreprotect.utility.DatabaseUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.WorldUtils;

public class LookupRaw extends Queue {

    private static final ThreadLocal<long[]> COUNT_OLDEST_TIME_SINK = new ThreadLocal<>();

    @FunctionalInterface
    public interface CountTimeCapture extends AutoCloseable {
        @Override
        void close();
    }

    public static CountTimeCapture captureCountOldestTime(long[] target) {
        long[] previous = COUNT_OLDEST_TIME_SINK.get();
        if (target == null) {
            COUNT_OLDEST_TIME_SINK.remove();
        }
        else {
            COUNT_OLDEST_TIME_SINK.set(target);
        }
        return () -> {
            if (previous == null) {
                COUNT_OLDEST_TIME_SINK.remove();
            }
            else {
                COUNT_OLDEST_TIME_SINK.set(previous);
            }
        };
    }

    private static boolean needsOldestTime() {
        long[] sink = COUNT_OLDEST_TIME_SINK.get();
        return sink != null && sink.length > 0;
    }

    static long[] currentCountOldestTimeTarget() {
        return COUNT_OLDEST_TIME_SINK.get();
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup) {
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, Collections.emptyList(), location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup);
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, List<String> messageFilters, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup) {
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, messageFilters, Collections.emptySet(), Collections.emptySet(), location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup);
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, List<String> messageFilters, Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup) {
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, EntityActionFilter.DEFAULT, messageFilters, loadedEntityUuids, loadedEntityCandidates, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup);
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup) {
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, loadedEntityUuids, loadedEntityCandidates, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup, null);
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId) {
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, loadedEntityUuids, loadedEntityCandidates, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, LookupRollbackState.ANY);
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState) {
        EntityLookupContext entityContext = EntityLookupContext.legacy(loadedEntityUuids, loadedEntityCandidates);
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, rollbackState, null, true, 0);
    }

    static RawLookupPage performDuckDBLookupPage(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, Set<UUID> loadedEntityUuids, Set<UUID> loadedEntityCandidates, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState) {
        EntityLookupContext entityContext = EntityLookupContext.legacy(loadedEntityUuids, loadedEntityCandidates);
        return performDuckDBLookupPage(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitCount, restrictWorld, lookup, entityContainerId, rollbackState);
    }

    static RawLookupPage performDuckDBLookupPage(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState) {
        return performLookupPage(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, 0, limitCount, -1L, null, restrictWorld, lookup, entityContainerId, rollbackState);
    }

    static RawLookupPage performLookupPage(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, long knownTotalRows, LookupCursor cursor, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState) {
        return performLookupPage(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitOffset, limitCount, knownTotalRows, cursor, restrictWorld, lookup, entityContainerId, rollbackState, 0);
    }

    static RawLookupPage performLookupPage(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, long knownTotalRows, LookupCursor cursor, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId) {
        return performLookupPage(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitOffset, limitCount, knownTotalRows, cursor, restrictWorld, lookup, entityContainerId, rollbackState, explicitWorldId, false);
    }

    static RawLookupPage performLookupPage(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, long knownTotalRows, LookupCursor cursor, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId, boolean failOnError) {
        if (!ConfigHandler.databaseType.isColumnar()) {
            throw new IllegalStateException("Lookup pages require a columnar database");
        }
        if (ConfigHandler.databaseType.isClickHouse() && knownTotalRows < 0L) {
            throw new IllegalArgumentException("ClickHouse lookup pages require a known row count");
        }
        if (limitCount <= 0 || limitOffset < 0) {
            throw new IllegalArgumentException("Lookup pages require a positive size and non-negative offset");
        }
        long currentPage = (long) limitOffset / limitCount + 1L;
        int branch = resolveLookupBranch(actionList, entityContainerId, lookup);
        if (cursor != null && (knownTotalRows < 0L || limitOffset == 0 || limitOffset % limitCount != 0
                || cursor.getPage() != currentPage - 1 || cursor.getPageSize() != limitCount
                || (cursor.getLookupBranch() >= 0 && cursor.getLookupBranch() != branch))) {
            cursor = null;
        }

        boolean paused = false;
        try {
            paused = Consumer.claimLookupPause();

            Map<Integer, List<PageRow>> pageRows = new HashMap<>();
            long totalRows = Math.max(knownTotalRows, 0L);
            long oldestRowTime = 0L;
            long cursorTime = 0L;
            long cursorRowId = 0L;
            int cursorSource = 0;
            boolean orderByTime = false;
            boolean foundPageRow = false;
            try (ResultSet results = queryResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime,
                    QueryOptions.page(limitOffset, limitCount, knownTotalRows, cursor, restrictWorld, lookup, entityContainerId, rollbackState, explicitWorldId))) {
                if (!Lookup.hasQueryResult(results, failOnError)) {
                    return new RawLookupPage(totalRows, Collections.emptyList(), null, 0L);
                }
                boolean first = true;
                while (results.next()) {
                    if (first) {
                        if (ConfigHandler.databaseType.isDuckDB()) {
                            totalRows = results.getLong("total_count");
                            if (knownTotalRows < 0L) {
                                if (totalRows > 0L && needsOldestTime()) {
                                    oldestRowTime = Math.max(0L, results.getLong("min_time"));
                                }
                                if (rowData != null) {
                                    for (int source = 0; source < rowData.length && source <= InventorySources.ENTITY_INTERACTION; source++) {
                                        rowData[source] = results.getLong("count_" + source);
                                    }
                                }
                            }
                        }
                        orderByTime = results.getBoolean("order_by_time");
                        first = false;
                    }
                    Object sourceValue = results.getObject("tbl");
                    Object rowIdValue = results.getObject("id");
                    if (sourceValue instanceof Number && rowIdValue instanceof Number) {
                        int source = ((Number) sourceValue).intValue();
                        long rowId = ((Number) rowIdValue).longValue();
                        pageRows.computeIfAbsent(source, ignored -> new ArrayList<>()).add(new PageRow(results, rowId));
                        cursorSource = source;
                        cursorRowId = rowId;
                        cursorTime = results.getLong("sort_time");
                        foundPageRow = true;
                    }
                }
            }

            if (totalRows == 0L || pageRows.isEmpty()) {
                return new RawLookupPage(totalRows, Collections.emptyList(), null, oldestRowTime);
            }
            List<Object[]> rows = performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, -1, -1, restrictWorld, lookup, entityContainerId, rollbackState, pageRows, false, explicitWorldId);
            if (!Lookup.hasQueryResult(rows, failOnError) || rows.isEmpty()) {
                return new RawLookupPage(totalRows, Collections.emptyList(), null, oldestRowTime);
            }
            LookupCursor nextCursor = foundPageRow && currentPage < Integer.MAX_VALUE
                    ? new LookupCursor((int) currentPage, limitCount, cursorTime, cursorSource, cursorRowId, orderByTime, totalRows, branch) : null;
            return new RawLookupPage(totalRows, rows, nextCursor, oldestRowTime);
        }
        catch (Exception exception) {
            if (exception instanceof Lookup.QueryFailure) {
                throw (Lookup.QueryFailure) exception;
            }
            if (failOnError) {
                throw new Lookup.QueryFailure(exception);
            }
            Database.reportDatabaseFailure(exception);
            return new RawLookupPage(knownTotalRows > 0L ? knownTotalRows : 0L, Collections.emptyList(), null, 0L);
        }
        finally {
            if (paused) {
                Consumer.releaseOperationPause();
            }
        }
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState) {
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, rollbackState, 0);
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId) {
        return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, rollbackState, null, true, explicitWorldId);
    }

    protected static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId, RollbackRowSnapshot snapshot) {
        if (snapshot == null) {
            return performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, LookupRollbackState.ANY);
        }
        return performSnapshotLookupRaw(statement, restrictList, excludeList, actionList, entityActionFilter, lookup, entityContainerId, snapshot);
    }

    static List<Object[]> performSnapshotLookupRaw(Statement statement, List<Object> restrictList, Map<Object, Boolean> excludeList, List<Integer> actionList, EntityActionFilter entityActionFilter, boolean lookup, Integer entityContainerId, RollbackRowSnapshot snapshot) {
        List<Object[]> list = new ArrayList<>();
        if (snapshot == null || snapshot.isEmpty()) {
            return list;
        }

        List<Integer> invalidRollbackActions = new ArrayList<>();
        invalidRollbackActions.add(LookupActions.INTERACTION);
        if (!entityActionFilter.includesAnySpawn(actionList, Config.getGlobal().ROLLBACK_ENTITIES)) {
            invalidRollbackActions.add(LookupActions.ENTITY_SPAWN);
        }
        if (!entityActionFilter.includesAnyKill(actionList, Config.getGlobal().ROLLBACK_ENTITIES)) {
            invalidRollbackActions.add(LookupActions.ENTITY_KILL);
        }
        if (LookupActions.isInventoryLookup(actionList)) {
            invalidRollbackActions.clear();
        }

        boolean paused = false;
        try {
            paused = Consumer.claimLookupPause();
            long chStartTime = snapshot.hasTimeBounds() && snapshot.minTime() > 0L ? Math.max(0L, snapshot.minTime() - 1L) : 0L;
            long chEndTime = snapshot.hasTimeBounds() && snapshot.maxTime() > 0L ? snapshot.maxTime() : 0L;
            String chTimePredicate = "";
            if (ConfigHandler.databaseType.isClickHouse() && snapshot.hasTimeBounds()) {
                if (chStartTime > 0L) {
                    chTimePredicate += " AND time>" + chStartTime;
                }
                if (chEndTime > 0L) {
                    chTimePredicate += " AND time<=" + chEndTime;
                }
            }
            ClickHouseLookup clickHouseLookup = ConfigHandler.databaseType.isClickHouse()
                    ? new ClickHouseLookup(ConfigHandler.prefix, true, false, "", chStartTime, chEndTime) : null;

            String userColumn = ConfigHandler.databaseType.getUserColumn();
            boolean signQuery = actionList.contains(LookupActions.SIGN);
            boolean inventoryQuery = !signQuery && LookupActions.isInventoryLookup(actionList);
            boolean containerOnlyQuery = !signQuery && !inventoryQuery && (actionList.contains(LookupActions.CONTAINER) || actionList.contains(LookupActions.INSPECT_CONTAINER));
            boolean itemOnlyQuery = !signQuery && !inventoryQuery && !containerOnlyQuery && actionList.contains(LookupActions.ITEM);

            if (signQuery) {
                List<?> signIncludes = !lookup ? List.copyOf(restrictList) : List.of();
                List<?> signExcludes = !lookup ? List.copyOf(excludeList.keySet()) : List.of();
                String columns = "rowid as id,time," + userColumn + ",wid,x,y,z,face,line_1,line_2,line_3,line_4,line_5,line_6,line_7,line_8"
                        + (!lookup ? ",action,rolled_back,color,color_secondary,data,waxed" : "");
                for (String batchIds : snapshot.batchedSignIds()) {
                    String predicate = "rowid IN(" + batchIds + ")";
                    String tableExpr = snapshotSourceTable("sign", predicate + chTimePredicate, clickHouseLookup);
                    String query = "SELECT 0 as tbl," + columns + " FROM " + tableExpr + " WHERE " + predicate;
                    try (ResultSet results = executeSnapshotQuery(statement, clickHouseLookup, query)) {
                        while (results.next()) {
                            long eventTime = results.getLong("time");
                            Number resultTime = lookup ? (Number) Long.valueOf(eventTime) : Integer.valueOf(Math.toIntExact(eventTime));
                            long resultId = results.getLong("id");
                            int resultUserId = results.getInt("user");
                            int resultWorldId = results.getInt("wid");
                            int resultX = results.getInt("x");
                            int resultY = results.getInt("y");
                            int resultZ = results.getInt("z");
                            boolean isFront = results.getInt("face") == 0;
                            if (!lookup) {
                                SignRollbackChange change = new SignRollbackChange(SignState.read(results), isFront, signIncludes, signExcludes);
                                list.add(new Object[] { resultId, resultTime, resultUserId, resultX, resultY, resultZ, 0, 0, LookupActions.SIGN, results.getInt("rolled_back"), resultWorldId, -1, null, null, change, 0 });
                            }
                            else {
                                String message = SignLookupText.read(results, isFront);
                                list.add(new Object[] { resultId, resultTime, resultUserId, resultWorldId, resultX, resultY, resultZ, message });
                            }
                        }
                    }
                }
                sortSnapshotRows(list, false);
                if (!lookup && !list.isEmpty()) {
                    SignStatement.loadRollbackStates(statement, list);
                }
                return list;
            }

            if (inventoryQuery) {
                String blockCols = "rowid as id,time," + userColumn + ",wid,x,y,z,type,meta as metadata,data,1 as amount,action,rolled_back,0 as entity_spawn_rowid";
                String containerCols = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,0 as entity_spawn_rowid";
                String entityContainerCols = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,entity_spawn_rowid";
                String itemCols = "rowid as id,time," + userColumn + ",wid,x,y,z,type,data as metadata,0 as data,amount,action,rolled_back,0 as entity_spawn_rowid";
                querySnapshotBatches(statement, clickHouseLookup, "block", InventorySources.BLOCK, blockCols, snapshot.batchedBlockIds(), chTimePredicate, true, lookup, invalidRollbackActions, list);
                querySnapshotBatches(statement, clickHouseLookup, "container", InventorySources.CONTAINER, containerCols, snapshot.batchedContainerIds(), chTimePredicate, true, lookup, invalidRollbackActions, list);
                querySnapshotBatches(statement, clickHouseLookup, "entity_container", InventorySources.ENTITY_CONTAINER, entityContainerCols, snapshot.batchedEntityContainerIds(), chTimePredicate, true, lookup, invalidRollbackActions, list);
                querySnapshotBatches(statement, clickHouseLookup, "item", InventorySources.ITEM, itemCols, snapshot.batchedItemIds(), chTimePredicate, true, lookup, invalidRollbackActions, list);
                sortSnapshotRows(list, true);
                return list;
            }

            if (containerOnlyQuery) {
                boolean includeEntityContainers = entityContainerId != null || actionList.contains(LookupActions.CONTAINER);
                if (entityContainerId == null) {
                    String containerCols = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,0 as entity_spawn_rowid";
                    querySnapshotBatches(statement, clickHouseLookup, "container", 0, containerCols, snapshot.batchedContainerIds(), chTimePredicate, true, lookup, invalidRollbackActions, list);
                }
                if (includeEntityContainers) {
                    String entityContainerCols = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,entity_spawn_rowid";
                    querySnapshotBatches(statement, clickHouseLookup, "entity_container", InventorySources.ENTITY_CONTAINER, entityContainerCols, snapshot.batchedEntityContainerIds(), chTimePredicate, true, lookup, invalidRollbackActions, list);
                }
                sortSnapshotRows(list, true);
                return list;
            }

            if (itemOnlyQuery) {
                String itemCols = "rowid as id,time," + userColumn + ",wid,x,y,z,type,data as metadata,0 as data,amount,action,rolled_back,0 as entity_spawn_rowid";
                querySnapshotBatches(statement, clickHouseLookup, "item", 0, itemCols, snapshot.batchedItemIds(), chTimePredicate, true, lookup, invalidRollbackActions, list);
                sortSnapshotRows(list, false);
                return list;
            }

            String blockCols = "rowid as id,time," + userColumn + ",wid,x,y,z,action,type,data,meta,blockdata,rolled_back";
            querySnapshotBatches(statement, clickHouseLookup, "block", 0, blockCols, snapshot.batchedBlockIds(), chTimePredicate, false, lookup, invalidRollbackActions, list);
            sortSnapshotRows(list, false);
            return list;
        }
        catch (Exception e) {
            Database.reportDatabaseFailure(e);
            return null;
        }
        finally {
            if (paused) {
                Consumer.releaseOperationPause();
            }
        }
    }

    private static void querySnapshotBatches(Statement statement, ClickHouseLookup clickHouseLookup, String table, int tblValue, String columns, List<String> batches, String chTimePredicate, boolean hasTbl, boolean lookup, List<Integer> invalidRollbackActions, List<Object[]> out) throws Exception {
        if (batches.isEmpty()) {
            return;
        }
        for (String batchIds : batches) {
            String predicate = "rowid IN(" + batchIds + ")";
            String tableExpr = snapshotSourceTable(table, predicate + chTimePredicate, clickHouseLookup);
            String sql = "SELECT " + tblValue + " as tbl," + columns + " FROM " + tableExpr + " WHERE " + predicate;
            try (ResultSet results = executeSnapshotQuery(statement, clickHouseLookup, sql)) {
                while (results.next()) {
                    long eventTime = results.getLong("time");
                    Number resultTime = lookup ? (Number) Long.valueOf(eventTime) : Integer.valueOf(Math.toIntExact(eventTime));
                    long resultId = results.getLong("id");
                    int resultUserId = results.getInt("user");
                    int resultAction = results.getInt("action");
                    int resultRolledBack = results.getInt("rolled_back");
                    int resultType = results.getInt("type");
                    int resultX = results.getInt("x");
                    int resultY = results.getInt("y");
                    int resultZ = results.getInt("z");
                    int resultWorldId = results.getInt("wid");
                    int resultData = results.getInt("data");
                    int resultAmount = -1;
                    int resultTable = 0;
                    int resultEntitySpawnId = 0;
                    byte[] resultMeta = null;
                    byte[] resultBlockData = null;
                    if (hasTbl) {
                        resultAmount = results.getInt("amount");
                        resultMeta = DatabaseUtils.getBytes(results, "metadata");
                        resultTable = results.getInt("tbl");
                        resultEntitySpawnId = results.getInt("entity_spawn_rowid");
                    }
                    else {
                        resultMeta = DatabaseUtils.getBytes(results, "meta");
                        resultBlockData = DatabaseUtils.getBytes(results, "blockdata");
                    }
                    if (!lookup && invalidRollbackActions.contains(resultAction)) {
                        continue;
                    }
                    out.add(new Object[] { resultId, resultTime, resultUserId, resultX, resultY, resultZ, resultType, resultData, resultAction, resultRolledBack, resultWorldId, resultAmount, resultMeta, resultBlockData, resultTable, resultEntitySpawnId });
                }
            }
        }
    }

    private static String snapshotSourceTable(String table, String keyPredicate, ClickHouseLookup clickHouseLookup) {
        if (clickHouseLookup != null) {
            return clickHouseLookup.lookupTable(table, keyPredicate);
        }
        return ConfigHandler.prefix + table;
    }

    private static ResultSet executeSnapshotQuery(Statement statement, ClickHouseLookup clickHouseLookup, String sql) throws Exception {
        if (clickHouseLookup == null) {
            return statement.executeQuery(sql);
        }
        try {
            return statement.executeQuery(clickHouseLookup.query(statement, sql, false));
        }
        catch (SQLException exception) {
            if (!clickHouseLookup.shouldRetry(exception)) {
                throw exception;
            }
            return statement.executeQuery(clickHouseLookup.query(statement, sql, true));
        }
    }

    private static void sortSnapshotRows(List<Object[]> rows, boolean multiTable) {
        if (rows.size() <= 1) {
            return;
        }
        boolean orderByTime = multiTable || ConfigHandler.databaseType.isClickHouse();
        rows.sort((first, second) -> {
            if (orderByTime) {
                int timeCmp = Long.compare(((Number) second[1]).longValue(), ((Number) first[1]).longValue());
                if (timeCmp != 0) {
                    return timeCmp;
                }
            }
            if (multiTable) {
                int tblCmp = Integer.compare(((Number) second[14]).intValue(), ((Number) first[14]).intValue());
                if (tblCmp != 0) {
                    return tblCmp;
                }
            }
            return Long.compare(((Number) second[0]).longValue(), ((Number) first[0]).longValue());
        });
    }

    public static int resolveLookupBranch(List<Integer> actionList, Integer entityContainerId, boolean lookup) {
        List<Integer> actions = actionList == null ? Collections.emptyList() : actionList;
        boolean containerLookup = actions.contains(LookupActions.CONTAINER) || actions.contains(LookupActions.INSPECT_CONTAINER);
        boolean chatLookup = actions.contains(LookupActions.CHAT);
        boolean commandLookup = actions.contains(LookupActions.COMMAND);
        boolean messageLookup = !containerLookup && (chatLookup || commandLookup);
        boolean sessionLookup = !containerLookup && !messageLookup && actions.contains(LookupActions.SESSION);
        boolean usernameLookup = !containerLookup && !messageLookup && !sessionLookup && actions.contains(LookupActions.USERNAME);
        boolean signLookup = !containerLookup && !messageLookup && !sessionLookup && !usernameLookup && actions.contains(LookupActions.SIGN);
        boolean inventoryQuery = LookupActions.isInventoryLookup(actions);
        boolean itemOnly = actions.contains(LookupActions.ITEM) && !containerLookup;
        boolean standardActionLookup = !containerLookup && !actions.contains(LookupActions.ITEM)
                && !chatLookup && !commandLookup && !sessionLookup && !usernameLookup && !signLookup;
        boolean includeEntityInteractions = lookup && standardActionLookup && (actions.isEmpty() || actions.contains(LookupActions.INTERACTION));
        boolean includeEntityContainers = entityContainerId != null || actions.contains(LookupActions.CONTAINER) || inventoryQuery || (lookup && actions.isEmpty());

        int branch = 0;
        if (lookup) {
            branch |= 1 << 0;
        }
        if (entityContainerId != null) {
            branch |= 1 << 1;
        }
        if (containerLookup) {
            branch |= 1 << 2;
        }
        if (inventoryQuery) {
            branch |= 1 << 3;
        }
        if (itemOnly) {
            branch |= 1 << 4;
        }
        if (chatLookup && !containerLookup) {
            branch |= 1 << 5;
        }
        if (commandLookup && !containerLookup) {
            branch |= 1 << 6;
        }
        if (sessionLookup) {
            branch |= 1 << 7;
        }
        if (usernameLookup) {
            branch |= 1 << 8;
        }
        if (signLookup) {
            branch |= 1 << 9;
        }
        if (includeEntityInteractions) {
            branch |= 1 << 10;
        }
        if (includeEntityContainers) {
            branch |= 1 << 11;
        }
        if (standardActionLookup && actions.isEmpty()) {
            branch |= 1 << 12;
        }
        if (standardActionLookup && !actions.isEmpty()) {
            branch |= 1 << 13;
        }
        if (actions.contains(LookupActions.BLOCK_BREAK)) {
            branch |= 1 << 14;
        }
        if (actions.contains(LookupActions.BLOCK_PLACE)) {
            branch |= 1 << 15;
        }
        if (actions.contains(LookupActions.INTERACTION)) {
            branch |= 1 << 16;
        }
        if (actions.contains(LookupActions.ENTITY_KILL)) {
            branch |= 1 << 17;
        }
        if (actions.contains(LookupActions.ENTITY_SPAWN)) {
            branch |= 1 << 18;
        }
        return branch;
    }

    private static List<Object[]> performLookupRaw(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, Integer entityContainerId, LookupRollbackState rollbackState, Map<Integer, List<PageRow>> pageRows, boolean managePause, int explicitWorldId) {
        List<Object[]> list = new ArrayList<>();
        List<Integer> invalidRollbackActions = new ArrayList<>();
        invalidRollbackActions.add(LookupActions.INTERACTION);
        if (!entityActionFilter.includesAnySpawn(actionList, Config.getGlobal().ROLLBACK_ENTITIES)) {
            invalidRollbackActions.add(LookupActions.ENTITY_SPAWN);
        }

        if (!entityActionFilter.includesAnyKill(actionList, Config.getGlobal().ROLLBACK_ENTITIES)) {
            invalidRollbackActions.add(LookupActions.ENTITY_KILL);
        }

        if (LookupActions.isInventoryLookup(actionList)) {
            invalidRollbackActions.clear();
        }

        boolean paused = false;
        ResultSet results = null;
        try {
            if (managePause) {
                paused = Consumer.claimLookupPause();
            }

            if (ConfigHandler.databaseType.isClickHouse() && pageRows == null && limitOffset >= 0 && limitCount > 0) {
                pageRows = new HashMap<>();
                try (ResultSet pageResults = queryResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime,
                        QueryOptions.page(limitOffset, limitCount, -1L, null, restrictWorld, lookup, entityContainerId, rollbackState, explicitWorldId))) {
                    if (pageResults == null) {
                        return null;
                    }
                    while (pageResults.next()) {
                        int source = pageResults.getInt("tbl");
                        long rowId = pageResults.getLong("id");
                        pageRows.computeIfAbsent(source, ignored -> new ArrayList<>()).add(new PageRow(pageResults, rowId));
                    }
                }
                if (pageRows.isEmpty()) {
                    return list;
                }
                limitOffset = -1;
                limitCount = -1;
            }

            results = queryResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime,
                    QueryOptions.rows(QueryMode.ROWS, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, rollbackState, explicitWorldId, pageRows));
            if (results == null) {
                return null;
            }

            List<?> signIncludes = !lookup && actionList.contains(LookupActions.SIGN) ? List.copyOf(restrictList) : List.of();
            List<?> signExcludes = !lookup && actionList.contains(LookupActions.SIGN) ? List.copyOf(excludeList.keySet()) : List.of();
            while (results.next()) {
                long eventTime = results.getLong("time");
                Number resultTime;
                if (lookup) {
                    resultTime = eventTime;
                }
                else {
                    resultTime = Math.toIntExact(eventTime);
                }
                if (actionList.contains(LookupActions.CHAT) || actionList.contains(LookupActions.COMMAND)) {
                    long resultId = results.getLong("id");
                    int resultUserId = results.getInt("user");
                    String resultMessage = results.getString("message");

                    Object[] dataArray = new Object[] { resultId, resultTime, resultUserId, resultMessage };
                    if (PluginChannelHandshakeListener.getInstance().isPluginChannelPlayer(user)) {
                        int resultWorldId = results.getInt("wid");
                        int resultX = results.getInt("x");
                        int resultY = results.getInt("y");
                        int resultZ = results.getInt("z");
                        dataArray = new Object[] { resultId, resultTime, resultUserId, resultMessage, resultWorldId, resultX, resultY, resultZ };
                    }
                    list.add(dataArray);
                }
                else if (actionList.contains(LookupActions.SESSION)) {
                    long resultId = results.getLong("id");
                    int resultUserId = results.getInt("user");
                    int resultWorldId = results.getInt("wid");
                    int resultX = results.getInt("x");
                    int resultY = results.getInt("y");
                    int resultZ = results.getInt("z");
                    int resultAction = results.getInt("action");

                    Object[] dataArray = new Object[] { resultId, resultTime, resultUserId, resultWorldId, resultX, resultY, resultZ, resultAction };
                    list.add(dataArray);
                }
                else if (actionList.contains(LookupActions.USERNAME)) {
                    long resultId = results.getLong("id");
                    String resultUuid = results.getString("uuid");
                    String resultUser = results.getString("user");

                    Object[] dataArray = new Object[] { resultId, resultTime, resultUuid, resultUser };
                    list.add(dataArray);
                }
                else if (actionList.contains(LookupActions.SIGN)) {
                    long resultId = results.getLong("id");
                    int resultUserId = results.getInt("user");
                    int resultWorldId = results.getInt("wid");
                    int resultX = results.getInt("x");
                    int resultY = results.getInt("y");
                    int resultZ = results.getInt("z");
                    boolean isFront = results.getInt("face") == 0;
                    if (!lookup) {
                        SignRollbackChange change = new SignRollbackChange(SignState.read(results), isFront, signIncludes, signExcludes);
                        list.add(new Object[] { resultId, resultTime, resultUserId, resultX, resultY, resultZ, 0, 0, LookupActions.SIGN, results.getInt("rolled_back"), resultWorldId, -1, null, null, change, 0 });
                        continue;
                    }
                    String message = SignLookupText.read(results, isFront);
                    Object[] dataArray = new Object[] { resultId, resultTime, resultUserId, resultWorldId, resultX, resultY, resultZ, message };
                    list.add(dataArray);
                }
                else {
                    int resultData = 0;
                    int resultAmount = -1;
                    int resultTable = 0;
                    int resultEntitySpawnId = 0;
                    byte[] resultMeta = null;
                    byte[] resultBlockData = null;
                    long resultId = results.getLong("id");
                    int resultUserId = results.getInt("user");
                    int resultAction = results.getInt("action");
                    int resultRolledBack = results.getInt("rolled_back");
                    int resultType = results.getInt("type");
                    int resultX = results.getInt("x");
                    int resultY = results.getInt("y");
                    int resultZ = results.getInt("z");
                    int resultWorldId = results.getInt("wid");

                    boolean hasTbl = false;
                    if ((lookup && actionList.size() == 0) || actionList.contains(LookupActions.INTERACTION) || actionList.contains(LookupActions.CONTAINER) || actionList.contains(LookupActions.INSPECT_CONTAINER) || actionList.contains(LookupActions.ITEM)) {
                        resultData = results.getInt("data");
                        resultAmount = results.getInt("amount");
                        resultMeta = DatabaseUtils.getBytes(results, "metadata");
                        resultTable = results.getInt("tbl");
                        resultEntitySpawnId = results.getInt("entity_spawn_rowid");
                        hasTbl = true;
                    }
                    else {
                        resultData = results.getInt("data");
                        resultMeta = DatabaseUtils.getBytes(results, "meta");
                        resultBlockData = DatabaseUtils.getBytes(results, "blockdata");
                    }

                    boolean valid = true;
                    if (!lookup) {
                        if (invalidRollbackActions.contains(resultAction)) {
                            valid = false;
                        }
                    }

                    if (valid) {
                        Object[] dataArray = new Object[] { resultId, resultTime, resultUserId, resultX, resultY, resultZ, resultType, resultData, resultAction, resultRolledBack, resultWorldId, resultAmount, resultMeta, resultBlockData, resultTable, resultEntitySpawnId };
                        list.add(dataArray);
                    }
                }
            }
            if (!lookup && actionList.contains(LookupActions.SIGN)) {
                results.close();
                results = null;
                SignStatement.loadRollbackStates(statement, list);
            }
        }
        catch (Exception e) {
            Database.reportDatabaseFailure(e);
            return null;
        }
        finally {
            if (results != null) {
                try {
                    results.close();
                }
                catch (Exception e) {
                    Database.reportDatabaseFailure(e);
                }
            }
            if (paused) {
                Consumer.releaseOperationPause();
            }
        }
        return list;
    }

    static final class RawLookupPage {

        private final long totalRows;
        private final List<Object[]> rows;
        private final LookupCursor nextCursor;
        private final long oldestRowTime;

        private RawLookupPage(long totalRows, List<Object[]> rows, LookupCursor nextCursor, long oldestRowTime) {
            this.totalRows = totalRows;
            this.rows = rows;
            this.nextCursor = nextCursor;
            this.oldestRowTime = Math.max(0L, oldestRowTime);
        }

        long getTotalRows() {
            return totalRows;
        }

        List<Object[]> getRows() {
            return rows;
        }

        LookupCursor getNextCursor() {
            return nextCursor;
        }

        long getOldestRowTime() {
            return oldestRowTime;
        }
    }

    static ResultSet rawLookupResultSet(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, boolean count) {
        return rawLookupResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList,
                EntityActionFilter.DEFAULT, Collections.emptyList(), EntityLookupContext.legacy(Collections.emptySet(), Collections.emptySet()), location, radius, rowData, startTime, endTime,
                limitOffset, limitCount, restrictWorld, lookup, count, null, LookupRollbackState.ANY, 0);
    }

    static ResultSet rawLookupResultSet(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, boolean count, Integer entityContainerId, LookupRollbackState rollbackState) {
        return rawLookupResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime, limitOffset, limitCount, restrictWorld, lookup, count, entityContainerId, rollbackState, 0);
    }

    static ResultSet rawLookupResultSet(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup, boolean count, Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId) {
        return queryResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, messageFilters, entityContext, location, radius, rowData, startTime, endTime,
                QueryOptions.rows(count ? QueryMode.COUNT : QueryMode.ROWS, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, rollbackState, explicitWorldId, null));
    }

    static ResultSet rawSummaryResultSet(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, EntityLookupContext entityContext, Location location, Integer[] radius, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, Integer entityContainerId, boolean countGroups, LookupRollbackState rollbackState) {
        return rawSummaryResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, entityContext, location, radius, startTime, endTime, limitOffset, limitCount, restrictWorld, entityContainerId, countGroups, rollbackState, 0);
    }

    static ResultSet rawSummaryResultSet(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, EntityLookupContext entityContext, Location location, Integer[] radius, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, Integer entityContainerId, boolean countGroups, LookupRollbackState rollbackState, int explicitWorldId) {
        return queryResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, Collections.emptyList(), entityContext, location, radius, null, startTime, endTime,
                QueryOptions.rows(countGroups ? QueryMode.SUMMARY_COUNT : QueryMode.SUMMARY, limitOffset, limitCount, restrictWorld, true, entityContainerId, rollbackState, explicitWorldId, null));
    }

    static ResultSet rawSummaryPageResultSet(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, EntityLookupContext entityContext, Location location, Integer[] radius, long startTime, long endTime, int limitOffset, int limitCount, boolean restrictWorld, Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId) {
        return queryResultSet(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, Collections.emptyList(), entityContext, location, radius, null, startTime, endTime,
                QueryOptions.rows(QueryMode.SUMMARY_PAGE, limitOffset, limitCount, restrictWorld, true, entityContainerId, rollbackState, explicitWorldId, null));
    }

    private static ResultSet queryResultSet(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, List<String> messageFilters, EntityLookupContext entityContext, Location location, Integer[] radius, Long[] rowData, long startTime, long endTime, QueryOptions options) {
        boolean restrictWorld = options.restrictWorld;
        boolean lookup = options.lookup;
        boolean count = options.mode == QueryMode.COUNT;
        boolean countGroups = options.mode == QueryMode.SUMMARY_COUNT;
        boolean includeGroupCount = options.mode == QueryMode.SUMMARY_PAGE;
        boolean summary = options.mode == QueryMode.SUMMARY || countGroups || includeGroupCount;
        boolean selectPageRows = options.mode == QueryMode.PAGE_IDS;
        Integer entityContainerId = options.entityContainerId;
        LookupRollbackState rollbackState = options.rollbackState;
        int explicitWorldId = options.explicitWorldId;
        int limitOffset = options.limitOffset;
        int limitCount = options.limitCount;
        int pageOffset = limitOffset;
        long knownTotalRows = selectPageRows ? options.page.knownTotalRows : -1L;
        LookupCursor cursor = selectPageRows ? options.page.cursor : null;
        Map<Integer, List<PageRow>> pageRows = options.selectedRows;
        ResultSet results = null;

        try {
            Set<UUID> loadedEntityUuids = entityContext.getLoadedEntityUuids();
            Set<UUID> loadedEntityCandidates = entityContext.getLoadedEntityCandidates();
            List<Integer> validActions = Arrays.asList(LookupActions.BLOCK_BREAK, LookupActions.BLOCK_PLACE, LookupActions.INTERACTION, LookupActions.ENTITY_KILL, LookupActions.ENTITY_SPAWN);
            boolean containerLookup = actionList.contains(LookupActions.CONTAINER) || actionList.contains(LookupActions.INSPECT_CONTAINER);
            boolean messageLookup = !containerLookup && (actionList.contains(LookupActions.CHAT) || actionList.contains(LookupActions.COMMAND));
            boolean sessionLookup = !containerLookup && !messageLookup && actionList.contains(LookupActions.SESSION);
            boolean usernameLookup = !containerLookup && !messageLookup && !sessionLookup && actionList.contains(LookupActions.USERNAME);
            boolean unsupportedLocation = usernameLookup && (restrictWorld || radius != null || explicitWorldId > 0);
            if (usernameLookup) {
                restrictWorld = false;
                radius = null;
                explicitWorldId = 0;
            }
            if (radius != null || explicitWorldId > 0) {
                restrictWorld = true;
            }
            boolean requiresLocationWorld = restrictWorld || (radius == null && actionList.contains(LookupActions.INSPECT_CONTAINER) && entityContainerId == null);
            int locationWorldId = explicitWorldId > 0 ? explicitWorldId : -1;
            if (requiresLocationWorld && locationWorldId < 0) {
                if (location == null || location.getWorld() == null) {
                    throw new IllegalArgumentException("Unable to resolve lookup world");
                }
                locationWorldId = WorldUtils.getWorldId(location.getWorld().getName());
            }
            Integer[] sourceBounds = radius;
            if (sourceBounds == null && actionList.contains(LookupActions.INSPECT_CONTAINER) && entityContainerId == null) {
                sourceBounds = new Integer[] {
                        0,
                        (int) Math.floor(location.getX()),
                        (int) Math.ceil(location.getX()),
                        location.getBlockY(),
                        location.getBlockY(),
                        (int) Math.floor(location.getZ()),
                        (int) Math.ceil(location.getZ())
                };
            }

            boolean inventoryQuery = LookupActions.isInventoryLookup(actionList);
            boolean standardActionLookup = !actionList.contains(LookupActions.CONTAINER) && !actionList.contains(LookupActions.INSPECT_CONTAINER) && !actionList.contains(LookupActions.ITEM) && !actionList.contains(LookupActions.CHAT) && !actionList.contains(LookupActions.COMMAND) && !actionList.contains(LookupActions.SESSION) && !actionList.contains(LookupActions.USERNAME) && !actionList.contains(LookupActions.SIGN);
            boolean includeEntityInteractions = !summary && lookup && standardActionLookup && (actionList.isEmpty() || actionList.contains(LookupActions.INTERACTION));
            boolean includeEntityContainers = entityContainerId != null || actionList.contains(LookupActions.CONTAINER) || inventoryQuery || (lookup && actionList.isEmpty());
            boolean includeEntitySpawnLocations = entityActionFilter.includesAnySpawn(actionList, lookup || Config.getGlobal().ROLLBACK_ENTITIES);
            boolean entitySpawnLocation = restrictWorld && locationWorldId > 0 && includeEntitySpawnLocations;
            boolean entityContainerLocation = restrictWorld && locationWorldId > 0 && includeEntityContainers;
            boolean entityInteractionLocation = restrictWorld && locationWorldId > 0 && includeEntityInteractions;
            boolean entitySpawnRadius = entitySpawnLocation && radius != null;
            boolean entityContainerRadius = entityContainerLocation && radius != null;
            boolean currentEntityRadius = !lookup && (entitySpawnRadius || entityContainerRadius);
            if (ConfigHandler.databaseType.isDuckDB()
                    && pageRows == null
                    && radius != null
                    && location != null
                    && location.getWorld() != null
                    && (includeEntitySpawnLocations || includeEntityContainers || includeEntityInteractions)
                    && !entityContext.isReusable()
                    && loadedEntityUuids.isEmpty()
                    && loadedEntityCandidates.isEmpty()) {
                entityContext = includeEntityContainers || includeEntityInteractions
                        ? EntitySpawnStatement.loadLookupContext(statement.getConnection(), location, radius)
                        : EntitySpawnStatement.loadLookupContext(statement.getConnection(), location, radius, startTime, endTime);
                loadedEntityUuids = entityContext.getLoadedEntityUuids();
                loadedEntityCandidates = entityContext.getLoadedEntityCandidates();
            }
            boolean validAction = false;
            String queryBlock = "";
            String queryLimit = "";
            String queryTable = "block";
            String action = "";
            String actionExclude = "";
            String includeBlock = "";
            String includeEntity = "";
            boolean restrictTypes = false;
            String excludeBlock = "";
            String excludeEntity = "";
            boolean hasExcludeMaterial = false;
            boolean hasExcludeEntity = false;
            String users = "";
            String excludeUsers = "";
            String userColumn = ConfigHandler.databaseType.getUserColumn();
            String unionLimit = "";
            String index = "";
            String query = "";
            String entitySpawnLocationQuery = "";
            String entitySpawnCurrentLocationQuery = "";
            String entityContainerLocationQuery = "";
            String entityInteractionLocationQuery = "";
            String standardLocationQuery = "";
            String entityLocationCte = "";
            List<String> messageFilterBindings = new ArrayList<>();

            if (!usernameLookup && !checkUsers.contains("#global")) {
                StringBuilder checkUserText = new StringBuilder();

                for (String checkUser : checkUsers) {
                    if (!checkUser.equals("#container")) {
                        int userId = UserStatement.findId(statement.getConnection(), checkUser);
                        if (checkUserText.length() == 0) {
                            checkUserText = checkUserText.append(userId);
                        }
                        else {
                            checkUserText.append(",").append(userId);
                        }
                    }
                }
                users = checkUserText.toString();
            }

            if (!restrictList.isEmpty()) {
                StringJoiner includeListMaterial = new StringJoiner(",");
                StringJoiner includeListEntity = new StringJoiner(",");

                for (Object restrictTarget : restrictList) {
                    if (restrictTarget instanceof Material) {
                        restrictTypes = true;
                        addMaterialTypeIds(includeListMaterial, (Material) restrictTarget);
                    }
                    else if (restrictTarget instanceof EntityType) {
                        restrictTypes = true;
                        addEntityTypeIds(includeListEntity, (EntityType) restrictTarget);
                    }
                    else if (restrictTarget instanceof String) {
                        restrictTypes = true;
                        addTypeId(includeListMaterial, MaterialUtils.getBlockId((String) restrictTarget, false));
                    }
                }

                includeBlock = includeListMaterial.toString();
                includeEntity = includeListEntity.toString();
            }

            if (!excludeList.isEmpty()) {
                StringJoiner excludeListMaterial = new StringJoiner(",");
                StringJoiner excludeListEntity = new StringJoiner(",");

                for (Object restrictTarget : excludeList.keySet()) {
                    if (restrictTarget instanceof Material) {
                        hasExcludeMaterial = true;
                        addMaterialTypeIds(excludeListMaterial, (Material) restrictTarget);
                    }
                    else if (restrictTarget instanceof EntityType) {
                        hasExcludeEntity = true;
                        addEntityTypeIds(excludeListEntity, (EntityType) restrictTarget);
                    }
                    else if (restrictTarget instanceof String) {
                        hasExcludeMaterial = true;
                        addTypeId(excludeListMaterial, MaterialUtils.getBlockId((String) restrictTarget, false));
                    }
                }

                excludeBlock = excludeListMaterial.toString();
                excludeEntity = excludeListEntity.toString();
            }

            if (!usernameLookup && !excludeUserList.isEmpty()) {
                StringBuilder excludeUserText = new StringBuilder();

                for (String excludeTarget : excludeUserList) {
                    int userId = UserStatement.findId(statement.getConnection(), excludeTarget);
                    if (userId < 0) {
                        continue;
                    }
                    if (excludeUserText.length() == 0) {
                        excludeUserText = excludeUserText.append(userId);
                    }
                    else {
                        excludeUserText.append(",").append(userId);
                    }
                }

                excludeUsers = excludeUserText.toString();
            }

            // Specify actions to exclude from a:item
            if ((lookup && actionList.size() == 0) || (actionList.contains(LookupActions.ITEM) && actionList.size() == 1)) {
                StringBuilder actionText = new StringBuilder();
                actionText = actionText.append(ItemTransactionActions.BREAK);
                actionText.append(",").append(ItemTransactionActions.DESTROY);
                actionText.append(",").append(ItemTransactionActions.CREATE);
                actionText.append(",").append(ItemTransactionActions.SELL);
                actionText.append(",").append(ItemTransactionActions.BUY);
                actionExclude = actionText.toString();
            }

            if (!actionList.isEmpty()) {
                StringBuilder actionText = new StringBuilder();
                for (Integer actionTarget : actionList) {
                    if (validActions.contains(actionTarget)) {
                        // If just looking up drops/pickups, remap the actions to the correct values
                        if (actionList.contains(LookupActions.ITEM) && !actionList.contains(LookupActions.CONTAINER)) {
                            if (actionTarget == ItemTransactionActions.REMOVE && !actionList.contains(ItemTransactionActions.DROP)) {
                                actionTarget = ItemTransactionActions.DROP;
                            }
                            else if (actionTarget == ItemTransactionActions.ADD && !actionList.contains(ItemTransactionActions.PICKUP)) {
                                actionTarget = ItemTransactionActions.PICKUP;
                            }
                        }

                        if (actionText.length() == 0) {
                            actionText = actionText.append(actionTarget);
                        }
                        else {
                            actionText.append(",").append(actionTarget);
                        }

                        // If selecting from co_item & co_container, add in actions for both transaction types
                        if (LookupActions.isInventoryLookup(actionList)) {
                            if (actionTarget == ItemTransactionActions.REMOVE) {
                                actionText.append(",").append(ItemTransactionActions.PICKUP);
                                actionText.append(",").append(ItemTransactionActions.REMOVE_ENDER);
                                actionText.append(",").append(ItemTransactionActions.CREATE);
                                actionText.append(",").append(ItemTransactionActions.BUY);
                            }
                            if (actionTarget == ItemTransactionActions.ADD) {
                                actionText.append(",").append(ItemTransactionActions.DROP);
                                actionText.append(",").append(ItemTransactionActions.ADD_ENDER);
                                actionText.append(",").append(ItemTransactionActions.THROW);
                                actionText.append(",").append(ItemTransactionActions.SHOOT);
                                actionText.append(",").append(ItemTransactionActions.BREAK);
                                actionText.append(",").append(ItemTransactionActions.DESTROY);
                                actionText.append(",").append(ItemTransactionActions.SELL);
                            }
                        }
                        // If just looking up drops/pickups, include ender chest transactions
                        else if (actionList.contains(LookupActions.ITEM) && !actionList.contains(LookupActions.CONTAINER)) {
                            if (actionTarget == ItemTransactionActions.DROP) {
                                actionText.append(",").append(ItemTransactionActions.ADD_ENDER);
                                actionText.append(",").append(ItemTransactionActions.THROW);
                                actionText.append(",").append(ItemTransactionActions.SHOOT);
                            }
                            if (actionTarget == ItemTransactionActions.PICKUP) {
                                actionText.append(",").append(ItemTransactionActions.REMOVE_ENDER);
                            }
                        }
                    }
                }

                action = actionText.toString();
            }

            for (Integer value : actionList) {
                if (validActions.contains(value)) {
                    validAction = true;
                }
            }

            String bounds = "";
            if (radius != null) {
                Integer xmin = radius[1];
                Integer xmax = radius[2];
                Integer ymin = radius[3];
                Integer ymax = radius[4];
                Integer zmin = radius[5];
                Integer zmax = radius[6];
                bounds = LocationQuery.predicate("x", " >= " + xmin) + " AND " + LocationQuery.predicate("x", " <= " + xmax)
                        + " AND " + LocationQuery.predicate("z", " >= " + zmin) + " AND " + LocationQuery.predicate("z", " <= " + zmax);

                if (ymin != null && ymax != null) {
                    bounds += " AND y >= " + ymin + " AND y <= " + ymax;
                }
            }

            if (entitySpawnLocation || entityContainerLocation || entityInteractionLocation) {
                int wid = locationWorldId;
                String originalLocation = "(" + LocationQuery.predicate("wid", "=" + wid) + (bounds.isEmpty() ? "" : " AND " + bounds) + ")";
                String entityBounds = "";
                if (radius != null) {
                    long entityMinX = radius[1];
                    long entityMaxX = (long) radius[2] + 1L;
                    long entityMinZ = radius[5];
                    long entityMaxZ = (long) radius[6] + 1L;
                    if (currentEntityRadius) {
                        entityMinX = Math.floorDiv(radius[1], 16) << 4;
                        entityMaxX = ((long) Math.floorDiv(radius[2], 16) << 4) + 16L;
                        entityMinZ = Math.floorDiv(radius[5], 16) << 4;
                        entityMaxZ = ((long) Math.floorDiv(radius[6], 16) << 4) + 16L;
                    }
                    entityBounds = "x >= " + entityMinX + " AND x < " + entityMaxX + " AND z >= " + entityMinZ + " AND z < " + entityMaxZ;
                    if (!currentEntityRadius && radius[3] != null && radius[4] != null) {
                        entityBounds += " AND y >= " + radius[3] + " AND y < " + ((long) radius[4] + 1L);
                    }
                }
                String databaseLocation = "(current_wid=" + wid + (entityBounds.isEmpty() ? "" : " AND " + entityBounds) + ")";
                if (!loadedEntityCandidates.isEmpty()) {
                    databaseLocation = "(" + databaseLocation + " AND uuid NOT IN(" + uuidList(loadedEntityCandidates) + "))";
                }
                if (!loadedEntityUuids.isEmpty()) {
                    databaseLocation += " OR uuid IN(" + uuidList(loadedEntityUuids) + ")";
                }
                boolean materializeEntityLocations = ConfigHandler.databaseType.isDuckDB() && pageRows == null;
                if (materializeEntityLocations) {
                    if (entityContext.isReusable()) {
                        entityLocationCte = entityLocationCte(entityContext, databaseLocation);
                    }
                    else {
                        entityLocationCte = "entity_location_rows AS MATERIALIZED (SELECT rowid,block_rowid,time FROM " + ConfigHandler.prefix + "entity_spawn WHERE (" + databaseLocation + "))";
                    }
                }

                if (entitySpawnLocation) {
                    String entitySpawnRows = materializeEntityLocations
                            ? "SELECT block_rowid FROM entity_location_rows WHERE 1" + entitySpawnTimeQuery(startTime, endTime)
                            : "SELECT block_rowid FROM " + ConfigHandler.prefix + "entity_spawn WHERE (" + databaseLocation + ")" + entitySpawnTimeQuery(startTime, endTime);
                    entitySpawnCurrentLocationQuery = "rowid IN(" + entitySpawnRows + ")";
                    String spawnLocation = entitySpawnCurrentLocationQuery;
                    if (lookup) {
                        spawnLocation = "(" + originalLocation + " OR " + spawnLocation + ")";
                    }
                    entitySpawnLocationQuery = "((action=" + LookupActions.ENTITY_SPAWN + " AND " + spawnLocation + ") OR (action!=" + LookupActions.ENTITY_SPAWN + " AND " + originalLocation + "))";
                }

                if (entityContainerLocation) {
                    String entitySpawnRows = materializeEntityLocations ? "SELECT rowid FROM entity_location_rows" : "SELECT rowid FROM " + ConfigHandler.prefix + "entity_spawn WHERE (" + databaseLocation + ")";
                    String currentLocation = "entity_spawn_rowid IN(" + entitySpawnRows + ")";
                    entityContainerLocationQuery = lookup ? "(" + originalLocation + " OR " + currentLocation + ")" : currentLocation;
                }

                if (entityInteractionLocation) {
                    String entitySpawnRows = materializeEntityLocations ? "SELECT rowid FROM entity_location_rows" : "SELECT rowid FROM " + ConfigHandler.prefix + "entity_spawn WHERE (" + databaseLocation + ")";
                    String currentLocation = "entity_spawn_rowid IN(" + entitySpawnRows + ")";
                    entityInteractionLocationQuery = "(" + originalLocation + " OR " + currentLocation + ")";
                }

                standardLocationQuery = originalLocation;
                queryBlock = queryBlock + " " + (entitySpawnLocation ? entitySpawnLocationQuery : originalLocation) + " AND";
            }
            else {
                if (restrictWorld) {
                    queryBlock = queryBlock + " " + LocationQuery.predicate("wid", "=" + locationWorldId) + " AND";
                }
                if (!bounds.isEmpty()) {
                    queryBlock = queryBlock + " " + bounds + " AND";
                }
            }

            if (radius == null && actionList.contains(LookupActions.INSPECT_CONTAINER) && entityContainerId == null) {
                int worldId = locationWorldId;
                int x = sourceBounds[1];
                int z = sourceBounds[5];
                int x2 = sourceBounds[2];
                int z2 = sourceBounds[6];

                queryBlock = queryBlock + " " + LocationQuery.predicate("wid", "=" + worldId)
                        + " AND (" + LocationQuery.predicate("x", " = " + x) + " OR " + LocationQuery.predicate("x", " = " + x2) + ")"
                        + " AND (" + LocationQuery.predicate("z", " = " + z) + " OR " + LocationQuery.predicate("z", " = " + z2) + ") AND y = " + location.getBlockY() + " AND";
            }

            String actionPredicate = "";
            if (validAction) {
                actionPredicate = standardActionLookup ? buildActionPredicate(action, actionList, entityActionFilter) : "action IN(" + action + ")";
                queryBlock = queryBlock + " " + actionPredicate + " AND";
            }
            else if (inventoryQuery || actionExclude.length() > 0) {
                queryBlock = queryBlock + " action NOT IN(-1) AND";
            }

            if (usernameLookup) {
                queryBlock += usernamePredicates(statement, checkUuids, checkUsers, excludeUserList, messageFilterBindings);
                if (unsupportedLocation) {
                    queryBlock += " 1=0 AND";
                }
            }
            else if (!checkUuids.isEmpty()) {
                queryBlock += " 1=0 AND";
            }

            if (users.length() > 0) {
                queryBlock = queryBlock + " " + userColumn + " IN(" + users + ") AND";
            }

            if (excludeUsers.length() > 0) {
                queryBlock = queryBlock + " " + userColumn + " NOT IN(" + excludeUsers + ") AND";
            }
            else if (!usernameLookup && !excludeUserList.isEmpty()) {
                queryBlock = queryBlock + " " + userColumn + " IS NOT NULL AND";
            }

            StringJoiner timeConditions = new StringJoiner(" AND ");
            if (startTime > 0) {
                timeConditions.add("time > " + startTime);
            }
            if (endTime > 0) {
                timeConditions.add("time <= " + endTime);
            }
            String timeQuery = timeConditions.toString();
            if (!timeQuery.isEmpty()) {
                queryBlock = queryBlock + " " + timeQuery + " AND";
            }

            String rollbackPredicate = buildRollbackPredicate(rollbackState, actionList.contains(LookupActions.ITEM));
            if (!rollbackPredicate.isEmpty()) {
                boolean hasRollbackColumn = !usernameLookup && !messageLookup && !sessionLookup;
                queryBlock += " " + (hasRollbackColumn ? rollbackPredicate : "1=0") + " AND";
            }

            if (actionList.contains(LookupActions.SIGN)) {
                if (lookup) {
                    queryBlock = queryBlock + " action = " + SignActions.PLACE + " AND " + SignLookupText.HAS_VISIBLE_TEXT + " AND";
                }
                else {
                    queryBlock = queryBlock + " action IN(" + SignActions.PLACE + "," + SignActions.EDIT + ") AND";
                }
            }

            if (queryBlock.length() > 0) {
                queryBlock = queryBlock.substring(0, queryBlock.length() - 4);
            }

            if (queryBlock.length() == 0) {
                queryBlock = " 1";
            }

            String queryNonBlock = queryBlock;
            if (!entitySpawnLocationQuery.isEmpty()) {
                queryNonBlock = queryNonBlock.replace(entitySpawnLocationQuery, standardLocationQuery);
            }
            String queryEntityContainer = queryNonBlock;
            if (!entityContainerLocationQuery.isEmpty()) {
                queryEntityContainer = queryEntityContainer.replace(standardLocationQuery, entityContainerLocationQuery);
            }
            if (entityContainerId != null) {
                queryEntityContainer += " AND entity_spawn_rowid=" + entityContainerId;
            }
            queryEntityContainer += sourceTypePredicate(restrictTypes, includeBlock, excludeBlock, hasExcludeMaterial);
            queryNonBlock += sourceTypePredicate(restrictTypes, includeBlock, excludeBlock, hasExcludeMaterial);

            String queryEntityInteraction = queryBlock;
            if (!entitySpawnLocationQuery.isEmpty()) {
                queryEntityInteraction = queryEntityInteraction.replace(entitySpawnLocationQuery, standardLocationQuery);
            }
            if (!entityInteractionLocationQuery.isEmpty()) {
                queryEntityInteraction = queryEntityInteraction.replace(standardLocationQuery, entityInteractionLocationQuery);
            }
            if (!actionPredicate.isEmpty()) {
                queryEntityInteraction = queryEntityInteraction.replace(actionPredicate, "1");
            }
            queryEntityInteraction += sourceTypePredicate(restrictTypes, includeEntity, excludeEntity, hasExcludeEntity);
            String blockSourceQuery = queryBlock + blockTypePredicate(restrictTypes, includeBlock, includeEntity, excludeBlock, excludeEntity, hasExcludeMaterial, hasExcludeEntity);
            if (!summary && !selectPageRows && limitOffset > -1 && limitCount > -1) {
                queryLimit = " LIMIT " + limitCount + " OFFSET " + limitOffset;
                unionLimit = " ORDER BY time DESC, id DESC LIMIT " + ((long) limitOffset + limitCount);
            }

            String rows = summary ? "rowid as id,time," + userColumn + ",wid,x,y,z,type,meta as metadata,data,-1 as amount,action,rolled_back,0 as entity_spawn_rowid" : "rowid as id,time," + userColumn + ",wid,x,y,z,action,type,data,meta,blockdata,rolled_back";
            String queryOrder = " ORDER BY " + ConfigHandler.getDescendingEventOrder();

            if (actionList.contains(LookupActions.CONTAINER) || actionList.contains(LookupActions.INSPECT_CONTAINER)) {
                queryTable = "container";
                rows = "rowid as id,time," + userColumn + ",wid,x,y,z,action,type,data,rolled_back,amount,metadata,0 as entity_spawn_rowid";
            }
            else if (actionList.contains(LookupActions.CHAT) || actionList.contains(LookupActions.COMMAND)) {
                queryTable = "chat";
                rows = "rowid as id,time," + userColumn + ",message";
                if (PluginChannelHandshakeListener.getInstance().isPluginChannelPlayer(user)) {
                    rows += ",wid,x,y,z";
                }

                if (!actionList.contains(LookupActions.CHAT) && actionList.contains(LookupActions.COMMAND)) {
                    queryTable = "command";
                }
            }
            else if (actionList.contains(LookupActions.SESSION)) {
                queryTable = "session";
                rows = "rowid as id,time," + userColumn + ",wid,x,y,z,action";
            }
            else if (actionList.contains(LookupActions.USERNAME)) {
                queryTable = "username_log";
                rows = "rowid as id,time,uuid," + userColumn;
            }
            else if (actionList.contains(LookupActions.SIGN)) {
                queryTable = "sign";
                rows = "rowid as id,time," + userColumn + ",wid,x,y,z,face,line_1,line_2,line_3,line_4,line_5,line_6,line_7,line_8";
                if (!lookup) {
                    rows += ",action,rolled_back,color,color_secondary,data,waxed";
                }
            }
            else if (actionList.contains(LookupActions.ITEM)) {
                queryTable = "item";
                rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,data as metadata,0 as data,amount,action,rolled_back,0 as entity_spawn_rowid";
            }

            String baseQuery = queryBlock;
            if (queryTable.equals("block")) {
                baseQuery = blockSourceQuery;
            }
            else if (queryTable.equals("container") || queryTable.equals("item")) {
                baseQuery = queryNonBlock;
            }
            else if (restrictTypes && (lookup || !queryTable.equals("sign"))) {
                baseQuery += " AND 1=0";
            }

            if (selectPageRows) {
                rows = "rowid as id,time" + (ConfigHandler.databaseType.isClickHouse() ? ",_key_time,_key_wid,_key_x,_key_z" : "");
                queryLimit = "";
                unionLimit = "";
            }
            if (count) {
                rows = needsOldestTime() ? "COUNT(*) as count,MIN(time) as min_time" : "COUNT(*) as count";
                queryLimit = " LIMIT 5 OFFSET 0";
                queryOrder = "";
                unionLimit = "";
            }

            String unionSelect = "SELECT * FROM (";
            if (ConfigHandler.databaseType.isMySQL()) {
                if (queryTable.equals("block")) {
                    if (!entitySpawnRadius && radius != null && ((long) radius[2] - radius[1]) <= 50 && ((long) radius[6] - radius[5]) <= 50) {
                        index = "USE INDEX(wid) ";
                    }
                    else if (users.length() > 0) {
                        index = "USE INDEX(user) ";
                    }
                    else if (includeBlock.length() > 0 || includeEntity.length() > 0) {
                        index = "USE INDEX(type) ";
                    }
                    else if (restrictWorld && !entitySpawnLocation) {
                        index = "USE INDEX(wid) ";
                    }
                }

                unionSelect = "(";
            }
            else if (ConfigHandler.databaseType.isSQLite()) {
                if (queryTable.equals("block")) {
                    if (includeBlock.length() > 0 || includeEntity.length() > 0) {
                        index = "INDEXED BY block_type_index ";
                    }
                    if (users.length() > 0) {
                        index = "INDEXED BY block_user_index ";
                    }
                    if (!entitySpawnRadius && radius != null && ((long) radius[2] - radius[1]) <= 50 && ((long) radius[6] - radius[5]) <= 50) {
                        index = "INDEXED BY block_index ";
                    }
                    if ((restrictWorld && (users.length() > 0 || includeBlock.length() > 0 || includeEntity.length() > 0))) {
                        index = "";
                    }
                }
            }

            String originalBlockLocationQuery = "";
            String currentBlockLocationQuery = "";
            if (entitySpawnRadius && queryTable.equals("block") && !summary
                    && (ConfigHandler.databaseType.isSQLite() || ConfigHandler.databaseType.isMySQL())
                    && (users.isEmpty() || ((long) radius[2] - radius[1] <= 50 && (long) radius[6] - radius[5] <= 50))
                    && (count || limitCount < 0 || users.isEmpty())) {
                originalBlockLocationQuery = "(" + standardLocationQuery + " AND action" + (lookup ? " IS NOT NULL" : "!=" + LookupActions.ENTITY_SPAWN) + ")";
                currentBlockLocationQuery = "(action=" + LookupActions.ENTITY_SPAWN + " AND " + entitySpawnCurrentLocationQuery
                        + (lookup ? " AND " + standardLocationQuery + " IS NOT TRUE" : "") + ")";
                if (ConfigHandler.databaseType.isMySQL()) {
                    index = "";
                }
                queryOrder = count ? "" : " ORDER BY id DESC";
            }

            if (selectPageRows && ConfigHandler.databaseType.isClickHouse()) {
                boolean useCursor = cursor != null && cursor.isOrderByTime();
                unionLimit = (useCursor ? " AND (time,tbl,id)<(" + cursor.getTime() + "," + cursor.getSource() + "," + cursor.getRowId() + ")" : "")
                        + " ORDER BY time DESC,id DESC LIMIT " + (useCursor ? limitCount : (long) pageOffset + limitCount);
            }

            ClickHouseLookup clickHouseLookup = ConfigHandler.databaseType.isClickHouse()
                    ? new ClickHouseLookup(ConfigHandler.prefix, !lookup || (!count && !selectPageRows && !summary)
                            || (rollbackState != null && rollbackState != LookupRollbackState.ANY),
                            count || selectPageRows || summary, users, startTime, endTime) : null;

            boolean chatLookup = actionList.contains(LookupActions.CHAT);
            boolean commandLookup = actionList.contains(LookupActions.COMMAND);
            if (chatLookup && commandLookup) {
                String chatQuery = appendMessageFilters(baseQuery, messageFilters, "chat", messageFilterBindings);
                String commandQuery = appendMessageFilters(baseQuery, messageFilters, "command", messageFilterBindings);
                chatQuery = restrictSource(chatQuery, pageRows, 0);
                commandQuery = restrictSource(commandQuery, pageRows, 1);
                String chatTable = sourceTable(statement, "chat", locationWorldId, sourceBounds, entityContext, false, pageRows, clickHouseLookup, pageRows == null ? timeQuery : chatQuery.trim());
                String commandTable = sourceTable(statement, "command", locationWorldId, sourceBounds, entityContext, false, pageRows, clickHouseLookup, pageRows == null ? timeQuery : commandQuery.trim());
                query = unionSelect + "SELECT 0 as tbl," + rows + " FROM " + chatTable + " WHERE" + chatQuery + unionLimit + ") UNION ALL ";
                query += unionSelect + "SELECT 1 as tbl," + rows + " FROM " + commandTable + " WHERE" + commandQuery + unionLimit + ")";
                if (!count) {
                    queryOrder = " ORDER BY time DESC, tbl DESC, id DESC";
                }
            }
            else if (chatLookup || commandLookup) {
                baseQuery = appendMessageFilters(baseQuery, messageFilters, queryTable, messageFilterBindings);
            }
            else if (actionList.contains(LookupActions.SIGN)) {
                baseQuery = appendMessageFilters(baseQuery, messageFilters, "sign", messageFilterBindings);
            }

            boolean itemLookup = inventoryQuery;
            if ((lookup && actionList.size() == 0) || (itemLookup && !actionList.contains(LookupActions.BLOCK_BREAK))) {
                if (!count && !selectPageRows) {
                    rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,meta as metadata,data,-1 as amount,action,rolled_back,0 as entity_spawn_rowid";
                }

                String inventoryBlockQuery = blockSourceQuery;
                if (inventoryQuery) {
                    if (validAction) {
                        inventoryBlockQuery = inventoryBlockQuery.replace("action IN(" + action + ")", "action IN(" + LookupActions.BLOCK_PLACE + ")");
                    }
                    else {
                        inventoryBlockQuery = inventoryBlockQuery.replace("action NOT IN(-1)", "action IN(" + LookupActions.BLOCK_PLACE + ")");
                    }

                    if (!count && !selectPageRows) {
                        rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,meta as metadata,data,1 as amount,action,rolled_back,0 as entity_spawn_rowid";
                    }
                }

                String sourceQuery = restrictSource(inventoryBlockQuery, pageRows, InventorySources.BLOCK);
                String sourceTable = sourceTable(statement, "block", locationWorldId, sourceBounds, entityContext, entitySpawnLocation, pageRows, clickHouseLookup, pageRows == null ? timeQuery : sourceQuery.trim());
                query = unionSelect + blockQuery(rows, sourceTable, index, sourceQuery, entitySpawnLocationQuery, originalBlockLocationQuery, currentBlockLocationQuery, count) + unionLimit + ") UNION ALL ";
                itemLookup = true;
            }

            if (itemLookup) {
                if (!count && !selectPageRows) {
                    rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,0 as entity_spawn_rowid";
                }
                String containerSourceQuery = restrictSource(queryNonBlock, pageRows, InventorySources.CONTAINER);
                String containerTable = sourceTable(statement, "container", locationWorldId, sourceBounds, entityContext, false, pageRows, clickHouseLookup, pageRows == null ? timeQuery : containerSourceQuery.trim());
                query = query + unionSelect + "SELECT 1 as tbl," + rows + " FROM " + containerTable + " WHERE" + containerSourceQuery + unionLimit + ") UNION ALL ";

                if (!count && !selectPageRows) {
                    rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,entity_spawn_rowid";
                }
                String entityContainerSourceQuery = restrictSource(queryEntityContainer, pageRows, InventorySources.ENTITY_CONTAINER);
                String entityContainerTable = sourceTable(statement, "entity_container", locationWorldId, sourceBounds, entityContext, entityContainerLocation, pageRows, clickHouseLookup, pageRows == null ? timeQuery : entityContainerSourceQuery.trim(), entityContainerId);
                query = query + unionSelect + "SELECT " + InventorySources.ENTITY_CONTAINER + " as tbl," + rows + " FROM " + entityContainerTable + " WHERE" + entityContainerSourceQuery + unionLimit + ") UNION ALL ";

                if (!count && !selectPageRows) {
                    rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,data as metadata,0 as data,amount,action,rolled_back,0 as entity_spawn_rowid";
                }
                if (!count) {
                    queryOrder = " ORDER BY time DESC, tbl DESC, id DESC";
                }

                if (actionExclude.length() > 0) {
                    queryNonBlock = queryNonBlock.replace("action NOT IN(-1)", "action NOT IN(" + actionExclude + ")");
                }

                String itemSourceQuery = restrictSource(queryNonBlock, pageRows, InventorySources.ITEM);
                String itemTable = sourceTable(statement, "item", locationWorldId, sourceBounds, entityContext, false, pageRows, clickHouseLookup, pageRows == null ? timeQuery : itemSourceQuery.trim());
                query = query + unionSelect + "SELECT 2 as tbl," + rows + " FROM " + itemTable + " WHERE" + itemSourceQuery + unionLimit + ")";
            }

            if (!itemLookup && (actionList.contains(LookupActions.CONTAINER) || actionList.contains(LookupActions.INSPECT_CONTAINER))) {
                if (!count && !selectPageRows) {
                    rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,0 as entity_spawn_rowid";
                }
                if (entityContainerId == null) {
                    String sourceQuery = restrictSource(queryNonBlock, pageRows, 0);
                    String sourceTable = sourceTable(statement, "container", locationWorldId, sourceBounds, entityContext, false, pageRows, clickHouseLookup, pageRows == null ? timeQuery : sourceQuery.trim());
                    query = unionSelect + "SELECT 0 as tbl," + rows + " FROM " + sourceTable + " WHERE" + sourceQuery + unionLimit + ")";
                }
                if (includeEntityContainers) {
                    if (!query.isEmpty()) {
                        query += " UNION ALL ";
                    }
                    if (!count && !selectPageRows) {
                        rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,data,amount,action,rolled_back,entity_spawn_rowid";
                    }
                    String sourceQuery = restrictSource(queryEntityContainer, pageRows, InventorySources.ENTITY_CONTAINER);
                    String sourceTable = sourceTable(statement, "entity_container", locationWorldId, sourceBounds, entityContext, entityContainerLocation, pageRows, clickHouseLookup, pageRows == null ? timeQuery : sourceQuery.trim(), entityContainerId);
                    query += unionSelect + "SELECT " + InventorySources.ENTITY_CONTAINER + " as tbl," + rows + " FROM " + sourceTable + " WHERE" + sourceQuery + unionLimit + ")";
                }
                if (!count) {
                    queryOrder = " ORDER BY time DESC, tbl DESC, id DESC";
                }
            }

            if (includeEntityInteractions) {
                if (query.isEmpty()) {
                    if (!count && !selectPageRows) {
                        rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,meta as metadata,data,-1 as amount,action,rolled_back,0 as entity_spawn_rowid";
                    }
                    String sourceQuery = restrictSource(blockSourceQuery, pageRows, InventorySources.BLOCK);
                    String sourceTable = sourceTable(statement, "block", locationWorldId, sourceBounds, entityContext, entitySpawnLocation, pageRows, clickHouseLookup, pageRows == null ? timeQuery : sourceQuery.trim());
                    query = unionSelect + blockQuery(rows, sourceTable, index, sourceQuery, entitySpawnLocationQuery, originalBlockLocationQuery, currentBlockLocationQuery, count) + unionLimit + ")";
                }

                if (!count && !selectPageRows) {
                    rows = "rowid as id,time," + userColumn + ",wid,x,y,z,type,metadata,action as data,-1 as amount," + LookupActions.INTERACTION + " as action,rolled_back,entity_spawn_rowid";
                }
                String sourceQuery = restrictSource(queryEntityInteraction, pageRows, InventorySources.ENTITY_INTERACTION);
                String sourceTable = sourceTable(statement, "entity_interaction", locationWorldId, sourceBounds, entityContext, entityInteractionLocation, pageRows, clickHouseLookup, pageRows == null ? timeQuery : sourceQuery.trim());
                query += " UNION ALL " + unionSelect + "SELECT " + InventorySources.ENTITY_INTERACTION + " as tbl," + rows + " FROM " + sourceTable + " WHERE" + sourceQuery + unionLimit + ")";
                if (!count) {
                    queryOrder = " ORDER BY time DESC, tbl DESC, id DESC";
                }
            }

            if (query.length() == 0) {
                if (actionExclude.length() > 0) {
                    baseQuery = baseQuery.replace("action NOT IN(-1)", "action NOT IN(" + actionExclude + ")");
                }

                boolean entityFallback = queryTable.equals("block") ? entitySpawnLocation
                        : queryTable.equals("entity_container") ? entityContainerLocation
                                : queryTable.equals("entity_interaction") && entityInteractionLocation;
                baseQuery = restrictSource(baseQuery, pageRows, 0);
                Integer exactEntitySpawnRowId = queryTable.equals("entity_container") ? entityContainerId : null;
                String sourceTable = sourceTable(statement, queryTable, locationWorldId, sourceBounds, entityContext, entityFallback, pageRows, clickHouseLookup, pageRows == null ? timeQuery : baseQuery.trim(), exactEntitySpawnRowId);
                query = queryTable.equals("block")
                        ? blockQuery(rows, sourceTable, index, baseQuery, entitySpawnLocationQuery, originalBlockLocationQuery, currentBlockLocationQuery, count)
                        : "SELECT 0 as tbl," + rows + " FROM " + sourceTable + " " + index + "WHERE" + baseQuery;
            }

            if (selectPageRows) {
                if (ConfigHandler.databaseType.isClickHouse()) {
                    query = buildClickHousePageQuery(query, pageOffset, limitCount, cursor, queryOrder.contains("time DESC"));
                }
                else {
                    query = buildDuckDBPageQuery(query, entityLocationCte, pageOffset, limitCount, knownTotalRows, cursor, queryOrder.contains("time DESC"));
                }
            }
            else if (summary) {
                query = buildSummaryQuery(query, inventoryQuery, countGroups, includeGroupCount, limitOffset, limitCount);
            }
            else {
                if (ConfigHandler.databaseType.isClickHouse() && query.contains(" UNION ALL ")) {
                    query = "SELECT * FROM (" + query + ") AS coreprotectLookupUnion" + queryOrder + queryLimit;
                }
                else {
                    query = query + queryOrder + queryLimit;
                }
            }
            if (!selectPageRows && !entityLocationCte.isEmpty()) {
                query = "WITH " + entityLocationCte + " " + query;
            }
            if (pageRows != null) {
                messageFilterBindings.clear();
            }
            try {
                results = executeQuery(statement, clickHouseLookup == null ? query : clickHouseLookup.query(statement, query, false), messageFilterBindings);
            }
            catch (SQLException exception) {
                if (clickHouseLookup == null || !clickHouseLookup.shouldRetry(exception)) {
                    throw exception;
                }
                results = executeQuery(statement, clickHouseLookup.query(statement, query, true), messageFilterBindings);
            }
        }
        catch (Exception e) {
            Database.reportDatabaseFailure(e);
        }

        return results;
    }

    private static String usernamePredicates(Statement statement, List<String> checkUuids, List<String> checkUsers, List<String> excludeUsers, List<String> bindings) throws SQLException {
        StringBuilder sql = new StringBuilder();
        appendUuidPredicate(sql, checkUuids, false, bindings);
        if (!checkUsers.contains("#global") && checkUsers.stream().anyMatch(name -> !"#container".equals(name))) {
            Set<String> included = resolveUsernameUuids(statement, checkUsers);
            if (included.isEmpty()) {
                sql.append(" 1=0 AND");
            }
            else {
                appendUuidPredicate(sql, included, false, bindings);
            }
        }
        appendUuidPredicate(sql, resolveUsernameUuids(statement, excludeUsers), true, bindings);
        return sql.toString();
    }

    private static Set<String> resolveUsernameUuids(Statement statement, List<String> users) throws SQLException {
        Set<String> result = new LinkedHashSet<>();
        for (String name : users) {
            if ("#container".equals(name) || "#global".equals(name)) {
                continue;
            }
            String uuid = UserStatement.getUuid(statement.getConnection(), name);
            if (uuid != null && !uuid.isEmpty()) {
                result.add(uuid);
            }
        }
        return result;
    }

    private static void appendUuidPredicate(StringBuilder sql, Collection<String> values, boolean exclude, List<String> bindings) {
        if (!values.isEmpty()) {
            sql.append(exclude ? " uuid NOT IN(" : " uuid IN(")
                    .append(String.join(",", Collections.nCopies(values.size(), "?"))).append(") AND");
            bindings.addAll(values);
        }
    }

    private enum QueryMode {
        ROWS, COUNT, SUMMARY, SUMMARY_COUNT, SUMMARY_PAGE, PAGE_IDS
    }

    private static final class QueryOptions {
        private final QueryMode mode;
        private final int limitOffset;
        private final int limitCount;
        private final boolean restrictWorld;
        private final boolean lookup;
        private final Integer entityContainerId;
        private final LookupRollbackState rollbackState;
        private final int explicitWorldId;
        private final Map<Integer, List<PageRow>> selectedRows;
        private final PageSelection page;

        private QueryOptions(QueryMode mode, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup,
                Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId, Map<Integer, List<PageRow>> selectedRows, PageSelection page) {
            this.mode = mode;
            this.limitOffset = limitOffset;
            this.limitCount = limitCount;
            this.restrictWorld = restrictWorld;
            this.lookup = lookup;
            this.entityContainerId = entityContainerId;
            this.rollbackState = rollbackState;
            this.explicitWorldId = explicitWorldId;
            this.selectedRows = selectedRows;
            this.page = page;
        }

        private static QueryOptions rows(QueryMode mode, int limitOffset, int limitCount, boolean restrictWorld, boolean lookup,
                Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId, Map<Integer, List<PageRow>> selectedRows) {
            return new QueryOptions(mode, limitOffset, limitCount, restrictWorld, lookup, entityContainerId, rollbackState, explicitWorldId, selectedRows, null);
        }

        private static QueryOptions page(int offset, int limit, long knownTotalRows, LookupCursor cursor, boolean restrictWorld, boolean lookup,
                Integer entityContainerId, LookupRollbackState rollbackState, int explicitWorldId) {
            return new QueryOptions(QueryMode.PAGE_IDS, offset, limit, restrictWorld, lookup, entityContainerId, rollbackState, explicitWorldId, null,
                    new PageSelection(knownTotalRows, cursor));
        }
    }

    private static final class PageSelection {
        private final long knownTotalRows;
        private final LookupCursor cursor;

        private PageSelection(long knownTotalRows, LookupCursor cursor) {
            this.knownTotalRows = knownTotalRows;
            this.cursor = cursor;
        }
    }

    private static String blockQuery(String rows, String table, String index, String predicate, String entityLocation, String originalLocation, String currentLocation, boolean count) {
        String select = "SELECT 0 as tbl," + rows + " FROM " + table + " ";
        if (originalLocation.isEmpty()) {
            return select + index + "WHERE" + predicate;
        }

        String originalQuery = select + index + "WHERE" + predicate.replace(entityLocation, originalLocation);
        String currentIndex = ConfigHandler.databaseType.isMySQL() ? "USE INDEX(PRIMARY) " : "NOT INDEXED ";
        String currentQuery = select + currentIndex + "WHERE" + predicate.replace(entityLocation, currentLocation);
        String projection = count ? "SELECT 0 as tbl,SUM(count) as count" : "SELECT *";
        return projection + (count && needsOldestTime() ? ",MIN(min_time) as min_time" : "")
                + " FROM (" + originalQuery + " UNION ALL " + currentQuery + ") AS coreprotect_block";
    }

    private static final class PageRow {

        private final long id;
        private final long time;
        private final int world;
        private final int x;
        private final int z;

        private PageRow(ResultSet result, long id) throws SQLException {
            this.id = id;
            boolean clickHouse = ConfigHandler.databaseType.isClickHouse();
            time = clickHouse ? result.getLong("_key_time") : 0;
            world = clickHouse ? result.getInt("_key_wid") : 0;
            x = clickHouse ? result.getInt("_key_x") : 0;
            z = clickHouse ? result.getInt("_key_z") : 0;
        }
    }

    private static String restrictSource(String query, Map<Integer, List<PageRow>> pageRows, int source) {
        if (pageRows != null) {
            List<PageRow> rows = pageRows.get(source);
            if (rows == null || rows.isEmpty()) {
                return " 1=0";
            }
            if (ConfigHandler.databaseType.isClickHouse()) {
                StringJoiner predicates = new StringJoiner(" OR ", " (", ")");
                for (PageRow row : rows) {
                    predicates.add("(rowid=" + row.id + " AND _key_time=" + row.time + " AND _key_wid=" + row.world
                            + " AND _key_x=" + row.x + " AND _key_z=" + row.z + ")");
                }
                return predicates.toString();
            }
            StringJoiner values = new StringJoiner(",");
            for (PageRow row : rows) {
                values.add(Long.toString(row.id));
            }
            return " rowid IN(" + values + ")";
        }
        return query;
    }

    private static String sourceTable(Statement statement, String table, int worldId, Integer[] sourceBounds, EntityLookupContext entityContext, boolean entityFallback, Map<Integer, List<PageRow>> pageRows, ClickHouseLookup clickHouseLookup, String keyPredicate) throws Exception {
        return sourceTable(statement, table, worldId, sourceBounds, entityContext, entityFallback, pageRows, clickHouseLookup, keyPredicate, null);
    }

    private static String sourceTable(Statement statement, String table, int worldId, Integer[] sourceBounds, EntityLookupContext entityContext, boolean entityFallback, Map<Integer, List<PageRow>> pageRows, ClickHouseLookup clickHouseLookup, String keyPredicate, Integer exactEntitySpawnRowId) throws Exception {
        String tableName = ConfigHandler.prefix + table;
        if (ConfigHandler.databaseType.isClickHouse()) {
            return clickHouseLookup.lookupTable(table, keyPredicate);
        }
        if (!ConfigHandler.databaseType.isDuckDB() || pageRows != null) {
            return tableName;
        }
        if (exactEntitySpawnRowId != null) {
            return DuckDBSpatialIndex.entityTableExpression(statement.getConnection(), ConfigHandler.prefix, table, Collections.singleton(exactEntitySpawnRowId), "duckdb_spatial_rows");
        }
        if (sourceBounds == null) {
            return tableName;
        }
        if (entityFallback && !entityContext.isReusable()) {
            return tableName;
        }

        Set<Integer> entitySpawnRowIds = entityFallback ? entityContext.getEntitySpawnRowIds() : Collections.emptySet();
        Set<Long> blockRowIds = entityFallback && table.equals("block") ? entityContext.getBlockRowIds() : Collections.emptySet();
        return DuckDBSpatialIndex.tableExpression(
                statement.getConnection(),
                ConfigHandler.prefix,
                table,
                worldId,
                sourceBounds[1],
                sourceBounds[2],
                sourceBounds[5],
                sourceBounds[6],
                entitySpawnRowIds,
                blockRowIds
        );
    }

    private static String entityLocationCte(EntityLookupContext context, String databaseLocation) {
        if (context.getRows().isEmpty()) {
            return "entity_location_rows AS MATERIALIZED (SELECT CAST(NULL AS BIGINT) AS rowid,CAST(NULL AS BIGINT) AS block_rowid,CAST(NULL AS BIGINT) AS time WHERE false)";
        }

        StringJoiner values = new StringJoiner(",");
        for (EntityLookupContext.Row row : context.getRows()) {
            String blockRowId = row.getBlockRowId() == null ? "CAST(NULL AS BIGINT)" : Long.toString(row.getBlockRowId());
            String time = row.getTime() == null ? "CAST(NULL AS BIGINT)" : Long.toString(row.getTime());
            String currentWorldId = row.getCurrentWorldId() == null ? "CAST(NULL AS INTEGER)" : Integer.toString(row.getCurrentWorldId());
            String x = nullableDoubleLiteral(row.getX());
            String y = nullableDoubleLiteral(row.getY());
            String z = nullableDoubleLiteral(row.getZ());
            values.add("(" + row.getRowId()
                    + "," + blockRowId
                    + "," + time
                    + ",'" + row.getUuid() + "'"
                    + "," + currentWorldId
                    + "," + x
                    + "," + y
                    + "," + z
                    + ")");
        }
        return "entity_location_rows AS MATERIALIZED (SELECT rowid,block_rowid,time FROM (VALUES " + values
                + ") AS entity_context(rowid,block_rowid,time,uuid,current_wid,x,y,z) WHERE (" + databaseLocation + "))";
    }

    private static String nullableDoubleLiteral(Double value) {
        return value == null ? "CAST(NULL AS DOUBLE)" : doubleLiteral(value);
    }

    private static String doubleLiteral(double value) {
        if (Double.isNaN(value)) {
            return "CAST('NaN' AS DOUBLE)";
        }
        if (value == Double.POSITIVE_INFINITY) {
            return "CAST('Infinity' AS DOUBLE)";
        }
        if (value == Double.NEGATIVE_INFINITY) {
            return "CAST('-Infinity' AS DOUBLE)";
        }
        return Double.toString(value);
    }

    private static String buildDuckDBPageQuery(String sourceQuery, String entityLocationCte, int offset, int limit, long knownTotalRows, LookupCursor cursor, boolean orderByTime) {
        if (limit <= 0) {
            throw new IllegalArgumentException("DuckDB lookup page size must be positive");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("DuckDB lookup page offset must not be negative");
        }
        if (cursor != null && (knownTotalRows < 0L || cursor.isOrderByTime() != orderByTime)) {
            cursor = null;
        }

        StringBuilder query = new StringBuilder("WITH ");
        if (!entityLocationCte.isEmpty()) {
            query.append(entityLocationCte).append(',');
        }
        query.append("candidate_rows AS (SELECT CAST(tbl AS INTEGER) AS tbl,id,time FROM (")
                .append(sourceQuery)
                .append(") lookup_sources),");
        if (cursor != null) {
            query.append("page_candidates AS (SELECT * FROM candidate_rows WHERE ");
            if (orderByTime) {
                query.append("STRUCT_PACK(sort_time := COALESCE(time,-2147483648),tbl := tbl,id := id)<STRUCT_PACK(sort_time := ")
                        .append(cursor.getTime())
                        .append(",tbl := ")
                        .append(cursor.getSource())
                        .append(",id := ")
                        .append(cursor.getRowId())
                        .append(")");
            }
            else {
                query.append("id<").append(cursor.getRowId());
            }
            query.append("),");
        }
        boolean countRows = knownTotalRows < 0L;
        String aggregateSource = cursor == null ? "candidate_rows" : "page_candidates";
        query.append("page_aggregate AS (SELECT ");
        if (countRows) {
            query.append("COUNT(*) AS total_count");
            if (needsOldestTime()) {
                query.append(",MIN(time) AS min_time");
            }
            for (int source = 0; source <= InventorySources.ENTITY_INTERACTION; source++) {
                query.append(",COUNT_IF(tbl=").append(source).append(") AS count_").append(source);
            }
            query.append(',');
        }
        query.append("MAX_BY(STRUCT_PACK(tbl := tbl,id := id,sort_time := COALESCE(time,-2147483648)),");
        if (orderByTime) {
            query.append("STRUCT_PACK(sort_time := COALESCE(time,-2147483648),tbl := tbl,id := id)");
        }
        else {
            query.append("STRUCT_PACK(id := id)");
        }
        long requestedRows = cursor == null ? (long) offset + limit : limit;
        if (requestedRows > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("DuckDB lookup page is too deep");
        }
        query.append(',').append(requestedRows).append(") AS newest FROM ").append(aggregateSource).append(") ")
                .append("SELECT ").append(countRows ? "total_count" : Long.toString(knownTotalRows)).append(" AS total_count");
        if (countRows && needsOldestTime()) {
            query.append(",min_time");
        }
        for (int source = 0; source <= InventorySources.ENTITY_INTERACTION; source++) {
            query.append(',').append(countRows ? "count_" + source : "0").append(" AS count_").append(source);
        }
        query.append(',').append(orderByTime).append(" AS order_by_time,candidate.tbl,candidate.id,candidate.sort_time FROM page_aggregate ")
                .append("LEFT JOIN LATERAL UNNEST(newest) AS page_row(candidate) ON true ");
        if (orderByTime) {
            query.append("ORDER BY candidate.sort_time DESC NULLS LAST,candidate.tbl DESC NULLS LAST,candidate.id DESC NULLS LAST");
        }
        else {
            query.append("ORDER BY candidate.id DESC NULLS LAST");
        }
        if (cursor == null && offset > 0) {
            query.append(" LIMIT ").append(limit).append(" OFFSET ").append(offset);
        }
        return query.toString();
    }

    private static String buildClickHousePageQuery(String sourceQuery, int offset, int limit, LookupCursor cursor, boolean orderByTime) {
        if (limit <= 0) {
            throw new IllegalArgumentException("ClickHouse lookup page size must be positive");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("ClickHouse lookup page offset must not be negative");
        }
        if (cursor != null && cursor.isOrderByTime() != orderByTime) {
            cursor = null;
        }
        StringBuilder query = new StringBuilder("SELECT tbl,id,time AS sort_time,")
                .append(orderByTime).append(" AS order_by_time,_key_time,_key_wid,_key_x,_key_z FROM (").append(sourceQuery)
                .append(") AS coreprotectLookupCandidates");
        if (cursor != null) {
            if (orderByTime) {
                query.append(" WHERE (time,tbl,id)<(").append(cursor.getTime()).append(',')
                        .append(cursor.getSource()).append(',').append(cursor.getRowId()).append(')');
            }
            else {
                query.append(" WHERE id<").append(cursor.getRowId());
            }
        }
        query.append(orderByTime ? " ORDER BY time DESC,tbl DESC,id DESC" : " ORDER BY id DESC")
                .append(" LIMIT ").append(limit);
        if (cursor == null && offset > 0) {
            query.append(" OFFSET ").append(offset);
        }
        return query.toString();
    }

    private static String buildRollbackPredicate(LookupRollbackState rollbackState, boolean inventoryRollback) {
        if (rollbackState == null || rollbackState == LookupRollbackState.ANY) {
            return "";
        }

        if (inventoryRollback) {
            return rollbackState == LookupRollbackState.ROLLED_BACK ? "rolled_back IN(2,3)" : "rolled_back IN(0,1)";
        }
        return rollbackState == LookupRollbackState.ROLLED_BACK ? "rolled_back IN(1,3)" : "rolled_back IN(0,2)";
    }

    private static String buildActionPredicate(String actions, List<Integer> actionList, EntityActionFilter entityActionFilter) {
        if (entityActionFilter == EntityActionFilter.DEFAULT) {
            return "action IN(" + actions + ")";
        }

        List<String> predicates = new ArrayList<>();
        StringJoiner nonEntityActions = new StringJoiner(",");
        for (String action : actions.split(",")) {
            if (!action.equals(Integer.toString(LookupActions.ENTITY_KILL)) && !action.equals(Integer.toString(LookupActions.ENTITY_SPAWN))) {
                nonEntityActions.add(action);
            }
        }
        if (nonEntityActions.length() > 0) {
            predicates.add("action IN(" + nonEntityActions + ")");
        }

        String placedEntityTypes = placedEntityTypeIds();
        addEntityActionPredicate(predicates, LookupActions.ENTITY_SPAWN, entityActionFilter.includesPlacedSpawn(actionList, false), entityActionFilter.includesSpawnedEntity(actionList, false), placedEntityTypes);
        addEntityActionPredicate(predicates, LookupActions.ENTITY_KILL, entityActionFilter.includesVehicleKill(actionList, false), entityActionFilter.includesKilledEntity(actionList, false), placedEntityTypes);
        if (predicates.isEmpty()) {
            return "action IN(-1)";
        }
        return "(" + String.join(" OR ", predicates) + ")";
    }

    private static void addEntityActionPredicate(List<String> predicates, int action, boolean includePlaced, boolean includeOther, String placedEntityTypes) {
        if (includePlaced && includeOther) {
            predicates.add("action=" + action);
        }
        else if (includePlaced || includeOther) {
            String typePredicate;
            if (ConfigHandler.databaseType.isDuckDB()) {
                typePredicate = includePlaced
                        ? "list_position([" + placedEntityTypes + "],type) IS NOT NULL"
                        : "(type IS NOT NULL AND list_position([" + placedEntityTypes + "],type) IS NULL)";
            }
            else {
                String negation = includePlaced ? "" : "NOT ";
                typePredicate = "type " + negation + "IN(" + placedEntityTypes + ")";
            }
            predicates.add("(action=" + action + " AND " + typePredicate + ")");
        }
    }

    private static void addEntityTypeIds(StringJoiner filter, EntityType type) {
        for (int id : EntityUtils.getEntityIds(type)) {
            addTypeId(filter, id);
        }
    }

    private static void addMaterialTypeIds(StringJoiner filter, Material material) {
        addTypeId(filter, MaterialUtils.getBlockId(material.name(), false));
        int legacyId = BukkitAdapter.ADAPTER.getLegacyBlockId(material);
        if (legacyId > 0) {
            addTypeId(filter, legacyId);
        }
    }

    private static void addTypeId(StringJoiner filter, int id) {
        if (id >= 0) {
            filter.add(Integer.toString(id));
        }
    }

    private static String sourceTypePredicate(boolean restrictTypes, String include, String exclude, boolean hasExclude) {
        String predicate = restrictTypes ? (include.isEmpty() ? " AND 1=0" : " AND type IN(" + include + ")") : "";
        if (!exclude.isEmpty()) {
            return predicate + " AND type NOT IN(" + exclude + ")";
        }
        return hasExclude ? predicate + " AND type IS NOT NULL" : predicate;
    }

    private static String blockTypePredicate(boolean restrictTypes, String includeMaterial, String includeEntity, String excludeMaterial, String excludeEntity, boolean hasExcludeMaterial, boolean hasExcludeEntity) {
        String entityActions = "(" + LookupActions.ENTITY_KILL + "," + LookupActions.ENTITY_SPAWN + ")";
        String materialAction = "action NOT IN" + entityActions;
        String entityAction = "action IN" + entityActions;
        StringBuilder predicate = new StringBuilder();
        if (restrictTypes) {
            StringJoiner allowed = new StringJoiner(" OR ");
            if (!includeMaterial.isEmpty()) {
                allowed.add("(" + materialAction + " AND type IN(" + includeMaterial + "))");
            }
            if (!includeEntity.isEmpty()) {
                allowed.add("(" + entityAction + " AND type IN(" + includeEntity + "))");
            }
            predicate.append(" AND ").append(allowed.length() == 0 ? "1=0" : "(" + allowed + ")");
        }
        if (!excludeMaterial.isEmpty()) {
            predicate.append(" AND (").append(entityAction).append(" OR type NOT IN(").append(excludeMaterial).append("))");
        }
        else if (hasExcludeMaterial) {
            predicate.append(" AND (").append(entityAction).append(" OR type IS NOT NULL)");
        }
        if (!excludeEntity.isEmpty()) {
            predicate.append(" AND (").append(materialAction).append(" OR type NOT IN(").append(excludeEntity).append("))");
        }
        else if (hasExcludeEntity) {
            predicate.append(" AND (").append(materialAction).append(" OR type IS NOT NULL)");
        }
        return predicate.toString();
    }

    private static String placedEntityTypeIds() {
        StringJoiner ids = new StringJoiner(",");
        for (Integer id : EntitySpawnTracking.getPlacedEntityTypeIds()) {
            ids.add(Integer.toString(id));
        }
        return ids.length() == 0 ? "0" : ids.toString();
    }

    private static String entitySpawnTimeQuery(long startTime, long endTime) {
        StringBuilder query = new StringBuilder();
        if (startTime > 0) {
            query.append(" AND time > ").append(startTime);
        }
        if (endTime > 0) {
            query.append(" AND time <= ").append(endTime);
        }
        return query.toString();
    }

    private static String uuidList(Set<UUID> uuids) {
        StringJoiner result = new StringJoiner(",");
        for (UUID uuid : uuids) {
            result.add("'" + uuid + "'");
        }
        return result.toString();
    }

    private static String appendMessageFilters(String baseQuery, List<String> messageFilters, String table, List<String> bindings) {
        if (messageFilters == null || messageFilters.isEmpty()) {
            return baseQuery;
        }

        List<String> included = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        for (String filter : messageFilters) {
            if (filter != null && filter.startsWith("-")) {
                excluded.add(filter.substring(1));
            }
            else {
                included.add(filter);
            }
        }

        return appendMessageFilters(baseQuery, included, excluded, table, bindings);
    }

    public static String appendMessageFilters(String baseQuery, List<String> included, List<String> excluded, String table, List<String> bindings) {
        List<String> safeIncluded = included == null ? Collections.emptyList() : included;
        List<String> safeExcluded = excluded == null ? Collections.emptyList() : excluded;
        boolean sign = table.equals("sign");
        String query = sign ? appendSignMessagePrefixes(baseQuery, safeIncluded, bindings) : appendMessagePrefixes(baseQuery, safeIncluded, table, bindings);
        return appendMessageExclusions(query, safeExcluded, sign, bindings);
    }

    private static String appendMessagePrefixes(String baseQuery, List<String> messageFilters, String table, List<String> bindings) {
        if (messageFilters.isEmpty()) {
            return baseQuery;
        }

        if (ConfigHandler.databaseType.isColumnar()) {
            String match = ConfigHandler.databaseType.isClickHouse() ? "message ILIKE ?" : "message ILIKE ? ESCAPE '~'";
            StringBuilder query = new StringBuilder(baseQuery).append(" AND (");
            for (int index = 0; index < messageFilters.size(); index++) {
                if (index > 0) {
                    query.append(" OR ");
                }
                query.append(match);
                String filter = messageFilters.get(index) == null ? "" : messageFilters.get(index);
                bindings.add(escapeLike(filter) + "%");
            }
            return query.append(')').toString();
        }

        if (ConfigHandler.databaseType.isSQLite() && MessageFilterSql.anyHasUnicodeCase(messageFilters)) {
            StringBuilder query = new StringBuilder(baseQuery).append(" AND (");
            for (int index = 0; index < messageFilters.size(); index++) {
                if (index > 0) {
                    query.append(" OR ");
                }
                String filter = messageFilters.get(index) == null ? "" : messageFilters.get(index);
                if (MessageFilterSql.hasUnicodeCase(filter)) {
                    query.append(MessageFilterSql.sqliteLike("message"));
                }
                else {
                    query.append("message LIKE ? ESCAPE '~'");
                }
                bindings.add(escapeLike(filter) + "%");
            }
            return query.append(')').toString();
        }

        String alias = table + "FilterRows";
        String match = " LIKE ? ESCAPE '~'";
        StringBuilder query = new StringBuilder(baseQuery)
                .append(" AND rowid IN (SELECT ").append(alias).append(".rowid FROM ")
                .append(ConfigHandler.prefix).append(table).append(" ").append(alias).append(" WHERE (");
        for (int index = 0; index < messageFilters.size(); index++) {
            if (index > 0) {
                query.append(" OR ");
            }

            String prefixExpression = messagePrefix(alias + ".message");
            query.append("(").append(prefixExpression).append(match).append(" AND ")
                    .append(alias).append(".message").append(match).append(")");

            String filter = messageFilters.get(index) == null ? "" : messageFilters.get(index);
            bindings.add(escapeLike(firstCodePoints(filter, 16)) + "%");
            bindings.add(escapeLike(filter) + "%");
        }
        return query.append("))").toString();
    }

    private static String appendSignMessagePrefixes(String baseQuery, List<String> messageFilters, List<String> bindings) {
        if (messageFilters.isEmpty()) {
            return baseQuery;
        }

        // Inline line predicates keep the outer restrictions usable. MySQL can still index merge the line prefix indexes when unrestricted.
        if (ConfigHandler.databaseType.isColumnar() || ConfigHandler.databaseType.isMySQL()) {
            String match = ConfigHandler.databaseType.isColumnar() ? " ILIKE ?" : " LIKE ?";
            if (!ConfigHandler.databaseType.isClickHouse()) {
                match += " ESCAPE '~'";
            }
            StringBuilder query = new StringBuilder(baseQuery).append(" AND (");
            for (int filterIndex = 0; filterIndex < messageFilters.size(); filterIndex++) {
                if (filterIndex > 0) {
                    query.append(" OR ");
                }
                query.append("((").append(SignLookupText.frontFace("face")).append(" AND (");
                appendSignLines(query, 1, 4, match);
                query.append(")) OR (face<>0 AND (");
                appendSignLines(query, 5, 8, match);
                query.append(")))");

                String filter = messageFilters.get(filterIndex) == null ? "" : messageFilters.get(filterIndex);
                String message = escapeLike(filter) + "%";
                for (int line = 1; line <= 8; line++) {
                    bindings.add(message);
                }
            }
            return query.append(')').toString();
        }

        if (ConfigHandler.databaseType.isSQLite() && MessageFilterSql.anyHasUnicodeCase(messageFilters)) {
            StringBuilder query = new StringBuilder(baseQuery).append(" AND (");
            for (int filterIndex = 0; filterIndex < messageFilters.size(); filterIndex++) {
                if (filterIndex > 0) {
                    query.append(" OR ");
                }
                String filter = messageFilters.get(filterIndex) == null ? "" : messageFilters.get(filterIndex);
                boolean unicodeCase = MessageFilterSql.hasUnicodeCase(filter);
                query.append("((").append(SignLookupText.frontFace("face")).append(" AND (");
                appendSqliteSignLines(query, 1, 4, unicodeCase);
                query.append(")) OR (face<>0 AND (");
                appendSqliteSignLines(query, 5, 8, unicodeCase);
                query.append(")))");

                String message = escapeLike(filter) + "%";
                for (int line = 1; line <= 8; line++) {
                    bindings.add(message);
                }
            }
            return query.append(')').toString();
        }

        String alias = "signFilterRows";
        String match = " LIKE ? ESCAPE '~'";
        StringBuilder query = new StringBuilder(baseQuery).append(" AND rowid IN (");
        boolean union = false;
        for (String rawFilter : messageFilters) {
            String filter = rawFilter == null ? "" : rawFilter;
            String prefix = escapeLike(firstCodePoints(filter, 16)) + "%";
            String message = escapeLike(filter) + "%";
            for (int line = 1; line <= 8; line++) {
                if (union) {
                    query.append(" UNION ALL ");
                }

                String column = "line_" + line;
                String prefixExpression = messagePrefix(alias + "." + column);
                query.append("SELECT ").append(alias).append(".rowid FROM ")
                        .append(ConfigHandler.prefix).append("sign ").append(alias)
                        .append(" WHERE ").append(line <= 4 ? SignLookupText.frontFace(alias + ".face") : alias + ".face <> 0")
                        .append(" AND (").append(prefixExpression).append(match).append(" AND ")
                        .append(alias).append(".").append(column).append(match).append(")");
                bindings.add(prefix);
                bindings.add(message);
                union = true;
            }
        }
        return query.append(")").toString();
    }

    private static String appendMessageExclusions(String baseQuery, List<String> excluded, boolean sign, List<String> bindings) {
        if (excluded.isEmpty()) {
            return baseQuery;
        }

        String match = (ConfigHandler.databaseType.isColumnar() ? " NOT ILIKE ?" : " NOT LIKE ?")
                + (ConfigHandler.databaseType.isClickHouse() ? "" : " ESCAPE '~'");
        boolean sqlite = ConfigHandler.databaseType.isSQLite();
        StringBuilder query = new StringBuilder(baseQuery);
        for (String rawFilter : excluded) {
            String filter = rawFilter == null ? "" : rawFilter;
            String pattern = escapeLike(filter) + "%";
            boolean sqliteUnicode = sqlite && MessageFilterSql.hasUnicodeCase(filter);
            if (sign) {
                query.append(" AND ((").append(SignLookupText.frontFace("face")).append(" AND (");
                appendExcludedSignLines(query, 1, 4, match, sqliteUnicode);
                query.append(")) OR (face<>0 AND (");
                appendExcludedSignLines(query, 5, 8, match, sqliteUnicode);
                query.append(")))");
                for (int line = 1; line <= 8; line++) {
                    bindings.add(pattern);
                }
            }
            else {
                if (sqliteUnicode) {
                    query.append(" AND (message IS NULL OR ").append(MessageFilterSql.sqliteNotLike("message")).append(')');
                }
                else {
                    query.append(" AND (message IS NULL OR message").append(match).append(')');
                }
                bindings.add(pattern);
            }
        }
        return query.toString();
    }

    private static void appendExcludedSignLines(StringBuilder query, int firstLine, int lastLine, String match, boolean sqliteUnicode) {
        for (int line = firstLine; line <= lastLine; line++) {
            if (line > firstLine) {
                query.append(" AND ");
            }
            String column = "line_" + line;
            if (sqliteUnicode) {
                query.append('(').append(column).append(" IS NULL OR ").append(MessageFilterSql.sqliteNotLike(column)).append(')');
            }
            else {
                query.append('(').append(column).append(" IS NULL OR ").append(column).append(match).append(')');
            }
        }
    }

    private static void appendSignLines(StringBuilder query, int firstLine, int lastLine, String match) {
        for (int line = firstLine; line <= lastLine; line++) {
            if (line > firstLine) {
                query.append(" OR ");
            }
            query.append("line_").append(line).append(match);
        }
    }

    private static void appendSqliteSignLines(StringBuilder query, int firstLine, int lastLine, boolean unicodeCase) {
        for (int line = firstLine; line <= lastLine; line++) {
            if (line > firstLine) {
                query.append(" OR ");
            }
            String column = "line_" + line;
            if (unicodeCase) {
                query.append(MessageFilterSql.sqliteLike(column));
            }
            else {
                query.append(column).append(" LIKE ? ESCAPE '~'");
            }
        }
    }

    private static String firstCodePoints(String value, int maximum) {
        if (value == null) {
            return "";
        }
        int codePoints = value.codePointCount(0, value.length());
        if (codePoints <= maximum) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maximum));
    }

    private static String messagePrefix(String column) {
        if (ConfigHandler.databaseType.isMySQL()) {
            return column;
        }
        return "substr(" + column + ",1,16)";
    }

    private static String escapeLike(String value) {
        if (ConfigHandler.databaseType.isClickHouse()) {
            return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        }
        return value.replace("~", "~~").replace("%", "~%").replace("_", "~_");
    }

    private static String buildSummaryQuery(String sourceQuery, boolean inventoryQuery, boolean countGroups, boolean includeGroupCount, int limitOffset, int limitCount) {
        String userColumn = ConfigHandler.databaseType.getUserColumn();
        int blockPositiveAction = inventoryQuery ? LookupActions.BLOCK_BREAK : LookupActions.BLOCK_PLACE;
        int transactionPositiveAction = inventoryQuery ? ItemTransactionActions.REMOVE : ItemTransactionActions.ADD;
        String positiveActions = transactionPositiveAction + "," + ItemTransactionActions.PICKUP + "," + ItemTransactionActions.REMOVE_ENDER + "," + ItemTransactionActions.CREATE + "," + ItemTransactionActions.BUY;
        String delta = "CASE WHEN amount=-1 THEN CASE WHEN action=" + blockPositiveAction + " THEN 1 ELSE -1 END "
                + "WHEN action IN(" + positiveActions + ") THEN amount ELSE -amount END";
        String eligible = "((amount=-1 AND action IN(" + LookupActions.BLOCK_BREAK + "," + LookupActions.BLOCK_PLACE + ")) OR "
                + "(amount<>-1 AND action BETWEEN " + ItemTransactionActions.REMOVE + " AND " + ItemTransactionActions.BUY + "))";
        String contributions = "SELECT " + userColumn + ",type," + delta + " AS delta FROM (" + sourceQuery + ") summary_source WHERE " + eligible;
        String grouped = "SELECT " + userColumn + ",type,SUM(CASE WHEN delta<0 THEN -delta ELSE 0 END) AS removed_amount,"
                + "SUM(CASE WHEN delta>0 THEN delta ELSE 0 END) AS placed_amount,SUM(delta) AS net_amount "
                + "FROM (" + contributions + ") summary_contributions GROUP BY " + userColumn + ",type";
        if (countGroups) {
            return "SELECT COUNT(*) AS count FROM (" + grouped + ") summary_groups";
        }

        String totalCount = includeGroupCount ? ",COUNT(*) OVER() AS total_count" : "";
        String query = "SELECT " + userColumn + ",type,removed_amount,placed_amount,net_amount AS amount" + totalCount + " FROM (" + grouped + ") summary_groups ORDER BY ABS(net_amount) DESC," + userColumn + " ASC,type ASC";
        if (limitOffset > -1 && limitCount > -1) {
            query += " LIMIT " + limitCount + " OFFSET " + limitOffset;
        }
        return query;
    }

    private static ResultSet executeQuery(Statement statement, String query, List<String> bindings) throws Exception {
        if (bindings.isEmpty()) {
            return statement.executeQuery(query);
        }

        PreparedStatement preparedStatement = statement.getConnection().prepareStatement(query);
        try {
            int queryTimeout = statement.getQueryTimeout();
            if (queryTimeout > 0) {
                preparedStatement.setQueryTimeout(queryTimeout);
            }
            for (int index = 0; index < bindings.size(); index++) {
                preparedStatement.setString(index + 1, bindings.get(index));
            }
            preparedStatement.closeOnCompletion();
            return preparedStatement.executeQuery();
        }
        catch (Exception e) {
            preparedStatement.close();
            throw e;
        }
    }

}
