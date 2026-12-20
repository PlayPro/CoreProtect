package net.coreprotect.database.rollback;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Powerable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.rollback.RollbackBlockHandler.BlockReplayResult;
import net.coreprotect.database.rollback.RollbackUtil.ContainerReplayResult;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.model.PendingBlockChange;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.rollback.RollbackRowSnapshot;
import net.coreprotect.model.rollback.RollbackUpdateTargets;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.model.item.InventorySources;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.slimefun.LegacyMachineRollback;
import net.coreprotect.slimefun.MachineBreakSnapshot;
import net.coreprotect.slimefun.MachineDropReceipt;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.Teleport;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.entity.EntityUtil;
import net.coreprotect.utility.entity.HangingUtil;

public class RollbackProcessor extends Queue {

    private static void normalizeRollbackBlockData(BlockData blockData) {
        if (blockData instanceof Powerable && blockData.getMaterial() == Material.NOTE_BLOCK) {
            ((Powerable) blockData).setPowered(false);
        }
    }

    private static String machineLocationKey(Object[] row) {
        return row[3] + "," + row[4] + "," + row[5];
    }

    private static boolean isEntityPlacementMaterial(Material material) {
        return BukkitAdapter.ADAPTER.isItemFrame(material) || material == Material.PAINTING
                || material == Material.ARMOR_STAND || material == Material.END_CRYSTAL;
    }

    /**
     * Process data for a specific chunk
     * 
     * @param finalChunkX
     *            The chunk X coordinate
     * @param finalChunkZ
     *            The chunk Z coordinate
     * @param chunkKey
     *            The chunk lookup key
     * @param blockList
     *            The list of block data to process
     * @param itemList
     *            The list of item data to process
     * @param rollbackType
     *            The rollback type (0=rollback, 1=restore)
     * @param preview
     *            Whether this is a preview (0=no, 1=yes-non-destructive, 2=yes-destructive)
     * @param finalUserString
     *            The username performing the rollback
     * @param finalUser
     *            The user performing the rollback
     * @param bukkitRollbackWorld
     *            The world to process
     * @param blockDataCache
     *            The rollback-scoped BlockData parse cache
     * @param inventoryContext
     *            If not null, player inventory changes are scheduled on each player's entity scheduler as mutations of this rollback context (Folia)
     * @param counters
     *            Counts world changes applied by this chunk
     * @return True if successful, false if there was an error
     */
    public static boolean processChunk(int finalChunkX, int finalChunkZ, long chunkKey, ArrayList<Object[]> blockList, ArrayList<Object[]> itemList, int rollbackType, int preview, String finalUserString, Player finalUser, World bukkitRollbackWorld, boolean inventoryRollback, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context inventoryContext, RollbackCounters counters) {
        return processChunk(finalChunkX, finalChunkZ, chunkKey, blockList, itemList, rollbackType, preview, finalUserString, finalUser, bukkitRollbackWorld, inventoryRollback, blockDataCache, inventoryContext, counters, null, null);
    }

    static boolean processChunk(int finalChunkX, int finalChunkZ, long chunkKey, ArrayList<Object[]> blockList, ArrayList<Object[]> itemList, int rollbackType, int preview, String finalUserString, Player finalUser, World bukkitRollbackWorld, boolean inventoryRollback, RollbackBlockDataCache blockDataCache, EntitySpawnRollbackHandler.Context inventoryContext, RollbackCounters counters, RollbackRowSnapshot.Builder snapshotBuilder, RollbackDiagnostics diagnostics) {
        ChunkBlockChanges chunkChanges = new ChunkBlockChanges();
        try {
            if (preview > 0 && finalUser == null) {
                return true;
            }

            boolean clearInventories = Config.getGlobal().ROLLBACK_ITEMS;
            ArrayList<Object[]> data = blockList != null ? blockList : new ArrayList<>();
            ArrayList<Object[]> itemData = itemList != null ? itemList : new ArrayList<>();
            loadChunk(bukkitRollbackWorld, finalChunkX, finalChunkZ, inventoryRollback);

            if (!data.isEmpty() && (Integer) data.get(0)[8] == LookupActions.SIGN) {
                if (preview == 0) {
                    RollbackSignHandler.processChunk(bukkitRollbackWorld, data, rollbackType, finalUserString, counters, snapshotBuilder);
                }
                data.clear();
            }

            // Machine records must not be mixed with vanilla block/container
            // replay at the same coordinates. In particular a later buffered
            // vanilla block write must not overwrite a restored machine.
            Set<String> machineLocations = new HashSet<>();
            Map<String, Integer> blockRowsPerLocation = new HashMap<>();
            boolean machineFailed = false;
            if (preview == 0) {
                for (Object[] row : data) {
                    String key = machineLocationKey(row);
                    blockRowsPerLocation.merge(key, 1, Integer::sum);
                    List<Object> capturedMeta = row[12] instanceof byte[] ? RollbackUtil.deserializeMetadata((byte[]) row[12]) : null;
                    if (MachineBreakSnapshot.isMachineRow(row, capturedMeta)) {
                        machineLocations.add(key);
                    }
                    else if (row[12] instanceof byte[] && capturedMeta == null) {
                        // A corrupt record could have contained a machine
                        // marker. Do not replay it or another row at this
                        // location as an ordinary block.
                        machineLocations.add(key);
                        Bukkit.getLogger().warning("CoreProtect refused rollback at " + bukkitRollbackWorld.getName() + ":" + key
                                + ": block metadata could not be decoded.");
                    }
                }
                if (!inventoryRollback && !machineLocations.isEmpty()) {
                    // These are vanilla container transactions, not BlockMenu
                    // history. Applying them to a Slimefun backing block is unsafe.
                    int previousSize = itemData.size();
                    itemData.removeIf(row -> machineLocations.contains(machineLocationKey(row)));
                    if (itemData.size() != previousSize) {
                        Bukkit.getLogger().warning("CoreProtect skipped vanilla container records at captured Slimefun machine locations; BlockMenu transactions are not supported.");
                    }
                }
            }

            // Process blocks
            for (Object[] row : data) {
                int rowX = (Integer) row[3];
                int rowY = (Integer) row[4];
                int rowZ = (Integer) row[5];
                int rowTypeRaw = (Integer) row[6];
                int rowData = (Integer) row[7];
                int rowAction = (Integer) row[8];
                int rowRolledBack = MaterialUtils.rolledBack((Integer) row[9], false);
                int rowWorldId = (Integer) row[10];
                byte[] rowMeta = (byte[]) row[12];
                byte[] rowBlockData = (byte[]) row[13];
                String blockDataString = BlockUtils.byteDataToString(rowBlockData, rowTypeRaw);
                Material rowType = MaterialUtils.getType(rowTypeRaw);

                List<Object> meta = null;
                if (rowMeta != null) {
                    meta = RollbackUtil.deserializeMetadata(rowMeta);
                }
                String machineKey = preview == 0 ? machineLocationKey(row) : null;
                if (preview == 0 && machineLocations.contains(machineKey)) {
                    long machineEntries = meta == null ? 0 : meta.stream().filter(MachineBreakSnapshot::isMetadataEntry).count();
                    Object machineMeta = machineEntries == 1 ? meta.stream().filter(MachineBreakSnapshot::isMetadataEntry).findFirst().orElse(null) : null;
                    if (blockRowsPerLocation.get(machineKey) != 1 || machineMeta == null) {
                        machineFailed = true;
                        if (machineEntries > 0) {
                            Bukkit.getLogger().warning("CoreProtect skipped Slimefun machine at " + bukkitRollbackWorld.getName() + ":" + machineKey
                                    + ": multiple block records or invalid snapshots; narrow the rollback time.");
                        }
                        continue;
                    }
                    if (rollbackType != 0 || rowAction != LookupActions.BLOCK_BREAK || rowRolledBack != 0) {
                        machineFailed = true;
                        Bukkit.getLogger().warning("CoreProtect skipped Slimefun machine at " + bukkitRollbackWorld.getName() + ":" + machineKey
                                + ": only rollback of a captured player break is supported.");
                        continue;
                    }
                    if (ConfigHandler.isFolia || Consumer.isPersistenceHalted() || !clearInventories) {
                        machineFailed = true;
                        Bukkit.getLogger().warning("CoreProtect skipped Slimefun machine at " + bukkitRollbackWorld.getName() + ":" + machineKey
                                + ": Folia, halted persistence or disabled rollback-items is not supported.");
                        continue;
                    }
                    try {
                        Block block = bukkitRollbackWorld.getBlockAt(rowX, rowY, rowZ);
                        BlockData machineBlockData = blockDataCache.getParsedBlockData(blockDataString);
                        if (machineBlockData == null) {
                            machineBlockData = blockDataCache.getDefaultBlockData(rowTypeRaw);
                        }
                        if (rowType == null || machineBlockData == null || machineBlockData.getMaterial() != rowType) {
                            throw new IllegalStateException("recorded block type and block data do not match");
                        }
                        MachineDropReceipt receipt = MachineDropReceipt.prepare(machineMeta, bukkitRollbackWorld);
                        LegacyMachineRollback.restore(Bukkit.getPluginManager().getPlugin("Slimefun"), block, machineBlockData, machineMeta, receipt);
                        Queue.queueRollbackUpdate(finalUserString, null, List.<Object[]>of(row), Process.ROLLBACK_UPDATE, rollbackType);
                        counters.addBlocks(1);
                        if (snapshotBuilder != null) {
                            snapshotBuilder.recordRows(RollbackUpdateTargets.BLOCK, List.<Object[]>of(row));
                        }
                    }
                    catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                        machineFailed = true;
                        Throwable cause = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null ? e.getCause() : e;
                        Bukkit.getLogger().warning("CoreProtect could not restore Slimefun machine at " + bukkitRollbackWorld.getName() + ":" + machineKey
                                + ": " + cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage())
                                + ". Inspect the location before retrying; a partial restore may remain.");
                    }
                    continue;
                }

                BlockData blockData = blockDataCache.getParsedBlockData(blockDataString);
                BlockData rawBlockData = null;
                if (blockData != null) {
                    rawBlockData = blockData.clone();
                }
                if (rawBlockData == null) {
                    rawBlockData = blockDataCache.getDefaultBlockData(rowTypeRaw);
                }
                if (rowType == Material.NOTE_BLOCK) {
                    normalizeRollbackBlockData(blockData);
                    normalizeRollbackBlockData(rawBlockData);
                }

                String rowUser = ConfigHandler.playerIdCacheReversed.getOrDefault((Integer) row[2], "");
                int oldTypeRaw = rowTypeRaw;
                Material oldTypeMaterial = MaterialUtils.getType(oldTypeRaw);

                if (rowAction == 1 && rollbackType == 0) { // block placement
                    rowType = Material.AIR;
                    blockData = null;
                    rowTypeRaw = 0;
                }
                else if (rowAction == 0 && rollbackType == 1) { // block removal
                    rowType = Material.AIR;
                    blockData = null;
                    rowTypeRaw = 0;
                }
                else if (rowAction == 4 && rollbackType == 0) { // entity placement
                    rowType = null;
                    rowTypeRaw = 0;
                }
                else if (rowAction == 3 && rollbackType == 1) { // entity removal
                    rowType = null;
                    rowTypeRaw = 0;
                }
                if (preview > 0) {
                    if (rowAction == LookupActions.ENTITY_KILL) {
                        counters.addEntities(1);
                    }
                    else if (rowAction != LookupActions.ENTITY_SPAWN && !isEntityPlacementMaterial(oldTypeMaterial) && !isEntityPlacementMaterial(rowType)) {
                        Block block = bukkitRollbackWorld.getBlockAt(rowX, rowY, rowZ);
                        if (preview == 2) {
                            BlockUtils.prepareTypeAndData(chunkChanges, block, block.getType(), block.getBlockData(), true);
                        }
                        else {
                            BlockUtils.prepareTypeAndData(chunkChanges, block, rowType, blockData, true);
                        }
                        counters.addBlocks(1);
                    }
                }
                else if (rowAction == LookupActions.ENTITY_KILL && rollbackType == 0 && inventoryContext != null) {
                    if (rowRolledBack == 0) {
                        restoreLegacyKill(inventoryContext, bukkitRollbackWorld, row);
                    }
                }
                else if (rowAction == LookupActions.ENTITY_KILL) {
                    AtomicBoolean removalStarted = new AtomicBoolean();
                    int entities = RollbackEntityHandler.processEntity(bukkitRollbackWorld, oldTypeRaw, rowTypeRaw, rowData, rowAction, rowRolledBack, rowX, rowY, rowZ, rowWorldId, rowUser,
                            inventoryContext == null ? null : () -> beginDeferredMutation(inventoryContext, removalStarted),
                            inventoryContext == null ? null : removal -> publishDeferredChange(inventoryContext, removalStarted, removal, row, rollbackType, false, true));
                    counters.addEntities(entities);
                    if (entities > 0) {
                        chunkChanges.recordReplay(null, row, BlockReplayResult.APPLIED, true);
                    }
                }
                else {
                    Block block = bukkitRollbackWorld.getBlockAt(rowX, rowY, rowZ);

                    boolean changeBlock = true;
                    boolean countBlock = true;
                    Material changeType = block.getType();
                    BlockData changeBlockData = block.getBlockData();
                    PendingBlockChange pendingChange = chunkChanges.get(block);
                    BlockData pendingChangeData = pendingChange != null ? pendingChange.blockData() : null;
                    Material pendingChangeType = changeType;

                    if (pendingChangeData != null) {
                        pendingChangeType = pendingChangeData.getMaterial();
                    }
                    else {
                        pendingChangeData = changeBlockData;
                    }

                    if (rowRolledBack == 1 && rollbackType == 0) { // rollback
                        countBlock = false;
                    }

                    if (rowType == pendingChangeType && !isEntityPlacementMaterial(oldTypeMaterial)) {
                        // block is already changed!
                        BlockData checkData = rowType == Material.AIR ? blockData : rawBlockData;
                        if (checkData != null) {
                            if (checkData.getAsString().equals(pendingChangeData.getAsString()) || checkData instanceof org.bukkit.block.data.MultipleFacing || checkData instanceof org.bukkit.block.data.type.Stairs || checkData instanceof org.bukkit.block.data.type.RedstoneWire) {
                                if (rowType != Material.CHEST && rowType != Material.TRAPPED_CHEST && !BukkitAdapter.ADAPTER.isCopperChest(rowType)) { // always update double chests
                                    changeBlock = false;
                                }
                            }
                        }
                        else if (rowType == Material.AIR) {
                            changeBlock = false;
                        }

                        countBlock = false;
                    }
                    else if ((pendingChangeType != Material.AIR) && (pendingChangeType != Material.CAVE_AIR)) {
                        countBlock = true;
                    }

                    if ((pendingChangeType == Material.WATER) && (rowType != Material.AIR) && (rowType != Material.CAVE_AIR) && blockData != null) {
                        if (blockData instanceof org.bukkit.block.data.Waterlogged) {
                            if (Material.WATER.createBlockData().equals(pendingChangeData)) {
                                org.bukkit.block.data.Waterlogged waterlogged = (org.bukkit.block.data.Waterlogged) blockData;
                                waterlogged.setWaterlogged(true);
                            }
                        }
                    }

                    BlockReplayResult result = RollbackBlockHandler.processBlockChange(bukkitRollbackWorld, block, row, rollbackType, clearInventories, chunkChanges, countBlock, oldTypeMaterial, pendingChangeType, pendingChangeData, counters, rawBlockData, changeType, changeBlock, changeBlockData, meta != null ? new ArrayList<>(meta) : null, blockData, rowUser, rowType, rowX, rowY, rowZ, rowTypeRaw, rowData, rowAction, rowWorldId, blockDataString, inventoryContext);
                    boolean markApplied = result.applied() && oldTypeMaterial != null && rowType != null && rowRolledBack == rollbackType;
                    chunkChanges.recordReplay(block, row, result, markApplied);
                }
            }
            data.clear();

            RollbackBlockHandler.applyBlockChanges(chunkChanges, preview, finalUser, chunkChanges::confirmPendingWrite);
            chunkChanges.publishAppliedRows(finalUserString, rollbackType, counters, snapshotBuilder);
            if (preview > 0) {
                return true;
            }

            if (inventoryRollback) {
                processInventoryRows(itemData, rollbackType, finalUserString, inventoryContext, counters, snapshotBuilder, diagnostics);
            }
            else {
                counters.addItems(replayContainerRows(bukkitRollbackWorld, null, itemData, rollbackType, finalUserString,
                        () -> inventoryContext != null && inventoryContext.isCancelled(), snapshotBuilder));
            }
            itemData.clear();

            if (!inventoryRollback) {
                for (Entity entity : bukkitRollbackWorld.getChunkAt(finalChunkX, finalChunkZ).getEntities()) {
                    if (!(entity instanceof Player)) {
                        continue;
                    }
                    Player player = (Player) entity;
                    if (PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(player)) {
                        continue;
                    }
                    Scheduler.runTask(CoreProtect.getInstance(), () -> {
                        Location currentLocation = player.getLocation();
                        if (bukkitRollbackWorld.equals(currentLocation.getWorld())
                                && (currentLocation.getBlockX() >> 4) == finalChunkX
                                && (currentLocation.getBlockZ() >> 4) == finalChunkZ) {
                            Teleport.performSafeTeleport(player, currentLocation, false);
                        }
                    }, player);
                }
            }

            return !machineFailed;
        }
        catch (Exception e) {
            try {
                chunkChanges.publishAppliedRows(finalUserString, rollbackType, counters, snapshotBuilder);
            }
            catch (Exception publicationFailure) {
                e.addSuppressed(publicationFailure);
            }
            if (diagnostics != null) {
                diagnostics.report("Chunk rollback processing failed", bukkitRollbackWorld, finalChunkX << 4, 0, finalChunkZ << 4, e);
            }
            else {
                ErrorReporter.report(e);
            }
            return false;
        }
    }

    private static final class ChunkBlockChanges extends LinkedHashMap<Block, PendingBlockChange> {
        private static final long serialVersionUID = 1L;

        private final Map<Block, PendingWrite> pendingWrites = new HashMap<>();
        private final List<PendingWrite> supersededWrites = new ArrayList<>();
        private final List<ReplayedBlockRow> rows = new ArrayList<>();

        @Override
        public PendingBlockChange remove(Object block) {
            PendingWrite superseded = pendingWrites.remove(block);
            if (superseded != null) {
                supersededWrites.add(superseded);
            }
            return super.remove(block);
        }

        private void recordReplay(Block block, Object[] row, BlockReplayResult result, boolean publishMarker) {
            if (result.applied()) {
                supersededWrites.forEach(write -> write.applied = true);
            }
            supersededWrites.clear();
            if (result.counted() || publishMarker) {
                PendingWrite write = containsKey(block) ? pendingWrites.computeIfAbsent(block, key -> new PendingWrite()) : null;
                rows.add(new ReplayedBlockRow(row, write, result.counted(), publishMarker));
            }
        }

        private void confirmPendingWrite(Block block) {
            PendingWrite write = pendingWrites.remove(block);
            if (write != null) {
                write.applied = true;
            }
        }

        private void publishAppliedRows(String actor, int rollbackType, RollbackCounters counters, RollbackRowSnapshot.Builder snapshotBuilder) {
            if (rows.isEmpty()) {
                return;
            }
            List<Object[]> applied = new ArrayList<>();
            for (ReplayedBlockRow replay : rows) {
                if (replay.write != null && !replay.write.applied) {
                    continue;
                }
                if (replay.counted) {
                    counters.addBlocks(1);
                }
                if (replay.publishMarker) {
                    applied.add(replay.row);
                }
            }
            rows.clear();
            if (!applied.isEmpty()) {
                Queue.queueRollbackUpdate(actor, null, applied, Process.ROLLBACK_UPDATE, rollbackType);
                if (snapshotBuilder != null) {
                    snapshotBuilder.recordRows(RollbackUpdateTargets.BLOCK, applied);
                }
            }
        }
    }

    private static final class PendingWrite {
        private boolean applied;
    }

    private static final class ReplayedBlockRow {
        private final Object[] row;
        private final PendingWrite write;
        private final boolean counted;
        private final boolean publishMarker;

        private ReplayedBlockRow(Object[] row, PendingWrite write, boolean counted, boolean publishMarker) {
            this.row = row;
            this.write = write;
            this.counted = counted;
            this.publishMarker = publishMarker;
        }
    }

    static void restoreLegacyKill(EntitySpawnRollbackHandler.Context context, World world, Object[] row) {
        int storedTypeId = (Integer) row[6];
        int dataId = (Integer) row[7];
        List<Object> data = context.getLegacyKillData(dataId);
        EntityType type = EntitySpawnTracking.resolveKillType(storedTypeId, data);
        if (type == null || type == EntityType.UNKNOWN || context.isCancelled()) {
            return;
        }

        Location location = new Location(world, (Integer) row[3], (Integer) row[4], (Integer) row[5]);
        AtomicBoolean started = new AtomicBoolean();
        CompletableFuture<Boolean> restored = EntityUtil.restoreLegacyEntity(location, type, data, storedTypeId, () -> beginDeferredMutation(context, started))
                .thenApply(entity -> entity != null);
        publishDeferredChange(context, started, restored, row, 0, false, true);
    }

    static boolean beginDeferredMutation(EntitySpawnRollbackHandler.Context context, AtomicBoolean started) {
        if (!context.beginMutation()) {
            return false;
        }
        started.set(true);
        return true;
    }

    static void publishDeferredChange(EntitySpawnRollbackHandler.Context context, AtomicBoolean started, CompletableFuture<Boolean> change,
            Object[] row, int rollbackType, boolean countBlock, boolean countEntity) {
        CompletableFuture<Boolean> publication = change.handle((applied, error) -> {
            try {
                if (error != null) {
                    context.reportFailure("Deferred rollback change did not finish", null, error);
                    return false;
                }
                if (applied) {
                    Queue.queueRollbackUpdate(context.actor(), null, List.<Object[]>of(row), Process.ROLLBACK_UPDATE, rollbackType);
                    context.recordSnapshotRow(RollbackUpdateTargets.BLOCK, row);
                    if (countBlock) {
                        context.addBlockCount();
                    }
                    if (countEntity) {
                        context.addEntityCount();
                    }
                }
                return true;
            }
            finally {
                if (started.get()) {
                    context.endMutation();
                }
            }
        });
        context.addPending(publication);
    }

    public static int replayContainerRows(World world, Block inspectedBlock, List<Object[]> rows, int rollbackType, String actor, BooleanSupplier cancelled) {
        return replayContainerRows(world, inspectedBlock, rows, rollbackType, actor, cancelled, null);
    }

    public static int replayContainerRows(World world, Block inspectedBlock, List<Object[]> rows, int rollbackType, String actor, BooleanSupplier cancelled, RollbackRowSnapshot.Builder snapshotBuilder) {
        if (rows == null || rows.isEmpty() || (cancelled != null && cancelled.getAsBoolean())) {
            return 0;
        }

        Map<ContainerTargetKey, TargetBucket> targets = new LinkedHashMap<>();
        for (Object[] row : rows) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                return 0;
            }
            int rowAction = (Integer) row[8];
            int rowAmount = (Integer) row[11];
            Material material = MaterialUtils.getType((Integer) row[6]);
            if (material == null || rowAmount <= 0 || rowAction < ItemTransactionActions.REMOVE || rowAction > ItemTransactionActions.ADD || MaterialUtils.rolledBack((Integer) row[9], false) != rollbackType) {
                continue;
            }

            byte[] rawMeta = (byte[]) row[12];
            RollbackUtil.ContainerItem decoded = RollbackUtil.decodeContainerItem(new ItemStack(material, 1), rawMeta);
            if ((decoded.armorStand() && (decoded.slot() < 0 || decoded.slot() > 5))
                    || (!decoded.faceData().isEmpty() && HangingUtil.parseFrameFace(decoded.faceData()) == null)) {
                continue;
            }

            boolean useInspectedBlock = inspectedBlock != null;
            int x = useInspectedBlock ? 0 : (Integer) row[3];
            int y = useInspectedBlock ? 0 : (Integer) row[4];
            int z = useInspectedBlock ? 0 : (Integer) row[5];
            ContainerTargetKey targetKey = new ContainerTargetKey(useInspectedBlock, x, y, z, decoded.armorStand(), decoded.faceData());
            TargetBucket bucket = targets.computeIfAbsent(targetKey, key -> new TargetBucket(key, decoded));

            int itemSlot = decoded.armorStand() ? decoded.slot() : 0;
            ContainerItemKey itemKey = new ContainerItemKey(material, itemSlot, rawMeta, decoded.stack());
            ItemDeltaAccumulator accumulator = bucket.items.get(itemKey);
            if (accumulator == null) {
                accumulator = new ItemDeltaAccumulator(material, rawMeta);
                bucket.items.put(itemKey, accumulator);
            }
            long delta = rowAction == rollbackType ? (long) rowAmount : -(long) rowAmount;
            accumulator.netDelta += delta;
            accumulator.rows.add(row);
        }

        if (targets.isEmpty()) {
            return 0;
        }

        List<Object[]> applied = new ArrayList<>();
        int modified = 0;
        try {
            boolean aborted = false;
            for (TargetBucket bucket : targets.values()) {
                if (aborted || (cancelled != null && cancelled.getAsBoolean())) {
                    break;
                }

                List<ItemDeltaAccumulator> removals = new ArrayList<>();
                List<ItemDeltaAccumulator> additions = new ArrayList<>();
                List<Object[]> netZeroRows = new ArrayList<>();
                for (ItemDeltaAccumulator accumulator : bucket.items.values()) {
                    if (accumulator.netDelta < 0L) {
                        removals.add(accumulator);
                    }
                    else if (accumulator.netDelta > 0L) {
                        additions.add(accumulator);
                    }
                    else {
                        netZeroRows.addAll(accumulator.rows);
                    }
                }
                if (removals.isEmpty() && additions.isEmpty()) {
                    continue;
                }

                Block block = inspectedBlock != null ? inspectedBlock : world.getBlockAt(bucket.key.x, bucket.key.y, bucket.key.z);
                RollbackUtil.ContainerTarget target = RollbackUtil.resolveContainer(block, bucket.sampleItem);
                if (target == null) {
                    continue;
                }
                if (target.container() instanceof Inventory) {
                    InventoryChangeListener.flushPendingContainer((Inventory) target.container(), block.getLocation());
                }

                boolean anyApplied = false;
                for (ItemDeltaAccumulator removal : removals) {
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        aborted = true;
                        break;
                    }
                    long absDelta = -removal.netDelta;
                    if (absDelta > Integer.MAX_VALUE) {
                        continue;
                    }
                    RollbackUtil.ContainerItem applyItem = RollbackUtil.decodeContainerItem(new ItemStack(removal.material, (int) absDelta), removal.sampleMeta);
                    ContainerReplayResult result = RollbackUtil.replayContainerItems(target.type(), target.container(), applyItem.slot(), applyItem.stack(), ItemTransactionActions.REMOVE);
                    if (result.applied()) {
                        anyApplied = true;
                        applied.addAll(removal.rows);
                        modified += result.modifiedAmount();
                    }
                }

                for (ItemDeltaAccumulator addition : additions) {
                    if (aborted || (cancelled != null && cancelled.getAsBoolean())) {
                        aborted = true;
                        break;
                    }
                    long absDelta = addition.netDelta;
                    if (absDelta > Integer.MAX_VALUE) {
                        continue;
                    }
                    RollbackUtil.ContainerItem applyItem = RollbackUtil.decodeContainerItem(new ItemStack(addition.material, (int) absDelta), addition.sampleMeta);
                    ContainerReplayResult result = RollbackUtil.replayContainerItems(target.type(), target.container(), applyItem.slot(), applyItem.stack(), ItemTransactionActions.ADD);
                    if (result.applied()) {
                        anyApplied = true;
                        applied.addAll(addition.rows);
                        modified += result.modifiedAmount();
                    }
                }

                if (anyApplied && !netZeroRows.isEmpty()) {
                    applied.addAll(netZeroRows);
                }
            }
        }
        finally {
            if (!applied.isEmpty()) {
                Queue.queueRollbackUpdate(actor, null, applied, Process.CONTAINER_ROLLBACK_UPDATE, rollbackType);
                if (snapshotBuilder != null) {
                    snapshotBuilder.recordRows(RollbackUpdateTargets.CONTAINER, applied);
                }
            }
        }
        return modified;
    }

    private static final class ContainerTargetKey {
        private final boolean useInspectedBlock;
        private final int x;
        private final int y;
        private final int z;
        private final boolean armorStand;
        private final String faceData;

        private ContainerTargetKey(boolean useInspectedBlock, int x, int y, int z, boolean armorStand, String faceData) {
            this.useInspectedBlock = useInspectedBlock;
            this.x = x;
            this.y = y;
            this.z = z;
            this.armorStand = armorStand;
            this.faceData = faceData == null ? "" : faceData;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ContainerTargetKey)) {
                return false;
            }
            ContainerTargetKey other = (ContainerTargetKey) obj;
            return useInspectedBlock == other.useInspectedBlock && x == other.x && y == other.y && z == other.z
                    && armorStand == other.armorStand && faceData.equals(other.faceData);
        }

        @Override
        public int hashCode() {
            return Objects.hash(useInspectedBlock, x, y, z, armorStand, faceData);
        }
    }

    private static final class TargetBucket {
        private final ContainerTargetKey key;
        private final RollbackUtil.ContainerItem sampleItem;
        private final Map<ContainerItemKey, ItemDeltaAccumulator> items = new LinkedHashMap<>();

        private TargetBucket(ContainerTargetKey key, RollbackUtil.ContainerItem sampleItem) {
            this.key = key;
            this.sampleItem = sampleItem;
        }
    }

    private static final class ContainerItemKey {
        private static final byte[] EMPTY_META = new byte[0];

        private final Material material;
        private final int slot;
        private final byte[] normalizedMeta;
        private final ItemStack sampleStack;

        private ContainerItemKey(Material material, int slot, byte[] rawMeta, ItemStack sampleStack) {
            this.material = material;
            this.slot = slot;
            this.normalizedMeta = rawMeta == null || rawMeta.length == 0 ? EMPTY_META : rawMeta;
            this.sampleStack = sampleStack;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ContainerItemKey)) {
                return false;
            }
            ContainerItemKey other = (ContainerItemKey) obj;
            if (material != other.material || slot != other.slot) {
                return false;
            }
            if (Arrays.equals(normalizedMeta, other.normalizedMeta)) {
                return true;
            }
            return sampleStack != null && other.sampleStack != null && sampleStack.isSimilar(other.sampleStack);
        }

        @Override
        public int hashCode() {
            return Objects.hash(material, slot);
        }
    }

    private static final class ItemDeltaAccumulator {
        private final Material material;
        private final byte[] sampleMeta;
        private final List<Object[]> rows = new ArrayList<>();
        private long netDelta;

        private ItemDeltaAccumulator(Material material, byte[] sampleMeta) {
            this.material = material;
            this.sampleMeta = sampleMeta;
        }
    }

    private static void processInventoryRows(List<Object[]> rows, int rollbackType, String actor, EntitySpawnRollbackHandler.Context context, RollbackCounters counters, RollbackRowSnapshot.Builder snapshotBuilder, RollbackDiagnostics diagnostics) {
        Map<Player, List<InventoryRow>> inventoryRows = new LinkedHashMap<>();
        for (Object[] row : rows) {
            if (MaterialUtils.rolledBack((Integer) row[9], true) != rollbackType || (Integer) row[11] <= 0) {
                continue;
            }
            Material type = MaterialUtils.getType((Integer) row[6]);
            Material inventoryItem = type == null ? null : ItemUtils.inventoryItemFilter(type, (Integer) row[14] == InventorySources.BLOCK);
            String rowUser = ConfigHandler.playerIdCacheReversed.get((Integer) row[2]);
            if (inventoryItem == null || rowUser == null) {
                continue;
            }

            String uuid = ConfigHandler.uuidCache.get(rowUser.toLowerCase(Locale.ROOT));
            Player player = uuid == null || uuid.isEmpty() ? null : Bukkit.getServer().getPlayer(UUID.fromString(uuid));
            if (player != null) {
                inventoryRows.computeIfAbsent(player, key -> new ArrayList<>()).add(new InventoryRow(row, inventoryItem));
            }
        }

        for (Entry<Player, List<InventoryRow>> playerRows : inventoryRows.entrySet()) {
            Player player = playerRows.getKey();
            if (ConfigHandler.isFolia && context != null) {
                scheduleInventoryRows(context, actor, player, playerRows.getValue(), rollbackType);
            }
            else {
                counters.addItems(applyInventoryRows(actor, player, playerRows.getValue(), rollbackType, context, snapshotBuilder));
            }
        }
    }

    private static int applyInventoryRows(String actor, Player player, List<InventoryRow> rows, int rollbackType, EntitySpawnRollbackHandler.Context context, RollbackRowSnapshot.Builder snapshotBuilder) {
        if (!player.isOnline()) {
            return 0;
        }

        List<Integer> sortSlots = new ArrayList<>();
        List<Object[]> applied = new ArrayList<>();
        int items = 0;
        try {
            for (InventoryRow inventoryRow : rows) {
                if (context != null && context.isCancelled()) {
                    break;
                }
                ContainerReplayResult result = applyInventoryRow(player, inventoryRow.row, inventoryRow.item, rollbackType);
                if (result != null && result.applied()) {
                    int modifiedArmor = result.modifiedArmorSlot();
                    if (modifiedArmor > -1 && !sortSlots.contains(modifiedArmor)) {
                        sortSlots.add(modifiedArmor);
                    }
                    applied.add(inventoryRow.row);
                    items += result.modifiedAmount();
                }
            }
            if (!sortSlots.isEmpty()) {
                RollbackItemHandler.sortContainerItems(player.getInventory(), sortSlots);
            }
        }
        finally {
            publishInventoryRows(actor, applied, rollbackType, snapshotBuilder);
        }
        return items;
    }

    private static ContainerReplayResult applyInventoryRow(Player player, Object[] row, Material inventoryItem, int rollbackType) {
        int rowAction = (Integer) row[8];
        int inventoryAction = ItemTransactionActions.getInventoryActionId(rowAction);
        int action = rollbackType == 0 ? (inventoryAction ^ 1) : inventoryAction;
        ItemStack itemstack = new ItemStack(inventoryItem, (Integer) row[11]);
        RollbackUtil.ContainerItem item = RollbackUtil.decodeContainerItem(itemstack, (byte[]) row[12]);
        PlayerInventory inventory = player.getInventory();
        if (rowAction != ItemTransactionActions.REMOVE_ENDER && rowAction != ItemTransactionActions.ADD_ENDER) {
            return RollbackUtil.replayContainerItems(null, inventory, item.slot(), item.stack(), action);
        }

        Inventory ender = player.getEnderChest();
        Inventory source = action == ItemTransactionActions.ADD ? ender : inventory;
        Inventory destination = action == ItemTransactionActions.ADD ? inventory : ender;
        ItemStack[] sourceContents = ItemUtils.getContainerState(source instanceof PlayerInventory ? source.getContents() : source.getStorageContents());
        ContainerReplayResult removed = RollbackUtil.replayContainerItems(null, source, item.slot(), item.stack(), ItemTransactionActions.REMOVE);
        if (!removed.applied() || removed.modifiedAmount() == 0) {
            return null;
        }

        ContainerReplayResult added = null;
        try {
            added = RollbackUtil.replayContainerItems(null, destination, item.slot(), item.stack(), ItemTransactionActions.ADD);
            return added;
        }
        finally {
            if (added == null || !added.applied()) {
                if (source instanceof PlayerInventory) {
                    source.setContents(sourceContents);
                }
                else {
                    source.setStorageContents(sourceContents);
                }
            }
        }
    }

    private static void publishInventoryRows(String actor, List<Object[]> rows, int rollbackType, RollbackRowSnapshot.Builder snapshotBuilder) {
        Map<Integer, List<Object[]>> updates = new LinkedHashMap<>();
        for (Object[] row : rows) {
            updates.computeIfAbsent((Integer) row[14], key -> new ArrayList<>()).add(row);
        }
        for (Entry<Integer, List<Object[]>> update : updates.entrySet()) {
            int target = update.getKey();
            if (target == InventorySources.ENTITY_CONTAINER) {
                Queue.queueEntityContainerRollbackUpdate(actor, (Location) null, update.getValue(), rollbackType, true);
                if (snapshotBuilder != null) {
                    snapshotBuilder.recordRows(RollbackUpdateTargets.ENTITY_CONTAINER, update.getValue());
                }
                continue;
            }
            int process;
            int snapshotTarget;
            if (target == RollbackUpdateTargets.INVENTORY_ITEM) {
                process = Process.INVENTORY_ROLLBACK_UPDATE;
                snapshotTarget = RollbackUpdateTargets.INVENTORY_ITEM;
            }
            else if (target == RollbackUpdateTargets.CONTAINER) {
                process = Process.INVENTORY_CONTAINER_ROLLBACK_UPDATE;
                snapshotTarget = RollbackUpdateTargets.INVENTORY_CONTAINER;
            }
            else {
                process = Process.BLOCK_INVENTORY_ROLLBACK_UPDATE;
                snapshotTarget = RollbackUpdateTargets.BLOCK_INVENTORY;
            }
            Queue.queueRollbackUpdate(actor, null, update.getValue(), process, rollbackType);
            if (snapshotBuilder != null) {
                snapshotBuilder.recordRows(snapshotTarget, update.getValue());
            }
        }
    }

    private static void scheduleInventoryRows(EntitySpawnRollbackHandler.Context context, String actor, Player player, List<InventoryRow> rows, int rollbackType) {
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        Runnable task = () -> {
            // Nothing is changed once the rollback is cancelled, and cleanup waits for a started mutation to finish
            if (!context.beginMutation()) {
                completion.complete(false);
                return;
            }

            boolean succeeded = false;
            try {
                context.addItemCount(applyInventoryRows(actor, player, rows, rollbackType, context, context.snapshotBuilder()));
                succeeded = true;
            }
            catch (Exception e) {
                context.cancel();
                context.reportFailure("Deferred player inventory rollback failed", null, e);
            }
            finally {
                context.endMutation();
                completion.complete(succeeded);
            }
        };

        // A player who logged out is skipped, like an offline player on the inline path
        Runnable retired = () -> completion.complete(true);
        if (!PaperAdapter.ADAPTER.executeEntityTask(CoreProtect.getInstance(), player, task, retired)) {
            retired.run();
        }
        context.addPending(completion);
    }

    private static void loadChunk(World world, int chunkX, int chunkZ, boolean inventoryRollback) {
        if (inventoryRollback || world == null) {
            return;
        }

        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            world.getChunkAt(chunkX, chunkZ);
        }
    }

    private static final class InventoryRow {
        private final Object[] row;
        private final Material item;

        private InventoryRow(Object[] row, Material item) {
            this.row = row;
            this.item = item;
        }
    }

}
