package net.coreprotect.listener.block;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ErrorReporter;

public final class BlockPistonListener extends Queue implements Listener {

    private static final String ACTOR = "#piston";
    private static final int VALIDATION_TICKS = 3;
    private static final long DUPLICATE_WINDOW_MS = 50L;
    private static final long PENDING_TTL_MS = 60_000L;
    private static final Map<Location, Move> PENDING = new ConcurrentHashMap<>();
    private static final Comparator<Move> SOURCE_ORDER = Comparator.comparingInt((Move move) -> move.source.getX())
            .thenComparingInt(move -> move.source.getY()).thenComparingInt(move -> move.source.getZ());

    private final LongSupplier clock;

    public BlockPistonListener() {
        this(System::currentTimeMillis);
    }

    BlockPistonListener(LongSupplier clock) {
        this.clock = clock;
    }

    protected void onBlockPiston(BlockPistonEvent event) {
        if (event.isCancelled()) {
            return;
        }

        Block piston = event.getBlock();
        World world = piston.getWorld();
        Config config = Config.getConfig(world);
        if (!config.PISTONS) {
            forget(piston);
            return;
        }
        boolean retracting = event instanceof BlockPistonRetractEvent;
        List<Block> blocks = retracting ? ((BlockPistonRetractEvent) event).getBlocks() : ((BlockPistonExtendEvent) event).getBlocks();
        if (blocks.isEmpty()) {
            forget(piston);
            return;
        }

        Location base = piston.getLocation();
        long now = clock.getAsLong();
        BlockData pistonData = piston.getBlockData();
        BlockFace movement = event.getDirection();
        BlockFace facing = pistonData instanceof Directional ? ((Directional) pistonData).getFacing()
                : retracting ? movement.getOppositeFace() : movement;
        Block head = piston.getRelative(facing);
        Map<Block, BlockState> originals = new LinkedHashMap<>();
        for (Block block : blocks) {
            originals.computeIfAbsent(block, Block::getState);
        }

        List<Move> moves = new ArrayList<>(originals.size());
        for (Map.Entry<Block, BlockState> entry : originals.entrySet()) {
            Block source = entry.getKey();
            PistonMoveReaction reaction = source.getPistonMoveReaction();
            Block destination = reaction == PistonMoveReaction.BREAK ? null : source.getRelative(movement);
            BlockState before = destination == null ? null : originals.get(destination);
            BlockState replaced = null;
            if (destination != null && before == null) {
                before = destination.getState();
                boolean pistonHead = destination.equals(head) && (before.getType() == Material.PISTON_HEAD || before.getType() == Material.MOVING_PISTON);
                if (!pistonHead && !BlockUtils.isAir(before.getType())) {
                    replaced = before;
                }
            }
            moves.add(new Move(base, entry.getValue(), before, replaced, reaction, now));
        }

        String signature = config.DUPLICATE_SUPPRESSION ? signature(moves, retracting) : null;
        if (suppressRepeat(base, movement, retracting, signature, now)) {
            return;
        }

        if (!PENDING.isEmpty() || PistonCycle.active()) {
            for (Move move : moves) {
                confirmPrevious(move.source.getLocation(), move.source, base);
                if (move.location != null) {
                    confirmPrevious(move.location, move.before, base);
                }
            }
        }

        Set<Block> recorded = new HashSet<>(originals.keySet());
        recorded.add(head);
        boolean eligible = config.DUPLICATE_SUPPRESSION && piston.getType() == Material.STICKY_PISTON;
        boolean held = PistonCycle.begin(base, movement, retracting, signature, moves, recorded, eligible, clock);
        if (!held) {
            for (Block block : originals.keySet()) {
                BlockBreakListener.processBlockBreak(null, ACTOR, block, true, BlockUtil.NONE, recorded);
            }
        }
        schedulePlacements(moves);
    }

    private static void forget(Block piston) {
        if (PistonCycle.active() || !CacheHandler.pistonCache.isEmpty()) {
            Location base = piston.getLocation();
            CacheHandler.pistonCache.remove(CacheHandler.locationKey(base));
            PistonCycle.interrupt(base, null);
        }
    }

    private static String signature(List<Move> moves, boolean retracting) {
        List<Move> ordered = moves;
        if (moves.size() > 1) {
            ordered = new ArrayList<>(moves);
            ordered.sort(SOURCE_ORDER);
        }
        StringBuilder key = new StringBuilder();
        for (Move move : ordered) {
            BlockState atRest = retracting && move.before != null ? move.before : move.source;
            key.append('|').append(atRest.getX()).append('.').append(atRest.getY()).append('.').append(atRest.getZ())
                    .append('=').append(move.reaction).append(':').append(move.data);
            if (move.replaced != null) {
                key.append('>').append(move.replaced.getBlockData().getAsString());
            }
        }
        return key.toString();
    }

    private static boolean suppressRepeat(Location base, BlockFace direction, boolean retracting, String signature, long now) {
        String key = CacheHandler.locationKey(base);
        if (signature == null) {
            CacheHandler.pistonCache.remove(key);
            return false;
        }
        Object[] previous = CacheHandler.pistonCache.put(key, new Object[] { now, direction, retracting, signature });
        if (previous == null || previous[1] != direction || retracting != (boolean) previous[2]) {
            return false;
        }
        long elapsed = now - (long) previous[0];
        return elapsed >= 0 && elapsed <= DUPLICATE_WINDOW_MS && signature.equals(previous[3]);
    }

    public static void beforeBlockChange(String user, BlockState location, BlockState before) {
        if (location != null && !ACTOR.equals(user) && (PistonCycle.active() || !PENDING.isEmpty())) {
            confirmPrevious(location.getLocation(), before, null);
        }
    }

    private static void confirmPrevious(Location location, BlockState observed, Location piston) {
        if (location == null) {
            return;
        }
        PistonCycle.interrupt(location, piston);
        Move previous = PENDING.remove(location);
        if (previous == null) {
            return;
        }
        if (!previous.base.equals(piston)) {
            CacheHandler.pistonCache.remove(CacheHandler.locationKey(previous.base));
        }
        if (previous.cycle != null && previous.cycle.confirm(previous, observed)) {
            return;
        }
        if (observed != null && observed.getType() == previous.source.getType()) {
            previous.place(observed);
        }
    }

    private static void schedulePlacements(List<Move> moves) {
        Map<Long, List<Move>> chunks = new LinkedHashMap<>();
        for (Move move : moves) {
            if (move.location == null) {
                continue;
            }
            Location location = move.location;
            long chunkKey = ((long) (location.getBlockX() >> 4) << 32) | (location.getBlockZ() >> 4 & 0xFFFFFFFFL);
            chunks.computeIfAbsent(chunkKey, unused -> new ArrayList<>()).add(move);
        }
        for (List<Move> group : chunks.values()) {
            for (Move move : group) {
                PENDING.put(move.location, move);
            }
            try {
                Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> validate(group), group.get(0).location, VALIDATION_TICKS);
            }
            catch (RuntimeException failure) {
                for (Move move : group) {
                    PENDING.remove(move.location, move);
                }
                group.get(0).cancelCycle();
                ErrorReporter.report(failure);
            }
        }
    }

    private static void validate(List<Move> group) {
        for (Move move : group) {
            if (PENDING.remove(move.location, move)) {
                move.validate();
            }
        }
    }

    static final class Move {
        final Location base;
        final BlockState source;
        final BlockState before;
        final BlockState replaced;
        final Location location;
        final PistonMoveReaction reaction;
        final String data;
        final long created;
        PistonCycle cycle;
        BlockState confirmed;

        Move(Location base, BlockState source, BlockState before, BlockState replaced, PistonMoveReaction reaction, long created) {
            this.base = base;
            this.source = source;
            this.before = before;
            this.replaced = replaced;
            this.location = before == null ? null : before.getLocation();
            this.reaction = reaction;
            this.created = created;
            this.data = source.getBlockData().getAsString();
        }

        void validate() {
            try {
                Block block = location.getBlock();
                if (cycle == null || !cycle.confirm(this, block.getState())) {
                    validateBlockPlace(ACTOR, before, block, replaced, source.getType(), -1, 0, data, false);
                }
            }
            catch (Exception failure) {
                cancelCycle();
                ErrorReporter.report(failure);
            }
        }

        void cancelCycle() {
            if (cycle != null) {
                cycle.close();
            }
        }

        void logBreak() {
            queueBlockBreak(ACTOR, source, source.getType(), data, source.getType(), 0, 7);
        }

        void place(BlockState state) {
            queueBlockPlace(ACTOR, state, source.getType(), replaced, source.getType(), -1, 0, data);
        }
    }

    public static void clearExpired(long now) {
        PistonCycle.expire(now);
        PENDING.values().removeIf(move -> now - move.created >= PENDING_TTL_MS);
    }

    static boolean canRead(Location location) {
        return !ConfigHandler.isFolia || (PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.isOwnedByCurrentRegion(
                location.getWorld(), location.getBlockX() >> 4, location.getBlockZ() >> 4));
    }

    public static void flushPending(World world) {
        PistonCycle.flush(world);
        if (world == null) {
            CacheHandler.pistonCache.clear();
        }
        else {
            String prefix = world.getUID() + ":";
            CacheHandler.pistonCache.keySet().removeIf(key -> key.startsWith(prefix));
        }
        PENDING.forEach((location, move) -> {
            if ((world == null || world.equals(location.getWorld())) && PENDING.remove(location, move)) {
                World target = location.getWorld();
                int chunkX = location.getBlockX() >> 4;
                int chunkZ = location.getBlockZ() >> 4;
                if (target != null && canRead(location) && target.isChunkLoaded(chunkX, chunkZ)) {
                    move.validate();
                }
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    protected void onWorldUnload(WorldUnloadEvent event) {
        flushPending(event.getWorld());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onBlockPistonExtend(BlockPistonExtendEvent event) {
        onBlockPiston(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    protected void onBlockPistonRetract(BlockPistonRetractEvent event) {
        onBlockPiston(event);
    }
}
