package net.coreprotect.slimefun;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    /** A marker that prevents an incomplete capture being replayed as a vanilla block. */
    public static MachineBreakSnapshot unavailable(String id) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", id == null ? "" : id);
        return new MachineBreakSnapshot(data);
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
            return unavailable(id);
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
                if (encoded.isEmpty() || !item.equals(ItemUtils.unserializeItemStack(encoded))) {
                    throw new IllegalStateException("Unable to preserve a machine item's complete data");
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
        result.validateRoundTrip(decoded);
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
            validateRoundTrip(decoded);
        }
        catch (RuntimeException e) {
            data.remove("drop-receipt-v1");
            throw e;
        }
    }

    private void validateRoundTrip(List<Object> decoded) {
        if (decoded == null || decoded.size() != 1 || !isMetadataEntry(decoded.get(0))) {
            throw new IllegalStateException("Slimefun machine snapshot cannot be persisted");
        }
        Object value = ((Map<?, ?>) decoded.get(0)).get(METADATA_KEY);
        if (!(value instanceof Map)) {
            throw new IllegalStateException("Invalid persisted Slimefun machine snapshot");
        }
        Map<?, ?> restored = (Map<?, ?>) value;
        if (!Objects.equals(data.get("id"), restored.get("id"))
                || !Objects.equals(data.get("block-info"), restored.get("block-info"))) {
            throw new IllegalStateException("Slimefun machine information changed during serialization");
        }
        validateRecords(data.get("slots"), restored.get("slots"), "slot", null);
        if (data.containsKey("drop-receipt-v1")) {
            validateRecords(data.get("drop-receipt-v1"), restored.get("drop-receipt-v1"), "uuid", "machine");
        }
    }

    private static void validateRecords(Object original, Object decoded, String key, String extraKey) {
        if (!(original instanceof List) || !(decoded instanceof List)
                || ((List<?>) original).size() != ((List<?>) decoded).size()) {
            throw new IllegalStateException("Slimefun snapshot records changed during serialization");
        }
        List<?> before = (List<?>) original;
        List<?> after = (List<?>) decoded;
        for (int i = 0; i < before.size(); i++) {
            if (!(before.get(i) instanceof Map) || !(after.get(i) instanceof Map)) {
                throw new IllegalStateException("Invalid Slimefun snapshot record");
            }
            Map<?, ?> expected = (Map<?, ?>) before.get(i);
            Map<?, ?> actual = (Map<?, ?>) after.get(i);
            if (!Objects.equals(expected.get(key), actual.get(key))
                    || (extraKey != null && !Objects.equals(expected.get(extraKey), actual.get(extraKey)))
                    || expected.containsKey("item") != actual.containsKey("item")) {
                throw new IllegalStateException("Slimefun snapshot record changed during serialization");
            }
            if (expected.containsKey("item")) {
                ItemStack expectedItem = ItemUtils.unserializeItemStack(expected.get("item"));
                ItemStack actualItem = ItemUtils.unserializeItemStack(actual.get("item"));
                if (expectedItem == null || !expectedItem.equals(actualItem)) {
                    throw new IllegalStateException("Slimefun item changed during serialization");
                }
            }
        }
    }

    public Map<String, Object> metadataEntry() {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(METADATA_KEY, data);
        return entry;
    }

    public static boolean isMachineRow(Object[] row) {
        if (row == null || row.length <= 14 || !(row[12] instanceof byte[])) {
            return false;
        }
        return isMachineRow(row, net.coreprotect.database.statement.BlockStatement.deserializeMetadata((byte[]) row[12]));
    }

    public static boolean isMachineRow(Object[] row, List<Object> metadata) {
        return row != null && row.length > 14 && row[12] instanceof byte[]
                && row[14] instanceof Integer && (Integer) row[14] == 0
                && row[8] instanceof Integer && (Integer) row[8] == 0
                && metadata != null && metadata.stream().anyMatch(MachineBreakSnapshot::isMetadataEntry);
    }

    public static String rowLocation(Object[] row) {
        return row[10] + ":" + row[3] + "," + row[4] + "," + row[5];
    }

    public static boolean isMetadataEntry(Object value) {
        return value instanceof Map && ((Map<?, ?>) value).containsKey(METADATA_KEY);
    }
}
