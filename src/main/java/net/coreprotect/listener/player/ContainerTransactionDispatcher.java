package net.coreprotect.listener.player;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.HopperTransactionUtils;

final class ContainerTransactionDispatcher {

    private static final int STRIPE_COUNT = 4;
    private static final int CONTAINER_IDLE_TICKS = 20;
    private static final int CONTAINER_BATCH_MINIMUM_LIMIT = 64;
    private static final Stripe[] STRIPES = new Stripe[STRIPE_COUNT];

    static {
        for (int i = 0; i < STRIPE_COUNT; i++) {
            STRIPES[i] = new Stripe();
        }
    }

    private ContainerTransactionDispatcher() {
        throw new IllegalStateException("Utility class");
    }

    static void submit(Location location, Runnable task) {
        submit(null, null, location, task);
    }

    static void submit(String user, Material type, Location location, Runnable task) {
        if (location == null || location.getWorld() == null || task == null) {
            return;
        }
        if (type == Material.ENDER_CHEST && user == null) {
            return;
        }

        String transactionId = HopperTransactionUtils.getTransactionId(user, type, location);
        stripe(transactionId).submit(task);
    }

    static void queueSnapshot(String user, Material type, Location location, ItemStack[] before, ItemStack[] after) {
        queueSnapshot(user, type, location, before, after, null);
    }

    static void queueSnapshot(String user, Material type, Location location, ItemStack[] before, ItemStack[] after, Player owner) {
        String transactionId = HopperTransactionUtils.getTransactionId(user, type, location);
        stripe(transactionId).queueSnapshot(transactionId, user, type, location, before, after, owner);
    }

    static void submitBoundary(Location location, Runnable task) {
        String transactionId = HopperTransactionUtils.getTransactionId(location);
        Stripe stripe = stripe(transactionId);
        stripe.submit(() -> {
            stripe.flushContainerBatch(transactionId);
            if (task != null) {
                task.run();
            }
        });
    }

    static void flushContainerBatch(Location location) {
        String transactionId = HopperTransactionUtils.getTransactionId(location);
        stripe(transactionId).flushContainerBatch(transactionId);
    }

    static void submitEnderChestBoundary(Player owner) {
        String transactionId = HopperTransactionUtils.getEnderChestGroupId(owner.getName());
        Stripe stripe = stripe(transactionId);
        stripe.submit(() -> stripe.flushOwnedContainerBatch(transactionId, owner));
    }

    private static Stripe stripe(String transactionId) {
        return STRIPES[(transactionId.hashCode() & Integer.MAX_VALUE) % STRIPE_COUNT];
    }

    static int pendingTasks() {
        int pending = 0;
        for (Stripe stripe : STRIPES) {
            pending += stripe.queue.size();
        }
        return pending;
    }

    static void drainForShutdown() {
        for (Stripe stripe : STRIPES) {
            stripe.drainForShutdown();
        }
    }

    private static final class Stripe {
        private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean running = new AtomicBoolean(false);
        private final Map<String, ContainerBatch> containerBatches = new ConcurrentHashMap<>();

        private void queueSnapshot(String transactionId, String user, Material type, Location location, ItemStack[] before, ItemStack[] after, Player owner) {
            HopperTransactionUtils.synchronizeTransaction(transactionId, () -> queueSnapshotLocked(transactionId, user, type, location, before, after, owner));
        }

        private void queueSnapshotLocked(String transactionId, String user, Material type, Location location, ItemStack[] before, ItemStack[] after, Player owner) {
            CoreProtect plugin = CoreProtect.getInstance();
            boolean groupTransfers = !user.startsWith("#") || "#hopper".equals(user) || "#dropper".equals(user);
            ItemChange change = groupTransfers && !ConfigHandler.shutdownDrainRunning && plugin != null && plugin.isEnabled()
                    ? ItemChange.fromSnapshots(before, after) : null;
            String enderChestBlock = type == Material.ENDER_CHEST ? HopperTransactionUtils.getLoggingIdSuffix(location) : null;
            ContainerBatch previous = containerBatches.get(transactionId);
            if (change != null && previous != null && previous.extend(user, type, owner, enderChestBlock, change, before, after)) {
                if (previous.isFull()) {
                    publishContainerBatch(transactionId, previous);
                }
                return;
            }

            if (previous != null) {
                publishContainerBatch(transactionId, previous);
            }
            if (change == null) {
                InventoryChangeListener.queueContainerTransaction(user, location, type, before, after);
                return;
            }

            ContainerBatch batch = new ContainerBatch(user, type, location, owner, enderChestBlock, change, before, after);
            containerBatches.put(transactionId, batch);
            if (batch.isFull()) {
                publishContainerBatch(transactionId, batch);
            }
            else {
                scheduleExpiration(plugin, transactionId, batch);
            }
        }

        private void scheduleExpiration(CoreProtect plugin, String transactionId, ContainerBatch batch) {
            long observedAmount = batch.amount;
            try {
                Scheduler.scheduleAsyncDelayedTask(plugin, () -> submit(() -> HopperTransactionUtils.synchronizeTransaction(transactionId,
                        () -> expireContainerBatch(plugin, transactionId, batch, observedAmount))), CONTAINER_IDLE_TICKS);
            }
            catch (RuntimeException e) {
                publishContainerBatch(transactionId, batch);
                ErrorReporter.report(e);
            }
        }

        private void expireContainerBatch(CoreProtect plugin, String transactionId, ContainerBatch batch, long observedAmount) {
            if (containerBatches.get(transactionId) != batch) {
                return;
            }
            if (batch.amount == observedAmount) {
                publishContainerBatch(transactionId, batch);
            }
            else {
                scheduleExpiration(plugin, transactionId, batch);
            }
        }

        private void flushContainerBatch(String transactionId) {
            HopperTransactionUtils.synchronizeTransaction(transactionId, () -> {
                ContainerBatch batch = containerBatches.remove(transactionId);
                if (batch != null) {
                    batch.publish();
                }
            });
        }

        private void flushOwnedContainerBatch(String transactionId, Player owner) {
            HopperTransactionUtils.synchronizeTransaction(transactionId, () -> {
                ContainerBatch batch = containerBatches.get(transactionId);
                if (batch != null && batch.owner == owner) {
                    publishContainerBatch(transactionId, batch);
                }
            });
        }

        private void publishContainerBatch(String transactionId, ContainerBatch batch) {
            if (containerBatches.remove(transactionId, batch)) {
                batch.publish();
            }
        }

        private synchronized void drainForShutdown() {
            drain();
            for (String transactionId : containerBatches.keySet()) {
                queue.add(() -> flushContainerBatch(transactionId));
            }
            drain();
        }

        private void submit(Runnable task) {
            queue.add(task);
            start();
        }

        private void start() {
            CoreProtect plugin = CoreProtect.getInstance();
            if (ConfigHandler.shutdownDrainRunning || plugin == null || !plugin.isEnabled()) {
                drain();
                return;
            }

            if (!running.compareAndSet(false, true)) {
                return;
            }

            try {
                Scheduler.runTaskAsynchronously(plugin, this::drain);
            }
            catch (RuntimeException e) {
                drain();
            }
        }

        private void drain() {
            synchronized (this) {
                try {
                    Runnable task;
                    while ((task = queue.poll()) != null) {
                        try {
                            task.run();
                        }
                        catch (Exception e) {
                            ErrorReporter.report(e);
                        }
                    }
                }
                finally {
                    running.set(false);
                    if (!queue.isEmpty()) {
                        start();
                    }
                }
            }
        }
    }

    private static final class ContainerBatch {
        private final String user;
        private final Material type;
        private final Location location;
        private final Player owner;
        private final String enderChestBlock;
        private final ItemChange change;
        private final ItemStack[] before;
        private final int limit;
        private ItemStack[] after;
        private long amount;

        private ContainerBatch(String user, Material type, Location location, Player owner, String enderChestBlock, ItemChange change, ItemStack[] before, ItemStack[] after) {
            this.user = user;
            this.type = type;
            this.location = location;
            this.owner = owner;
            this.enderChestBlock = enderChestBlock;
            this.change = change;
            this.before = before;
            this.after = after;
            this.limit = Math.max(CONTAINER_BATCH_MINIMUM_LIMIT, change.item.getMaxStackSize());
            this.amount = change.amount;
        }

        private boolean extend(String user, Material type, Player owner, String enderChestBlock, ItemChange change, ItemStack[] before, ItemStack[] after) {
            if (!this.user.equals(user) || this.type != type || this.owner != owner || !Objects.equals(this.enderChestBlock, enderChestBlock)
                    || amount + change.amount > limit || !this.change.matches(change.item, change.added)
                    || !this.change.sameContents(this.after, before)) {
                return false;
            }
            this.after = after;
            amount += change.amount;
            return true;
        }

        private boolean isFull() {
            return amount >= limit;
        }

        private void publish() {
            InventoryChangeListener.queueContainerTransaction(user, location, type, before, after);
        }
    }

    private static final class ItemChange {
        private final ItemStack item;
        private final boolean added;
        private final long amount;

        private ItemChange(ItemStack item, boolean added, long amount) {
            this.item = item;
            this.added = added;
            this.amount = amount;
        }

        private boolean matches(ItemStack item, boolean added) {
            return this.added == added && this.item.isSimilar(item);
        }

        private boolean sameContents(ItemStack[] before, ItemStack[] after) {
            if (before.length != after.length) {
                return false;
            }

            long difference = 0;
            for (int slot = 0; slot < before.length; slot++) {
                ItemStack previous = before[slot];
                ItemStack current = after[slot];
                if (!Objects.equals(previous, current)) {
                    int previousAmount = amount(previous);
                    int currentAmount = amount(current);
                    if ((previousAmount > 0 && !item.isSimilar(previous)) || (currentAmount > 0 && !item.isSimilar(current))) {
                        return false;
                    }
                    difference += (long) currentAmount - previousAmount;
                }
            }
            return difference == 0;
        }

        private static ItemChange fromSnapshots(ItemStack[] before, ItemStack[] after) {
            if (before.length != after.length) {
                return null;
            }
            ItemStack movedItem = null;
            boolean added = false;
            long amount = 0;
            for (int slot = 0; slot < before.length; slot++) {
                ItemStack previous = before[slot];
                ItemStack current = after[slot];
                if (Objects.equals(previous, current)) {
                    continue;
                }

                int previousAmount = amount(previous);
                int currentAmount = amount(current);
                if (previousAmount == 0 && currentAmount == 0) {
                    continue;
                }
                if (previousAmount == currentAmount || (previousAmount > 0 && currentAmount > 0 && !previous.isSimilar(current))) {
                    return null;
                }

                long difference = (long) currentAmount - previousAmount;
                boolean slotAdded = difference > 0;
                ItemStack item = slotAdded ? current : previous;
                if (movedItem == null) {
                    movedItem = item;
                    added = slotAdded;
                }
                else if (added != slotAdded || !movedItem.isSimilar(item)) {
                    return null;
                }
                amount += Math.abs(difference);
            }
            return movedItem == null ? null : new ItemChange(movedItem, added, amount);
        }

        private static int amount(ItemStack item) {
            return item == null || BlockUtils.isAir(item.getType()) ? 0 : Math.max(0, item.getAmount());
        }
    }
}
