package net.coreprotect.database.lookup;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.LookupThrottle;
import net.coreprotect.database.Database;
import net.coreprotect.database.DuckDBLookupQuery;
import net.coreprotect.database.LocationQuery;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.listener.channel.PluginChannelListener;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.utility.*;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.command.CommandSender;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.UUID;

public class BlockLookup {

    public static String performLookup(String command, Statement statement, BlockState block, CommandSender commandSender, int offset, int page, int limit) {
        return performLookup(command, statement, block, commandSender, offset, page, limit, null);
    }

    public static String performEntityLookup(String command, Statement statement, BlockState block, CommandSender commandSender, int page, int limit, UUID entityUuid) throws SQLException {
        return performEntityLookup(command, statement, block, commandSender, page, limit, entityUuid, ConfigHandler.inspectSessionStore().generation());
    }

    public static String performEntityLookup(String command, Statement statement, BlockState block, CommandSender commandSender, int page, int limit, UUID entityUuid, long inspectGeneration) throws SQLException {
        Integer entitySpawnRowId = EntitySpawnStatement.findRowIdByUuid(statement.getConnection(), entityUuid);
        if (entitySpawnRowId == null) {
            String name = ConfigHandler.sessionIdentity(commandSender);
            LookupThrottle.publish(name, () -> {
                if (!ConfigHandler.inspectSessionStore().removeIfCurrent(inspectGeneration, name)) {
                    return;
                }
                if (!Integer.valueOf(LookupSession.STANDARD_LOOKUP).equals(ConfigHandler.lookupType.get(name))) {
                    ConfigHandler.lookupType.remove(name);
                }
                ConfigHandler.lookupCommand.remove(name);
                ConfigHandler.lookupPage.remove(name);
            });
            return Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_DATA_LOCATION, Selector.FIRST);
        }
        return performLookup(command, statement, block, commandSender, 0, page, limit, entitySpawnRowId, inspectGeneration);
    }

    public static String performLookup(String command, Statement statement, BlockState block, CommandSender commandSender, int offset, int page, int limit, Integer entitySpawnRowId) {
        return performLookup(command, statement, block, commandSender, offset, page, limit, entitySpawnRowId, ConfigHandler.inspectSessionStore().generation());
    }

    public static String performLookup(String command, Statement statement, BlockState block, CommandSender commandSender, int offset, int page, int limit, Integer entitySpawnRowId, long inspectGeneration) {
        String resultText = "";

        try {
            if (block == null) {
                return resultText;
            }

            command = InspectorLookup.resolveCommand(command, commandSender);

            boolean found = false;
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            long time = (System.currentTimeMillis() / 1000L);
            int worldId = WorldUtils.getWorldId(block.getWorld().getName());
            long checkTime = 0;
            if (offset > 0) {
                checkTime = time - offset;
            }

            String blockName = block.getType().name().toLowerCase(Locale.ROOT);
            String where;
            String index;
            if (entitySpawnRowId == null) {
                String placedEntityTypes = placedEntityTypeIds();
                String placedEntityPredicate = ConfigHandler.databaseType.isDuckDB()
                        ? "list_position([" + placedEntityTypes + "],type) IS NOT NULL"
                        : "type IN(" + placedEntityTypes + ")";
                String actionPredicate = "(action IN(" + LookupActions.BLOCK_BREAK + "," + LookupActions.BLOCK_PLACE + "," + LookupActions.ENTITY_SPAWN + ") OR (action=" + LookupActions.ENTITY_KILL + " AND " + placedEntityPredicate + "))";
                where = LocationQuery.predicate("wid", " = " + worldId) + " AND " + LocationQuery.predicate("x", " = " + x) + " AND " + LocationQuery.predicate("z", " = " + z) + " AND y = " + y + " AND " + actionPredicate + " AND time >= " + checkTime;
                index = WorldUtils.getWidIndex("block");
            }
            else {
                where = "rowid IN(" + entityBlockRowIds(statement, entitySpawnRowId, checkTime) + ") AND action IN(" + LookupActions.ENTITY_SPAWN + "," + LookupActions.ENTITY_KILL + ") AND time >= " + checkTime;
                index = "";
            }
            String table = ConfigHandler.prefix + "block";
            String spatialTable = null;
            if (ConfigHandler.databaseType.isDuckDB()) {
                spatialTable = entitySpawnRowId == null ? DuckDBLookupQuery.spatialTable(statement.getConnection(), "block", worldId, x, x, z, z, "spatial_rows") : table;
            }
            String columns = "time," + ConfigHandler.databaseType.getUserColumn() + ",action,type,data,rolled_back" + (entitySpawnRowId == null ? "" : ",wid,x,y,z");
            InspectorLookup.Page pageQuery = InspectorLookup.queryPage(statement, table, spatialTable, index, where, columns, ConfigHandler.getDescendingEventOrder(), false, page, limit);
            long count = pageQuery.count;

            StringBuilder resultTextBuilder = new StringBuilder();

            try (ResultSet results = statement.executeQuery(pageQuery.query)) {
                while (results.next()) {
                    if (pageQuery.combinedCount) {
                        count = results.getLong("count");
                        if (results.getObject("result_id") == null) {
                            continue;
                        }
                    }
                    int resultUserId = results.getInt("user");
                    int resultAction = results.getInt("action");
                    int resultType = results.getInt("type");
                    int resultData = results.getInt("data");
                    long resultTime = results.getLong("time");
                    int resultRolledBack = results.getInt("rolled_back");

                    String resultUser = UserStatement.getName(statement.getConnection(), resultUserId);
                    String timeAgo = ChatUtils.getTimeSince(resultTime, time, true);

                    if (!found) {
                        resultTextBuilder = new StringBuilder(Color.WHITE + "----- " + Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "----- " + ChatUtils.getCoordinates(command, worldId, x, y, z, false, false) + "\n");
                    }
                    found = true;

                    Phrase phrase = Phrase.LOOKUP_BLOCK;
                    String selector = Selector.FIRST;
                    String tag = Color.WHITE + "-";
                    if (resultAction == LookupActions.ENTITY_SPAWN) {
                        phrase = EntitySpawnTracking.isPlacedEntityType(EntityUtils.getEntityType(resultType)) ? Phrase.LOOKUP_BLOCK : Phrase.LOOKUP_ENTITY_SPAWN;
                        selector = Selector.FIRST;
                        tag = Color.GREEN + "+";
                    }
                    else if (resultAction == LookupActions.ENTITY_KILL && EntitySpawnTracking.isPlacedEntityType(EntityUtils.getEntityType(resultType))) {
                        phrase = Phrase.LOOKUP_BLOCK;
                        selector = Selector.SECOND;
                        tag = Color.RED + "-";
                    }
                    else if (resultAction == LookupActions.INTERACTION || resultAction == LookupActions.ENTITY_KILL) {
                        phrase = Phrase.LOOKUP_INTERACTION; // {clicked|killed}
                        selector = (resultAction != LookupActions.ENTITY_KILL ? Selector.FIRST : Selector.SECOND);
                        tag = (resultAction != LookupActions.ENTITY_KILL ? Color.WHITE + "-" : Color.RED + "-");
                    }
                    else {
                        phrase = Phrase.LOOKUP_BLOCK; // {placed|broke}
                        selector = (resultAction != LookupActions.BLOCK_BREAK ? Selector.FIRST : Selector.SECOND);
                        tag = (resultAction != LookupActions.BLOCK_BREAK ? Color.GREEN + "+" : Color.RED + "-");
                    }

                    String rbFormat = "";
                    if (resultRolledBack == 1 || resultRolledBack == 3) {
                        rbFormat = Color.STRIKETHROUGH;
                    }

                    String target;
                    String tooltipType;
                    boolean entityRow = resultAction == LookupActions.ENTITY_KILL || resultAction == LookupActions.ENTITY_SPAWN;
                    if (entityRow) {
                        target = EntityInteractionLookup.entityName(resultType);
                        tooltipType = EntityInteractionLookup.entityTooltipType(resultType);
                    }
                    else {
                        target = MaterialUtils.getBlockDisplayName(resultType, resultData);
                        if (target.length() > 0 && !target.contains(":")) {
                            target = "minecraft:" + target.toLowerCase(Locale.ROOT);
                        }
                        String storedBlockName = MaterialUtils.getBlockName(resultType);
                        tooltipType = ChatUtils.normalizeTooltipType(storedBlockName != null && !storedBlockName.isEmpty() ? storedBlockName : target);
                    }

                    target = InspectorLookup.displayTarget(target);
                    String dataText = (!entityRow && resultData > 0) ? Integer.toString(resultData) : null;
                    String tooltip = ChatUtils.buildDetailsTooltip(null, tooltipType, null, dataText, rbFormat.length() > 0);

                    String coordinateInfo = "";
                    if (entitySpawnRowId != null) {
                        int originWorldId = results.getInt("wid");
                        int originX = results.getInt("x");
                        int originY = results.getInt("y");
                        int originZ = results.getInt("z");
                        if (originWorldId != worldId || originX != x || originY != y || originZ != z) {
                            coordinateInfo = ChatUtils.getCoordinateTooltip(originWorldId, originX, originY, originZ, Phrase.build(Phrase.LOOKUP_ENTITY_ORIGIN), true);
                        }
                    }
                    resultTextBuilder.append(timeAgo + " " + tag + " ").append(Phrase.build(phrase, Color.DARK_AQUA + rbFormat + resultUser + Color.WHITE + rbFormat, ChatUtils.createTooltip(Color.DARK_AQUA + rbFormat + target, tooltip) + Color.WHITE + coordinateInfo, selector)).append("\n");
                    PluginChannelListener.getInstance().sendData(commandSender, resultTime, phrase, selector, resultUser, target, -1, x, y, z, worldId, rbFormat, false, tag.contains("+"));
                }
            }

            resultText = resultTextBuilder.toString();
            int totalPages = InspectorLookup.totalPages(count, limit);

            if (found) {
                if (count > limit) {
                    String pageInfo = Color.WHITE + "-----\n";
                    pageInfo = pageInfo + ChatUtils.getPageNavigation(command, page, totalPages) + "\n";
                    resultText = resultText + pageInfo;
                }
            }
            else {
                if (pageQuery.end > count && count > 0) {
                    resultText = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS_PAGE, Selector.SECOND);
                }
                else {
                    // resultText = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Color.WHITE + "No block data found at " + Color.ITALIC + "x" + x + "/y" + y + "/z" + z + ".";
                    resultText = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_DATA_LOCATION, Selector.FIRST);
                    if (entitySpawnRowId == null && !BlockTypeUtils.isAir(blockName)) {
                        resultText = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_DATA, Color.ITALIC + block.getType().name().toLowerCase(Locale.ROOT) + Color.WHITE) + "\n";
                    }
                }
            }

            String name = ConfigHandler.sessionIdentity(commandSender);
            String history = x + "." + y + "." + z + "." + worldId + ".0." + limit + (entitySpawnRowId == null ? "" : "." + entitySpawnRowId);
            long updatedAt = ConfigHandler.nextSessionTimestamp();
            InspectSessionStore.InspectSession inspectSession = new InspectSessionStore.InspectSession(2, x, y, z, worldId, x, y, z, page, limit, entitySpawnRowId, history, updatedAt, count);
            LookupThrottle.publish(name, () -> {
                if (!ConfigHandler.inspectSessionStore().putIfCurrent(inspectGeneration, name, inspectSession)) {
                    return;
                }
                ConfigHandler.lookupPage.put(name, page);
                ConfigHandler.lookupType.put(name, 2);
                ConfigHandler.lookupCommand.put(name, history);
            });
        }
        catch (Exception e) {
            Database.reportDatabaseFailure(e);
        }
        return resultText;
    }

    private static String entityBlockRowIds(Statement statement, int entitySpawnRowId, long minimumTime) throws SQLException {
        StringJoiner ids = new StringJoiner(",");
        long blockRowId = 0L;
        long killRowId = 0L;
        long spawnTime = 0L;
        try (ResultSet results = statement.executeQuery("SELECT block_rowid,kill_rowid,time FROM " + ConfigHandler.prefix + "entity_spawn WHERE rowid=" + entitySpawnRowId)) {
            if (results.next()) {
                blockRowId = results.getLong("block_rowid");
                killRowId = results.getLong("kill_rowid");
                spawnTime = results.getLong("time");
                if (blockRowId > 0L) {
                    ids.add(Long.toString(blockRowId));
                }
            }
        }
        if (killRowId > 0L) {
            String query = "SELECT rowid AS id FROM " + ConfigHandler.prefix + "block WHERE action=" + LookupActions.ENTITY_KILL + " AND data=" + killRowId;
            long candidateTime = Math.max(minimumTime, spawnTime);
            String candidate = query + " AND time >= " + candidateTime + (blockRowId > 0L ? " AND rowid > " + blockRowId : "");
            if (!appendBlockRowIds(statement, candidate, ids) && (blockRowId > 0L || candidateTime > minimumTime)) {
                appendBlockRowIds(statement, query + " AND time >= " + minimumTime, ids);
            }
        }
        return ids.length() == 0 ? "0" : ids.toString();
    }

    private static boolean appendBlockRowIds(Statement statement, String query, StringJoiner ids) throws SQLException {
        try (ResultSet results = statement.executeQuery(query)) {
            boolean found = results.next();
            if (found) {
                do {
                    ids.add(Long.toString(results.getLong("id")));
                }
                while (results.next());
            }
            return found;
        }
    }

    private static String placedEntityTypeIds() {
        StringJoiner ids = new StringJoiner(",");
        for (Integer id : EntitySpawnTracking.getPlacedEntityTypeIds()) {
            ids.add(Integer.toString(id));
        }
        return ids.length() == 0 ? "0" : ids.toString();
    }

}
