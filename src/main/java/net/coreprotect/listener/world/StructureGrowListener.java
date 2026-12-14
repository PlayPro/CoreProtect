package net.coreprotect.listener.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.TreeType;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.StructureGrowEvent;

import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.BlockLookup;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.BlockUtils;

public final class StructureGrowListener extends Queue implements Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onStructureGrow(StructureGrowEvent event) {
        // Event that is called when an organic structure attempts to grow (Sapling -> Tree), (Mushroom -> Huge Mushroom), naturally or using bonemeal.
        TreeType treeType = event.getSpecies();
        String user = "#tree";
        int tree = 1;

        // Skip logging for bad event calls
        if (treeType == null || event.isFromBonemeal()) {
            return;
        }

        List<BlockState> blocks = event.getBlocks();
        if (blocks.size() <= 4) {
            for (BlockState block : blocks) {
                if (Tag.SAPLINGS.isTagged(block.getType()) || block.getType().equals(Material.BROWN_MUSHROOM) || block.getType().equals(Material.RED_MUSHROOM)) {
                    return;
                }
            }
        }

        if (treeType.name().toLowerCase(Locale.ROOT).contains("mushroom")) {
            user = "#mushroom";
            tree = 0;
        }

        if (!event.isCancelled()) {
            World world = event.getWorld();
            if ((tree == 1 && Config.getConfig(world).TREE_GROWTH) || (tree == 0 && Config.getConfig(world).MUSHROOM_GROWTH)) {
                Player player = event.getPlayer();
                Location location = event.getLocation();
                if (PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                    return;
                }
                BlockState originState = world.getBlockAt(location).getState();
                if (player != null) {
                    user = player.getName();
                }
                else {
                    String cachedUser = BlockLookup.whoPlacedCache(originState);
                    if (!cachedUser.isEmpty()) {
                        user = cachedUser;
                    }
                }

                List<BlockState> structureBlocks = new ArrayList<>(blocks.size());
                for (BlockState changedBlock : blocks) {
                    if (PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, changedBlock.getX() >> 4, changedBlock.getZ() >> 4)) {
                        continue;
                    }
                    BlockState original = changedBlock.getBlock().getState();
                    if (!BlockUtils.isAir(original.getType())) {
                        structureBlocks.add(original);
                    }
                }

                int replacedListSize = structureBlocks.size();
                structureBlocks.addAll(blocks);

                Queue.queueStructureGrow(user, originState, structureBlocks, replacedListSize);
            }
        }
    }
}
