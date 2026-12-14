package net.coreprotect.listener.block;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Furnace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.config.Config;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.paper.PaperAdapter;

public final class FurnaceListener implements Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    protected void onFurnaceBurn(FurnaceBurnEvent event) {
        if (event == null || event.isCancelled() || !event.isBurning()) {
            return;
        }
        captureFurnaceTransaction(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    protected void onFurnaceSmelt(FurnaceSmeltEvent event) {
        if (event == null || event.isCancelled()) {
            return;
        }
        captureFurnaceTransaction(event.getBlock());
    }

    private static void captureFurnaceTransaction(Block block) {
        if (block == null) {
            return;
        }

        World world = block.getWorld();
        if (world == null) {
            return;
        }

        Config config = Config.getConfig(world);
        if (config == null || !config.CONTAINER_TRANSACTIONS || PaperAdapter.ADAPTER == null) {
            return;
        }

        BlockState blockState = PaperAdapter.ADAPTER.getBlockState(block, false);
        if (!(blockState instanceof Furnace)) {
            return;
        }

        Inventory inventory = ((Furnace) blockState).getInventory();
        if (inventory == null) {
            return;
        }

        ItemStack[] contents = inventory.getContents();
        if (contents == null) {
            return;
        }

        InventoryChangeListener.inventoryTransaction("#furnace", blockState, contents);
    }

}
