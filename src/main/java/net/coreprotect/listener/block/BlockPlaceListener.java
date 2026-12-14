package net.coreprotect.listener.block;

import java.util.Collections;
import java.util.List;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.Bisected.Half;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Gate;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.model.SignState;
import net.coreprotect.model.action.SignActions;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ErrorReporter;

public final class BlockPlaceListener extends Queue implements Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onBlockPlace(BlockPlaceEvent event) {
        World world = event.getBlockPlaced().getWorld();
        if (!event.isCancelled() && Config.getConfig(world).BLOCK_PLACE) {
            Player player = event.getPlayer();
            Block blockPlaced = event.getBlockPlaced();
            String bBlockData = null;
            BlockState blockReplaced = event.getBlockReplacedState();
            Material blockType = blockPlaced.getType();
            List<BlockState> replacedBlockStates = event instanceof BlockMultiPlaceEvent ? ((BlockMultiPlaceEvent) event).getReplacedBlockStates() : null;
            boolean abort = false;
            boolean placed = true;

            if (blockType == Material.LECTERN && blockReplaced.getType() == Material.LECTERN) {
                // Logged by PlayerInteractListener; prevent a false lectern block-place record.
                abort = true;
                placed = false;
            }
            else if (BlockGroup.CONTAINERS.contains(blockType) || BlockGroup.DIRECTIONAL_BLOCKS.contains(blockType) || blockType.name().endsWith("_STAIRS")) {
                BlockData blockData = blockPlaced.getBlockData();
                Waterlogged waterlogged = BlockUtils.checkWaterlogged(blockData, blockReplaced);
                if (waterlogged != null) {
                    bBlockData = waterlogged.getAsString();
                    blockReplaced = null;
                }
                Queue.queueBlockPlaceDelayed(player.getName(), blockPlaced.getLocation(), blockPlaced.getType(), bBlockData, blockReplaced, 0);
                abort = true;
            }
            else if (BlockGroup.FIRE.contains(blockType)) {
                ItemStack item = event.getItemInHand();
                Material itemType = item.getType();

                if (!BlockGroup.FIRE.contains(itemType)) {
                    abort = true;
                    placed = false;
                }
            }
            else if (BlockGroup.LIGHTABLES.contains(blockType) && blockType == blockReplaced.getType()) {
                // Lighting blocks is logged in BlockIgniteListener, extinguishing is logged in PlayerInteractListener
                BlockData blockPlacedData = blockPlaced.getBlockData();
                BlockData blockReplacedData = blockReplaced.getBlockData();
                if (blockPlacedData instanceof Lightable && blockReplacedData instanceof Lightable && ((Lightable) blockPlacedData).isLit() != ((Lightable) blockReplacedData).isLit()) {
                    abort = true;
                    placed = false;
                }
            }

            if (!abort) {
                BlockState blockState = blockPlaced.getState();
                BlockData blockData = blockState.getBlockData();
                if (blockData instanceof Bisected && !(blockData instanceof Stairs || blockData instanceof TrapDoor)
                        && ((Bisected) blockData).getHalf() == Half.TOP && blockPlaced.getY() > BukkitAdapter.ADAPTER.getMinHeight(world)) {
                    BlockState lower = world.getBlockAt(blockPlaced.getX(), blockPlaced.getY() - 1, blockPlaced.getZ()).getState();
                    BlockData lowerData = lower.getBlockData();
                    if (lower.getType() == blockType && lowerData instanceof Bisected && ((Bisected) lowerData).getHalf() == Half.BOTTOM) {
                        blockState = lower;
                        blockData = lowerData;
                        blockReplaced = null;
                        if (replacedBlockStates != null) {
                            for (BlockState replaced : replacedBlockStates) {
                                if (replaced.getX() == lower.getX() && replaced.getY() == lower.getY() && replaced.getZ() == lower.getZ()) {
                                    blockReplaced = replaced;
                                    break;
                                }
                            }
                        }
                    }
                }

                Waterlogged waterlogged = blockReplaced == null ? null : BlockUtils.checkWaterlogged(blockData, blockReplaced);
                if (waterlogged != null) {
                    bBlockData = waterlogged.getAsString();
                    blockReplaced = null;
                }

                if (blockType.hasGravity() || BlockUtil.isFloatingScaffolding(blockData)) {
                    CacheHandler.recordBlockSource(world, blockState.getX(), blockState.getY(), blockState.getZ(), player.getName(), blockType);
                }

                if (blockData instanceof Bed && replacedBlockStates != null) {
                    for (BlockState replaced : replacedBlockStates) {
                        if (replaced.getX() == blockState.getX() && replaced.getY() == blockState.getY() && replaced.getZ() == blockState.getZ()) {
                            continue;
                        }
                        if (!BlockUtils.isAir(replaced.getType())) {
                            Queue.queueBlockBreak(player.getName(), replaced, replaced.getType(), replaced.getBlockData().getAsString(), 0);
                        }
                    }
                }

                Queue.queueBlockPlace(player.getName(), blockState, blockPlaced.getType(), blockReplaced, null, -1, 0, bBlockData);

                if (blockState instanceof Sign && Config.getConfig(world).SIGN_TEXT) {
                    try {
                        SignState sign = SignState.capture((Sign) blockState);
                        if (sign.hasText()) {
                            Queue.queueSignText(player.getName(), blockState.getLocation(), SignActions.PLACE, sign, true, 0);
                        }
                    }
                    catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                }
            }

            if (placed) {
                queueFarmlandOrPathConversion(event, world, player, blockPlaced, blockType, replacedBlockStates);
            }
        }
    }

    private static void queueFarmlandOrPathConversion(BlockPlaceEvent event, World world, Player player, Block blockPlaced, Material blockType, List<BlockState> replacedBlockStates) {
        if (blockPlaced.getBlockData() instanceof Gate) {
            return;
        }
        List<BlockState> placedStates = replacedBlockStates != null
                ? replacedBlockStates
                : Collections.singletonList(event.getBlockReplacedState());
        if (placedStates == null || placedStates.isEmpty()) {
            return;
        }
        int minHeight = BukkitAdapter.ADAPTER != null ? BukkitAdapter.ADAPTER.getMinHeight(world) : Integer.MIN_VALUE;
        Boolean solid = null;
        for (BlockState placedState : placedStates) {
            if (placedState == null || placedState.getY() <= minHeight) {
                continue;
            }
            Block below = world.getBlockAt(placedState.getX(), placedState.getY() - 1, placedState.getZ());
            if (below == null || !isFarmlandOrPath(below.getType())) {
                continue;
            }
            if (solid == null) {
                solid = isSolidMaterial(blockType);
            }
            if (!solid) {
                return;
            }
            BlockState belowState = below.getState();
            Queue.queueBlockPlaceValidate(player.getName(), belowState, below, belowState, Material.DIRT, -1, 0, null, 2);
        }
    }

    private static boolean isFarmlandOrPath(Material type) {
        if (type == null) {
            return false;
        }
        if (type == Material.FARMLAND) {
            return true;
        }
        String name = type.name();
        return "DIRT_PATH".equals(name) || "GRASS_PATH".equals(name);
    }

    private static boolean isSolidMaterial(Material type) {
        if (type == null) {
            return false;
        }
        if (Bukkit.getServer() == null) {
            return !BlockUtils.isAir(type);
        }
        return type.isSolid();
    }

}
