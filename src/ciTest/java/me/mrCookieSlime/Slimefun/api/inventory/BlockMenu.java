package me.mrCookieSlime.Slimefun.api.inventory;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public class BlockMenu {
    private final BlockMenuPreset preset;
    private final Inventory inventory;

    public BlockMenu(BlockMenuPreset preset, Inventory inventory) {
        this.preset = preset;
        this.inventory = inventory;
    }

    public BlockMenuPreset getPreset() {
        return preset;
    }

    public Inventory toInventory() {
        return inventory;
    }

    public void replaceExistingItem(int slot, ItemStack item, boolean event) {
        inventory.setItem(slot, item);
    }
}
