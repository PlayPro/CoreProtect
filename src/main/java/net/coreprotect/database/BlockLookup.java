package net.coreprotect.database;

import java.sql.ResultSet;
import java.sql.Statement;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.ErrorReporter;

public class BlockLookup {

    public static String whoPlaced(Statement statement, BlockState block) {
        String result = "";

        try {
            if (block == null) {
                return result;
            }

            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            long cacheTimeMillis = System.currentTimeMillis();
            int worldId = WorldUtils.getWorldId(block.getWorld().getName());
            String table = DuckDBLookupQuery.spatialTable(statement.getConnection(), "block", worldId, x, x, z, z, "spatial_rows");
            String index = ConfigHandler.databaseType.isDuckDB() ? "" : WorldUtils.getWidIndex("block");
            String query = "SELECT " + ConfigHandler.databaseType.getUserColumn() + ",type FROM " + table + " " + index + "WHERE " + LocationQuery.predicate("wid", " = " + worldId) + " AND " + LocationQuery.predicate("x", " = " + x) + " AND " + LocationQuery.predicate("z", " = " + z) + " AND y = " + y + " AND rolled_back IN(0,2) AND action=" + LookupActions.BLOCK_PLACE + " ORDER BY " + ConfigHandler.getDescendingEventOrder() + " LIMIT 1 OFFSET 0";

            try (ResultSet results = statement.executeQuery(query)) {
                while (results.next()) {
                    int resultUserId = results.getInt("user");
                    int resultType = results.getInt("type");

                    result = UserStatement.getName(statement.getConnection(), resultUserId);
                    if (result.length() > 0) {
                        Material resultMaterial = MaterialUtils.getType(resultType);
                        CacheHandler.lookupCache.put("" + x + "." + y + "." + z + "." + worldId + "", new Object[] { cacheTimeMillis, result, resultMaterial });
                    }
                }
            }
        }
        catch (Exception e) {
            Database.reportDatabaseFailure(e);
        }

        return result;
    }

    public static String whoPlacedCache(Block block) {
        if (block == null) {
            return "";
        }

        return whoPlacedCache(block.getState());
    }

    public static String whoPlacedCache(BlockState block) {
        String result = "";

        try {
            if (block == null) {
                return result;
            }

            World world = block.getWorld();
            String worldName = world == null ? null : world.getName();
            Integer worldId = worldName == null ? null : ConfigHandler.worlds.get(worldName);
            if (worldId == null) {
                return result;
            }

            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();

            String cords = "" + x + "." + y + "." + z + "." + worldId + "";
            Object[] data = CacheHandler.lookupCache.get(cords);

            if (data != null && data[1] instanceof String) {
                result = (String) data[1];
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }

        return result;
    }

    public static String whoRemovedCache(BlockState block) {
        /*
         * Performs a lookup on who removed a block, from memory. Only searches through the last 30 seconds of block removal data.
         */
        String result = "";

        try {
            if (block != null) {
                int x = block.getX();
                int y = block.getY();
                int z = block.getZ();
                int worldId = WorldUtils.getWorldId(block.getWorld().getName());

                String cords = "" + x + "." + y + "." + z + "." + worldId + "";
                Object[] data = CacheHandler.breakCache.get(cords);

                if (data != null) {
                    result = (String) data[1];
                }
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }

        return result;
    }
}
