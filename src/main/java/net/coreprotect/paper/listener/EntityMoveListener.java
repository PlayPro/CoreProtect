package net.coreprotect.paper.listener;

import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import io.papermc.paper.event.entity.EntityMoveEvent;
import net.coreprotect.utility.EntitySpawnTracking;

public final class EntityMoveListener implements Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityMove(EntityMoveEvent event) {
        if (event.isCancelled() || !event.hasChangedBlock()) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (!EntitySpawnTracking.changesSection(from, to)) {
            return;
        }
        EntitySpawnTracking.handleSectionChange(event.getEntity(), to);
    }
}
