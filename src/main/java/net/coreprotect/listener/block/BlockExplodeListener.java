package net.coreprotect.listener.block;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.Bisected.Half;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;

import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.Database;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.model.SignState;
import net.coreprotect.model.action.SignActions;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.BlockUtils;

public final class BlockExplodeListener extends Queue implements Listener {

    // (dx, dy, dz) in BlockBreakListener's scan order.
    private static final int[] SCAN_OFFSETS = { 1, 0, 0, -1, 0, 0, 0, 0, 1, 0, 0, -1, 0, 1, 0, 0, -1, 0 };
    private static final long RESPAWN_ANCHOR_INTERACTION_TTL_MILLIS = 2_000L;
    private static final ConcurrentHashMap<String, RespawnAnchorInteraction> RESPAWN_ANCHOR_INTERACTIONS = new ConcurrentHashMap<>();

    public static void recordRespawnAnchorInteraction(Block block, String user) {
        if (block == null || block.getWorld() == null || user == null || user.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (RESPAWN_ANCHOR_INTERACTIONS.size() >= 64) {
            clearExpiredRespawnAnchorInteractions(now);
        }
        RESPAWN_ANCHOR_INTERACTIONS.put(anchorKey(block), new RespawnAnchorInteraction(user, block.getState(), now));
    }

    public static void clearExpiredRespawnAnchorInteractions(long now) {
        RESPAWN_ANCHOR_INTERACTIONS.values().removeIf(interaction -> now - interaction.timestamp > RESPAWN_ANCHOR_INTERACTION_TTL_MILLIS);
    }

    public static void clearRespawnAnchorInteractions() {
        RESPAWN_ANCHOR_INTERACTIONS.clear();
    }

    private static RespawnAnchorInteraction consumeRespawnAnchorInteraction(Block block) {
        if (block == null || block.getWorld() == null) {
            return null;
        }
        RespawnAnchorInteraction interaction = RESPAWN_ANCHOR_INTERACTIONS.remove(anchorKey(block));
        if (interaction == null) {
            return null;
        }
        long age = System.currentTimeMillis() - interaction.timestamp;
        return age >= 0L && age <= RESPAWN_ANCHOR_INTERACTION_TTL_MILLIS ? interaction : null;
    }

    private static String anchorKey(Block block) {
        return block.getWorld().getName() + ":" + block.getX() + ":" + block.getY() + ":" + block.getZ();
    }

    private static boolean containsBlock(List<Block> blockList, Block target) {
        if (blockList == null || target == null) {
            return false;
        }
        int x = target.getX();
        int y = target.getY();
        int z = target.getZ();
        for (Block block : blockList) {
            if (block != null && block.getX() == x && block.getY() == y && block.getZ() == z) {
                return true;
            }
        }
        return false;
    }

    private static final class RespawnAnchorInteraction {
        private final String user;
        private final BlockState blockState;
        private final long timestamp;

        private RespawnAnchorInteraction(String user, BlockState blockState, long timestamp) {
            this.user = user;
            this.blockState = blockState;
            this.timestamp = timestamp;
        }
    }

    // Packs block coordinates into one long, so the scan keys its map without a Location per block
    private static long positionKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL);
    }

    public static void processBlockExplode(String user, World world, List<Block> blockList) {
        HashMap<Long, Block> blockMap = new HashMap<>();

        for (Block block : blockList) {
            blockMap.put(positionKey(block.getX(), block.getY(), block.getZ()), block);
        }

        if (Config.getConfig(world).NATURAL_BREAK) {
            int worldMaxHeight = world.getMaxHeight();
            int worldMinHeight = BukkitAdapter.ADAPTER.getMinHeight(world);
            for (Block block : new ArrayList<>(blockMap.values())) {
                int x = block.getX();
                int y = block.getY();
                int z = block.getZ();

                for (int offset = 0; offset < SCAN_OFFSETS.length; offset += 3) {
                    int scan = offset / 3 + 1;
                    int scanY = y + SCAN_OFFSETS[offset + 1];
                    if (scanY < worldMinHeight || scanY >= worldMaxHeight) {
                        continue;
                    }

                    int scanX = x + SCAN_OFFSETS[offset];
                    int scanZ = z + SCAN_OFFSETS[offset + 2];
                    long key = positionKey(scanX, scanY, scanZ);
                    if (blockMap.containsKey(key)) {
                        continue;
                    }

                    Block scanBlock = world.getBlockAt(scanX, scanY, scanZ);
                    Material scanType = scanBlock.getType();
                    if (scanType == Material.SCAFFOLDING) {
                        if (scan == BlockUtil.TOP || (scan < BlockUtil.TOP && block.getType() == Material.SCAFFOLDING)) {
                            BlockFadeListener.trackScaffoldingBreak(user, world, scanX, scanY, scanZ);
                        }
                        continue;
                    }
                    if (!tracksAttachment(scanType, scan) && !followsColumn(block.getType(), scanType, scan)) {
                        continue;
                    }

                    BlockData blockData = scanBlock.getBlockData();
                    if (scanType == Material.PISTON_HEAD && block.getType() != Material.PISTON && block.getType() != Material.STICKY_PISTON) {
                        continue;
                    }
                    if (!BlockBreakListener.isAttached(block, scanBlock, blockData, scan) || !allFacesLoseSupport(blockMap, scanBlock, blockData)) {
                        continue;
                    }
                    blockMap.put(key, scanBlock);
                    if (extendsColumn(scanType, scan)) {
                        appendColumn(blockMap, scanBlock, scan, worldMinHeight, worldMaxHeight);
                    }

                    if (blockData instanceof Bisected && !BukkitAdapter.ADAPTER.isSingleBlockPitcherCrop(blockData)) {
                        Half half = ((Bisected) blockData).getHalf();
                        int bisectY = half == Half.TOP ? scanY - 1 : scanY + 1;
                        long bisectKey = positionKey(scanX, bisectY, scanZ);
                        if (bisectY >= worldMinHeight && bisectY < worldMaxHeight && !blockMap.containsKey(bisectKey)) {
                            Block partner = world.getBlockAt(scanX, bisectY, scanZ);
                            BlockData partnerData = partner.getType() == scanType ? partner.getBlockData() : null;
                            if (partnerData instanceof Bisected && ((Bisected) partnerData).getHalf() != half) {
                                blockMap.put(bisectKey, partner);
                            }
                        }
                    }
                }
            }
        }

        for (Map.Entry<Long, Block> entry : blockMap.entrySet()) {
            Block block = entry.getValue();
            Material blockType = block.getType();
            BlockState blockState = block.getState();
            if (blockState instanceof Sign && Config.getConfig(world).SIGN_TEXT) {
                try {
                    Queue.queueSignText(user, blockState.getLocation(), SignActions.BREAK, SignState.capture((Sign) blockState), true, 5);
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }

            Database.containerBreakCheck(user, blockType, block, null, block.getLocation());
            Queue.queueBlockBreak(user, blockState, blockType, blockState.getBlockData().getAsString(), 0);
        }
    }

    private static boolean allFacesLoseSupport(Map<Long, Block> blockMap, Block block, BlockData data) {
        if (!(data instanceof MultipleFacing)) {
            return true;
        }
        for (BlockFace face : ((MultipleFacing) data).getFaces()) {
            if (!blockMap.containsKey(positionKey(block.getX() + face.getModX(), block.getY() + face.getModY(), block.getZ() + face.getModZ()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean extendsColumn(Material material, int scan) {
        if (scan == BlockUtil.TOP) {
            return BlockGroup.VERTICAL_TOP.contains(material) || BlockGroup.VERTICAL_TOP_BOTTOM.contains(material);
        }
        if (scan == BlockUtil.BOTTOM) {
            return BlockGroup.VERTICAL_BOTTOM.contains(material) || BlockGroup.VERTICAL_TOP_BOTTOM.contains(material);
        }
        return false;
    }

    private static boolean followsColumn(Material support, Material candidate, int scan) {
        return extendsColumn(candidate, scan) && (support == candidate || tracksAttachment(candidate, scan));
    }

    private static void appendColumn(Map<Long, Block> blockMap, Block support, int scan, int minHeight, int maxHeight) {
        World world = support.getWorld();
        int step = scan == BlockUtil.TOP ? 1 : -1;
        int x = support.getX();
        int z = support.getZ();
        for (int y = support.getY() + step; y >= minHeight && y < maxHeight; y += step) {
            long key = positionKey(x, y, z);
            if (blockMap.containsKey(key)) {
                break;
            }
            Block next = world.getBlockAt(x, y, z);
            if (!followsColumn(support.getType(), next.getType(), scan) || !BlockBreakListener.isAttached(support, next, scan)) {
                break;
            }
            blockMap.put(key, next);
            support = next;
        }
    }

    private static boolean tracksAttachment(Material type, int scan) {
        if (BlockGroup.TRACK_ANY.contains(type)) {
            return true;
        }
        switch (scan) {
            case BlockUtil.TOP:
                return BlockGroup.TRACK_TOP.contains(type) || BlockGroup.TRACK_TOP_BOTTOM.contains(type);
            case BlockUtil.BOTTOM:
                return BlockGroup.TRACK_BOTTOM.contains(type) || BlockGroup.TRACK_TOP_BOTTOM.contains(type);
            default:
                return BlockGroup.TRACK_SIDE.contains(type);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onBlockExplode(BlockExplodeEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Block eventBlock = event.getBlock();
        World world = eventBlock.getWorld();
        if (!Config.getConfig(world).EXPLOSIONS || !BukkitAdapter.ADAPTER.shouldLogExplosion(event)) {
            return;
        }
        RespawnAnchorInteraction anchorInteraction = consumeRespawnAnchorInteraction(eventBlock);
        BlockState explodedState = BukkitAdapter.ADAPTER.getExplodedBlockState(event);
        Material eventMaterial = (explodedState != null && !BlockUtils.isAir(explodedState.getType()))
                ? explodedState.getType()
                : BukkitAdapter.ADAPTER.getExplodedBlock(event);
        if ((eventMaterial == null || BlockUtils.isAir(eventMaterial)) && anchorInteraction != null) {
            eventMaterial = Material.RESPAWN_ANCHOR;
            explodedState = anchorInteraction.blockState;
        }
        String user = "#explosion";
        if (eventMaterial != null && !BlockUtils.isAir(eventMaterial)) {
            String name = eventMaterial.name().toLowerCase(Locale.ROOT);
            if (eventMaterial == Material.RESPAWN_ANCHOR) {
                user = "#respawn_anchor";
            }
            else if (name.endsWith("_bed")) {
                user = "#bed";
            }
        }
        if (eventMaterial == Material.RESPAWN_ANCHOR) {
            BlockState anchorState = (explodedState != null && explodedState.getType() == Material.RESPAWN_ANCHOR)
                    ? explodedState
                    : (anchorInteraction != null ? anchorInteraction.blockState : null);
            if (anchorState != null && !containsBlock(event.blockList(), eventBlock)) {
                String breakUser = anchorInteraction != null ? anchorInteraction.user : user;
                BlockData anchorData = anchorState.getBlockData();
                Queue.queueBlockBreak(breakUser, anchorState, Material.RESPAWN_ANCHOR, anchorData != null ? anchorData.getAsString() : null, 0);
            }
        }
        processBlockExplode(user, world, event.blockList());
    }

}
