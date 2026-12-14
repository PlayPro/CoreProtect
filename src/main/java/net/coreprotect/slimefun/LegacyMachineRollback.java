package net.coreprotect.slimefun;

import java.io.File;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.coreprotect.utility.ItemUtils;

/** Experimental restoration of a captured, directly broken legacy BlockMenu machine. */
public final class LegacyMachineRollback {
    private LegacyMachineRollback() {
    }

    /**
     * Called on the owning server thread. Throws on a conflict or failed restore.
     * A failure after changing the block may leave a partially restored machine;
     * callers must report it and must not mark the database row as applied.
     */
    public static void restore(Plugin slimefun, Block block, BlockData blockData, Object metadata, MachineDropReceipt reclaimDrops) throws ReflectiveOperationException {
        if (reclaimDrops == null) {
            throw new IllegalArgumentException("missing machine drop reclamation");
        }
        if (slimefun == null || !slimefun.isEnabled() || block == null || blockData == null || blockData.getMaterial().isAir()) {
            throw new IllegalStateException("Slimefun, block or block data is unavailable");
        }
        if (!block.getType().isAir()) {
            throw new IllegalStateException("the destination block is not empty");
        }
        Map<?, ?> saved = payload(metadata);
        String id = requiredString(saved.get("id"));
        String json = requiredString(saved.get("block-info"));
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("invalid Slimefun block information");
        }
        JsonObject info = parsed.getAsJsonObject();
        if (!info.has("id") || !info.get("id").isJsonPrimitive() || !id.equals(info.get("id").getAsString())) {
            throw new IllegalArgumentException("Slimefun block ID does not match its information");
        }
        SortedMap<Integer, ItemStack> slots = decodeSlots(saved.get("slots"));
        Location location = block.getLocation();
        World world = block.getWorld();
        String worldName = world.getName();
        if (worldName.indexOf(';') >= 0 || worldName.indexOf('/') >= 0 || worldName.indexOf('\\') >= 0) {
            throw new IllegalStateException("unsupported world name for legacy machine storage");
        }
        File savedInventory = new File("data-storage/Slimefun/stored-inventories/" + worldName + ';'
                + block.getX() + ';' + block.getY() + ';' + block.getZ() + ".sfi");
        if (savedInventory.exists()) {
            throw new IllegalStateException("an existing Slimefun inventory file is present");
        }

        ClassLoader loader = slimefun.getClass().getClassLoader();
        Class<?> storage = Class.forName("me.mrCookieSlime.Slimefun.api.BlockStorage", false, loader);
        Class<?> menuType = Class.forName("me.mrCookieSlime.Slimefun.api.inventory.BlockMenu", false, loader);
        Class<?> presetType = Class.forName("me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset", false, loader);
        Class<?> slimefunType = Class.forName("io.github.thebusybiscuit.slimefun4.implementation.Slimefun", false, loader);
        Class<?> itemType = Class.forName("io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem", false, loader);
        Object ticker = slimefunType.getMethod("getTickerTask").invoke(null);
        Object dataService = slimefunType.getMethod("getBlockDataService").invoke(null);
        Object item = itemType.getMethod("getById", String.class).invoke(null, id);
        Object preset = presetType.getMethod("getPreset", String.class).invoke(null, id);
        if (ticker == null || dataService == null || item == null || preset == null
                || Boolean.TRUE.equals(itemType.getMethod("isDisabledIn", World.class).invoke(item, world))
                || Boolean.TRUE.equals(presetType.getMethod("isUniversalInventory", String.class).invoke(null, id))
                || !Boolean.TRUE.equals(storage.getMethod("isWorldLoaded", World.class).invoke(null, world))) {
            throw new IllegalStateException("the recorded legacy machine is unavailable or disabled");
        }
        Object expectedSlots = presetType.getMethod("getInventorySlots").invoke(preset);
        if (!(expectedSlots instanceof Set) || !slots.keySet().equals(expectedSlots)) {
            throw new IllegalStateException("the machine's stored slots have changed since capture");
        }
        if (Boolean.TRUE.equals(ticker.getClass().getMethod("isDeletedSoon", Location.class).invoke(ticker, location))) {
            throw new IllegalStateException("Slimefun has not finished deleting the old machine; retry later");
        }
        Method checkId = storage.getMethod("checkID", Location.class);
        if (checkId.invoke(null, location) != null || Boolean.TRUE.equals(storage.getMethod("hasInventory", Block.class).invoke(null, block))) {
            throw new IllegalStateException("Slimefun data already exists at the destination");
        }
        // Validate reflective entry points before the first world mutation.
        Method setInfo = storage.getMethod("setBlockInfo", Block.class, String.class, boolean.class);
        Method getInventory = storage.getMethod("getInventory", Block.class);
        Method replaceItem = menuType.getMethod("replaceExistingItem", int.class, ItemStack.class, boolean.class);
        Method isTile = dataService.getClass().getMethod("isTileEntity", Material.class);
        Method setBlockData = dataService.getClass().getMethod("setBlockData", Block.class, String.class);
        Method getBlockData = dataService.getClass().getMethod("getBlockData", Block.class);

        block.setBlockData(blockData, false);
        if (Boolean.TRUE.equals(isTile.invoke(dataService, blockData.getMaterial()))) {
            setBlockData.invoke(dataService, block, id);
            Object storedId = getBlockData.invoke(dataService, block);
            if (!(storedId instanceof Optional) || !id.equals(((Optional<?>) storedId).orElse(null))) {
                throw new IllegalStateException("Slimefun tile data could not be restored");
            }
        }
        // Do not enable the ticker before the full inventory has been restored.
        setInfo.invoke(null, block, json, false);
        if (!id.equals(checkId.invoke(null, location))) {
            throw new IllegalStateException("Slimefun did not register the restored block");
        }
        Object menu = getInventory.invoke(null, block);
        if (!menuType.isInstance(menu)) {
            throw new IllegalStateException("Slimefun did not create the recorded machine menu");
        }
        Object rawInventory = menuType.getMethod("toInventory").invoke(menu);
        if (!(rawInventory instanceof Inventory)) {
            throw new IllegalStateException("Slimefun machine inventory is unavailable");
        }
        Inventory inventory = (Inventory) rawInventory;
        if (!inventory.getViewers().isEmpty()) {
            throw new IllegalStateException("the restored machine is being viewed");
        }
        for (int slot : slots.keySet()) {
            if (slot >= inventory.getSize() || inventory.getItem(slot) != null) {
                throw new IllegalStateException("the restored machine's stored slots are not empty");
            }
        }
        try {
            for (Map.Entry<Integer, ItemStack> entry : slots.entrySet()) {
                if (entry.getValue() != null) {
                    replaceItem.invoke(menu, entry.getKey(), entry.getValue().clone(), false);
                }
            }
            for (Map.Entry<Integer, ItemStack> entry : slots.entrySet()) {
                if (!java.util.Objects.equals(entry.getValue(), inventory.getItem(entry.getKey()))) {
                    throw new IllegalStateException("a machine item could not be restored exactly");
                }
            }
            // Ticker stays disabled while the original item entities are reclaimed.
            reclaimDrops.reclaim();
        }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Originals must remain the source of truth if reclamation could not finish.
            for (int slot : slots.keySet()) {
                try {
                    replaceItem.invoke(menu, slot, null, false);
                }
                catch (ReflectiveOperationException | RuntimeException cleanupFailure) {
                    e.addSuppressed(cleanupFailure);
                }
            }
            throw e;
        }
        // A second call updates Slimefun's ticker registration after item restoration.
        setInfo.invoke(null, block, json, true);
    }

    private static Map<?, ?> payload(Object metadata) {
        if (!(metadata instanceof Map)) {
            throw new IllegalArgumentException("invalid machine metadata");
        }
        Object payload = ((Map<?, ?>) metadata).get(MachineBreakSnapshot.METADATA_KEY);
        if (!(payload instanceof Map)) {
            throw new IllegalArgumentException("invalid machine snapshot");
        }
        return (Map<?, ?>) payload;
    }

    private static String requiredString(Object value) {
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new IllegalArgumentException("missing machine snapshot field");
        }
        return (String) value;
    }

    private static SortedMap<Integer, ItemStack> decodeSlots(Object raw) {
        if (!(raw instanceof List) || ((List<?>) raw).size() > 54) {
            throw new IllegalArgumentException("invalid stored slot list");
        }
        SortedMap<Integer, ItemStack> result = new TreeMap<>();
        for (Object value : (List<?>) raw) {
            if (!(value instanceof Map)) {
                throw new IllegalArgumentException("invalid stored slot");
            }
            Map<?, ?> slotData = (Map<?, ?>) value;
            Object rawSlot = slotData.get("slot");
            if (!(rawSlot instanceof Integer) || (Integer) rawSlot < 0 || (Integer) rawSlot >= 54 || result.containsKey(rawSlot)) {
                throw new IllegalArgumentException("invalid or duplicate stored slot");
            }
            ItemStack item = null;
            if (slotData.containsKey("item")) {
                item = ItemUtils.unserializeItemStack(slotData.get("item"));
                if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
                    throw new IllegalArgumentException("cannot decode a stored machine item");
                }
            }
            result.put((Integer) rawSlot, item);
        }
        return result;
    }
}
