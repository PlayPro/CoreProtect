package net.coreprotect.listener.entity;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityEnterBlockEvent;

import net.coreprotect.utility.EntitySpawnTracking;

public final class EntityEnterBlockListener implements Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityEnterBlock(EntityEnterBlockEvent event) {
        if (event.isCancelled()) {
            return;
        }
        EntitySpawnTracking.preserveHiveOccupant(event.getEntity());
    }
}
