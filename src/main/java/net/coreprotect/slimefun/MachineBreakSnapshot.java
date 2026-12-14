package net.coreprotect.slimefun;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bukkit.block.Block;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import net.coreprotect.utility.ItemUtils;

/** Captures the persisted part of an already loaded legacy BlockMenu before a player breaks it. */
public final class MachineBreakSnapshot {
    public static final String METADATA_KEY = "coreprotect:slimefun-machine-v1";
    private final Map<String, Object> data;

    private MachineBreakSnapshot(Map<String, Object> data) {
        this.data = data;
    }

    /** Must be called on the block's owning thread, before Slimefun handles the break. */
    public static MachineBreakSnapshot capture(Plugin slimefun, Block block) throws ReflectiveOperationException {
        if (slimefun == null || !slimefun.isEnabled() || block == null) {
            return null;
        }
        ClassLoader loader = slimefun.getClass().getClassLoader();
        Class<?> storage = Class.forName("me.mrCookieSlime.Slimefun.api.BlockStorage", false, loader);
        String id = (String) storage.getMethod("checkID", Block.class).invoke(null, block);
        if (id == null || id.isEmpty()) {
            return null;
        }
        if (!Boolean.TRUE.equals(storage.getMethod("hasInventory", Block.class).invoke(null, block))) {
            return null;
        }
        String json = (String) storage.getMethod("getBlockInfoAsJson", Block.class).invoke(null, block);
        if (json == null || json.isEmpty()) {
            throw new IllegalStateException("Slimefun block data is missing");
        }
        Object menu = storage.getMethod("getInventory", Block.class).invoke(null, block);
        Class<?> menuType = Class.forName("me.mrCookieSlime.Slimefun.api.inventory.BlockMenu", false, loader);
        Class<?> presetType = Class.forName("me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset", false, loader);
        if (!menuType.isInstance(menu)) {
            throw new IllegalStateException("Slimefun menu is unavailable");
        }
        Object preset = menuType.getMethod("getPreset").invoke(menu);
        Object slots = presetType.getMethod("getInventorySlots").invoke(preset);
        Object inventory = menuType.getMethod("toInventory").invoke(menu);
        if (!(slots instanceof Set) || !(inventory instanceof Inventory)) {
            throw new IllegalStateException("Unsupported Slimefun menu");
        }
        MachineInventorySnapshot snapshot = MachineInventorySnapshot.capture((Inventory) inventory, (Set<?>) slots);
        List<Object> savedSlots = new ArrayList<>();
        for (int slot : snapshot.slots()) {
            ItemStack item = snapshot.itemAt(slot);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("slot", slot);
            if (item != null && !item.getType().isAir()) {
                Map<String, Object> encoded = ItemUtils.serializeItemStack(item, null, slot);
                if (encoded.isEmpty()) {
                    throw new IllegalStateException("Unable to serialize a machine item");
                }
                entry.put("item", encoded);
            }
            savedSlots.add(entry);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", id);
        data.put("block-info", json);
        data.put("slots", savedSlots);
        MachineBreakSnapshot result = new MachineBreakSnapshot(data);
        // Do not enqueue a snapshot which the configured database codec cannot persist.
        List<Object> metadata = new ArrayList<>();
        metadata.add(result.metadataEntry());
        byte[] encoded = net.coreprotect.database.statement.BlockStatement.serializeMetadata(metadata);
        List<Object> decoded = net.coreprotect.database.statement.BlockStatement.deserializeMetadata(encoded);
        if (decoded == null || decoded.size() != 1 || !isMetadataEntry(decoded.get(0))) {
            throw new IllegalStateException("Slimefun machine snapshot cannot be persisted");
        }
        return result;
    }

    public String machineId() {
        return (String) data.get("id");
    }

    public List<ItemStack> storedItems() {
        List<ItemStack> result = new ArrayList<>();
        for (Object value : (List<?>) data.get("slots")) {
            Map<?, ?> slot = (Map<?, ?>) value;
            if (slot.containsKey("item")) {
                ItemStack item = ItemUtils.unserializeItemStack(slot.get("item"));
                if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
                    throw new IllegalStateException("Cannot decode a captured machine item");
                }
                result.add(item);
            }
        }
        return result;
    }

    public void setDropReceipt(List<Map<String, Object>> drops) {
        data.put("drop-receipt-v1", new ArrayList<>(drops));
        try {
            byte[] encoded = net.coreprotect.database.statement.BlockStatement.serializeMetadata(java.util.Collections.singletonList(metadataEntry()));
            List<Object> decoded = net.coreprotect.database.statement.BlockStatement.deserializeMetadata(encoded);
            if (decoded == null || decoded.size() != 1 || !isMetadataEntry(decoded.get(0))) {
                throw new IllegalStateException("machine drop receipt cannot be persisted");
            }
        }
        catch (RuntimeException e) {
            data.remove("drop-receipt-v1");
            throw e;
        }
    }

    public Map<String, Object> metadataEntry() {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(METADATA_KEY, data);
        return entry;
    }

    public static boolean isMachineRow(Object[] row) {
        if (row == null || row.length <= 14 || !(row[12] instanceof byte[])
                || !(row[14] instanceof Integer) || (Integer) row[14] != 0
                || !(row[8] instanceof Integer) || (Integer) row[8] != 0) {
            return false;
        }
        List<Object> metadata = net.coreprotect.database.statement.BlockStatement.deserializeMetadata((byte[]) row[12]);
        return metadata != null && metadata.stream().anyMatch(MachineBreakSnapshot::isMetadataEntry);
    }

    public static String rowLocation(Object[] row) {
        return row[10] + ":" + row[3] + "," + row[4] + "," + row[5];
    }

    public static boolean isMetadataEntry(Object value) {
        return value instanceof Map && ((Map<?, ?>) value).containsKey(METADATA_KEY);
    }
}
