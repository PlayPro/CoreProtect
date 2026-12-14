package net.coreprotect.listener.block;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.FaceAttachable;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.Rail;
import org.bukkit.block.data.Rail.Shape;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Bell;
import org.bukkit.block.data.type.Lantern;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.Database;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.model.SignState;
import net.coreprotect.model.action.SignActions;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.slimefun.MachineBreakSnapshot;
import net.coreprotect.slimefun.MachineDropTracker;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.ItemUtils;

public final class BlockBreakListener extends Queue implements Listener {

    @EventHandler(priority = EventPriority.LOWEST)
    public void captureSlimefunMachine(BlockBreakEvent event) {
        MachineBreakSnapshot snapshot = null;
        try {
            Block block = event.getBlock();
            // A different plugin may uncancel the event before Slimefun's
            // HIGHEST handler, so inspect it even if it starts cancelled.
            if (!net.coreprotect.config.ConfigHandler.isFolia && Config.getConfig(block.getWorld()).BLOCK_BREAK) {
                org.bukkit.plugin.Plugin slimefun = event.getPlayer().getServer().getPluginManager().getPlugin("Slimefun");
                if (slimefun != null && slimefun.isEnabled()) {
                    snapshot = MachineBreakSnapshot.capture(slimefun, block);
                }
            }
        }
        catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            // Even if identification failed, do not later treat this break as a
            // safely restorable vanilla block when Slimefun capture failed.
            snapshot = MachineBreakSnapshot.unavailable(null);
            event.getPlayer().getServer().getLogger().warning("CoreProtect could not capture Slimefun machine before break: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        finally {
            MachineDropTracker.begin(event, snapshot);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void trackSlimefunDrop(ItemSpawnEvent event) {
        MachineDropTracker.spawned(event.getEntity());
    }

    static boolean isAttached(Block block, Block scanBlock, int scanMin) {
        return isAttached(block, scanBlock, scanBlock.getBlockData(), scanMin, null, false);
    }

    static boolean isAttached(Block block, Block scanBlock, int scanMin, Set<Block> recordedBlocks, boolean confirmMultiface) {
        return isAttached(block, scanBlock, scanBlock.getBlockData(), scanMin, recordedBlocks, confirmMultiface);
    }

    static boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin) {
        return isAttached(block, scanBlock, blockData, scanMin, null, false);
    }

    static boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin, Set<Block> recordedBlocks, boolean confirmMultiface) {
        if (blockData instanceof Bell) {
            Bell bell = (Bell) blockData;
            switch (bell.getAttachment()) {
                case SINGLE_WALL:
                    return scanMin < BlockUtil.TOP && scanBlock.getRelative(bell.getFacing()).getLocation().equals(block.getLocation());
                case FLOOR:
                    return scanMin == BlockUtil.TOP;
                case CEILING:
                    return scanMin == BlockUtil.BOTTOM;
                default:
                    return false;
            }
        }
        if (blockData instanceof Rail && scanMin < BlockUtil.TOP) {
            Shape shape = ((Rail) blockData).getShape();
            return (scanMin == 1 && shape == Shape.ASCENDING_WEST)
                    || (scanMin == 2 && shape == Shape.ASCENDING_EAST)
                    || (scanMin == 3 && shape == Shape.ASCENDING_NORTH)
                    || (scanMin == 4 && shape == Shape.ASCENDING_SOUTH);
        }
        if (blockData instanceof Directional && !(blockData instanceof Bisected || blockData instanceof FaceAttachable) && scanMin < BlockUtil.TOP) {
            Directional directional = (Directional) blockData;
            BlockFace blockFace = directional.getFacing();
            if (blockData instanceof Bed) {
                if (block.getType() != scanBlock.getType()) {
                    return false;
                }
                blockFace = ((Bed) blockData).getPart() == Bed.Part.FOOT ? blockFace.getOppositeFace() : blockFace;
            }
            return scanBlock.getRelative(blockFace.getOppositeFace()).getLocation().equals(block.getLocation());
        }
        else if (blockData instanceof MultipleFacing) {
            MultipleFacing multipleFacing = (MultipleFacing) blockData;
            Set<BlockFace> faces = multipleFacing.getFaces();
            if (confirmMultiface && BlockGroup.MULTIFACE.contains(scanBlock.getType())) {
                if (faces.isEmpty()) {
                    return false;
                }
                for (BlockFace blockFace : faces) {
                    Block attachedTo = scanBlock.getRelative(blockFace);
                    if (!attachedTo.getLocation().equals(block.getLocation())
                            && (recordedBlocks == null || !recordedBlocks.contains(attachedTo))) {
                        return false;
                    }
                }
                return true;
            }
            for (BlockFace blockFace : faces) {
                boolean adjacent = scanBlock.getRelative(blockFace).getLocation().equals(block.getLocation());
                if (adjacent) {
                    return true;
                }
            }

            return false;
        }
        else if (blockData instanceof Lantern) {
            boolean scan = false;
            switch (scanMin) {
                case BlockUtil.TOP:
                    scan = !((Lantern) blockData).isHanging();
                    break;
                case BlockUtil.BOTTOM:
                    scan = ((Lantern) blockData).isHanging();
                    break;
                default:
                    break;
            }

            return scan;
        }
        else if (!BukkitAdapter.ADAPTER.isAttached(block, scanBlock, blockData, scanMin)
                || !PaperAdapter.ADAPTER.isAttached(block, scanBlock, blockData, scanMin)) {
            return false;
        }

        return true;
    }

    private static boolean isPiston(Material type) {
        return type == Material.PISTON || type == Material.STICKY_PISTON;
    }

    protected static void processBlockBreak(Player player, String user, Block block, boolean logBreak, int skipScan) {
        processBlockBreak(player, user, block, logBreak, skipScan, null);
    }

    static void processBlockBreak(Player player, String user, Block block, boolean logBreak, int skipScan, Set<Block> recordedBlocks) {
        processBlockBreak(player, user, block, logBreak, skipScan, recordedBlocks, null);
    }

    private static void processBlockBreak(Player player, String user, Block block, boolean logBreak, int skipScan, Set<Block> recordedBlocks, MachineBreakSnapshot snapshot) {
        CoreProtect plugin = CoreProtect.getInstance();
        List<PendingAdjacentBreak> pendingAdjacent = plugin != null ? new ArrayList<>() : null;
        processBlockBreak(player, user, block, logBreak, skipScan, recordedBlocks, pendingAdjacent, true, snapshot);
        if (pendingAdjacent != null && !pendingAdjacent.isEmpty()) {
            scheduleAdjacentBreakVerification(plugin, pendingAdjacent);
        }
    }

    static void processBlockBreak(Player player, String user, Block block, boolean logBreak, int skipScan, Set<Block> recordedBlocks, List<PendingAdjacentBreak> pendingAdjacent, boolean isRoot) {
        processBlockBreak(player, user, block, logBreak, skipScan, recordedBlocks, pendingAdjacent, isRoot, null);
    }

    private static void processBlockBreak(Player player, String user, Block block, boolean logBreak, int skipScan, Set<Block> recordedBlocks, List<PendingAdjacentBreak> pendingAdjacent, boolean isRoot, MachineBreakSnapshot snapshot) {
        Material type = block.getType();
        World world = block.getWorld();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();

        Location[] locationMap = new Location[6];
        locationMap[0] = new Location(world, x + 1, y, z);
        locationMap[1] = new Location(world, x - 1, y, z);
        locationMap[2] = new Location(world, x, y, z + 1);
        locationMap[3] = new Location(world, x, y, z - 1);
        locationMap[4] = new Location(world, x, y + 1, z);
        locationMap[5] = new Location(world, x, y - 1, z);

        int scanMin = 1;
        int scanMax = 8;
        if (!Config.getConfig(world).NATURAL_BREAK) {
            scanMin = 7;
        }
        if (!logBreak) { // log base block breakage
            scanMax = 7;
        }
        while (scanMin < scanMax) {
            Block blockLog = block;
            boolean log = true;

            if (scanMin == skipScan) {
                scanMin++;
                continue;
            }

            if (scanMin < 7) {
                Location scanLocation = locationMap[scanMin - 1];
                Block scanBlock = world.getBlockAt(scanLocation);
                if (recordedBlocks != null && recordedBlocks.contains(scanBlock)) {
                    scanMin++;
                    continue;
                }
                Material scanType = scanBlock.getType();
                if (scanType == Material.SCAFFOLDING) {
                    if (scanMin == BlockUtil.TOP || (type == Material.SCAFFOLDING && scanMin < BlockUtil.TOP)) {
                        BlockFadeListener.trackScaffoldingBreak(user, world, scanLocation.getBlockX(), scanLocation.getBlockY(), scanLocation.getBlockZ());
                    }
                    scanMin++;
                    continue;
                }
                if (scanMin == BlockUtil.TOP && (scanType.hasGravity() || BukkitAdapter.ADAPTER.isSuspiciousBlock(scanType)) && Config.getConfig(world).BLOCK_MOVEMENT) {
                    seedGravityFallAttribution(user, world, x, z, y + 1, scanType);
                }
                if (BlockGroup.TRACK_ANY.contains(scanType)) {
                    log = scanType == Material.PISTON_HEAD ? isPiston(type) : isAttached(block, scanBlock, scanMin, recordedBlocks, true);
                }
                else if (scanMin < BlockUtil.TOP) {
                    log = BlockGroup.TRACK_SIDE.contains(scanType) && isAttached(block, scanBlock, scanMin, recordedBlocks, true);
                }
                else if (BlockUtil.verticalBreakScan(player, user, block, scanBlock, scanType, scanMin, recordedBlocks, pendingAdjacent)) {
                    log = false;
                }
                else {
                    Set<Material> tracked = scanMin == BlockUtil.TOP ? BlockGroup.TRACK_TOP : BlockGroup.TRACK_BOTTOM;
                    log = (tracked.contains(scanType) || BlockGroup.TRACK_TOP_BOTTOM.contains(scanType)) && isAttached(block, scanBlock, scanMin, recordedBlocks, true);
                }
                if (!log && type == Material.PISTON_HEAD && isPiston(scanType)) {
                    log = true;
                }
                if (log) {
                    blockLog = scanBlock;
                    if (recordedBlocks != null) {
                        recordedBlocks.add(blockLog);
                    }
                }
            }

            if (!log) {
                scanMin++;
                continue;
            }

            Material blockType = blockLog.getType();
            BlockState blockState = blockLog.getState();
            SignState signState = null;
            if (blockState instanceof Sign && Config.getConfig(world).SIGN_TEXT) {
                try {
                    signState = SignState.capture((Sign) blockState);
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }

            boolean iceBreak = false;
            if (player != null && BlockUtils.iceBreakCheck(blockState, user, blockType)) {
                ItemStack handItem = player.getInventory().getItemInMainHand();
                if (!(player.getGameMode().equals(GameMode.CREATIVE)) && !(handItem != null && handItem.containsEnchantment(Enchantment.SILK_TOUCH))) {
                    iceBreak = true;
                }
            }

            BlockData blockDataB1 = blockState.getBlockData();
            boolean waterlogged = blockDataB1 instanceof Waterlogged && ((Waterlogged) blockDataB1).isWaterlogged();
            String blockDataString = blockDataB1.getAsString();

            if (pendingAdjacent != null && (!isRoot || scanMin < 7)) {
                ItemStack[] containerContents = BlockGroup.CONTAINERS.contains(blockType) ? ItemUtils.getContainerContents(blockType, blockLog, blockLog.getLocation()) : null;
                pendingAdjacent.add(new PendingAdjacentBreak(user, blockLog, blockState, blockType, blockDataString, type, scanMin, signState, containerContents, iceBreak, waterlogged));
            }
            else {
                if (signState != null) {
                    Queue.queueSignText(user, blockState.getLocation(), SignActions.BREAK, signState, true, 5);
                }
                Database.containerBreakCheck(user, blockType, blockLog, null, blockLog.getLocation());
                if (isRoot && scanMin == 7 && snapshot != null) {
                    Queue.queueBlockBreakWithMachineSnapshot(user, blockState, blockType, blockDataString, type, 0, scanMin, snapshot);
                }
                else {
                    Queue.queueBlockBreak(user, blockState, blockType, blockDataString, type, 0, scanMin);
                }
                if (iceBreak) {
                    Queue.queueBlockPlaceValidate(user, blockState, blockLog, null, Material.WATER, -1, 0, null, 0);
                }
                if (waterlogged) {
                    Queue.queueBlockPlace(user, blockState, blockType, null, Material.WATER, -1, 0, null);
                }
            }

            scanMin++;
        }
    }

    private static void scheduleAdjacentBreakVerification(CoreProtect plugin, List<PendingAdjacentBreak> pendingAdjacent) {
        Map<Long, List<PendingAdjacentBreak>> byChunk = new LinkedHashMap<>();
        for (PendingAdjacentBreak candidate : pendingAdjacent) {
            long chunkKey = ((long) (candidate.block.getX() >> 4) << 32) | (candidate.block.getZ() >> 4 & 0xFFFFFFFFL);
            byChunk.computeIfAbsent(chunkKey, unused -> new ArrayList<>()).add(candidate);
        }
        for (List<PendingAdjacentBreak> group : byChunk.values()) {
            Location regionLocation = group.get(0).block.getLocation();
            Scheduler.runTask(plugin, () -> {
                for (PendingAdjacentBreak candidate : group) {
                    try {
                        if (!Objects.equals(candidate.block.getType(), candidate.type)) {
                            logConfirmedBreak(candidate);
                        }
                    }
                    catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            }, regionLocation);
        }
    }

    private static void logConfirmedBreak(PendingAdjacentBreak candidate) {
        if (candidate.signState != null) {
            Queue.queueSignText(candidate.user, candidate.blockState.getLocation(), SignActions.BREAK, candidate.signState, true, 5);
        }
        if (candidate.containerContents != null) {
            Database.containerBreakCheck(candidate.user, candidate.type, candidate.block, candidate.containerContents, candidate.block.getLocation());
        }
        Queue.queueBlockBreak(candidate.user, candidate.blockState, candidate.type, candidate.blockData, candidate.breakType, 0, candidate.scanMin);
        if (candidate.iceBreak) {
            Queue.queueBlockPlaceValidate(candidate.user, candidate.blockState, candidate.block, null, Material.WATER, -1, 0, null, 0);
        }
        if (candidate.waterlogged) {
            Queue.queueBlockPlace(candidate.user, candidate.blockState, candidate.type, null, Material.WATER, -1, 0, null);
        }
    }

    static final class PendingAdjacentBreak {
        final String user;
        final Block block;
        final BlockState blockState;
        final Material type;
        final String blockData;
        final Material breakType;
        final int scanMin;
        final SignState signState;
        final ItemStack[] containerContents;
        final boolean iceBreak;
        final boolean waterlogged;

        PendingAdjacentBreak(String user, Block block, BlockState blockState, Material type, String blockData, Material breakType, int scanMin,
                SignState signState, ItemStack[] containerContents, boolean iceBreak, boolean waterlogged) {
            this.user = user;
            this.block = block;
            this.blockState = blockState;
            this.type = type;
            this.blockData = blockData;
            this.breakType = breakType;
            this.scanMin = scanMin;
            this.signState = signState;
            this.containerContents = containerContents;
            this.iceBreak = iceBreak;
            this.waterlogged = waterlogged;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onBlockBreak(BlockBreakEvent event) {
        MachineBreakSnapshot snapshot = MachineDropTracker.finish(event);
        if (!event.isCancelled()) {
            String user = event.getPlayer().getName();
            Block block = event.getBlock();
            processBlockBreak(event.getPlayer(), user, block, Config.getConfig(block.getWorld()).BLOCK_BREAK, BlockUtil.NONE, null, snapshot);
        }
    }

    private static void seedGravityFallAttribution(String user, World world, int x, int z, int startY, Material startType) {
        int worldMax = world.getMaxHeight();
        Material currentType = startType;
        int scanY = startY;
        while (scanY < worldMax) {
            CacheHandler.recordBlockSource(world, x, scanY, z, user, currentType);
            scanY++;
            if (scanY >= worldMax) {
                break;
            }
            currentType = world.getBlockAt(x, scanY, z).getType();
            if (!currentType.hasGravity() && !BukkitAdapter.ADAPTER.isSuspiciousBlock(currentType)) {
                break;
            }
        }
    }

}
