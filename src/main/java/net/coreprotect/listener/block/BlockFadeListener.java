package net.coreprotect.listener.block;

import java.util.Collection;
import java.util.stream.Collectors;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.util.BoundingBox;

import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.EntityUtils;

public final class BlockFadeListener extends Queue implements Listener {

    private static final long SCAFFOLDING_ATTRIBUTION_TTL_MS = 2500L;
    private static final long BRITTLE_ICE_ATTRIBUTION_TTL_MS = 1000L;
    private static final BlockFace[] BRITTLE_ICE_NEIGHBOURS = { BlockFace.EAST, BlockFace.WEST, BlockFace.SOUTH, BlockFace.NORTH, BlockFace.UP, BlockFace.DOWN };

    private static String brittleIceCacheKey(Block block) {
        return CacheHandler.locationKey(block.getWorld(), block.getX(), block.getY(), block.getZ()) + ".BRITTLE_ICE";
    }

    // Called for each crack. The cracker is also kept, until the cache cleanup drops it, for findBrittleIceWalker.
    public static void trackBrittleIce(String user, Block block) {
        Object[] data = new Object[] { System.currentTimeMillis(), block.getType(), user };
        CacheHandler.interactCache.put(brittleIceCacheKey(block), data);
        CacheHandler.interactCache.put(brittleIceCacheKey(block) + "_CRACKER", data);
    }

    // Paper names the entity only when it cracks the ice. The final break, and the cracks or breaks it spreads
    // to neighbouring brittle ice, come without one, so take whoever is standing on it and pass them on.
    private static void logBrittleIce(Block block, BlockState newState, Config config) {
        Object[] data = CacheHandler.interactCache.remove(brittleIceCacheKey(block));
        boolean broken = BlockUtils.isAir(newState.getType());
        String user = null;
        if (data != null && System.currentTimeMillis() - (Long) data[0] <= BRITTLE_ICE_ATTRIBUTION_TTL_MS) {
            user = (String) data[2];
        }
        else if (broken) {
            Object[] cracker = CacheHandler.interactCache.remove(brittleIceCacheKey(block) + "_CRACKER");
            user = findBrittleIceWalker(block, cracker != null ? (String) cracker[2] : null, config);
            // Passed on even when unknown, so the blocks a break spreads to are never searched on their own.
            for (BlockFace face : BRITTLE_ICE_NEIGHBOURS) {
                Block neighbour = block.getRelative(face);
                if (neighbour.getType() == block.getType()) {
                    CacheHandler.interactCache.put(brittleIceCacheKey(neighbour), new Object[] { System.currentTimeMillis(), block.getType(), user });
                }
            }
        }
        if (user == null) {
            return; // cause unknown (e.g. another plugin): not logged
        }

        BlockState before = block.getState();
        if (broken) {
            if (config.BLOCK_BREAK) {
                Queue.queueBlockBreak(user, before, before.getType(), before.getBlockData().getAsString(), 0);
            }
        }
        else if (config.BLOCK_PLACE) {
            Queue.queueBlockPlace(user, before, before.getType(), before, newState.getType(), -1, 0, newState.getBlockData().getAsString());
        }
    }

    // A player before a mob, and among players the one who last cracked this block.
    private static String findBrittleIceWalker(Block block, String cracker, Config config) {
        String player = null;
        String user = null;
        // Vanilla steps on the block under the feet down to 0.2 below them (getOnPos(0.2F)), so whoever broke it is always in this box.
        BoundingBox top = new BoundingBox(block.getX(), block.getY() + 1, block.getZ(), block.getX() + 1, block.getY() + 1.2, block.getZ() + 1);
        Collection<Entity> walkers = block.getWorld().getNearbyEntities(top, entity -> entity instanceof LivingEntity && entity.isOnGround());
        Collection<Entity> overBlock = walkers.stream().filter(entity -> entity.getLocation().getBlockX() == block.getX() && entity.getLocation().getBlockZ() == block.getZ()).collect(Collectors.toList());
        // Only an entity standing on this block can break it, so a lone toucher is the breaker; with several, only those whose feet are over it count.
        for (Entity entity : walkers.size() == 1 ? walkers : overBlock) {
            if (entity instanceof Player) {
                if (entity.getName().equals(cracker)) {
                    return cracker;
                }
                if (player == null) {
                    player = entity.getName();
                }
            }
            else if (config.ENTITY_CHANGE) {
                user = EntityUtils.getBreakUser(entity, "#entity");
            }
        }
        return player != null ? player : user;
    }

    static String scaffoldingCacheKey(World world, int x, int y, int z) {
        return (world != null ? CacheHandler.locationKey(world, x, y, z) : (x + ":" + y + ":" + z)) + ".SCAFFOLDING";
    }

    static void trackScaffoldingBreak(String user, World world, int x, int y, int z) {
        if (user == null || user.isEmpty() || world == null) {
            return;
        }
        CacheHandler.interactCache.put(scaffoldingCacheKey(world, x, y, z), new Object[] { System.currentTimeMillis(), Material.SCAFFOLDING, user });
    }

    private static String consumeScaffoldingBreaker(World world, int x, int y, int z) {
        Object[] data = CacheHandler.interactCache.remove(scaffoldingCacheKey(world, x, y, z));
        if (data != null && data.length >= 3 && data[0] instanceof Long && data[2] instanceof String) {
            if (System.currentTimeMillis() - (Long) data[0] <= SCAFFOLDING_ATTRIBUTION_TTL_MS) {
                return (String) data[2];
            }
        }
        return "#physics";
    }

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onBlockFade(BlockFadeEvent event) {
        if (event.isCancelled()) {
            if (event.getBlock().getType().name().equals("BRITTLE_ICE")) {
                // The change did not happen; drop its pending user so a later, unrelated change is not credited to them.
                CacheHandler.interactCache.remove(brittleIceCacheKey(event.getBlock()));
            }
            return;
        }

        Block block = event.getBlock();
        Material type = block.getType();
        World world = block.getWorld();

        if (BlockGroup.FIRE.contains(type)) {
            if (!Config.getConfig(world).FIRE_EXTINGUISH) {
                return;
            }

            BlockState newState = event.getNewState();
            Material newType = newState.getType();
            if (newType == Material.AIR || newType == Material.CAVE_AIR || newType == Material.VOID_AIR) {
                Queue.queueBlockBreak("#fire", block.getState(), type, block.getBlockData().getAsString(), 0);
            }
        }
        else if (type.equals(Material.TURTLE_EGG)) {
            if (!Config.getConfig(world).ENTITY_CHANGE) {
                return;
            }

            Queue.queueBlockBreak("#turtle", block.getState(), type, block.getBlockData().getAsString(), 0);
        }
        else if (type == Material.SCAFFOLDING) {
            if (event.getNewState().getType() == Material.SCAFFOLDING) {
                return;
            }

            if (BlockUtil.isFloatingScaffolding(block.getBlockData())) {
                return;
            }

            if (!Config.getConfig(world).NATURAL_BREAK) {
                CacheHandler.interactCache.remove(scaffoldingCacheKey(world, block.getX(), block.getY(), block.getZ()));
                return;
            }

            String user = consumeScaffoldingBreaker(world, block.getX(), block.getY(), block.getZ());
            BlockBreakListener.processBlockBreak(null, user, block, true, BlockUtil.NONE);
        }
        else if (type.name().equals("BRITTLE_ICE")) {
            logBrittleIce(block, event.getNewState(), Config.getConfig(world));
        }
    }

}
