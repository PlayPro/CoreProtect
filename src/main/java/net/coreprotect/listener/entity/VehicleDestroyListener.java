package net.coreprotect.listener.entity;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Vehicle;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.listener.player.EntityInteractionListener;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.EntityUtils;

public final class VehicleDestroyListener implements Listener {

    private static final Map<UUID, PendingTntRemoval> pendingTntRemovals = new ConcurrentHashMap<>();

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        Vehicle vehicle = event.getVehicle();
        if (EntitySpawnTracking.isCoreProtectRemoval(vehicle.getUniqueId())) {
            return;
        }

        String user = EntitySpawnTracking.isPlacedEntity(vehicle) && Config.getConfig(vehicle.getWorld()).ENTITY_KILLS ? getUser(event) : null;
        if (vehicle instanceof ExplosiveMinecart) {
            deferTntRemoval(vehicle, user);
            return;
        }

        logDestruction(vehicle, user);
    }

    private static void logDestruction(Vehicle vehicle, String user) {
        InventoryChangeListener.flushEntityContainer(vehicle);

        if (EntitySpawnTracking.isPlacedEntity(vehicle) && Config.getConfig(vehicle.getWorld()).ENTITY_KILLS) {
            if (user != null && !user.isEmpty()) {
                Queue.queueEntityKill(user, vehicle.getLocation(), EntitySpawnTracking.serializeKillData(vehicle), vehicle.getType());
            }
        }

        if (EntitySpawnTracking.isTrackedOrPendingIdentity(vehicle)) {
            EntityInteractionListener.flushPendingInteractions(vehicle);
            Queue.queueEntitySpawnRemoved(vehicle);
            EntitySpawnTracking.clearTracking(vehicle.getUniqueId());
        }
    }

    private static void deferTntRemoval(Vehicle vehicle, String user) {
        UUID uuid = vehicle.getUniqueId();
        PendingTntRemoval pending = pendingTntRemovals.get(uuid);
        if (pending != null) {
            if (!pending.completed) {
                pending.user = user;
            }
            return;
        }

        PendingTntRemoval removal = new PendingTntRemoval(vehicle, user);
        pendingTntRemovals.put(uuid, removal);
        try {
            Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), removal::completeIfDead,
                    () -> pendingTntRemovals.remove(uuid, removal), vehicle, 0);
        }
        catch (RuntimeException e) {
            pendingTntRemovals.remove(uuid, removal);
            throw e;
        }
    }

    public static boolean completeTntRemoval(Vehicle vehicle) {
        PendingTntRemoval removal = pendingTntRemovals.get(vehicle.getUniqueId());
        if (removal == null) {
            return false;
        }
        if (!removal.completed) {
            removal.completed = true;
            logDestruction(vehicle, removal.user);
        }
        return true;
    }

    static void logTntExplosion(ExplosiveMinecart vehicle) {
        if (EntitySpawnTracking.isCoreProtectRemoval(vehicle.getUniqueId())) {
            return;
        }
        deferTntRemoval(vehicle, "#tnt");
        completeTntRemoval(vehicle);
    }

    public static void cancelTntRemoval(Entity entity) {
        pendingTntRemovals.remove(entity.getUniqueId());
    }

    public static void flushPendingRemovalsForShutdown() {
        if (!ConfigHandler.isFolia) {
            pendingTntRemovals.values().forEach(PendingTntRemoval::completeIfDead);
        }
    }

    private static final class PendingTntRemoval {
        private final Vehicle vehicle;
        private String user;
        private boolean completed;

        private PendingTntRemoval(Vehicle vehicle, String user) {
            this.vehicle = vehicle;
            this.user = user;
        }

        private void completeIfDead() {
            if (pendingTntRemovals.remove(vehicle.getUniqueId(), this) && !completed && vehicle.isDead()) {
                logDestruction(vehicle, user);
            }
        }
    }

    private static String getUser(VehicleDestroyEvent event) {
        Entity attacker = event.getAttacker();
        EntityDamageEvent damage = event.getVehicle().getLastDamageCause();
        String user = EntityUtils.getBreakUser(attacker == null ? EntityUtils.getDamager(damage) : attacker, null);
        if (user != null) {
            return user;
        }
        if (damage instanceof EntityDamageByBlockEvent) {
            Block damagerBlock = ((EntityDamageByBlockEvent) damage).getDamager();
            if (damagerBlock != null && !BlockUtils.isAir(damagerBlock.getType())) {
                return "#" + damagerBlock.getType().name().toLowerCase(Locale.ROOT);
            }
        }
        if (damage != null) {
            switch (damage.getCause()) {
                case FIRE:
                case FIRE_TICK:
                    return "#fire";
                case LAVA:
                    return "#lava";
                case BLOCK_EXPLOSION:
                case ENTITY_EXPLOSION:
                    return "#explosion";
                case MAGIC:
                    return "#magic";
                case WITHER:
                    return "#wither_effect";
                case CONTACT:
                    return "#cactus";
                default:
                    return "#" + damage.getCause().name().toLowerCase(Locale.ROOT);
            }
        }
        Vehicle vehicle = event.getVehicle();
        Location location = vehicle.getLocation();
        if (location != null && location.getWorld() != null) {
            return inferHazardActor(location);
        }
        return null;
    }

    private static String inferHazardActor(Location center) {
        World world = center.getWorld();
        if (world == null) {
            return null;
        }
        int cx = center.getBlockX();
        int cy = center.getBlockY();
        int cz = center.getBlockZ();
        int minY = BukkitAdapter.ADAPTER != null ? BukkitAdapter.ADAPTER.getMinHeight(world) : 0;
        int maxY = world.getMaxHeight();
        int[][] offsets = { { 0, 0, 0 }, { 1, 0, 0 }, { -1, 0, 0 }, { 0, 0, 1 }, { 0, 0, -1 }, { 0, -1, 0 } };
        for (int[] offset : offsets) {
            int nx = cx + offset[0];
            int ny = cy + offset[1];
            int nz = cz + offset[2];
            if (ny < minY || ny >= maxY) {
                continue;
            }
            if (PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, nx >> 4, nz >> 4)) {
                continue;
            }
            Block block = world.getBlockAt(nx, ny, nz);
            if (block == null) {
                continue;
            }
            Material material = block.getType();
            if (material == Material.CACTUS) {
                return "#cactus";
            }
            if (material == Material.LAVA) {
                return "#lava";
            }
            if (material == Material.FIRE || material == Material.SOUL_FIRE || material == Material.CAMPFIRE || material == Material.SOUL_CAMPFIRE) {
                return "#fire";
            }
            if (material == Material.SWEET_BERRY_BUSH) {
                return "#sweet_berry_bush";
            }
            if (material == Material.MAGMA_BLOCK) {
                return "#magma_block";
            }
        }
        return null;
    }
}
