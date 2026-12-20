package net.coreprotect.slimefun;

import java.util.Collections;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * An isolated copy of the explicitly stored slots in a legacy Slimefun menu.
 *
 * This does not capture Slimefun block data or constitute a rollback record.
 * Capture must run on the thread that owns the inventory, while it is stable.
 */
public final class MachineInventorySnapshot {
    private final SortedMap<Integer, ItemStack> slots;

    private MachineInventorySnapshot(SortedMap<Integer, ItemStack> slots) {
        this.slots = slots;
    }

    public static MachineInventorySnapshot capture(Inventory inventory, Set<?> storedSlots) {
        if (inventory == null || storedSlots == null) {
            throw new IllegalArgumentException("Missing inventory or stored slots");
        }
        SortedMap<Integer, ItemStack> copy = new TreeMap<>();
        int size = inventory.getSize();
        // Validate the entire slot list before accessing the inventory. Skipping
        // unknown slots would create an incomplete snapshot that looks valid.
        for (Object value : storedSlots) {
            if (!(value instanceof Integer) || (Integer) value < 0 || (Integer) value >= size) {
                throw new IllegalArgumentException("Invalid stored inventory slot");
            }
            copy.put((Integer) value, null);
        }
        for (Integer slot : copy.keySet()) {
            ItemStack item = inventory.getItem(slot);
            copy.put(slot, item == null ? null : item.clone());
        }
        return new MachineInventorySnapshot(Collections.unmodifiableSortedMap(copy));
    }

    public Set<Integer> slots() {
        return slots.keySet();
    }

    /** Returns a fresh copy, so callers cannot mutate the captured state. */
    public ItemStack itemAt(int slot) {
        if (!slots.containsKey(slot)) {
            throw new IllegalArgumentException("Not a stored inventory slot");
        }
        ItemStack item = slots.get(slot);
        return item == null ? null : item.clone();
    }
}
