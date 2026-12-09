package net.coreprotect.bukkit;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;

import net.coreprotect.model.BlockGroup;

/**
 * Bukkit adapter implementation for Minecraft 26.4.
 */
public class Bukkit_v26_4 extends Bukkit_v26_3 {

    public Bukkit_v26_4() {
        initializeBlockGroups();
    }

    void initializeBlockGroups() {
        BlockGroup.TRACK_ANY.add(Material.ICE_CRYSTAL);
        BlockGroup.UPDATE_STATE.add(Material.ICE_CRYSTAL);
        BlockGroup.NON_ATTACHABLE.add(Material.ICE_CRYSTAL);

        BlockGroup.TRACK_TOP_BOTTOM.add(Material.ICICLE);
        BlockGroup.VERTICAL_TOP_BOTTOM.add(Material.ICICLE);
        BlockGroup.NON_ATTACHABLE.add(Material.ICICLE);
    }

    @Override
    protected boolean isNonPaperSpeleothem(Material material) {
        return material == Material.ICICLE || super.isNonPaperSpeleothem(material);
    }

    @Override
    public boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin) {
        if (blockData instanceof Directional && blockData.getMaterial() == Material.ICE_CRYSTAL) {
            BlockFace facing = ((Directional) blockData).getFacing();
            return scanBlock.getRelative(facing.getOppositeFace()).getLocation().equals(block.getLocation());
        }

        return super.isAttached(block, scanBlock, blockData, scanMin);
    }

}
