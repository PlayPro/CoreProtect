package net.coreprotect.listener.block;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.config.Config;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.paper.PaperAdapter;

public final class CrafterCraftListener implements Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    protected void onCrafterCraft(CrafterCraftEvent event) {
        if (event == null || event.isCancelled()) {
            return;
        }

        Block block = event.getBlock();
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
        if (!(blockState instanceof InventoryHolder)) {
            return;
        }

        Inventory inventory = ((InventoryHolder) blockState).getInventory();
        if (inventory == null) {
            return;
        }

        ItemStack[] contents = inventory.getContents();
        if (contents == null) {
            return;
        }

        InventoryChangeListener.inventoryTransaction("#crafter", blockState, contents, event.getResult());
    }

}
