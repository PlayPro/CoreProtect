package net.coreprotect.database.rollback;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;

public final class RollbackSectionLoader implements AutoCloseable {

    private static final ConcurrentHashMap<ChunkPinKey, AtomicInteger> GLOBAL_PINS = new ConcurrentHashMap<>();

    private final Plugin plugin;
    private final boolean folia;
    private final Set<Pin> ownedPins = ConcurrentHashMap.newKeySet();
    private final Map<ChunkPinKey, Pin> prefetchPins = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    public RollbackSectionLoader(Plugin plugin) {
        this(plugin, ConfigHandler.isFolia);
    }

    RollbackSectionLoader(Plugin plugin, boolean folia) {
        this.plugin = plugin;
        this.folia = folia;
    }

    public Pin pin(World world, int chunkX, int chunkZ) {
        if (world == null || closed.get()) {
            return Pin.NOOP;
        }
        ChunkPinKey key = new ChunkPinKey(world, chunkX, chunkZ);
        GLOBAL_PINS.compute(key, (ignored, count) -> {
            if (count == null) {
                acquireTicket(world, chunkX, chunkZ);
                return new AtomicInteger(1);
            }
            count.incrementAndGet();
            return count;
        });

        Pin pin = new Pin(this, key, world, chunkX, chunkZ);
        ownedPins.add(pin);
        if (closed.get()) {
            pin.close();
            return Pin.NOOP;
        }
        return pin;
    }

    public Pin prefetchAndPin(World world, int chunkX, int chunkZ) {
        if (world == null || closed.get()) {
            return Pin.NOOP;
        }
        ChunkPinKey key = new ChunkPinKey(world, chunkX, chunkZ);
        Pin pin = prefetchPins.computeIfAbsent(key, ignored -> pin(world, chunkX, chunkZ));
        if (closed.get()) {
            prefetchPins.remove(key, pin);
            pin.close();
            return Pin.NOOP;
        }
        if (PaperAdapter.ADAPTER != null) {
            try {
                PaperAdapter.ADAPTER.prefetchChunk(world, chunkX, chunkZ);
            }
            catch (RuntimeException | LinkageError ignored) {
                // Best-effort async chunk prefetch; synchronous chunk load remains fallback.
            }
        }
        return pin;
    }

    public void releasePrefetch(World world, int chunkX, int chunkZ) {
        if (world == null) {
            return;
        }
        ChunkPinKey key = new ChunkPinKey(world, chunkX, chunkZ);
        Pin pin = prefetchPins.remove(key);
        if (pin != null) {
            pin.close();
        }
    }

    @Override
    public void close() {
        closed.set(true);
        prefetchPins.clear();
        for (Pin pin : new ArrayList<>(ownedPins)) {
            pin.close();
        }
    }

    static int activePinCount(World world, int chunkX, int chunkZ) {
        if (world == null) {
            return 0;
        }
        AtomicInteger count = GLOBAL_PINS.get(new ChunkPinKey(world, chunkX, chunkZ));
        return count == null ? 0 : count.get();
    }

    static void clearPinsForTesting() {
        GLOBAL_PINS.clear();
    }

    private void release(Pin pin) {
        ownedPins.remove(pin);
        GLOBAL_PINS.computeIfPresent(pin.key, (ignored, count) -> {
            if (count.decrementAndGet() <= 0) {
                releaseTicket(pin.world, pin.chunkX, pin.chunkZ);
                return null;
            }
            return count;
        });
    }

    private boolean isPluginEnabled() {
        if (plugin == null) {
            return false;
        }
        try {
            return plugin.isEnabled();
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private void acquireTicket(World world, int chunkX, int chunkZ) {
        if (!isPluginEnabled()) {
            return;
        }
        if (folia && PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, chunkX, chunkZ)) {
            scheduleRegionTicketTask(world, chunkX, chunkZ, () -> safeAddTicket(world, chunkX, chunkZ));
            return;
        }
        safeAddTicket(world, chunkX, chunkZ);
    }

    private void releaseTicket(World world, int chunkX, int chunkZ) {
        if (!isPluginEnabled()) {
            return;
        }
        if (folia && PaperAdapter.ADAPTER != null && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, chunkX, chunkZ)) {
            scheduleRegionTicketTask(world, chunkX, chunkZ, () -> safeRemoveTicket(world, chunkX, chunkZ));
            return;
        }
        safeRemoveTicket(world, chunkX, chunkZ);
    }

    private void scheduleRegionTicketTask(World world, int chunkX, int chunkZ, Runnable task) {
        if (!isPluginEnabled()) {
            return;
        }
        try {
            Location chunkLocation = new Location(world, (chunkX << 4), 0, (chunkZ << 4));
            if (plugin instanceof CoreProtect) {
                Scheduler.scheduleSyncDelayedTask((CoreProtect) plugin, task, chunkLocation, 0);
            }
            else if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.scheduleSyncDelayedTask(plugin, task, null, chunkLocation, 0);
            }
        }
        catch (RuntimeException | LinkageError ignored) {
            // Plugin disabling or unsupported test scheduler; Bukkit clears plugin tickets on disable.
        }
    }

    private void safeAddTicket(World world, int chunkX, int chunkZ) {
        if (!isPluginEnabled()) {
            return;
        }
        try {
            world.addPluginChunkTicket(chunkX, chunkZ, plugin);
        }
        catch (RuntimeException | LinkageError ignored) {
            // Handles MockBukkit UnimplementedOperationException (TestAbortedException) and disabled plugins.
        }
    }

    private void safeRemoveTicket(World world, int chunkX, int chunkZ) {
        AtomicInteger activeCount = GLOBAL_PINS.get(new ChunkPinKey(world, chunkX, chunkZ));
        if (!isPluginEnabled() || (activeCount != null && activeCount.get() > 0)) {
            return;
        }
        try {
            world.removePluginChunkTicket(chunkX, chunkZ, plugin);
        }
        catch (RuntimeException | LinkageError ignored) {
            // Handles MockBukkit UnimplementedOperationException (TestAbortedException) and disabled plugins.
        }
    }

    public static final class Pin implements AutoCloseable {
        private static final Pin NOOP = new Pin();

        private final RollbackSectionLoader loader;
        private final ChunkPinKey key;
        private final World world;
        private final int chunkX;
        private final int chunkZ;
        private final AtomicBoolean released;

        private Pin() {
            this.loader = null;
            this.key = null;
            this.world = null;
            this.chunkX = 0;
            this.chunkZ = 0;
            this.released = new AtomicBoolean(true);
        }

        private Pin(RollbackSectionLoader loader, ChunkPinKey key, World world, int chunkX, int chunkZ) {
            this.loader = loader;
            this.key = key;
            this.world = world;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.released = new AtomicBoolean(false);
        }

        @Override
        public void close() {
            if (loader != null && released.compareAndSet(false, true)) {
                loader.release(this);
            }
        }
    }

    private static final class ChunkPinKey {
        private final Object worldKey;
        private final int chunkX;
        private final int chunkZ;

        private ChunkPinKey(World world, int chunkX, int chunkZ) {
            UUID uid = safeUid(world);
            this.worldKey = uid != null ? uid : new IdentityWorldKey(world);
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
        }

        private static UUID safeUid(World world) {
            try {
                return world.getUID();
            }
            catch (RuntimeException | LinkageError ignored) {
                return null;
            }
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ChunkPinKey)) {
                return false;
            }
            ChunkPinKey other = (ChunkPinKey) obj;
            return chunkX == other.chunkX && chunkZ == other.chunkZ && Objects.equals(worldKey, other.worldKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(worldKey, chunkX, chunkZ);
        }
    }

    private static final class IdentityWorldKey {
        private final World world;
        private final int hash;

        private IdentityWorldKey(World world) {
            this.world = world;
            this.hash = System.identityHashCode(world);
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof IdentityWorldKey && this.world == ((IdentityWorldKey) obj).world;
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
