package net.coreprotect.listener.entity;

import java.util.Iterator;
import java.util.Map;
import java.util.Map.Entry;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.listener.block.BlockUtil;
import net.coreprotect.listener.player.SpawnEggUseListener;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.EntityUtils;

public final class CreatureSpawnListener implements Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        World world = event.getEntity().getWorld();
        if (event.getSpawnReason() == SpawnReason.BEEHIVE) {
            EntitySpawnTracking.handleLoad(event.getEntity());
        }
        if (Config.getConfig(world).ENTITY_SPAWNS) {
            String user = null;
            if (event.getSpawnReason() == SpawnReason.SPAWNER_EGG) {
                user = SpawnEggUseListener.consumeUser(event.getEntity());
            }
            else if (event.getSpawnReason() == SpawnReason.DISPENSE_EGG) {
                user = "#dispenser";
            }

            if (user != null && !EntitySpawnTracking.isTracked(event.getEntity())) {
                EntitySpawnTracking.track(event.getEntity());
                Queue.queueEntitySpawnLog(user, event.getEntity().getUniqueId(), event.getEntityType(), event.getEntity().getLocation());
            }
        }
        if (Config.getConfig(world).PLAYER_INTERACTIONS) {
            EntitySpawnTracking.seedOrigin(event.getEntity());
        }

        if (!event.getEntityType().equals(EntityType.ARMOR_STAND)) {
            return;
        }

        if (!Config.getConfig(world).BLOCK_PLACE) {
            return;
        }

        Location location = event.getEntity().getLocation();
        String key = world.getName() + "-" + location.getBlockX() + "-" + location.getBlockY() + "-" + location.getBlockZ();
        Iterator<Entry<String, Object[]>> it = ConfigHandler.entityBlockMapper.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Object[]> pair = it.next();
            String name = pair.getKey();
            Object[] data = pair.getValue();
            if ((data[1].equals(key) || data[2].equals(key)) && EntityUtils.getEntityMaterial(event.getEntityType()) == ((ItemStack) data[3]).getType()) {
                Block gravityLocation = BlockUtil.gravityScan(location, Material.ARMOR_STAND, name);
                Queue.queueBlockPlace(name, gravityLocation.getState(), location.getBlock().getType(), location.getBlock().getState(), ((ItemStack) data[3]).getType(), (int) event.getEntity().getLocation().getYaw(), 1, null);
                it.remove();
            }
        }
    }

}
