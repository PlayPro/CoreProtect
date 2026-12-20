package net.coreprotect.slimefun;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.SlimefunItemId;

/** Validates and reclaims only the specific item entities recorded at break time. */
public final class MachineDropReceipt {
    private final World world;
    private final List<UUID> ids;
    private final List<ItemStack> items;

    private MachineDropReceipt(World world, List<UUID> ids, List<ItemStack> items) {
        this.world = world;
        this.ids = ids;
        this.items = items;
    }

    public static MachineDropReceipt prepare(Object metadata, World world) {
        if (!(metadata instanceof Map) || world == null) {
            throw new IllegalStateException("missing machine drop receipt");
        }
        Object payload = ((Map<?, ?>) metadata).get(MachineBreakSnapshot.METADATA_KEY);
        if (!(payload instanceof Map)) {
            throw new IllegalStateException("invalid machine snapshot");
        }
        Map<?, ?> saved = (Map<?, ?>) payload;
        Object machineId = saved.get("id");
        Object rawDrops = saved.get("drop-receipt-v1");
        Object rawSlots = saved.get("slots");
        if (!(machineId instanceof String) || !(rawDrops instanceof List) || !(rawSlots instanceof List)
                || ((List<?>) rawDrops).size() > 128 || ((List<?>) rawSlots).size() > 54) {
            throw new IllegalStateException("original machine drops were not tracked; rollback refused");
        }
        List<ItemStack> expected = new ArrayList<>();
        for (Object entry : (List<?>) rawSlots) {
            if (!(entry instanceof Map)) {
                throw new IllegalStateException("invalid machine slots");
            }
            Map<?, ?> slot = (Map<?, ?>) entry;
            if (slot.containsKey("item")) {
                expected.add(decode(slot.get("item")));
            }
        }
        List<UUID> ids = new ArrayList<>();
        List<ItemStack> items = new ArrayList<>();
        List<ItemStack> menuItems = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        long machineAmount = 0;
        for (Object entry : (List<?>) rawDrops) {
            if (!(entry instanceof Map)) {
                throw new IllegalStateException("invalid machine drop record");
            }
            Map<?, ?> drop = (Map<?, ?>) entry;
            if (!(drop.get("uuid") instanceof String) || !(drop.get("machine") instanceof Boolean)) {
                throw new IllegalStateException("invalid machine drop identity");
            }
            UUID id = UUID.fromString((String) drop.get("uuid"));
            if (!seen.add(id)) {
                throw new IllegalStateException("duplicate machine drop identity");
            }
            ItemStack item = decode(drop.get("item"));
            if ((Boolean) drop.get("machine")) {
                if (!item.hasItemMeta() || !SlimefunItemId.matches(item.getItemMeta(), (String) machineId)) {
                    throw new IllegalStateException("machine drop ID does not match");
                }
                machineAmount += item.getAmount();
            }
            else {
                menuItems.add(item);
            }
            ids.add(id);
            items.add(item);
        }
        if (machineAmount != 1 || !sameItems(expected, menuItems)) {
            throw new IllegalStateException("machine drop receipt is incomplete");
        }
        MachineDropReceipt receipt = new MachineDropReceipt(world, ids, items);
        receipt.verify();
        return receipt;
    }

    private static ItemStack decode(Object raw) {
        ItemStack item = ItemUtils.unserializeItemStack(raw);
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            throw new IllegalStateException("invalid item in machine drop receipt");
        }
        return item;
    }

    /** Compare quantities and full item identity without relying on slot order. */
    public static boolean sameItems(List<ItemStack> expected, List<ItemStack> actual) {
        long[] remaining = new long[actual.size()];
        for (int i = 0; i < actual.size(); i++) {
            ItemStack item = actual.get(i);
            if (item == null || item.getAmount() <= 0 || item.getType().isAir()) return false;
            remaining[i] = item.getAmount();
        }
        for (ItemStack item : expected) {
            if (item == null || item.getAmount() <= 0 || item.getType().isAir()) return false;
            long needed = item.getAmount();
            for (int i = 0; i < actual.size() && needed > 0; i++) {
                if (remaining[i] > 0 && item.isSimilar(actual.get(i))) {
                    long used = Math.min(needed, remaining[i]);
                    remaining[i] -= used;
                    needed -= used;
                }
            }
            if (needed != 0) return false;
        }
        for (long amount : remaining) {
            if (amount != 0) return false;
        }
        return true;
    }

    private List<Item> verify() {
        List<Item> live = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            Entity entity = Bukkit.getEntity(ids.get(i));
            if (!(entity instanceof Item) || !entity.isValid() || !world.equals(entity.getWorld())
                    || !items.get(i).equals(((Item) entity).getItemStack())) {
                throw new IllegalStateException("an original machine drop was picked up, changed, unloaded or is missing; rollback refused");
            }
            live.add((Item) entity);
        }
        return live;
    }

    /** Must run on the owning server thread, immediately before enabling the ticker. */
    public void reclaim() {
        List<Item> live = verify();
        List<Location> locations = new ArrayList<>();
        for (Item entity : live) {
            locations.add(entity.getLocation().clone());
        }
        int index = 0;
        try {
            for (; index < live.size(); index++) {
                live.get(index).remove();
                if (live.get(index).isValid()) {
                    throw new IllegalStateException("an original machine drop could not be removed");
                }
            }
        }
        catch (RuntimeException failure) {
            // Best-effort compensation if an exceptional removal fails partway through.
            for (int i = 0; i <= index && i < live.size(); i++) {
                try {
                    if (!live.get(i).isValid()) {
                        world.dropItemNaturally(locations.get(i), items.get(i).clone());
                    }
                }
                catch (RuntimeException compensationFailure) {
                    failure.addSuppressed(compensationFailure);
                }
            }
            throw failure;
        }
    }
}
