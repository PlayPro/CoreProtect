package net.coreprotect.paper.listener;

import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Dispenser;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import io.papermc.paper.event.block.BlockPreDispenseEvent;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.paper.PaperAdapter;

public final class BlockPreDispenseListener extends Queue implements Listener {

    public static volatile boolean useBlockPreDispenseEvent = true;
    public static volatile boolean useForDroppers = false;

    // Maximum time to keep entries in the cache (in milliseconds)
    private static final long CACHE_EXPIRY_TIME = 5000; // 5 seconds

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPreDispense(BlockPreDispenseEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        Config config = Config.getConfig(world);
        if (event.isCancelled()) {
            return;
        }

        BlockData blockData = block.getBlockData();
        if (blockData instanceof Dispenser) {
            if (!useForDroppers && block.getType() == Material.DROPPER) {
                useForDroppers = true;
            }

            if (!config.CONTAINER_TRANSACTIONS) {
                return;
            }

            // Safeguard against null items
            ItemStack item = event.getItemStack();
            if (item == null) {
                return;
            }

            String locationKey = world.getUID().toString() + "." + block.getX() + "." + block.getY() + "." + block.getZ();
            if (config.DUPLICATE_SUPPRESSION) {
                String eventKey = event.getSlot() + "." + item.getType().name() + ":" + item.getAmount();

                if (item.hasItemMeta()) {
                    try {
                        eventKey += ":" + item.getItemMeta().hashCode();
                    }
                    catch (Exception e) {
                    }
                }

                ConcurrentHashMap<String, Long> locationMap = ConfigHandler.dispenserNoChange.computeIfAbsent(locationKey, k -> new ConcurrentHashMap<>());
                Long lastNoChangeTime = locationMap.get(eventKey);

                long currentTime = System.currentTimeMillis();
                if (lastNoChangeTime != null && (currentTime - lastNoChangeTime) < CACHE_EXPIRY_TIME) {
                    locationMap.put(eventKey, currentTime);
                    return;
                }

                ConfigHandler.dispenserNoChange.remove(locationKey);
                ConfigHandler.dispenserPending.put(locationKey, new Object[] { eventKey, currentTime, event.getSlot(), item.clone() });
            }
            else {
                ConfigHandler.dispenserNoChange.remove(locationKey);
                ConfigHandler.dispenserPending.remove(locationKey);
            }

            // Process the inventory transaction
            String user = block.getType() == Material.DROPPER ? "#dropper" : "#dispenser";
            BlockState blockState = PaperAdapter.ADAPTER.getBlockState(block, false);
            ItemStack[] inventory = ((InventoryHolder) blockState).getInventory().getStorageContents();
            InventoryChangeListener.inventoryTransaction(user, blockState, inventory);
        }
    }
}
