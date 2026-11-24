package net.coreprotect.paper.listener;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.CopperGolem;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ItemUtils;

public final class CopperGolemChestListener implements Listener {

    private static final String USERNAME = "#copper_golem";
    private static final long OPEN_INTERACTION_TIMEOUT_MILLIS = 20000L;
    private static final long CLEANUP_INTERVAL_MILLIS = 60000L;
    private static final long EMPTY_COPPER_CHEST_SKIP_TTL_MILLIS = 6000L;
    private static final long RECENT_CLOSE_TTL_MILLIS = 1500L;
    private static final long SAME_TICK_OPEN_COALESCE_MILLIS = 50L;
    private static final long CLOSE_FINALIZE_DELAY_TICKS = 1L;
    private static final int CLOSE_FINALIZE_MAX_ATTEMPTS = 3;
    private static final int CLOSE_FALLBACK_MAX_ATTEMPTS = 2;

    private final CoreProtect plugin;
    private final Map<UUID, OpenInteraction> openInteractions = new ConcurrentHashMap<>();
    private final Map<UUID, TransportTarget> transportTargets = new ConcurrentHashMap<>();
    private final Map<UUID, RecentEmptyCopperChestSkip> recentEmptyCopperChestSkips = new ConcurrentHashMap<>();
    private final Map<TransactionKey, Map<UUID, OpenInteraction>> openInteractionIndexByContainerKey = new ConcurrentHashMap<>();
    private final Map<TransactionKey, Set<UUID>> emptySkipGolemsByContainerKey = new ConcurrentHashMap<>();
    private final Map<GolemContainerKey, Long> recentClosedInteractions = new ConcurrentHashMap<>();
    private final AtomicLong nextCleanupMillis = new AtomicLong();

    public CopperGolemChestListener(CoreProtect plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onValidateTarget(ItemTransportingEntityValidateTargetEvent event) {
        if (event == null || !event.isAllowed() || !(event.getEntity() instanceof CopperGolem)
                || event.getBlock() == null || event.getBlock().getWorld() == null) {
            return;
        }

        Config config = Config.getConfig(event.getBlock().getWorld());
        if (config == null || !config.CONTAINER_TRANSACTIONS) {
            return;
        }

        long now = System.currentTimeMillis();
        cleanupOpenInteractions(now);
        CopperGolem golem = (CopperGolem) event.getEntity();
        transportTargets.put(golem.getUniqueId(), new TransportTarget(TransactionKey.of(event.getBlock().getLocation()), new WeakReference<>(golem), now));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGenericGameEvent(GenericGameEvent event) {
        if (event == null || PaperAdapter.ADAPTER == null) {
            return;
        }

        GameEvent gameEvent = event.getEvent();
        if (gameEvent != GameEvent.CONTAINER_OPEN && gameEvent != GameEvent.CONTAINER_CLOSE) {
            return;
        }

        Entity entity = event.getEntity();
        if (gameEvent == GameEvent.CONTAINER_OPEN && entity != null && !(entity instanceof CopperGolem)) {
            return;
        }
        if (entity instanceof CopperGolem && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion((CopperGolem) entity)) {
            return;
        }

        Location eventLocation = event.getLocation();
        if (eventLocation == null || eventLocation.getWorld() == null) {
            return;
        }

        Config config = Config.getConfig(eventLocation.getWorld());
        if (config == null || !config.CONTAINER_TRANSACTIONS) {
            return;
        }

        Block eventBlock = eventLocation.getBlock();
        if (!isChest(eventBlock.getType())) {
            return;
        }
        BlockState blockState = PaperAdapter.ADAPTER.getBlockState(eventBlock, false);
        if (!(blockState instanceof InventoryHolder)) {
            return;
        }

        Location containerLocation = blockState.getLocation();
        if (containerLocation == null || containerLocation.getWorld() == null) {
            return;
        }

        Material containerType = blockState.getType();

        long now = System.currentTimeMillis();
        cleanupOpenInteractions(now);

        InventoryHolder inventoryHolder = (InventoryHolder) blockState;
        Inventory inventory = inventoryHolder.getInventory();
        Location canonicalLocation = getCanonicalContainerLocation(containerLocation, inventory);
        TransactionKey containerKey = TransactionKey.of(canonicalLocation);

        if (gameEvent == GameEvent.CONTAINER_OPEN) {
            if (entity == null) {
                entity = findOpeningGolem(eventLocation, inventory);
                if (entity == null) {
                    return;
                }
            }
            handleContainerOpen((CopperGolem) entity, canonicalLocation, containerKey, containerType, inventoryHolder, now);
        }
        else {
            if (entity instanceof CopperGolem) {
                handleContainerClose((CopperGolem) entity, canonicalLocation, containerKey, containerType, now);
            }
            else if (entity == null || openInteractionIndexByContainerKey.containsKey(containerKey)) {
                handleContainerCloseWithoutEntity(containerKey, containerType, entity == null, now);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityEquipmentChanged(EntityEquipmentChangedEvent event) {
        if (event == null || PaperAdapter.ADAPTER == null || !(event.getEntity() instanceof CopperGolem)) {
            return;
        }

        CopperGolem golem = (CopperGolem) event.getEntity();
        if (!PaperAdapter.ADAPTER.isOwnedByCurrentRegion(golem)) {
            return;
        }

        Map<EquipmentSlot, EntityEquipmentChangedEvent.EquipmentChange> changes = event.getEquipmentChanges();
        EntityEquipmentChangedEvent.EquipmentChange mainHandChange = changes == null ? null : changes.get(EquipmentSlot.HAND);
        if (mainHandChange == null || Objects.equals(mainHandChange.oldItem(), mainHandChange.newItem())) {
            return;
        }

        Location golemLocation = golem.getLocation();
        if (golemLocation == null || golemLocation.getWorld() == null) {
            return;
        }

        Config config = Config.getConfig(golemLocation.getWorld());
        if (config == null || !config.CONTAINER_TRANSACTIONS) {
            return;
        }

        long now = System.currentTimeMillis();
        cleanupOpenInteractions(now);

        ItemStack oldItem = mainHandChange.oldItem();
        ItemStack newItem = mainHandChange.newItem();
        boolean isCopperPickup = isEmptyItem(oldItem) && !isEmptyItem(newItem) && newItem.getAmount() <= 16;

        UUID golemId = golem.getUniqueId();
        OpenInteraction interaction = openInteractions.get(golemId);
        ResolvedCopperChestTarget resolvedTarget = null;
        if (interaction != null) {
            boolean expiredOrOutOfRange = now - interaction.openedAtMillis > OPEN_INTERACTION_TIMEOUT_MILLIS
                    || !interaction.bounds.isWithinRange(golemLocation);
            boolean overriddenByTarget = false;
            if (!expiredOrOutOfRange && isCopperPickup && isCopperChest(interaction.containerType) && interaction.heldMaterial == null) {
                resolvedTarget = resolveInRangeCopperChestTarget(golemId, golemLocation, now);
                overriddenByTarget = resolvedTarget != null
                        && !interaction.bounds.containsKey(resolvedTarget.rawKey)
                        && !interaction.bounds.containsKey(resolvedTarget.canonicalKey);
            }
            if (expiredOrOutOfRange || overriddenByTarget) {
                if (openInteractions.remove(golemId, interaction)) {
                    unindexInteraction(golemId, interaction);
                }
            }
            else {
                if (!isRecentlyClosed(new GolemContainerKey(golemId, interaction.containerKey), now)
                        && interaction.probing.compareAndSet(false, true)) {
                    scheduleCloseFinalize(golemId, interaction, true, 1);
                }
                return;
            }
        }

        if (!isCopperPickup) {
            return;
        }

        if (resolvedTarget == null) {
            resolvedTarget = resolveInRangeCopperChestTarget(golemId, golemLocation, now);
        }
        if (resolvedTarget == null) {
            return;
        }

        GolemContainerKey closedKey = new GolemContainerKey(golemId, resolvedTarget.canonicalKey);
        if (isRecentlyClosed(closedKey, now)) {
            return;
        }

        recentClosedInteractions.put(closedKey, now);
        scheduleUntrackedCopperChestCloseFinalize(new WeakReference<>(golem), resolvedTarget.canonicalLocation.clone(), resolvedTarget.blockType, 1);
    }

    void captureSortBaseline(CopperGolem golem, Inventory inventory, ItemStack heldStack) {
        if (golem == null || inventory == null || isEmptyItem(heldStack) || PaperAdapter.ADAPTER == null
                || !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(golem)) {
            return;
        }

        InventoryHolder holder = PaperAdapter.ADAPTER.getHolder(inventory, false);
        Location containerLocation = null;
        Material containerType = null;
        if (holder instanceof BlockState) {
            BlockState state = (BlockState) holder;
            containerLocation = state.getLocation();
            containerType = state.getType();
        }
        else if (holder instanceof DoubleChest) {
            DoubleChest doubleChest = (DoubleChest) holder;
            containerLocation = doubleChest.getLocation();
            if (doubleChest.getLeftSide() instanceof BlockState) {
                BlockState leftSide = (BlockState) doubleChest.getLeftSide();
                containerType = leftSide.getType();
                if (containerLocation == null) {
                    containerLocation = leftSide.getLocation();
                }
            }
            else if (doubleChest.getRightSide() instanceof BlockState) {
                BlockState rightSide = (BlockState) doubleChest.getRightSide();
                containerType = rightSide.getType();
                if (containerLocation == null) {
                    containerLocation = rightSide.getLocation();
                }
            }
            else {
                containerType = Material.CHEST;
            }
        }

        if (containerLocation == null || containerLocation.getWorld() == null || containerType == null
                || !isChest(containerType) || isCopperChest(containerType)) {
            return;
        }

        Config config = Config.getConfig(containerLocation.getWorld());
        if (config == null || !config.CONTAINER_TRANSACTIONS) {
            return;
        }

        Location canonicalLocation = getCanonicalContainerLocation(containerLocation, inventory);
        if (canonicalLocation == null || canonicalLocation.getWorld() == null) {
            return;
        }

        ItemStack[] contents = inventory.getContents();
        if (contents == null || !hasSpaceForMaterial(contents, heldStack.getType())) {
            return;
        }

        long now = System.currentTimeMillis();
        cleanupOpenInteractions(now);

        UUID golemId = golem.getUniqueId();
        TransactionKey containerKey = TransactionKey.of(canonicalLocation);
        if (isRecentlyClosed(new GolemContainerKey(golemId, containerKey), now)) {
            return;
        }

        OpenInteraction existing = openInteractions.get(golemId);
        if (existing != null && existing.probing.get() && existing.containerKey.equals(containerKey)) {
            return;
        }

        ItemStack[] baseline = ItemUtils.getContainerState(contents);
        if (baseline == null) {
            return;
        }

        ContainerBounds bounds = ContainerBounds.resolve(canonicalLocation, inventory);
        OpenInteraction interaction = new OpenInteraction(containerKey, canonicalLocation.clone(), bounds, containerType, baseline, heldStack.getType(), heldStack.getAmount(), now, golem);
        OpenInteraction previous = openInteractions.put(golemId, interaction);
        if (previous != null) {
            unindexInteraction(golemId, previous);
        }
        openInteractionIndexByContainerKey.compute(containerKey, (key, entries) -> {
            Map<UUID, OpenInteraction> open = entries == null ? new ConcurrentHashMap<>() : entries;
            open.put(golemId, interaction);
            return open;
        });
    }

    private CopperGolem findOpeningGolem(Location location, Inventory inventory) {
        if (PaperAdapter.ADAPTER == null || inventory == null || !inventory.getViewers().isEmpty()) {
            return null;
        }

        ContainerBounds bounds = ContainerBounds.resolve(location, inventory);
        CopperGolem openingGolem = null;
        long now = System.currentTimeMillis();
        for (TransportTarget target : transportTargets.values()) {
            if (now - target.selectedAtMillis > OPEN_INTERACTION_TIMEOUT_MILLIS
                    || !bounds.containsKey(target.containerKey)) {
                continue;
            }
            CopperGolem nearby = getOwnedGolem(target.golem);
            if (nearby == null || !PaperAdapter.ADAPTER.isCopperGolemInteracting(nearby)) {
                continue;
            }
            Location golemLocation = nearby.getLocation();
            if (!bounds.isWithinRange(golemLocation)) {
                continue;
            }
            if (openingGolem != null) {
                return null;
            }
            openingGolem = nearby;
        }
        return openingGolem;
    }

    static Location getCanonicalContainerLocation(Location containerLocation, Inventory inventory) {
        if (PaperAdapter.ADAPTER == null || containerLocation == null || containerLocation.getWorld() == null || inventory == null) {
            return containerLocation;
        }

        InventoryHolder holder = PaperAdapter.ADAPTER.getHolder(inventory, false);
        if (!(holder instanceof DoubleChest)) {
            return containerLocation;
        }

        Location doubleChestLocation = ((DoubleChest) holder).getLocation();
        if (doubleChestLocation == null) {
            return containerLocation;
        }

        Location canonical = new Location(containerLocation.getWorld(), doubleChestLocation.getBlockX(), doubleChestLocation.getBlockY(), doubleChestLocation.getBlockZ());
        if (canonical.getWorld() == null) {
            return containerLocation;
        }

        return canonical;
    }

    private static boolean isChest(Material material) {
        return isCopperChest(material) || material == Material.CHEST || material == Material.TRAPPED_CHEST;
    }

    private static boolean isCompatibleContainerType(Material expected, Material actual) {
        if (expected == actual) {
            return true;
        }
        return isCopperChest(expected) && isCopperChest(actual);
    }

    private ResolvedCopperChestTarget resolveInRangeCopperChestTarget(UUID golemId, Location golemLocation, long now) {
        TransportTarget target = transportTargets.get(golemId);
        if (target == null || now - target.selectedAtMillis > OPEN_INTERACTION_TIMEOUT_MILLIS
                || !isGolemWithinCoarseRange(golemLocation, target.containerKey)) {
            return null;
        }

        World targetWorld = golemLocation.getWorld();
        if (targetWorld == null || !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(targetWorld, target.containerKey.x >> 4, target.containerKey.z >> 4)) {
            return null;
        }

        Block block = targetWorld.getBlockAt(target.containerKey.x, target.containerKey.y, target.containerKey.z);
        if (!isCopperChest(block.getType())) {
            return null;
        }

        BlockState blockState = PaperAdapter.ADAPTER.getBlockState(block, false);
        if (!(blockState instanceof InventoryHolder) || !isCopperChest(blockState.getType())) {
            return null;
        }

        Inventory inventory = ((InventoryHolder) blockState).getInventory();
        Location canonicalLocation = getCanonicalContainerLocation(blockState.getLocation(), inventory);
        if (canonicalLocation == null || canonicalLocation.getWorld() == null) {
            return null;
        }

        ContainerBounds bounds = ContainerBounds.resolve(canonicalLocation, inventory);
        if (!bounds.isWithinRange(golemLocation)) {
            return null;
        }

        return new ResolvedCopperChestTarget(target.containerKey, TransactionKey.of(canonicalLocation), canonicalLocation, blockState.getType());
    }

    private static boolean isGolemWithinCoarseRange(Location golemLocation, TransactionKey key) {
        if (golemLocation == null || golemLocation.getWorld() == null || key == null) {
            return false;
        }
        return Objects.equals(golemLocation.getWorld().getUID(), key.worldId)
                && Math.abs(golemLocation.getX() - key.x) <= 4
                && Math.abs(golemLocation.getY() - key.y) <= 2
                && Math.abs(golemLocation.getZ() - key.z) <= 4;
    }

    private boolean hasMatchingHeldItem(CopperGolem golem, OpenInteraction interaction) {
        HeldItemSnapshot heldNow = getHeldItemSnapshot(golem);
        return heldNow.material == interaction.heldMaterial && heldNow.amount == interaction.heldAmount;
    }

    private static CopperGolem getOwnedGolem(WeakReference<CopperGolem> reference) {
        CopperGolem golem = reference.get();
        return golem != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.isOwnedByCurrentRegion(golem) && golem.isValid() ? golem : null;
    }

    private static boolean isCopperChest(Material material) {
        return BukkitAdapter.ADAPTER != null && BukkitAdapter.ADAPTER.isCopperChest(material);
    }

    private void handleContainerOpen(CopperGolem golem, Location containerLocation, TransactionKey containerKey, Material containerType, InventoryHolder inventoryHolder, long nowMillis) {
        Inventory inventory = inventoryHolder.getInventory();
        if (inventory == null) {
            return;
        }

        HeldItemSnapshot held = getHeldItemSnapshot(golem);
        boolean isCopperChest = isCopperChest(containerType);
        if (isCopperChest) {
            if (held.material != null) {
                return;
            }
        }
        else {
            if (held.material == null) {
                return;
            }
        }

        UUID golemId = golem.getUniqueId();
        Material heldMaterial = isCopperChest ? null : held.material;
        int heldAmount = isCopperChest ? 0 : held.amount;
        OpenInteraction existing = openInteractions.get(golemId);
        if (existing != null && !existing.containerKey.equals(containerKey)) {
            if (openInteractions.remove(golemId, existing)) {
                unindexInteraction(golemId, existing);
            }
        }
        else if (existing != null
                && existing.containerKey.equals(containerKey)
                && !existing.probing.get()
                && existing.heldMaterial == heldMaterial
                && existing.heldAmount == heldAmount
                && nowMillis - existing.openedAtMillis <= SAME_TICK_OPEN_COALESCE_MILLIS) {
            return;
        }

        ItemStack[] contents = inventory.getContents();
        if (contents == null) {
            return;
        }

        if (isCopperChest) {
            if (isInventoryEmpty(contents)) {
                recentClosedInteractions.remove(new GolemContainerKey(golemId, containerKey));
                RecentEmptyCopperChestSkip previous = recentEmptyCopperChestSkips.put(golemId, new RecentEmptyCopperChestSkip(containerKey, nowMillis));
                if (previous != null) {
                    unindexEmptySkip(previous.containerKey, golemId);
                }
                indexEmptySkip(containerKey, golemId);
                return;
            }
        }
        else if (!hasSpaceForMaterial(contents, held.material)) {
            return;
        }

        ItemStack[] baseline = ItemUtils.getContainerState(contents);
        if (baseline == null) {
            return;
        }

        recentClosedInteractions.remove(new GolemContainerKey(golemId, containerKey));
        ContainerBounds bounds = ContainerBounds.resolve(containerLocation, inventory);
        OpenInteraction interaction = new OpenInteraction(containerKey, containerLocation.clone(), bounds, containerType, baseline, heldMaterial, heldAmount, nowMillis, golem);
        RecentEmptyCopperChestSkip removedSkip = recentEmptyCopperChestSkips.remove(golemId);
        if (removedSkip != null) {
            unindexEmptySkip(removedSkip.containerKey, golemId);
        }

        OpenInteraction previous = openInteractions.put(golemId, interaction);
        if (previous != null) {
            unindexInteraction(golemId, previous);
        }
        openInteractionIndexByContainerKey.compute(containerKey, (key, entries) -> {
            Map<UUID, OpenInteraction> open = entries == null ? new ConcurrentHashMap<>() : entries;
            open.put(golemId, interaction);
            return open;
        });
    }

    private void unindexInteraction(UUID golemId, OpenInteraction interaction) {
        openInteractionIndexByContainerKey.computeIfPresent(interaction.containerKey, (key, entries) -> {
            entries.remove(golemId, interaction);
            return entries.isEmpty() ? null : entries;
        });
    }

    private void handleContainerClose(CopperGolem golem, Location containerLocation, TransactionKey containerKey, Material containerType, long nowMillis) {
        UUID golemId = golem.getUniqueId();
        GolemContainerKey closedKey = new GolemContainerKey(golemId, containerKey);
        OpenInteraction interaction = openInteractions.get(golemId);
        if (interaction != null && !interaction.containerKey.equals(containerKey)) {
            if (openInteractions.remove(golemId, interaction)) {
                unindexInteraction(golemId, interaction);
            }
            interaction = null;
        }
        if (interaction == null) {
            if (isCopperChest(containerType)) {
                if (isRecentlyClosed(closedKey, nowMillis)) {
                    return;
                }
                RecentEmptyCopperChestSkip emptySkip = recentEmptyCopperChestSkips.get(golemId);
                if (emptySkip != null && emptySkip.containerKey.equals(containerKey) && nowMillis - emptySkip.skippedAtMillis <= EMPTY_COPPER_CHEST_SKIP_TTL_MILLIS) {
                    if (recentEmptyCopperChestSkips.remove(golemId, emptySkip)) {
                        unindexEmptySkip(emptySkip.containerKey, golemId);
                        recentClosedInteractions.put(closedKey, nowMillis);
                    }
                    return;
                }

                recentClosedInteractions.put(closedKey, nowMillis);
                scheduleUntrackedCopperChestCloseFinalize(new WeakReference<>(golem), containerLocation.clone(), containerType, 1);
            }
            return;
        }

        if (openInteractions.remove(golemId, interaction)) {
            unindexInteraction(golemId, interaction);
            recentClosedInteractions.put(closedKey, nowMillis);
            if (nowMillis - interaction.openedAtMillis <= OPEN_INTERACTION_TIMEOUT_MILLIS) {
                scheduleCloseFinalize(golemId, interaction, false, 1);
            }
        }
    }

    private boolean isRecentlyClosed(GolemContainerKey key, long nowMillis) {
        Long closedAt = recentClosedInteractions.get(key);
        return closedAt != null && nowMillis - closedAt <= RECENT_CLOSE_TTL_MILLIS;
    }

    private void handleContainerCloseWithoutEntity(TransactionKey containerKey, Material containerType, boolean clearEmptySkips, long nowMillis) {
        if (clearEmptySkips && isCopperChest(containerType)) {
            clearRecentEmptyCopperChestSkipsByKey(containerKey);
        }

        Map<UUID, OpenInteraction> candidates = openInteractionIndexByContainerKey.get(containerKey);
        if (candidates == null) {
            return;
        }
        candidates.forEach((golemId, interaction) -> {
            if (nowMillis - interaction.openedAtMillis > OPEN_INTERACTION_TIMEOUT_MILLIS) {
                if (openInteractions.remove(golemId, interaction)) {
                    unindexInteraction(golemId, interaction);
                }
            }
            else if (interaction.probing.compareAndSet(false, true)) {
                scheduleCloseFinalize(golemId, interaction, true, 1);
            }
        });
    }

    private void clearRecentEmptyCopperChestSkipsByKey(TransactionKey containerKey) {
        Set<UUID> golemIds = emptySkipGolemsByContainerKey.remove(containerKey);
        if (golemIds == null || golemIds.isEmpty()) {
            return;
        }

        for (UUID golemId : golemIds) {
            RecentEmptyCopperChestSkip skip = recentEmptyCopperChestSkips.get(golemId);
            if (skip != null && skip.containerKey.equals(containerKey)) {
                recentEmptyCopperChestSkips.remove(golemId, skip);
            }
        }
    }

    private void indexEmptySkip(TransactionKey containerKey, UUID golemId) {
        emptySkipGolemsByContainerKey.computeIfAbsent(containerKey, key -> ConcurrentHashMap.newKeySet()).add(golemId);
    }

    private void unindexEmptySkip(TransactionKey containerKey, UUID golemId) {
        if (containerKey == null || golemId == null) {
            return;
        }
        Set<UUID> golemIds = emptySkipGolemsByContainerKey.get(containerKey);
        if (golemIds == null) {
            return;
        }
        golemIds.remove(golemId);
        if (golemIds.isEmpty()) {
            emptySkipGolemsByContainerKey.remove(containerKey, golemIds);
        }
    }

    private void scheduleCloseFinalize(UUID golemId, OpenInteraction interaction, boolean probe, int attempt) {
        Scheduler.scheduleSyncDelayedTask(plugin, () -> finalizeContainerClose(golemId, interaction, probe, attempt), interaction.location, (int) CLOSE_FINALIZE_DELAY_TICKS);
    }

    private void scheduleUntrackedCopperChestCloseFinalize(WeakReference<CopperGolem> golem, Location containerLocation, Material containerType, int attempt) {
        Scheduler.scheduleSyncDelayedTask(plugin, () -> finalizeUntrackedCopperChestClose(golem, containerLocation, containerType, attempt), containerLocation, (int) CLOSE_FINALIZE_DELAY_TICKS);
    }

    private void finalizeContainerClose(UUID golemId, OpenInteraction interaction, boolean probe, int attempt) {
        if (probe && openInteractions.get(golemId) != interaction) {
            return;
        }

        CopperGolem golem = getOwnedGolem(interaction.golem);
        if (golem == null || PaperAdapter.ADAPTER == null) {
            evictFailedProbe(golemId, interaction, probe);
            return;
        }
        if (probe && !interaction.bounds.isWithinRange(golem.getLocation())) {
            evictFailedProbe(golemId, interaction, true);
            return;
        }

        Block block = interaction.location.getBlock();
        BlockState blockState = PaperAdapter.ADAPTER.getBlockState(block, false);
        if (!isCompatibleContainerType(interaction.containerType, blockState.getType()) || !(blockState instanceof InventoryHolder)) {
            evictFailedProbe(golemId, interaction, probe);
            return;
        }

        Inventory inventory = ((InventoryHolder) blockState).getInventory();
        if (inventory == null) {
            evictFailedProbe(golemId, interaction, probe);
            return;
        }

        ItemStack[] currentContents = inventory.getContents();
        if (currentContents == null) {
            evictFailedProbe(golemId, interaction, probe);
            return;
        }

        boolean changed = hasInventoryChanged(interaction.baselineState, currentContents);
        if (!changed || !isAttributableToGolem(golem, interaction, currentContents)) {
            if (attempt < CLOSE_FINALIZE_MAX_ATTEMPTS) {
                scheduleCloseFinalize(golemId, interaction, probe, attempt + 1);
            }
            else if (System.currentTimeMillis() - interaction.openedAtMillis > OPEN_INTERACTION_TIMEOUT_MILLIS
                    || (probe && !hasMatchingHeldItem(golem, interaction))) {
                evictFailedProbe(golemId, interaction, probe);
            }
            else {
                interaction.probing.set(false);
            }
            return;
        }

        if (!probe || openInteractions.remove(golemId, interaction)) {
            if (probe) {
                unindexInteraction(golemId, interaction);
                recentClosedInteractions.put(new GolemContainerKey(golemId, interaction.containerKey), System.currentTimeMillis());
            }
            InventoryChangeListener.queueContainerSnapshots(USERNAME, interaction.location, blockState.getType(), interaction.baselineState, currentContents);
            updateOtherBaselines(interaction, currentContents);
        }
    }

    private void evictFailedProbe(UUID golemId, OpenInteraction interaction, boolean probe) {
        interaction.probing.set(false);
        if (probe && openInteractions.remove(golemId, interaction)) {
            unindexInteraction(golemId, interaction);
        }
    }

    private void updateOtherBaselines(OpenInteraction completed, ItemStack[] contents) {
        Map<UUID, OpenInteraction> others = openInteractionIndexByContainerKey.get(completed.containerKey);
        if (others == null) {
            return;
        }
        ItemStack[] snapshot = ItemUtils.getContainerState(contents);
        for (OpenInteraction other : others.values()) {
            if (other == completed || hasInventoryChanged(completed.baselineState, other.baselineState)) {
                continue;
            }
            CopperGolem golem = getOwnedGolem(other.golem);
            if (golem != null) {
                HeldItemSnapshot held = getHeldItemSnapshot(golem);
                if (held.material == other.heldMaterial && held.amount == other.heldAmount) {
                    other.baselineState = snapshot;
                }
            }
        }
    }

    private void finalizeUntrackedCopperChestClose(WeakReference<CopperGolem> reference, Location containerLocation, Material containerType, int attempt) {
        CopperGolem golem = getOwnedGolem(reference);
        if (golem == null || PaperAdapter.ADAPTER == null || !isCopperChest(containerType)) {
            return;
        }

        ItemStack heldNowStack = getHeldItemStack(golem);
        if (isEmptyItem(heldNowStack) || heldNowStack == null || heldNowStack.getAmount() <= 0) {
            if (attempt < CLOSE_FALLBACK_MAX_ATTEMPTS) {
                scheduleUntrackedCopperChestCloseFinalize(reference, containerLocation, containerType, attempt + 1);
            }
            return;
        }

        int heldAmount = heldNowStack.getAmount();
        if (heldAmount > 16) {
            return;
        }

        BlockState blockState = PaperAdapter.ADAPTER.getBlockState(containerLocation.getBlock(), false);
        if (!(blockState instanceof InventoryHolder) || !isCopperChest(blockState.getType())) {
            return;
        }

        Inventory inventory = ((InventoryHolder) blockState).getInventory();
        if (inventory == null) {
            return;
        }

        ItemStack[] currentContents = inventory.getContents();
        if (currentContents == null) {
            return;
        }

        ItemStack[] baselineCandidate = reconstructCopperChestBaseline(currentContents, heldNowStack);
        if (baselineCandidate == null) {
            return;
        }

        InventoryChangeListener.queueContainerSnapshots(USERNAME, containerLocation, blockState.getType(), baselineCandidate, currentContents);
    }

    private boolean isAttributableToGolem(CopperGolem golem, OpenInteraction interaction, ItemStack[] currentContents) {
        boolean isCopperChest = isCopperChest(interaction.containerType);
        HeldItemSnapshot heldNow = getHeldItemSnapshot(golem);

        if (isCopperChest) {
            if (heldNow.material == null || heldNow.amount <= 0 || !otherSlotsUnchanged(interaction.baselineState, currentContents, heldNow.material)) {
                return false;
            }

            int baselineTotal = sumAllItems(interaction.baselineState);
            int currentTotal = sumAllItems(currentContents);
            int totalRemoved = baselineTotal - currentTotal;
            if (totalRemoved != heldNow.amount) {
                return false;
            }

            int removedSameMaterial = sumMaterialAmount(interaction.baselineState, heldNow.material) - sumMaterialAmount(currentContents, heldNow.material);
            return removedSameMaterial == heldNow.amount;
        }

        Material heldMaterial = interaction.heldMaterial;
        if (heldMaterial == null || interaction.heldAmount <= 0) {
            return false;
        }

        if (!otherSlotsUnchanged(interaction.baselineState, currentContents, heldMaterial)) {
            return false;
        }

        int baselineCount = sumMaterialAmount(interaction.baselineState, heldMaterial);
        int currentCount = sumMaterialAmount(currentContents, heldMaterial);
        int added = currentCount - baselineCount;
        if (added <= 0) {
            return false;
        }

        int heldAfter = (heldNow.material == heldMaterial ? heldNow.amount : 0);
        int removedFromGolem = interaction.heldAmount - heldAfter;
        return added == removedFromGolem;
    }

    private ItemStack getHeldItemStack(CopperGolem copperGolem) {
        if (copperGolem == null) {
            return null;
        }
        EntityEquipment equipment = copperGolem.getEquipment();
        if (equipment == null) {
            return null;
        }
        ItemStack mainHand = equipment.getItemInMainHand();
        if (isEmptyItem(mainHand)) {
            return null;
        }
        return mainHand.clone();
    }

    private ItemStack[] reconstructCopperChestBaseline(ItemStack[] currentContents, ItemStack heldNowStack) {
        if (currentContents == null || heldNowStack == null || isEmptyItem(heldNowStack) || heldNowStack.getAmount() <= 0) {
            return null;
        }

        ItemStack[] baseline = ItemUtils.getContainerState(currentContents);
        if (baseline == null) {
            return null;
        }

        int addAmount = heldNowStack.getAmount();
        int remaining = addAmount;
        int rawMaxStack = heldNowStack.getMaxStackSize();
        int maxStack = rawMaxStack > 0 ? rawMaxStack : Math.max(addAmount, 64);

        for (int i = 0; i < baseline.length && remaining > 0; i++) {
            ItemStack item = baseline[i];
            if (isEmptyItem(item)) {
                continue;
            }
            if (item.isSimilar(heldNowStack)) {
                int available = maxStack - item.getAmount();
                if (available <= 0) {
                    continue;
                }
                int toAdd = Math.min(remaining, available);
                item.setAmount(item.getAmount() + toAdd);
                remaining -= toAdd;
            }
        }

        for (int i = 0; i < baseline.length && remaining > 0; i++) {
            ItemStack item = baseline[i];
            if (isEmptyItem(item)) {
                int toAdd = Math.min(remaining, maxStack);
                ItemStack placed = heldNowStack.clone();
                placed.setAmount(toAdd);
                baseline[i] = placed;
                remaining -= toAdd;
            }
        }

        return remaining == 0 ? baseline : null;
    }

    private void cleanupOpenInteractions(long nowMillis) {
        long next = nextCleanupMillis.get();
        if (nowMillis < next || !nextCleanupMillis.compareAndSet(next, nowMillis + CLEANUP_INTERVAL_MILLIS)) {
            return;
        }
        transportTargets.values().removeIf(target -> nowMillis - target.selectedAtMillis > OPEN_INTERACTION_TIMEOUT_MILLIS || target.golem.get() == null);
        openInteractions.forEach((golemId, interaction) -> {
            if ((nowMillis - interaction.openedAtMillis > OPEN_INTERACTION_TIMEOUT_MILLIS || interaction.golem.get() == null)
                    && openInteractions.remove(golemId, interaction)) {
                unindexInteraction(golemId, interaction);
            }
        });
        recentEmptyCopperChestSkips.forEach((golemId, skip) -> {
            if (nowMillis - skip.skippedAtMillis > EMPTY_COPPER_CHEST_SKIP_TTL_MILLIS && recentEmptyCopperChestSkips.remove(golemId, skip)) {
                unindexEmptySkip(skip.containerKey, golemId);
            }
        });
        recentClosedInteractions.entrySet().removeIf(entry -> nowMillis - entry.getValue() > RECENT_CLOSE_TTL_MILLIS);
    }

    private boolean hasInventoryChanged(ItemStack[] previousState, ItemStack[] currentState) {
        if (previousState == null || currentState == null) {
            return true;
        }
        if (previousState.length != currentState.length) {
            return true;
        }

        for (int i = 0; i < previousState.length; i++) {
            ItemStack previousItem = previousState[i];
            ItemStack currentItem = currentState[i];

            if (previousItem == null && currentItem == null) {
                continue;
            }

            if (previousItem == null || currentItem == null) {
                return true;
            }

            if (!previousItem.equals(currentItem)) {
                return true;
            }
        }

        return false;
    }

    private boolean isInventoryEmpty(ItemStack[] state) {
        if (state == null) {
            return true;
        }

        for (ItemStack item : state) {
            if (!isEmptyItem(item)) {
                return false;
            }
        }

        return true;
    }

    private boolean isEmptyItem(ItemStack item) {
        return item == null || BlockUtils.isAir(item.getType()) || item.getAmount() <= 0;
    }

    private boolean otherSlotsUnchanged(ItemStack[] before, ItemStack[] after, Material material) {
        if (before.length != after.length) {
            return false;
        }
        for (int slot = 0; slot < before.length; slot++) {
            ItemStack oldItem = before[slot];
            ItemStack newItem = after[slot];
            if (Objects.equals(oldItem, newItem)) {
                continue;
            }
            if ((!isEmptyItem(oldItem) && oldItem.getType() != material) || (!isEmptyItem(newItem) && newItem.getType() != material)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasSpaceForMaterial(ItemStack[] state, Material material) {
        if (state == null || material == null) {
            return false;
        }

        for (ItemStack item : state) {
            if (isEmptyItem(item)) {
                return true;
            }
            if (item.getType() == material && item.getAmount() < item.getMaxStackSize()) {
                return true;
            }
        }

        return false;
    }

    private int sumMaterialAmount(ItemStack[] state, Material material) {
        if (state == null || material == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack item : state) {
            if (!isEmptyItem(item) && item.getType() == material) {
                total += item.getAmount();
            }
        }
        return total;
    }

    private int sumAllItems(ItemStack[] state) {
        if (state == null) {
            return 0;
        }
        int total = 0;
        for (ItemStack item : state) {
            if (!isEmptyItem(item)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    private HeldItemSnapshot getHeldItemSnapshot(CopperGolem copperGolem) {
        if (copperGolem == null) {
            return HeldItemSnapshot.EMPTY;
        }
        EntityEquipment equipment = copperGolem.getEquipment();
        if (equipment == null) {
            return HeldItemSnapshot.EMPTY;
        }
        ItemStack mainHand = equipment.getItemInMainHand();
        if (isEmptyItem(mainHand)) {
            return HeldItemSnapshot.EMPTY;
        }
        return new HeldItemSnapshot(mainHand.getType(), mainHand.getAmount());
    }

    private static final class OpenInteraction {

        private final TransactionKey containerKey;
        private final Location location;
        private final ContainerBounds bounds;
        private final Material containerType;
        private ItemStack[] baselineState;
        private final Material heldMaterial;
        private final int heldAmount;
        private final long openedAtMillis;
        private final WeakReference<CopperGolem> golem;
        private final AtomicBoolean probing = new AtomicBoolean();

        private OpenInteraction(TransactionKey containerKey, Location location, ContainerBounds bounds, Material containerType, ItemStack[] baselineState, Material heldMaterial, int heldAmount, long openedAtMillis, CopperGolem golem) {
            this.containerKey = containerKey;
            this.location = location;
            this.bounds = bounds;
            this.containerType = containerType;
            this.baselineState = baselineState;
            this.heldMaterial = heldMaterial;
            this.heldAmount = heldAmount;
            this.openedAtMillis = openedAtMillis;
            this.golem = new WeakReference<>(golem);
        }
    }

    private static final class ContainerBounds {

        private final UUID worldId;
        private final int minX;
        private final int maxX;
        private final int y;
        private final int minZ;
        private final int maxZ;

        private ContainerBounds(UUID worldId, int minX, int maxX, int y, int minZ, int maxZ) {
            this.worldId = worldId;
            this.minX = minX;
            this.maxX = maxX;
            this.y = y;
            this.minZ = minZ;
            this.maxZ = maxZ;
        }

        private static ContainerBounds resolve(Location fallbackLocation, Inventory inventory) {
            UUID worldId = fallbackLocation.getWorld().getUID();
            int minX = fallbackLocation.getBlockX();
            int maxX = minX;
            int y = fallbackLocation.getBlockY();
            int minZ = fallbackLocation.getBlockZ();
            int maxZ = minZ;

            if (PaperAdapter.ADAPTER != null && inventory != null) {
                InventoryHolder holder = PaperAdapter.ADAPTER.getHolder(inventory, false);
                if (holder instanceof DoubleChest) {
                    DoubleChest doubleChest = (DoubleChest) holder;
                    if (doubleChest.getLeftSide() instanceof BlockState) {
                        Location leftLoc = ((BlockState) doubleChest.getLeftSide()).getLocation();
                        if (leftLoc != null && leftLoc.getWorld() != null && worldId.equals(leftLoc.getWorld().getUID())) {
                            minX = Math.min(minX, leftLoc.getBlockX());
                            maxX = Math.max(maxX, leftLoc.getBlockX());
                            minZ = Math.min(minZ, leftLoc.getBlockZ());
                            maxZ = Math.max(maxZ, leftLoc.getBlockZ());
                        }
                    }
                    if (doubleChest.getRightSide() instanceof BlockState) {
                        Location rightLoc = ((BlockState) doubleChest.getRightSide()).getLocation();
                        if (rightLoc != null && rightLoc.getWorld() != null && worldId.equals(rightLoc.getWorld().getUID())) {
                            minX = Math.min(minX, rightLoc.getBlockX());
                            maxX = Math.max(maxX, rightLoc.getBlockX());
                            minZ = Math.min(minZ, rightLoc.getBlockZ());
                            maxZ = Math.max(maxZ, rightLoc.getBlockZ());
                        }
                    }
                    if (minX == maxX && minZ == maxZ) {
                        Location dcLoc = doubleChest.getLocation();
                        if (dcLoc != null) {
                            if (Math.abs(dcLoc.getX() - Math.floor(dcLoc.getX()) - 0.5) < 0.01) {
                                int baseX = (int) Math.floor(dcLoc.getX());
                                minX = Math.min(minX, baseX);
                                maxX = Math.max(maxX, baseX + 1);
                            }
                            if (Math.abs(dcLoc.getZ() - Math.floor(dcLoc.getZ()) - 0.5) < 0.01) {
                                int baseZ = (int) Math.floor(dcLoc.getZ());
                                minZ = Math.min(minZ, baseZ);
                                maxZ = Math.max(maxZ, baseZ + 1);
                            }
                        }
                    }
                }
            }

            return new ContainerBounds(worldId, minX, maxX, y, minZ, maxZ);
        }

        private boolean containsKey(TransactionKey key) {
            return key != null
                    && worldId.equals(key.worldId)
                    && key.y == y
                    && key.x >= minX && key.x <= maxX
                    && key.z >= minZ && key.z <= maxZ;
        }

        private boolean isWithinRange(Location golemLocation) {
            if (golemLocation == null || golemLocation.getWorld() == null) {
                return false;
            }
            return Objects.equals(golemLocation.getWorld().getUID(), worldId)
                    && golemLocation.getX() >= minX - 3.0 && golemLocation.getX() <= maxX + 3.0
                    && Math.abs(golemLocation.getY() - y) <= 2.0
                    && golemLocation.getZ() >= minZ - 3.0 && golemLocation.getZ() <= maxZ + 3.0;
        }
    }

    private static final class ResolvedCopperChestTarget {

        private final TransactionKey rawKey;
        private final TransactionKey canonicalKey;
        private final Location canonicalLocation;
        private final Material blockType;

        private ResolvedCopperChestTarget(TransactionKey rawKey, TransactionKey canonicalKey, Location canonicalLocation, Material blockType) {
            this.rawKey = rawKey;
            this.canonicalKey = canonicalKey;
            this.canonicalLocation = canonicalLocation;
            this.blockType = blockType;
        }
    }

    private static final class RecentEmptyCopperChestSkip {

        private final TransactionKey containerKey;
        private final long skippedAtMillis;

        private RecentEmptyCopperChestSkip(TransactionKey containerKey, long skippedAtMillis) {
            this.containerKey = containerKey;
            this.skippedAtMillis = skippedAtMillis;
        }
    }

    private static final class HeldItemSnapshot {

        private static final HeldItemSnapshot EMPTY = new HeldItemSnapshot(null, 0);

        private final Material material;
        private final int amount;

        private HeldItemSnapshot(Material material, int amount) {
            this.material = material;
            this.amount = amount;
        }
    }

    private static final class TransactionKey {

        private final UUID worldId;
        private final int x;
        private final int y;
        private final int z;

        private TransactionKey(UUID worldId, int x, int y, int z) {
            this.worldId = worldId;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private static TransactionKey of(Location location) {
            if (location == null || location.getWorld() == null) {
                throw new IllegalArgumentException("Location must have world");
            }
            return new TransactionKey(location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TransactionKey)) {
                return false;
            }
            TransactionKey other = (TransactionKey) obj;
            return worldId.equals(other.worldId) && x == other.x && y == other.y && z == other.z;
        }

        @Override
        public int hashCode() {
            return Objects.hash(worldId, x, y, z);
        }

    }

    private static final class GolemContainerKey {

        private final UUID golemId;
        private final TransactionKey containerKey;

        private GolemContainerKey(UUID golemId, TransactionKey containerKey) {
            this.golemId = golemId;
            this.containerKey = containerKey;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof GolemContainerKey)) {
                return false;
            }
            GolemContainerKey other = (GolemContainerKey) obj;
            return golemId.equals(other.golemId) && containerKey.equals(other.containerKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(golemId, containerKey);
        }
    }

    private static final class TransportTarget {
        private final TransactionKey containerKey;
        private final WeakReference<CopperGolem> golem;
        private final long selectedAtMillis;

        private TransportTarget(TransactionKey containerKey, WeakReference<CopperGolem> golem, long selectedAtMillis) {
            this.containerKey = containerKey;
            this.golem = golem;
            this.selectedAtMillis = selectedAtMillis;
        }
    }
}
