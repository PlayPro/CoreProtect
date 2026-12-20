package io.github.thebusybiscuit.slimefun4.api.items;

import org.bukkit.World;

public final class SlimefunItem {
    public static boolean available = true;
    public static boolean disabled;

    public static SlimefunItem getById(String id) {
        return available ? new SlimefunItem() : null;
    }

    public boolean isDisabledIn(World world) {
        return disabled;
    }
}
