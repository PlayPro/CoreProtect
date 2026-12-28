package net.coreprotect.database.rollback;

import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.LookupCommand;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.Lookup;
import net.coreprotect.database.LookupConverter;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.database.statement.EntityStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.entity.EntitySpawnRecord;
import net.coreprotect.model.item.InventorySources;
import net.coreprotect.model.lookup.EntityLookupContext;
import net.coreprotect.model.rollback.RollbackRowSnapshot;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.thread.TickTimeMonitor;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.DatabaseUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.WorldUtils;

public class Rollback extends RollbackUtil {

    private static final long ROLLBACK_BATCH_BUDGET_BASELINE_NANOS = 25_000_000L;
    private static final long ROLLBACK_BATCH_BUDGET_FLOOR_NANOS = 20_000_000L;
    private static final long ROLLBACK_BATCH_BUDGET_CEILING_NANOS = 50_000_000L;
    private static final long ROLLBACK_BATCH_TICK_YIELD_NANOS = 50_000_000L;
    private static final int CHUNK_PREFETCH_DISTANCE = 8;

    public static boolean includesItems(List<String> users, List<Integer> actions, List<Object> include, Map<Object, Boolean> exclude, boolean enabled) {
        return includesItems(users, actions, includesContainerPlacement(actions, include, exclude), enabled);
    }

    private static boolean includesItems(List<String> users, List<Integer> actions, boolean containerPlacement, boolean enabled) {
        return enabled && !users.contains("#container") && (actions.isEmpty() || actions.contains(LookupActions.CONTAINER) || containerPlacement);
    }

    private static boolean includesContainerPlacement(List<Integer> actions, List<Object> include, Map<Object, Boolean> exclude) {
        if (actions.contains(LookupActions.BLOCK_PLACE)) {
            for (Object target : include) {
                if (target instanceof Material && !exclude.containsKey(target) && BlockGroup.CONTAINERS.contains(target)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static List<String[]> performRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, final int preview) {
        return performRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, EntityActionFilter.DEFAULT, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, preview);
    }

    public static List<String[]> performRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, final int preview) {
        return performRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, preview, null);
    }

    public static List<String[]> performRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, final int preview, BooleanSupplier admission) {
        return performRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, preview, admission, null, null);
    }

    public static List<String[]> performRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, final int preview, BooleanSupplier admission, RollbackRowSnapshot replaySnapshot, RollbackRowSnapshot.Builder captureBuilder) {
        return performRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, preview, admission, replaySnapshot, captureBuilder, null);
    }

    public static List<String[]> performRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, final int preview, BooleanSupplier admission, RollbackRowSnapshot replaySnapshot, RollbackRowSnapshot.Builder captureBuilder, Supplier<SavedRollbackEntry> beforeCompletionOutput) {
        Integer containerEntityId = user != null && actionList.contains(LookupActions.INSPECT_CONTAINER) && replaySnapshot == null
                ? LookupCommand.resolveContainerEntityId(user.getName()) : null;
        return performRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, preview, admission, replaySnapshot, captureBuilder, beforeCompletionOutput, containerEntityId);
    }

    public static List<String[]> performRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, EntityActionFilter entityActionFilter, Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, final int preview, BooleanSupplier admission, RollbackRowSnapshot replaySnapshot, RollbackRowSnapshot.Builder captureBuilder, Supplier<SavedRollbackEntry> beforeCompletionOutput, Integer containerEntityId) {
        List<String[]> list = new ArrayList<>();
        EntitySpawnRollbackHandler.Context entitySpawnContext = null;
        String userString = user == null ? "#server" : user.getName();
        RollbackDiagnostics diagnostics = new RollbackDiagnostics(userString, rollbackType, preview);

        try {
            long timeStart = System.currentTimeMillis();
            if (replaySnapshot != null && replaySnapshot.isEmpty()) {
                if (preview == 0 && Consumer.isPersistenceHalted()) {
                    diagnostics.report("Database persistence halted before rollback updates could be queued.", location, null);
                    sendAborted(user);
                    return null;
                }
                if (admission != null && !admission.getAsBoolean()) {
                    return null;
                }
                long timeFinish = System.currentTimeMillis();
                double totalSeconds = (timeFinish - timeStart) / 1000.0;
                SavedRollbackEntry completed = beforeCompletionOutput != null ? beforeCompletionOutput.get() : null;
                if (user != null) {
                    RollbackComplete.output(user, location, checkUsers, restrictList, excludeList, excludeUserList, actionList, timeString, 0, totalSeconds, 0, 0, 0, rollbackType, radius, verbose, restrictWorld, preview, completed);
                }
                return list;
            }

            List<Object[]> lookupList = new ArrayList<>();
            EntityLookupContext entityContext = EntityLookupContext.legacy(Collections.emptySet(), Collections.emptySet());
            Integer exactEntityContainerId = replaySnapshot != null
                    ? (actionList.contains(5) && replaySnapshot.entityContainerRowIds().length > 0 && replaySnapshot.containerRowIds().length == 0 ? 0 : null)
                    : containerEntityId;
            boolean rollbackContainerItems = includesContainerPlacement(actionList, restrictList, excludeList);
            List<Object> itemRestrictList = rollbackContainerItems ? new ArrayList<>() : new ArrayList<>(restrictList);
            Map<Object, Boolean> itemExcludeList = rollbackContainerItems ? new HashMap<>() : new HashMap<>(excludeList);
            boolean includeItemLookup = preview == 0 && exactEntityContainerId == null
                    && includesItems(checkUsers, actionList, rollbackContainerItems, Config.getGlobal().ROLLBACK_ITEMS);
            boolean entityLocationsReconciled = false;

            if ((!actionList.contains(LookupActions.CONTAINER) && !actionList.contains(5) && !checkUsers.contains("#container")) || exactEntityContainerId != null) {
                boolean includeEntitySpawns = entityActionFilter.includesAnySpawn(actionList, Config.getGlobal().ROLLBACK_ENTITIES);
                if (replaySnapshot == null && !ConfigHandler.databaseType.isDuckDB() && !lookup && rollbackType == 0 && radius != null && includeEntitySpawns) {
                    Set<UUID> databaseCandidates = includeItemLookup
                            ? EntitySpawnStatement.loadActiveUuids(statement.getConnection(), location, radius)
                            : EntitySpawnStatement.loadActiveUuids(statement.getConnection(), location, radius, startTime, endTime);
                    EntitySpawnTracking.LoadedEntityRadius loadedEntities = EntitySpawnTracking.findLoadedEntities(location, radius, databaseCandidates);
                    entityContext = EntityLookupContext.legacy(loadedEntities.getInside(), loadedEntities.getLoadedCandidates());
                    entityLocationsReconciled = true;
                }
                if (replaySnapshot != null) {
                    lookupList = Lookup.performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, entityContext, location, radius, null, startTime, endTime, -1, -1, restrictWorld, lookup, exactEntityContainerId, replaySnapshot);
                }
                else {
                    lookupList = Lookup.performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, entityActionFilter, entityContext, location, radius, null, startTime, endTime, -1, -1, restrictWorld, lookup, exactEntityContainerId);
                }
            }

            if (lookupList == null) {
                sendAborted(user, "Unable to load rollback records from the database.");
                return null;
            }

            List<Object[]> spawnList = new ArrayList<>();
            List<Object[]> trackedKillList = new ArrayList<>();
            List<Object[]> entityContainerList = new ArrayList<>();
            List<Object[]> entityContainerInventoryList = new ArrayList<>();
            List<Object[]> rollbackLookupList = new ArrayList<>();
            Set<Integer> entitySpawnRowIds = new HashSet<>();
            Set<Integer> entityKillRowIds = new HashSet<>();
            Set<Integer> entityContainerTrackingRowIds = new HashSet<>();
            boolean inventoryRollback = actionList.contains(LookupActions.ITEM);
            for (Object[] row : lookupList) {
                if (row.length > 15 && row[14] instanceof Integer && (Integer) row[14] == InventorySources.ENTITY_CONTAINER) {
                    if (inventoryRollback) {
                        entityContainerInventoryList.add(row);
                    }
                    else {
                        entityContainerList.add(row);
                        entityContainerTrackingRowIds.add((Integer) row[15]);
                    }
                }
                else if ((Integer) row[8] == LookupActions.ENTITY_SPAWN) {
                    spawnList.add(row);
                    entitySpawnRowIds.add((Integer) row[7]);
                }
                else {
                    rollbackLookupList.add(row);
                    if ((Integer) row[8] == LookupActions.ENTITY_KILL && (Integer) row[7] > 0) {
                        entityKillRowIds.add((Integer) row[7]);
                    }
                }
            }
            Map<Integer, EntitySpawnRecord> entitySpawnRecords = EntitySpawnStatement.loadRecords(statement.getConnection(), entitySpawnRowIds);
            if (entitySpawnRecords.size() != entitySpawnRowIds.size()) {
                warnMissingEntityRows("Skipping entity spawn rows with missing tracking data", entitySpawnRowIds, entitySpawnRecords.keySet());
            }
            Map<Integer, EntitySpawnRecord> entityKillRecords = EntitySpawnStatement.loadRecordsByKillRowIds(statement.getConnection(), entityKillRowIds);
            if (!entityKillRecords.isEmpty()) {
                rollbackLookupList.removeIf(row -> {
                    if ((Integer) row[8] == LookupActions.ENTITY_KILL && entityKillRecords.containsKey((Integer) row[7])) {
                        trackedKillList.add(row);
                        return true;
                    }
                    return false;
                });
            }
            Map<Integer, List<Object>> entityKillData = new HashMap<>();
            if (rollbackType == 0 && !trackedKillList.isEmpty()) {
                Set<Integer> requiredKillData = new HashSet<>();
                for (Object[] row : trackedKillList) {
                    int killRowId = (Integer) row[7];
                    EntitySpawnRecord record = entityKillRecords.get(killRowId);
                    if (record != null && record.isRemoved() && MaterialUtils.rolledBack((Integer) row[9], false) == 0) {
                        requiredKillData.add(killRowId);
                    }
                }
                entityKillData.putAll(EntityStatement.loadData(statement.getConnection(), requiredKillData));
                if (entityKillData.size() != requiredKillData.size()) {
                    warnMissingEntityRows("Skipping tracked entity kill rows with missing entity data", requiredKillData, entityKillData.keySet());
                }
            }

            List<Object[]> itemList = new ArrayList<>();
            if (includeItemLookup) {
                List<Integer> itemActionList = new ArrayList<>(actionList);

                if (!itemActionList.contains(LookupActions.CONTAINER)) {
                    itemActionList.add(LookupActions.CONTAINER);
                }

                itemExcludeList.entrySet().removeIf(entry -> Boolean.TRUE.equals(entry.getValue()));
                if (replaySnapshot != null) {
                    if (replaySnapshot.containerRowIds().length > 0
                            || replaySnapshot.entityContainerRowIds().length > 0
                            || (inventoryRollback && (replaySnapshot.itemRowIds().length > 0 || replaySnapshot.blockRowIds().length > 0))) {
                        itemList = Lookup.performLookupRaw(statement, user, checkUuids, checkUsers, itemRestrictList, itemExcludeList, excludeUserList, itemActionList, EntityActionFilter.DEFAULT, entityContext, location, radius, null, startTime, endTime, -1, -1, restrictWorld, lookup, null, replaySnapshot);
                    }
                }
                else {
                    if (!ConfigHandler.databaseType.isDuckDB() && !lookup && radius != null && !entityLocationsReconciled) {
                        Set<UUID> databaseCandidates = EntitySpawnStatement.loadActiveUuids(statement.getConnection(), location, radius);
                        EntitySpawnTracking.LoadedEntityRadius loadedEntities = EntitySpawnTracking.findLoadedEntities(location, radius, databaseCandidates);
                        entityContext = EntityLookupContext.legacy(loadedEntities.getInside(), loadedEntities.getLoadedCandidates());
                    }
                    itemList = Lookup.performLookupRaw(statement, user, checkUuids, checkUsers, itemRestrictList, itemExcludeList, excludeUserList, itemActionList, EntityActionFilter.DEFAULT, entityContext, location, radius, null, startTime, endTime, -1, -1, restrictWorld, lookup, null);
                }
                if (itemList == null) {
                    sendAborted(user, "Unable to load container rollback records from the database.");
                    return null;
                }

                itemList.removeIf(row -> {
                    if (row.length > 15 && row[14] instanceof Integer && (Integer) row[14] == InventorySources.ENTITY_CONTAINER) {
                        if (!inventoryRollback) {
                            entityContainerList.add(row);
                            entityContainerTrackingRowIds.add((Integer) row[15]);
                            return true;
                        }
                    }
                    return false;
                });
            }
            itemList.addAll(entityContainerInventoryList);

            if (!entityContainerTrackingRowIds.isEmpty()) {
                Map<Integer, EntitySpawnRecord> containerRecords = EntitySpawnStatement.loadRecords(statement.getConnection(), entityContainerTrackingRowIds);
                entitySpawnRecords.putAll(containerRecords);
                if (containerRecords.size() != entityContainerTrackingRowIds.size()) {
                    warnMissingEntityRows("Skipping entity container rows with missing tracking data", entityContainerTrackingRowIds, containerRecords.keySet());
                }
            }

            LinkedHashSet<Integer> worldList = new LinkedHashSet<>();
            TreeMap<Long, Integer> chunkList = new TreeMap<>();
            HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList = new HashMap<>();
            HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList = new HashMap<>();
            Set<Integer> inventoryUserUuids = new HashSet<>();
            List<World> loadedWorlds = inventoryRollback ? Bukkit.getWorlds() : Collections.emptyList();
            Integer inventoryDispatchWorld = loadedWorlds.isEmpty() ? null : WorldUtils.getWorldId(loadedWorlds.get(0).getName());
            int listC = 0;
            while (listC < 2) {
                List<Object[]> scanList = rollbackLookupList;

                if (listC == 1) {
                    scanList = itemList;
                }

                for (Object[] result : scanList) {
                    int userId = (Integer) result[2];
                    int rowX = (Integer) result[3];
                    int rowY = (Integer) result[4];
                    int rowZ = (Integer) result[5];
                    int rowWorldId = inventoryDispatchWorld != null && listC == 1 ? inventoryDispatchWorld : (Integer) result[10];
                    int chunkX = rowX >> 4;
                    int chunkZ = rowZ >> 4;
                    long chunkKey = inventoryRollback ? 0 : (chunkX & 0xffffffffL | (chunkZ & 0xffffffffL) << 32);

                    if (chunkList.get(chunkKey) == null) {
                        int distance = 0;
                        if (location != null) {
                            distance = (int) Math.sqrt(Math.pow((Integer) result[3] - location.getBlockX(), 2) + Math.pow((Integer) result[5] - location.getBlockZ(), 2));
                        }

                        chunkList.put(chunkKey, distance);
                    }

                    String rowUser = UserStatement.getName(statement.getConnection(), userId);
                    if (inventoryRollback && inventoryUserUuids.add(userId) && rowUser != null && !rowUser.isEmpty()) {
                        UserStatement.getUuid(statement.getConnection(), rowUser);
                    }

                    HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> modifyList = dataList;
                    if (listC == 1) {
                        modifyList = itemDataList;
                    }

                    if (modifyList.get(rowWorldId) == null) {
                        dataList.put(rowWorldId, new HashMap<>());
                        itemDataList.put(rowWorldId, new HashMap<>());
                        worldList.add(rowWorldId);
                    }

                    if (modifyList.get(rowWorldId).get(chunkKey) == null) {
                        dataList.get(rowWorldId).put(chunkKey, new ArrayList<>());
                        itemDataList.get(rowWorldId).put(chunkKey, new ArrayList<>());
                    }

                    modifyList.get(rowWorldId).get(chunkKey).add(result);
                }

                listC++;
            }

            if (rollbackType == 1) { // Restore
                Iterator<Map.Entry<Integer, HashMap<Long, ArrayList<Object[]>>>> dlIterator = dataList.entrySet().iterator();
                while (dlIterator.hasNext()) {
                    for (ArrayList<Object[]> map : dlIterator.next().getValue().values()) {
                        Collections.reverse(map);
                    }
                }

                dlIterator = itemDataList.entrySet().iterator();
                while (dlIterator.hasNext()) {
                    for (ArrayList<Object[]> map : dlIterator.next().getValue().values()) {
                        Collections.reverse(map);
                    }
                }
            }

            Integer chunkCount = 0;
            entitySpawnContext = EntitySpawnRollbackHandler.prepare(spawnList, entitySpawnRecords, trackedKillList, entityKillRecords, entityKillData, entityContainerList, rollbackType, inventoryRollback, preview, userString, location, replaySnapshot != null ? null : radius, diagnostics, preview == 0 ? captureBuilder : null);
            if (rollbackType == 1) {
                entitySpawnContext.reverseWork();
            }
            else if (preview == 0) {
                Set<Integer> legacyKillIds = new HashSet<>();
                for (Object[] row : rollbackLookupList) {
                    if ((Integer) row[8] == LookupActions.ENTITY_KILL && (Integer) row[7] > 0 && MaterialUtils.rolledBack((Integer) row[9], false) == 0) {
                        legacyKillIds.add((Integer) row[7]);
                    }
                }
                if (!legacyKillIds.isEmpty()) {
                    entitySpawnContext.setLegacyKillData(EntityStatement.loadData(statement.getConnection(), legacyKillIds));
                }
            }
            addEntitySpawnChunks(entitySpawnContext, worldList, chunkList, location);

            if (user != null && verbose && preview == 0 && !actionList.contains(LookupActions.ITEM)) {
                Integer chunks = chunkList.size();
                Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_CHUNKS_FOUND, chunks.toString(), (chunks == 1 ? Selector.FIRST : Selector.SECOND)));
            }

            final String finalUserString = userString;
            RollbackBlockDataCache blockDataCache = new RollbackBlockDataCache();
            List<Entry<Long, Integer>> sortedChunks = DatabaseUtils.entriesSortedByValues(chunkList);
            if (entitySpawnContext.isCancelled()) {
                sendAborted(user);
                return null;
            }
            if (preview == 0 && Consumer.isPersistenceHalted()) {
                entitySpawnContext.reportFailure("Database persistence halted before rollback updates could be queued.", null);
                entitySpawnContext.cancel();
                sendAborted(user);
                return null;
            }
            if (admission != null && !admission.getAsBoolean()) {
                return null;
            }
            try (RollbackSectionLoader sectionLoader = new RollbackSectionLoader(CoreProtect.getInstance())) {
                if (ConfigHandler.isFolia) {
                    chunkCount += processFoliaChunks(sortedChunks, worldList, dataList, itemDataList, rollbackType, preview, finalUserString, user, inventoryRollback, verbose, actionList, blockDataCache, entitySpawnContext, sectionLoader, diagnostics);
                }
                else {
                    chunkCount += processBukkitChunks(sortedChunks, worldList, dataList, itemDataList, rollbackType, preview, finalUserString, user, inventoryRollback, verbose, actionList, blockDataCache, entitySpawnContext, sectionLoader, diagnostics);
                }
            }
            if (!entitySpawnContext.completeDirectTransitions()) {
                entitySpawnContext.cancel();
            }

            chunkList.clear();
            dataList.clear();
            itemDataList.clear();

            if (entitySpawnContext.isCancelled()) {
                sendAborted(user);
                return null;
            }
            int itemCount = entitySpawnContext.getItemCount();
            int blockCount = entitySpawnContext.getBlockCount();
            int entityCount = entitySpawnContext.getEntityCount();
            long timeFinish = System.currentTimeMillis();
            double totalSeconds = (timeFinish - timeStart) / 1000.0;

            SavedRollbackEntry completed = beforeCompletionOutput != null ? beforeCompletionOutput.get() : null;
            if (user != null) {
                RollbackComplete.output(user, location, checkUsers, restrictList, excludeList, excludeUserList, actionList, timeString, chunkCount, totalSeconds, itemCount, blockCount, entityCount, rollbackType, radius, verbose, restrictWorld, preview, completed);
            }

            list = LookupConverter.convertRawLookup(statement, lookupList);
            return list;
        }
        catch (Exception e) {
            diagnostics.report("Rollback or restore execution failed", location, e);
        }
        finally {
            if (entitySpawnContext != null) {
                entitySpawnContext.close();
            }
        }

        return null;
    }

    private static void addEntitySpawnChunks(EntitySpawnRollbackHandler.Context context, LinkedHashSet<Integer> worldList, TreeMap<Long, Integer> chunkList, Location origin) {
        for (EntitySpawnRollbackHandler.Work work : context.getWork()) {
            Location location = work.getLocation();
            int worldId = WorldUtils.getWorldId(location.getWorld().getName());
            int chunkX = location.getBlockX() >> 4;
            int chunkZ = location.getBlockZ() >> 4;
            long chunkKey = chunkX & 0xffffffffL | (chunkZ & 0xffffffffL) << 32;
            if (!chunkList.containsKey(chunkKey)) {
                int distance = origin == null ? 0 : (int) Math.sqrt(Math.pow(location.getBlockX() - origin.getBlockX(), 2) + Math.pow(location.getBlockZ() - origin.getBlockZ(), 2));
                chunkList.put(chunkKey, distance);
            }
            worldList.add(worldId);
        }
    }

    private static void warnMissingEntityRows(String message, Set<Integer> requiredRowIds, Set<Integer> loadedRowIds) {
        List<Integer> missingRowIds = new ArrayList<>();
        for (Integer rowId : requiredRowIds) {
            if (!loadedRowIds.contains(rowId)) {
                missingRowIds.add(rowId);
            }
        }
        warnSkippedEntityRows(message, missingRowIds);
    }

    static void warnSkippedEntityRows(String message, Collection<Integer> skippedRowIds) {
        List<Integer> sortedRowIds = new ArrayList<>(skippedRowIds);
        Collections.sort(sortedRowIds);
        StringBuilder rowIds = new StringBuilder();
        int displayLimit = Math.min(sortedRowIds.size(), 10);
        for (int index = 0; index < displayLimit; index++) {
            if (index > 0) {
                rowIds.append(", ");
            }
            rowIds.append(sortedRowIds.get(index));
        }
        if (sortedRowIds.size() > displayLimit) {
            rowIds.append(" and ").append(sortedRowIds.size() - displayLimit).append(" more");
        }
        Chat.console(message + " (rowid: " + rowIds + ").");
    }

    protected static void sendAborted(CommandSender user) {
        if (user == null) {
            Chat.console(Phrase.build(Phrase.ROLLBACK_ABORTED));
        }
        else {
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_ABORTED));
        }
    }

    protected static void sendAborted(CommandSender user, String reason) {
        Chat.console("Rollback/restore for " + (user == null ? "#server" : user.getName()) + " aborted: " + reason);
        sendAborted(user);
    }

    private static int processFoliaChunks(List<Entry<Long, Integer>> sortedChunks, LinkedHashSet<Integer> worldList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList, int rollbackType, int preview, String userString, CommandSender user, boolean inventoryRollback, boolean verbose, List<Integer> actionList, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context entitySpawnContext, RollbackSectionLoader sectionLoader, RollbackDiagnostics diagnostics) throws InterruptedException {
        FoliaRollbackBatchState batchState = new FoliaRollbackBatchState(buildFoliaChunkWork(sortedChunks, worldList, dataList, itemDataList, entitySpawnContext), sortedChunks.size());
        Collection<World> batchWorlds = collectFoliaWorlds(batchState);
        while (batchState.hasNext()) {
            if (entitySpawnContext.isCancelled()) {
                break;
            }
            processFoliaEmptyChunks(batchState, verbose, user, preview, actionList);
            if (!batchState.hasNext()) {
                break;
            }

            CompletableFuture<Boolean> batchFuture = new CompletableFuture<>();
            WorldBatch<Boolean> worldBatch = new WorldBatch<>(batchFuture, batchWorlds, diagnostics, entitySpawnContext::isCancelled);
            scheduleFoliaChunkBatchTask(batchState, batchFuture, worldBatch, sectionLoader, rollbackType, preview, userString, user, inventoryRollback, verbose, actionList, blockDataCache, entitySpawnContext, diagnostics);
            if (!awaitChunkTasks(Collections.singletonList(batchFuture), preview, entitySpawnContext, worldBatch, diagnostics) || !awaitChunkTasks(entitySpawnContext.drainPending(), preview, entitySpawnContext, null, diagnostics)) {
                Chat.console(Phrase.build(Phrase.ROLLBACK_ABORTED));
                entitySpawnContext.cancel();
                break;
            }
        }

        return batchState.chunkCount;
    }

    private static Collection<World> collectFoliaWorlds(FoliaRollbackBatchState batchState) {
        Set<World> worlds = new LinkedHashSet<>();
        for (FoliaChunkWork work : batchState.work) {
            if (work.world != null) {
                worlds.add(work.world);
            }
        }
        return worlds;
    }

    private static List<FoliaChunkWork> buildFoliaChunkWork(List<Entry<Long, Integer>> sortedChunks, LinkedHashSet<Integer> worldList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList, EntitySpawnRollbackHandler.Context entitySpawnContext) {
        List<FoliaChunkWork> work = new ArrayList<>();
        HashMap<Integer, World> worldMap = getRollbackWorlds(worldList);
        List<Entry<Integer, World>> rollbackWorlds = new ArrayList<>(worldMap.entrySet());

        for (Entry<Long, Integer> entry : sortedChunks) {
            long chunkKey = entry.getKey();
            int chunkX = getChunkX(entry);
            int chunkZ = getChunkZ(entry);

            List<Entry<Integer, World>> chunkWorlds = new ArrayList<>();
            for (Entry<Integer, World> rollbackWorld : rollbackWorlds) {
                if (hasChunkWork(rollbackWorld.getKey(), chunkKey, dataList, itemDataList, entitySpawnContext)) {
                    chunkWorlds.add(rollbackWorld);
                }
            }

            if (chunkWorlds.isEmpty()) {
                work.add(new FoliaChunkWork(chunkKey, chunkX, chunkZ, -1, null, null, null, true));
                continue;
            }

            for (int index = 0; index < chunkWorlds.size(); index++) {
                Entry<Integer, World> rollbackWorld = chunkWorlds.get(index);
                int rollbackWorldId = rollbackWorld.getKey();
                World world = rollbackWorld.getValue();
                HashMap<Long, ArrayList<Object[]>> blockList = dataList.get(rollbackWorldId);
                HashMap<Long, ArrayList<Object[]>> itemList = itemDataList.get(rollbackWorldId);
                work.add(new FoliaChunkWork(chunkKey, chunkX, chunkZ, rollbackWorldId, world, blockList, itemList, index == chunkWorlds.size() - 1));
            }
        }

        return work;
    }

    private static void processFoliaEmptyChunks(FoliaRollbackBatchState batchState, boolean verbose, CommandSender user, int preview, List<Integer> actionList) {
        while (batchState.hasNext() && batchState.peek().world == null) {
            FoliaChunkWork work = batchState.next();

            if (work.lastWorldForChunk) {
                batchState.chunkCount++;
                completeChunk(batchState.chunkCount, batchState.totalChunks, verbose, user, preview, actionList);
            }
        }

    }

    private static void scheduleFoliaChunkBatchTask(FoliaRollbackBatchState batchState, CompletableFuture<Boolean> future, WorldBatch<Boolean> worldBatch, RollbackSectionLoader sectionLoader, int rollbackType, int preview, String userString, CommandSender user, boolean inventoryRollback, boolean verbose, List<Integer> actionList, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context entitySpawnContext, RollbackDiagnostics diagnostics) {
        FoliaChunkWork firstWork = batchState.peek();
        Location chunkLocation = new Location(firstWork.world, (firstWork.chunkX << 4), 0, (firstWork.chunkZ << 4));

        Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> {
            if (future.isDone() || (worldBatch != null && !worldBatch.canRun())) {
                future.complete(false);
                return;
            }
            try {
                long batchStart = System.nanoTime();
                BooleanSupplier shouldYield = () -> System.nanoTime() - batchStart >= ROLLBACK_BATCH_BUDGET_BASELINE_NANOS;
                do {
                    FoliaChunkWork work = batchState.peek();

                    if (!processChunkWorld(work.chunkX, work.chunkZ, work.chunkKey, work.worldId, work.blockList, work.itemList, rollbackType, preview, userString, user, work.world, inventoryRollback, blockDataCache, entitySpawnContext, sectionLoader, diagnostics, shouldYield)) {
                        future.complete(false);
                        return;
                    }
                    if (entitySpawnContext.partialChunk != null) {
                        break;
                    }

                    batchState.next();
                    if (work.lastWorldForChunk) {
                        batchState.chunkCount++;
                        completeChunk(batchState.chunkCount, batchState.totalChunks, verbose, user, preview, actionList);
                    }
                }
                while (canContinueFoliaBatch(batchState, batchStart, worldBatch));

                future.complete(true);
            }
            catch (Exception e) {
                entitySpawnContext.cancel();
                diagnostics.report("Folia rollback chunk task failed", chunkLocation, e);
                future.complete(false);
            }
        }, chunkLocation, entitySpawnContext.partialChunk == null ? 0 : 1);
    }

    private static int processBukkitChunks(List<Entry<Long, Integer>> sortedChunks, LinkedHashSet<Integer> worldList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList, int rollbackType, int preview, String userString, CommandSender user, boolean inventoryRollback, boolean verbose, List<Integer> actionList, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context entitySpawnContext, RollbackSectionLoader sectionLoader, RollbackDiagnostics diagnostics) throws InterruptedException {
        HashMap<Integer, World> worldMap = getRollbackWorlds(worldList);
        RollbackBatchState batchState = new RollbackBatchState(sortedChunks);
        if (!batchState.hasNext()) {
            return 0;
        }

        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        WorldBatch<Boolean> worldBatch = new WorldBatch<>(completion, worldMap.values(), diagnostics, entitySpawnContext::isCancelled);
        scheduleChunkBatchTask(batchState, worldMap, dataList, itemDataList, rollbackType, preview, userString, user, inventoryRollback, verbose, actionList, blockDataCache, entitySpawnContext, worldBatch, sectionLoader, diagnostics, completion, 0);
        if (!awaitRollbackCompletion(completion, batchState, preview, entitySpawnContext, worldBatch, diagnostics) || !awaitChunkTasks(entitySpawnContext.drainPending(), preview, entitySpawnContext, null, diagnostics)) {
            Chat.console(Phrase.build(Phrase.ROLLBACK_ABORTED));
            entitySpawnContext.cancel();
        }

        return batchState.chunkCount;
    }

    private static void scheduleChunkBatchTask(RollbackBatchState batchState, HashMap<Integer, World> worldMap, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList, int rollbackType, int preview, String userString, CommandSender user, boolean inventoryRollback, boolean verbose, List<Integer> actionList, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context entitySpawnContext, WorldBatch<Boolean> worldBatch, RollbackSectionLoader sectionLoader, RollbackDiagnostics diagnostics, CompletableFuture<Boolean> completion, int delay) {
        Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> {
            if (completion.isDone()) {
                return;
            }

            try {
                if (entitySpawnContext.isCancelled() || (worldBatch != null && !worldBatch.canRun())) {
                    completion.complete(false);
                    return;
                }
                long batchBudget = adaptiveBatchBudgetNanos();
                long batchStart = System.nanoTime();
                BooleanSupplier shouldYield = () -> System.nanoTime() - batchStart >= batchBudget;
                do {
                    prefetchUpcomingChunks(batchState, worldMap, dataList, itemDataList, entitySpawnContext, inventoryRollback, sectionLoader);

                    if (!processChunkEntry(batchState, worldMap, dataList, itemDataList, rollbackType, preview, userString, user, inventoryRollback, blockDataCache, entitySpawnContext, sectionLoader, diagnostics, shouldYield)) {
                        completion.complete(false);
                        return;
                    }
                    batchState.progress++;
                    if (entitySpawnContext.partialChunk != null) {
                        break;
                    }
                    batchState.chunkCount++;
                    completeChunk(batchState.chunkCount, batchState.totalChunks(), verbose, user, preview, actionList);
                }
                while (batchState.hasNext() && !shouldYield.getAsBoolean() && (worldBatch == null || worldBatch.canRun()));

                if (worldBatch != null && !worldBatch.canRun()) {
                    completion.complete(false);
                    return;
                }
                if (batchState.hasNext()) {
                    batchState.nanosSinceTickYield += (System.nanoTime() - batchStart);
                    int nextDelay = 0;
                    if (entitySpawnContext.partialChunk != null || batchState.nanosSinceTickYield >= ROLLBACK_BATCH_TICK_YIELD_NANOS) {
                        batchState.nanosSinceTickYield = 0;
                        nextDelay = 1;
                    }
                    scheduleChunkBatchTask(batchState, worldMap, dataList, itemDataList, rollbackType, preview, userString, user, inventoryRollback, verbose, actionList, blockDataCache, entitySpawnContext, worldBatch, sectionLoader, diagnostics, completion, nextDelay);
                }
                else {
                    completion.complete(true);
                }
            }
            catch (Exception e) {
                entitySpawnContext.cancel();
                diagnostics.report("Rollback chunk task failed", e);
                completion.complete(false);
            }
        }, delay);
    }

    private static boolean awaitRollbackCompletion(CompletableFuture<Boolean> completion, RollbackBatchState batchState, int preview, EntitySpawnRollbackHandler.Context context) throws InterruptedException {
        return awaitRollbackCompletion(completion, batchState, preview, context, null, null);
    }

    private static boolean awaitRollbackCompletion(CompletableFuture<Boolean> completion, RollbackBatchState batchState, int preview, EntitySpawnRollbackHandler.Context context, WorldBatch<Boolean> worldBatch, RollbackDiagnostics diagnostics) throws InterruptedException {
        if (worldBatch != null) {
            try {
                Boolean result = worldBatch.await(300_000L, () -> batchState.progress);
                return Boolean.TRUE.equals(result);
            }
            catch (CancellationException cancelled) {
                return false;
            }
            catch (TimeoutException timeout) {
                String message = "Rollback chunk processing made no progress for 300 seconds (chunk " + batchState.chunkCount + " of " + batchState.totalChunks() + ").";
                if (diagnostics != null) {
                    diagnostics.report(message, timeout);
                }
                else if (context != null) {
                    context.reportFailure(message, null);
                }
                completion.complete(false);
                return false;
            }
            catch (ExecutionException e) {
                if (diagnostics != null) {
                    diagnostics.report("A scheduled rollback chunk task completed exceptionally.", e);
                }
                else {
                    if (context != null) {
                        context.reportFailure("A scheduled rollback chunk task completed exceptionally.", null);
                    }
                    ErrorReporter.report(e);
                }
                return false;
            }
        }

        int delay = preview == 1 ? 1 : 5;
        int lastChunkCount = -1;
        long stalledTime = 0;

        while (!completion.isDone()) {
            int chunkCount = batchState.chunkCount;
            if (chunkCount != lastChunkCount) {
                lastChunkCount = chunkCount;
                stalledTime = 0;
            }

            stalledTime += delay;
            if (stalledTime > 300000) {
                context.reportFailure("Rollback chunk processing made no progress for 300 seconds (chunk " + chunkCount + " of " + batchState.totalChunks() + ").", null);
                completion.complete(false);
                return false;
            }
            Thread.sleep(delay);
        }

        try {
            return Boolean.TRUE.equals(completion.getNow(Boolean.FALSE));
        }
        catch (Exception e) {
            context.reportFailure("A scheduled rollback chunk task completed exceptionally.", null);
            ErrorReporter.report(e);
            return false;
        }
    }

    static long adaptiveBatchBudgetNanos() {
        double averageTickTime = PaperAdapter.ADAPTER.getAverageTickTime(Bukkit.getServer());
        if (averageTickTime <= 0.0D) {
            averageTickTime = TickTimeMonitor.getEstimatedTickTime();
        }

        return batchBudgetNanos(averageTickTime);
    }

    public static long batchBudgetNanos(double averageTickTime) {
        if (averageTickTime <= 0.0D) {
            return ROLLBACK_BATCH_BUDGET_BASELINE_NANOS;
        }

        // Scale linearly from the 50ms ceiling on an idle server down to the 20ms floor on an overloaded one, so rollbacks mostly expand into idle tick time
        long tickTimeNanos = (long) (averageTickTime * 1_000_000.0D);
        long budgetNanos = ROLLBACK_BATCH_BUDGET_BASELINE_NANOS + ROLLBACK_BATCH_BUDGET_CEILING_NANOS - tickTimeNanos;
        return Math.max(ROLLBACK_BATCH_BUDGET_FLOOR_NANOS, Math.min(ROLLBACK_BATCH_BUDGET_CEILING_NANOS, budgetNanos));
    }

    private static boolean canContinueFoliaBatch(FoliaRollbackBatchState batchState, long batchStart, WorldBatch<Boolean> worldBatch) {
        if (!batchState.hasNext() || (System.nanoTime() - batchStart) >= ROLLBACK_BATCH_BUDGET_BASELINE_NANOS
                || (worldBatch != null && !worldBatch.canRun())) {
            return false;
        }

        FoliaChunkWork nextWork = batchState.peek();
        return nextWork.world != null && PaperAdapter.ADAPTER.isOwnedByCurrentRegion(nextWork.world, nextWork.chunkX, nextWork.chunkZ);
    }

    private static boolean processChunkEntry(RollbackBatchState batchState, HashMap<Integer, World> worldMap, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList, int rollbackType, int preview, String userString, CommandSender user, boolean inventoryRollback, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context entitySpawnContext, RollbackSectionLoader sectionLoader, RollbackDiagnostics diagnostics, BooleanSupplier shouldYield) {
        Entry<Long, Integer> entry = batchState.sortedChunks.get(batchState.chunkCount);
        long chunkKey = entry.getKey();
        int chunkX = getChunkX(entry);
        int chunkZ = getChunkZ(entry);

        for (Entry<Integer, World> rollbackWorlds : worldMap.entrySet()) {
            int rollbackWorldId = rollbackWorlds.getKey();
            if (batchState.resumeWorldId != null && batchState.resumeWorldId != rollbackWorldId) {
                continue;
            }
            batchState.resumeWorldId = null;
            World bukkitRollbackWorld = rollbackWorlds.getValue();
            HashMap<Long, ArrayList<Object[]>> blockList = dataList.get(rollbackWorldId);
            HashMap<Long, ArrayList<Object[]>> itemList = itemDataList.get(rollbackWorldId);

            if (!hasChunkWork(rollbackWorldId, chunkKey, dataList, itemDataList, entitySpawnContext)) {
                continue;
            }
            try {
                if (!processChunkWorld(chunkX, chunkZ, chunkKey, rollbackWorldId, blockList, itemList, rollbackType, preview, userString, user, bukkitRollbackWorld, inventoryRollback, blockDataCache, entitySpawnContext, sectionLoader, diagnostics, shouldYield)) {
                    return false;
                }
                if (entitySpawnContext.partialChunk != null) {
                    batchState.resumeWorldId = rollbackWorldId;
                    return true;
                }
            }
            finally {
                if (sectionLoader != null && batchState.resumeWorldId == null) {
                    sectionLoader.releasePrefetch(bukkitRollbackWorld, chunkX, chunkZ);
                }
            }
        }

        return true;
    }

    private static void prefetchUpcomingChunks(RollbackBatchState batchState, HashMap<Integer, World> worldMap, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList, EntitySpawnRollbackHandler.Context entitySpawnContext, boolean inventoryRollback, RollbackSectionLoader sectionLoader) {
        if (inventoryRollback) {
            return;
        }

        int prefetchLimit = Math.min(batchState.chunkCount + CHUNK_PREFETCH_DISTANCE, batchState.totalChunks());
        while (batchState.prefetchIndex < prefetchLimit) {
            Entry<Long, Integer> entry = batchState.sortedChunks.get(batchState.prefetchIndex);
            int chunkX = getChunkX(entry);
            int chunkZ = getChunkZ(entry);
            for (Entry<Integer, World> worldEntry : worldMap.entrySet()) {
                int worldId = worldEntry.getKey();
                boolean standardWork = containsChunk(dataList.get(worldId), entry.getKey()) || containsChunk(itemDataList.get(worldId), entry.getKey());
                List<EntitySpawnRollbackHandler.Work> entityWork = entitySpawnContext.getWork(worldId, entry.getKey());
                if (standardWork || EntitySpawnRollbackHandler.requiresChunk(entitySpawnContext, entityWork)) {
                    if (sectionLoader != null) {
                        sectionLoader.prefetchAndPin(worldEntry.getValue(), chunkX, chunkZ);
                    }
                    else {
                        PaperAdapter.ADAPTER.prefetchChunk(worldEntry.getValue(), chunkX, chunkZ);
                    }
                }
            }
            batchState.prefetchIndex++;
        }
    }

    private static int getChunkX(Entry<Long, Integer> entry) {
        return (int) (long) entry.getKey();
    }

    private static int getChunkZ(Entry<Long, Integer> entry) {
        return (int) (entry.getKey() >> 32);
    }

    private static HashMap<Integer, World> getRollbackWorlds(LinkedHashSet<Integer> worldList) {
        HashMap<Integer, World> worldMap = new HashMap<>();
        for (int rollbackWorldId : worldList) {
            String rollbackWorld = WorldUtils.getWorldName(rollbackWorldId);
            if (rollbackWorld.length() == 0) {
                continue;
            }

            World bukkitRollbackWorld = Bukkit.getServer().getWorld(rollbackWorld);
            if (bukkitRollbackWorld == null) {
                continue;
            }

            worldMap.put(rollbackWorldId, bukkitRollbackWorld);
        }

        return worldMap;
    }

    private static boolean hasChunkWork(int worldId, long chunkKey, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> dataList, HashMap<Integer, HashMap<Long, ArrayList<Object[]>>> itemDataList, EntitySpawnRollbackHandler.Context entitySpawnContext) {
        return containsChunk(dataList.get(worldId), chunkKey) || containsChunk(itemDataList.get(worldId), chunkKey) || !entitySpawnContext.getWork(worldId, chunkKey).isEmpty();
    }

    private static boolean containsChunk(HashMap<Long, ArrayList<Object[]>> data, long chunkKey) {
        List<Object[]> rows = data == null ? null : data.get(chunkKey);
        return rows != null && !rows.isEmpty();
    }

    private static void completeChunk(Integer chunkCount, int totalChunks, boolean verbose, CommandSender user, int preview, List<Integer> actionList) {
        if (verbose && user != null && preview == 0 && !actionList.contains(LookupActions.ITEM)) {
            Integer chunks = totalChunks;
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_CHUNKS_MODIFIED, chunkCount.toString(), chunks.toString(), (chunks == 1 ? Selector.FIRST : Selector.SECOND)));
        }
    }

    static boolean processChunkWorld(int chunkX, int chunkZ, long chunkKey, int worldId, HashMap<Long, ArrayList<Object[]>> blockList, HashMap<Long, ArrayList<Object[]>> itemList, int rollbackType, int preview, String userString, CommandSender user, World world, boolean inventoryRollback, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context entitySpawnContext, RollbackSectionLoader sectionLoader, RollbackDiagnostics diagnostics, BooleanSupplier shouldYield) {
        if (preview == 0 && Consumer.isPersistenceHalted()) {
            entitySpawnContext.reportFailure("Database persistence halted during rollback chunk processing.", null);
            return false;
        }
        ArrayList<Object[]> blockData = blockList != null ? blockList.getOrDefault(chunkKey, new ArrayList<>()) : new ArrayList<>();
        ArrayList<Object[]> itemData = itemList != null ? itemList.getOrDefault(chunkKey, new ArrayList<>()) : new ArrayList<>();
        List<EntitySpawnRollbackHandler.Work> entitySpawnWork = entitySpawnContext.getWork(worldId, chunkKey);
        RollbackSectionLoader.Pin chunkPin = (!inventoryRollback && sectionLoader != null) ? sectionLoader.pin(world, chunkX, chunkZ) : null;
        CompletableFuture<Boolean> entitySpawnFuture = null;
        try {
            if (entitySpawnContext.partialChunk == null && !entitySpawnWork.isEmpty()) {
                entitySpawnFuture = EntitySpawnRollbackHandler.processChunk(entitySpawnContext, world, chunkX, chunkZ, entitySpawnWork);
                entitySpawnContext.addPending(entitySpawnFuture);
                if (entitySpawnFuture.isDone() && !Boolean.TRUE.equals(entitySpawnFuture.getNow(Boolean.FALSE))) {
                    return false;
                }
            }
            if (blockData.isEmpty() && itemData.isEmpty()) {
                return true;
            }
            Player rollbackPlayer = user instanceof Player ? (Player) user : null;
            // On Folia, player inventories are changed on each player's entity scheduler as mutations of this rollback's context
            if (!entitySpawnContext.beginMutation()) {
                return false;
            }
            RollbackCounters counters = new RollbackCounters();
            try {
                RollbackProcessor.ChunkProgress progress = entitySpawnContext.partialChunk;
                if (progress == null) {
                    progress = new RollbackProcessor.ChunkProgress();
                }
                RollbackProcessor.ChunkResult result = RollbackProcessor.processChunkSlice(chunkX, chunkZ, blockData, itemData, rollbackType, preview, userString, rollbackPlayer, world, inventoryRollback, blockDataCache, entitySpawnContext, counters, entitySpawnContext.snapshotBuilder(), diagnostics, progress, shouldYield);
                entitySpawnContext.partialChunk = result == RollbackProcessor.ChunkResult.YIELDED ? progress : null;
                return result != RollbackProcessor.ChunkResult.FAILED;
            }
            finally {
                entitySpawnContext.addChunkCounts(counters);
                entitySpawnContext.endMutation();
            }
        }
        finally {
            if (chunkPin != null) {
                if (entitySpawnFuture != null && !entitySpawnFuture.isDone()) {
                    entitySpawnFuture.whenComplete((ignored, error) -> chunkPin.close());
                }
                else {
                    chunkPin.close();
                }
            }
        }
    }

    private static final class RollbackBatchState {
        private final List<Entry<Long, Integer>> sortedChunks;
        private Integer resumeWorldId;
        private int prefetchIndex = 0;
        private long nanosSinceTickYield = 0L;
        private volatile int chunkCount = 0;
        private volatile int progress;

        private RollbackBatchState(List<Entry<Long, Integer>> sortedChunks) {
            this.sortedChunks = sortedChunks;
        }

        private boolean hasNext() {
            return chunkCount < sortedChunks.size();
        }

        private int totalChunks() {
            return sortedChunks.size();
        }
    }

    private static final class FoliaRollbackBatchState {
        private final List<FoliaChunkWork> work;
        private final int totalChunks;
        private int index = 0;
        private int chunkCount = 0;

        private FoliaRollbackBatchState(List<FoliaChunkWork> work, int totalChunks) {
            this.work = work;
            this.totalChunks = totalChunks;
        }

        private boolean hasNext() {
            return index < work.size();
        }

        private FoliaChunkWork next() {
            return work.get(index++);
        }

        private FoliaChunkWork peek() {
            return work.get(index);
        }
    }

    private static final class FoliaChunkWork {
        private final long chunkKey;
        private final int chunkX;
        private final int chunkZ;
        private final int worldId;
        private final World world;
        private final HashMap<Long, ArrayList<Object[]>> blockList;
        private final HashMap<Long, ArrayList<Object[]>> itemList;
        private final boolean lastWorldForChunk;

        private FoliaChunkWork(long chunkKey, int chunkX, int chunkZ, int worldId, World world, HashMap<Long, ArrayList<Object[]>> blockList, HashMap<Long, ArrayList<Object[]>> itemList, boolean lastWorldForChunk) {
            this.chunkKey = chunkKey;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.worldId = worldId;
            this.world = world;
            this.blockList = blockList;
            this.itemList = itemList;
            this.lastWorldForChunk = lastWorldForChunk;
        }
    }

    private static boolean awaitChunkTasks(List<CompletableFuture<Boolean>> futures, int preview, EntitySpawnRollbackHandler.Context context) throws InterruptedException {
        return awaitChunkTasks(futures, preview, context, null, null);
    }

    private static boolean awaitChunkTasks(List<CompletableFuture<Boolean>> futures, int preview, EntitySpawnRollbackHandler.Context context, WorldBatch<Boolean> worldBatch, RollbackDiagnostics diagnostics) throws InterruptedException {
        if (futures.isEmpty()) {
            return true;
        }

        if (worldBatch != null && futures.size() == 1) {
            try {
                return Boolean.TRUE.equals(worldBatch.await(300_000L, null));
            }
            catch (CancellationException cancelled) {
                return false;
            }
            catch (TimeoutException timeout) {
                String message = "Timed out after 300 seconds waiting for scheduled rollback tasks.";
                if (diagnostics != null) {
                    diagnostics.report(message, timeout);
                }
                else if (context != null) {
                    context.reportFailure(message, null);
                }
                return false;
            }
            catch (ExecutionException e) {
                if (diagnostics != null) {
                    diagnostics.report("A scheduled rollback task completed exceptionally.", e);
                }
                else {
                    if (context != null) {
                        context.reportFailure("A scheduled rollback task completed exceptionally.", null);
                    }
                    ErrorReporter.report(e);
                }
                return false;
            }
        }

        CompletableFuture<Void> all = CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0]));
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(300L);
        while (!all.isDone()) {
            if (context != null && context.isCancelled()) {
                return false;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                String message = "Timed out after 300 seconds waiting for scheduled rollback tasks.";
                if (diagnostics != null) {
                    diagnostics.report(message, null);
                }
                else if (context != null) {
                    context.reportFailure(message, null);
                }
                return false;
            }
            try {
                all.get(Math.min(WorldBatch.WATCHDOG_INTERVAL_MILLIS, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos))), TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException ignored) {
                // Re-check cancellation and remaining budget on each watchdog interval.
            }
            catch (ExecutionException ignored) {
                break;
            }
        }

        for (CompletableFuture<Boolean> future : futures) {
            Boolean result;
            try {
                result = future.getNow(Boolean.FALSE);
            }
            catch (Exception e) {
                if (diagnostics != null) {
                    diagnostics.report("A scheduled rollback task completed exceptionally.", e);
                }
                else {
                    if (context != null) {
                        context.reportFailure("A scheduled rollback task completed exceptionally.", null);
                    }
                    ErrorReporter.report(e);
                }
                return false;
            }

            if (!Boolean.TRUE.equals(result)) {
                return false;
            }
        }

        return true;
    }

}
