package me.mrCookieSlime.Slimefun.api.inventory;

import java.util.Set;

public class BlockMenuPreset {
    private final Set<Integer> slots;
    public static BlockMenuPreset registered;
    public static boolean universal;

    public static BlockMenuPreset getPreset(String id) {
        return registered;
    }

    public static boolean isUniversalInventory(String id) {
        return universal;
    }

    public BlockMenuPreset(Set<Integer> slots) {
        this.slots = slots;
    }

    public Set<Integer> getInventorySlots() {
        return slots;
    }
}
