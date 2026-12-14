package net.coreprotect.slimefun;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.SlimefunItemId;

/** Tracks only synchronous Slimefun drops created during the same break event. */
public final class MachineDropTracker {
    private static final ThreadLocal<Deque<Frame>> FRAMES = ThreadLocal.withInitial(ArrayDeque::new);

    private MachineDropTracker() {
    }

    public static void begin(BlockBreakEvent event, MachineBreakSnapshot snapshot) {
        FRAMES.get().push(new Frame(event, snapshot));
    }

    public static void spawned(Item entity) {
        Deque<Frame> frames = FRAMES.get();
        if (frames.isEmpty()) {
            FRAMES.remove();
            return;
        }
        Frame frame = frames.peek();
        if (frame.snapshot == null || frame.event.isCancelled() || entity == null) {
            return;
        }
        Location location = entity.getLocation();
        Location block = frame.event.getBlock().getLocation();
        if (location.getWorld() == null || !location.getWorld().equals(block.getWorld())
                || location.getBlockX() != block.getBlockX() || location.getBlockY() != block.getBlockY()
                || location.getBlockZ() != block.getBlockZ()) {
            return;
        }
        boolean menuDrop = false;
        boolean machineDrop = false;
        for (StackTraceElement element : Thread.currentThread().getStackTrace()) {
            if (element.getClassName().equals("me.mrCookieSlime.Slimefun.api.inventory.BlockMenu")
                    && element.getMethodName().equals("dropItems")) {
                menuDrop = true;
            }
            if (element.getClassName().equals("io.github.thebusybiscuit.slimefun4.implementation.listeners.BlockListener")
                    && element.getMethodName().equals("dropItems")) {
                machineDrop = true;
            }
        }
        ItemStack item = entity.getItemStack();
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            frame.invalid = true;
            return;
        }
        if (menuDrop) {
            frame.drops.add(new Drop(entity.getUniqueId(), item.clone(), false));
        }
        else if (machineDrop && item.hasItemMeta()
                && SlimefunItemId.matches(item.getItemMeta(), frame.snapshot.machineId())) {
            frame.drops.add(new Drop(entity.getUniqueId(), item.clone(), true));
        }
    }

    public static MachineBreakSnapshot finish(BlockBreakEvent event) {
        Deque<Frame> frames = FRAMES.get();
        if (frames.isEmpty() || frames.peek().event != event) {
            frames.clear();
            FRAMES.remove();
            // Without the matching LOWEST frame we cannot prove whether this
            // was a Slimefun break. Do not replay it as a vanilla block.
            return event.isCancelled() ? null : MachineBreakSnapshot.unavailable(null);
        }
        Frame frame = frames.pop();
        if (frames.isEmpty()) {
            FRAMES.remove();
        }
        if (event.isCancelled() || frame.snapshot == null) {
            return null;
        }
        try {
            List<ItemStack> menuItems = new ArrayList<>();
            List<Map<String, Object>> receipt = new ArrayList<>();
            Set<UUID> ids = new HashSet<>();
            int machineAmount = 0;
            for (Drop drop : frame.drops) {
                if (!ids.add(drop.id)) {
                    frame.invalid = true;
                    break;
                }
                if (drop.machine) {
                    machineAmount += drop.item.getAmount();
                }
                else {
                    menuItems.add(drop.item);
                }
                Map<String, Object> record = new LinkedHashMap<>();
                record.put("uuid", drop.id.toString());
                record.put("machine", drop.machine);
                Map<String, Object> encoded = ItemUtils.serializeItemStack(drop.item, null, 0);
                if (encoded.isEmpty() || !drop.item.equals(ItemUtils.unserializeItemStack(encoded))) {
                    frame.invalid = true;
                    break;
                }
                record.put("item", encoded);
                receipt.add(record);
            }
            if (!frame.invalid && machineAmount == 1 && MachineDropReceipt.sameItems(frame.snapshot.storedItems(), menuItems)) {
                frame.snapshot.setDropReceipt(receipt);
            }
        }
        catch (RuntimeException e) {
            // A missing or invalid receipt is rejected later before any restoration.
        }
        return frame.snapshot;
    }

    private static final class Frame {
        final BlockBreakEvent event;
        final MachineBreakSnapshot snapshot;
        final List<Drop> drops = new ArrayList<>();
        boolean invalid;
        Frame(BlockBreakEvent event, MachineBreakSnapshot snapshot) {
            this.event = event;
            this.snapshot = snapshot;
        }
    }

    private static final class Drop {
        final UUID id;
        final ItemStack item;
        final boolean machine;
        Drop(UUID id, ItemStack item, boolean machine) {
            this.id = id;
            this.item = item;
            this.machine = machine;
        }
    }
}
