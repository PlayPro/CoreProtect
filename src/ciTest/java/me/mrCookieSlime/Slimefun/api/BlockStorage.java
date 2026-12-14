package me.mrCookieSlime.Slimefun.api;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;

/** Minimal test double for the optional Slimefun API. */
public final class BlockStorage {
    public static boolean loaded;
    public static int reads;
    public static BlockMenu menu;
    public static String id;
    public static String json;

    public static String checkID(Block block) {
        return id;
    }

    public static String getBlockInfoAsJson(Block block) {
        return json;
    }

    public static boolean isWorldLoaded(World world) {
        return true;
    }

    public static String checkID(Location location) {
        return id;
    }

    public static void setBlockInfo(Block block, String data, boolean updateTicker) {
        json = data;
        id = "MACHINE";
        loaded = true;
        if (updateTicker) {
            tickerUpdates++;
        }
    }

    public static int tickerUpdates;

    public static boolean hasInventory(Block block) {
        return loaded;
    }

    public static BlockMenu getInventory(Block block) {
        reads++;
        return menu;
    }
}
