package net.coreprotect.listener.block;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Waterlogged;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.listener.block.BlockPistonListener.Move;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ErrorReporter;

final class PistonCycle {

    private static final int TICK_MILLIS = 50;
    private static final int RETURN_TICKS = 20;
    private static final long IDLE_MILLIS = 30_000L;
    private static final BlockFace[] NEIGHBORS = { BlockFace.EAST, BlockFace.WEST, BlockFace.SOUTH, BlockFace.NORTH, BlockFace.UP, BlockFace.DOWN };
    private static final Map<Location, PistonCycle> WATCHED = new ConcurrentHashMap<>();

    private final Location base;
    private final BlockFace direction;
    private final String signature;
    private final Set<Location> positions = new HashSet<>();
    private final List<Location> vacatedByPush = new ArrayList<>();
    private final List<Location> vacatedByPull = new ArrayList<>();
    private final Location head;
    private final LongSupplier clock;
    private final long started;
    private long lastPush;
    private boolean timerPending;
    private long lastMovement;
    private long completed;
    private boolean extended;
    private boolean closed;
    private List<Move> validating;
    private List<Move> heldPush;
    private int remaining;

    private PistonCycle(Location base, BlockFace direction, String signature, List<Move> moves, LongSupplier clock, long now) {
        this.base = base;
        this.direction = direction;
        this.signature = signature;
        this.clock = clock;
        this.started = now;
        this.lastMovement = now;
        this.head = base.clone().add(direction.getModX(), direction.getModY(), direction.getModZ());
        positions.add(base);
        for (Move move : moves) {
            Location source = move.source.getLocation();
            if (positions.add(source)) {
                vacatedByPush.add(source);
            }
            else {
                vacatedByPull.remove(source);
            }
            if (positions.add(move.location)) {
                vacatedByPull.add(move.location);
            }
            else {
                vacatedByPush.remove(move.location);
            }
        }
    }

    static boolean begin(Location base, BlockFace movement, boolean retracting, String signature, List<Move> moves, Set<Block> recorded, boolean enabled, LongSupplier clock) {
        if (!enabled) {
            interrupt(base, null);
            return false;
        }
        long now = clock.getAsLong();
        PistonCycle cycle = WATCHED.get(base);
        if (cycle != null && (!cycle.base.equals(base) || !cycle.matches(movement, retracting, signature, now))) {
            cycle.close();
            cycle = null;
        }
        if (retracting && cycle == null) {
            return false;
        }
        if (!reversible(moves, recorded)) {
            if (cycle != null) {
                cycle.close();
            }
            return false;
        }

        if (cycle == null) {
            cycle = new PistonCycle(base, movement, signature, moves, clock, now);
            if (!cycle.watch()) {
                return false;
            }
        }
        return cycle.beginStroke(moves, now);
    }

    private synchronized boolean watch() {
        for (Location position : positions) {
            if (WATCHED.putIfAbsent(position, this) != null) {
                close();
                return false;
            }
        }
        return true;
    }

    private static boolean reversible(List<Move> moves, Set<Block> recorded) {
        for (Move move : moves) {
            BlockState source = move.source;
            Material type = source.getType();
            if (move.reaction != PistonMoveReaction.MOVE || move.replaced != null || source instanceof TileState
                    || type.hasGravity() || BlockUtils.isAir(type) || type == Material.MOVING_PISTON
                    || BlockGroup.CONTAINERS.contains(type) || BlockGroup.LOGGED_BY_LOWER_HALF.contains(type)
                    || (source.getBlockData() instanceof Waterlogged && ((Waterlogged) source.getBlockData()).isWaterlogged())) {
                return false;
            }
        }
        for (Block block : recorded) {
            for (int i = 0; i < NEIGHBORS.length; i++) {
                Block adjacent = block.getRelative(NEIGHBORS[i]);
                if (recorded.contains(adjacent)) {
                    continue;
                }
                Material type = adjacent.getType();
                int scan = i + 1;
                if (BlockUtil.tracksAttachment(type, scan) || BlockGroup.VERTICAL.contains(type) || type == Material.SCAFFOLDING
                        || (scan == BlockUtil.TOP && (type.hasGravity() || BukkitAdapter.ADAPTER.isSuspiciousBlock(type)))) {
                    return false;
                }
            }
        }
        return true;
    }

    private synchronized boolean matches(BlockFace movement, boolean retracting, String key, long now) {
        return !closed && validating == null && extended == retracting && signature.equals(key)
                && movement == (retracting ? direction.getOppositeFace() : direction)
                && now >= lastMovement && now - lastMovement < IDLE_MILLIS;
    }

    private synchronized boolean beginStroke(List<Move> moves, long now) {
        if (closed) {
            return false;
        }
        if (completed > 0 && !extended) {
            lastPush = now;
            if (!timerPending && !scheduleTimeout(RETURN_TICKS)) {
                return false;
            }
        }
        validating = moves;
        remaining = moves.size();
        lastMovement = now;
        for (Move move : moves) {
            move.cycle = this;
        }
        return completed > 0;
    }

    private boolean endpointsClear() {
        for (Location location : extended ? vacatedByPull : vacatedByPush) {
            if (!BlockPistonListener.canRead(location)) {
                return false;
            }
            Material type = location.getBlock().getType();
            if (!BlockUtils.isAir(type) && (extended || !location.equals(head) || type != Material.PISTON_HEAD)) {
                return false;
            }
        }
        return true;
    }

    synchronized boolean confirm(Move move, BlockState observed) {
        if (closed) {
            return false;
        }
        if (observed == null || observed.getType() != move.source.getType() || !move.data.equals(observed.getBlockData().getAsString())
                || (remaining == 1 && !endpointsClear())) {
            close();
            return false;
        }
        boolean held = completed > 0;
        move.confirmed = observed;
        if (--remaining == 0) {
            if (extended) {
                heldPush = null;
                completed++;
            }
            else if (held) {
                heldPush = validating;
            }
            extended = !extended;
            validating = null;
        }
        return held;
    }

    static void interrupt(Location location, Location piston) {
        PistonCycle owner = WATCHED.get(location);
        if (owner != null && !owner.base.equals(piston)) {
            CacheHandler.pistonCache.remove(CacheHandler.locationKey(owner.base));
            owner.close();
        }
    }

    static boolean active() {
        return !WATCHED.isEmpty();
    }

    private boolean scheduleTimeout(int ticks) {
        try {
            timerPending = true;
            Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), this::expirePush, base, ticks);
            return true;
        }
        catch (RuntimeException failure) {
            close();
            ErrorReporter.report(failure);
            return false;
        }
    }

    private synchronized void expirePush() {
        timerPending = false;
        if (closed || (heldPush == null && validating == null)) {
            return;
        }
        long elapsed = clock.getAsLong() - lastPush;
        if (elapsed < 0 || elapsed >= RETURN_TICKS * TICK_MILLIS) {
            close();
        }
        else {
            scheduleTimeout(RETURN_TICKS - (int) (elapsed / TICK_MILLIS));
        }
    }

    static void expire(long now) {
        WATCHED.forEach((position, cycle) -> {
            if (position.equals(cycle.base)) {
                synchronized (cycle) {
                    if (now - cycle.lastMovement >= IDLE_MILLIS) {
                        cycle.close();
                    }
                }
            }
        });
    }

    static void flush(World world) {
        WATCHED.forEach((position, cycle) -> {
            if (position.equals(cycle.base) && (world == null || world.equals(position.getWorld()))) {
                cycle.close();
            }
        });
    }

    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (Location position : positions) {
            WATCHED.remove(position, this);
        }
        if (completed > 0) {
            release(heldPush);
            release(validating);
        }
        if (completed > 1) {
            Logger.getLogger(BlockPistonListener.class.getName()).fine(() -> "Skipped " + (completed - 1)
                    + " repeated piston cycles at " + base + " between " + started + " and " + lastMovement);
        }
    }

    private static void release(List<Move> stroke) {
        if (stroke == null) {
            return;
        }
        for (Move move : stroke) {
            move.logBreak();
        }
        for (Move move : stroke) {
            if (move.confirmed != null) {
                move.place(move.confirmed);
            }
        }
    }
}
