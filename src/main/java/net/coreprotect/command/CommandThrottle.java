package net.coreprotect.command;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.config.ConfigHandler;

public final class CommandThrottle {
    public static final long LOOKUP_MILLIS = 100L;
    public static final long LOOKUP_COMMAND_MILLIS = 50L;
    public static final long TELEPORT_MILLIS = 500L;
    public static final int PRUNE_THRESHOLD = 64;
    public static final long DEFAULT_MAX_IDLE_NANOS = TimeUnit.SECONDS.toNanos(60L);

    private static final Map<Object, Entry> LOOKUP = new ConcurrentHashMap<>();
    private static final Map<Object, Entry> TELEPORT = new ConcurrentHashMap<>();
    private static volatile LongSupplier nanoTimeSupplier = System::nanoTime;

    private CommandThrottle() {
    }

    public static Claim tryAcquire(CommandSender sender, long cooldownMillis) {
        return tryAcquireInternal(LOOKUP, key(sender), cooldownMillis);
    }

    public static Claim tryAcquire(String identity, long cooldownMillis) {
        return tryAcquireInternal(LOOKUP, identity, cooldownMillis);
    }

    public static Claim tryAcquireTeleport(CommandSender sender) {
        return tryAcquireTeleport(sender, TELEPORT_MILLIS);
    }

    public static Claim tryAcquireTeleport(CommandSender sender, long cooldownMillis) {
        return tryAcquireInternal(TELEPORT, key(sender), cooldownMillis);
    }

    public static Claim tryAcquire(Map<String, Object[]> throttleMap, String identity, long cooldownMillis) {
        Objects.requireNonNull(throttleMap, "throttleMap");
        Objects.requireNonNull(identity, "identity");
        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (throttleMap) {
            long nowMillis = System.currentTimeMillis();
            long nowNanos = nanoTimeSupplier.getAsLong();
            if (throttleMap.size() >= PRUNE_THRESHOLD) {
                pruneExpiredLocked(throttleMap, nowMillis, nowNanos, DEFAULT_MAX_IDLE_NANOS);
            }
            Object[] state = throttleMap.get(identity);
            if (isEntryThrottled(state, clampedCooldownMillis, cooldownNanos, nowMillis, nowNanos)) {
                return null;
            }
            Object[] active = new Object[] { Boolean.TRUE, nowMillis, nowNanos, cooldownNanos };
            throttleMap.put(identity, active);
            return new Claim(throttleMap, identity, active, cooldownNanos);
        }
    }

    public static boolean isThrottled(CommandSender sender, long cooldownMillis) {
        return isThrottledInternal(LOOKUP, key(sender), cooldownMillis);
    }

    public static boolean isThrottled(String identity, long cooldownMillis) {
        return isThrottledInternal(LOOKUP, identity, cooldownMillis);
    }

    public static boolean isTeleportThrottled(CommandSender sender, long cooldownMillis) {
        return isThrottledInternal(TELEPORT, key(sender), cooldownMillis);
    }

    public static boolean isTeleportThrottled(String identity, long cooldownMillis) {
        return isThrottledInternal(TELEPORT, identity, cooldownMillis);
    }

    public static boolean isThrottled(Map<String, Object[]> throttleMap, String identity, long cooldownMillis) {
        if (throttleMap == null || identity == null) {
            return false;
        }
        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (throttleMap) {
            Object[] state = throttleMap.get(identity);
            return isEntryThrottled(state, clampedCooldownMillis, cooldownNanos, System.currentTimeMillis(), nanoTimeSupplier.getAsLong());
        }
    }

    public static void recordTeleport(String identity) {
        recordCompletionInternal(TELEPORT, identity, TimeUnit.MILLISECONDS.toNanos(TELEPORT_MILLIS));
    }

    public static void recordCompletion(Map<String, Object[]> throttleMap, String identity, long cooldownNanos) {
        if (throttleMap == null || identity == null) {
            return;
        }
        synchronized (throttleMap) {
            long nowMillis = System.currentTimeMillis();
            long nowNanos = nanoTimeSupplier.getAsLong();
            if (throttleMap.size() >= PRUNE_THRESHOLD) {
                pruneExpiredLocked(throttleMap, nowMillis, nowNanos, DEFAULT_MAX_IDLE_NANOS);
            }
            throttleMap.put(identity, new Object[] { Boolean.FALSE, nowMillis, nowNanos, Math.max(0L, cooldownNanos) });
        }
    }

    public static void clearConnection(Player player) {
        if (player == null) {
            return;
        }
        ConnectionKey key = new ConnectionKey(player);
        synchronized (LOOKUP) {
            LOOKUP.remove(key);
        }
        synchronized (TELEPORT) {
            TELEPORT.remove(key);
        }
    }

    public static void forgetSender(CommandSender sender) {
        Object key = key(sender);
        if (key == null) {
            return;
        }
        synchronized (LOOKUP) {
            LOOKUP.remove(key);
        }
        synchronized (TELEPORT) {
            TELEPORT.remove(key);
        }
    }

    public static void forgetPlayer(String identity) {
        if (identity == null) {
            return;
        }
        synchronized (LOOKUP) {
            LOOKUP.remove(identity);
        }
        synchronized (TELEPORT) {
            TELEPORT.remove(identity);
        }
        Map<String, Object[]> lookupMap = ConfigHandler.lookupThrottle;
        if (lookupMap != null) {
            synchronized (lookupMap) {
                lookupMap.remove(identity);
            }
        }
        Map<String, Object[]> teleportMap = ConfigHandler.teleportThrottle;
        if (teleportMap != null) {
            synchronized (teleportMap) {
                teleportMap.remove(identity);
            }
        }
    }

    public static void pruneExpired(long idleThresholdNanos) {
        long clampedThreshold = Math.max(0L, idleThresholdNanos);
        long nowNanos = nanoTimeSupplier.getAsLong();
        synchronized (LOOKUP) {
            pruneExpiredLocked(LOOKUP, nowNanos, clampedThreshold);
        }
        synchronized (TELEPORT) {
            pruneExpiredLocked(TELEPORT, nowNanos, clampedThreshold);
        }
        pruneExpired(ConfigHandler.lookupThrottle, clampedThreshold);
        pruneExpired(ConfigHandler.teleportThrottle, clampedThreshold);
    }

    public static void pruneExpired(Map<String, Object[]> throttleMap, long idleThresholdNanos) {
        if (throttleMap == null) {
            return;
        }
        synchronized (throttleMap) {
            pruneExpiredLocked(throttleMap, System.currentTimeMillis(), nanoTimeSupplier.getAsLong(), Math.max(0L, idleThresholdNanos));
        }
    }

    public static void clearLookup() {
        synchronized (LOOKUP) {
            LOOKUP.clear();
        }
        Map<String, Object[]> lookupMap = ConfigHandler.lookupThrottle;
        if (lookupMap != null) {
            synchronized (lookupMap) {
                lookupMap.clear();
            }
        }
    }

    public static void clear() {
        synchronized (LOOKUP) {
            LOOKUP.clear();
        }
        synchronized (TELEPORT) {
            TELEPORT.clear();
        }
        Map<String, Object[]> lookupMap = ConfigHandler.lookupThrottle;
        if (lookupMap != null) {
            synchronized (lookupMap) {
                lookupMap.clear();
            }
        }
        Map<String, Object[]> teleportMap = ConfigHandler.teleportThrottle;
        if (teleportMap != null) {
            synchronized (teleportMap) {
                teleportMap.clear();
            }
        }
    }

    public static void setNanoTimeSupplierForTesting(LongSupplier supplier) {
        nanoTimeSupplier = supplier != null ? supplier : System::nanoTime;
    }

    public static void resetNanoTimeSupplierForTesting() {
        nanoTimeSupplier = System::nanoTime;
    }

    public static int lookupSizeForTesting() {
        synchronized (LOOKUP) {
            return LOOKUP.size();
        }
    }

    public static int teleportSizeForTesting() {
        synchronized (TELEPORT) {
            return TELEPORT.size();
        }
    }

    public static boolean isLookupActiveForTesting(CommandSender sender) {
        return isActiveInternal(LOOKUP, key(sender));
    }

    public static boolean isLookupActiveForTesting(String identity) {
        return isActiveInternal(LOOKUP, identity);
    }

    public static boolean hasLookupEntryForTesting(CommandSender sender) {
        return hasEntryInternal(LOOKUP, key(sender));
    }

    public static boolean hasLookupEntryForTesting(String identity) {
        return hasEntryInternal(LOOKUP, identity);
    }

    public static boolean hasTeleportEntryForTesting(CommandSender sender) {
        return hasEntryInternal(TELEPORT, key(sender));
    }

    public static boolean hasTeleportEntryForTesting(String identity) {
        return hasEntryInternal(TELEPORT, identity);
    }

    private static boolean isActiveInternal(Map<Object, Entry> entries, Object key) {
        if (key == null) {
            return false;
        }
        synchronized (entries) {
            Entry entry = entries.get(key);
            return entry != null && entry.active;
        }
    }

    private static boolean hasEntryInternal(Map<Object, Entry> entries, Object key) {
        if (key == null) {
            return false;
        }
        synchronized (entries) {
            return entries.containsKey(key);
        }
    }

    private static Claim tryAcquireInternal(Map<Object, Entry> entries, Object key, long cooldownMillis) {
        if (key == null) {
            return null;
        }
        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (entries) {
            long nowNanos = nanoTimeSupplier.getAsLong();
            if (entries.size() >= PRUNE_THRESHOLD) {
                pruneExpiredLocked(entries, nowNanos, DEFAULT_MAX_IDLE_NANOS);
            }
            Entry existing = entries.get(key);
            if (isEntryThrottledLocked(existing, clampedCooldownMillis, cooldownNanos, nowNanos)) {
                return null;
            }
            Entry created = new Entry(true, nowNanos, cooldownNanos);
            entries.put(key, created);
            return new Claim(entries, key, created, cooldownNanos);
        }
    }

    private static boolean isThrottledInternal(Map<Object, Entry> entries, Object key, long cooldownMillis) {
        if (key == null) {
            return false;
        }
        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (entries) {
            Entry existing = entries.get(key);
            return isEntryThrottledLocked(existing, clampedCooldownMillis, cooldownNanos, nanoTimeSupplier.getAsLong());
        }
    }

    private static void recordCompletionInternal(Map<Object, Entry> entries, Object key, long cooldownNanos) {
        if (key == null) {
            return;
        }
        synchronized (entries) {
            long nowNanos = nanoTimeSupplier.getAsLong();
            if (entries.size() >= PRUNE_THRESHOLD) {
                pruneExpiredLocked(entries, nowNanos, DEFAULT_MAX_IDLE_NANOS);
            }
            entries.put(key, new Entry(false, nowNanos, Math.max(0L, cooldownNanos)));
        }
    }

    private static boolean isEntryThrottledLocked(Entry entry, long cooldownMillis, long cooldownNanos, long nowNanos) {
        if (entry == null) {
            return false;
        }
        if (entry.active) {
            return true;
        }
        if (cooldownMillis <= 0L) {
            return false;
        }
        return (nowNanos - entry.updatedAtNanos) < cooldownNanos;
    }

    private static void pruneExpiredLocked(Map<Object, Entry> entries, long nowNanos, long idleThresholdNanos) {
        entries.entrySet().removeIf(mapEntry -> {
            Entry entry = mapEntry.getValue();
            if (entry == null) {
                return true;
            }
            if (entry.active) {
                return false;
            }
            long retentionNanos = Math.max(entry.cooldownNanos, idleThresholdNanos);
            return (nowNanos - entry.updatedAtNanos) >= retentionNanos;
        });
    }

    private static Object key(CommandSender sender) {
        if (sender == null) {
            return null;
        }
        if (sender instanceof Player) {
            return new ConnectionKey((Player) sender);
        }
        if (sender instanceof BlockCommandSender) {
            Block block = ((BlockCommandSender) sender).getBlock();
            if (block != null) {
                World world = block.getWorld();
                Object worldKey = world != null ? (world.getUID() != null ? world.getUID() : world.getName()) : null;
                return new BlockSenderKey(worldKey, block.getX(), block.getY(), block.getZ());
            }
        }
        String name = sender.getName();
        return name == null ? "" : name;
    }

    private static boolean isEntryThrottled(Object[] state, long cooldownMillis, long cooldownNanos, long nowMillis, long nowNanos) {
        if (state == null || state.length == 0) {
            return false;
        }
        if (Boolean.TRUE.equals(state[0])) {
            return true;
        }
        if (cooldownMillis <= 0L) {
            return false;
        }
        if (state.length >= 3 && state[2] instanceof Long) {
            return (nowNanos - (Long) state[2]) < cooldownNanos;
        }
        if (state.length >= 2 && state[1] instanceof Long) {
            return (nowMillis - (Long) state[1]) < cooldownMillis;
        }
        return false;
    }

    private static void pruneExpiredLocked(Map<String, Object[]> throttleMap, long nowMillis, long nowNanos, long idleThresholdNanos) {
        long idleThresholdMillis = TimeUnit.NANOSECONDS.toMillis(idleThresholdNanos);
        throttleMap.entrySet().removeIf(entry -> {
            Object[] state = entry.getValue();
            if (state == null || state.length < 2) {
                return true;
            }
            if (Boolean.TRUE.equals(state[0])) {
                return false;
            }
            if (state.length >= 3 && state[2] instanceof Long) {
                long entryCooldownNanos = (state.length >= 4 && state[3] instanceof Long) ? (Long) state[3] : 0L;
                long retentionNanos = Math.max(entryCooldownNanos, idleThresholdNanos);
                return (nowNanos - (Long) state[2]) >= retentionNanos;
            }
            if (!(state[1] instanceof Long)) {
                return true;
            }
            return (nowMillis - (Long) state[1]) > idleThresholdMillis;
        });
    }

    private static final class Entry {
        private boolean active;
        private long updatedAtNanos;
        private long cooldownNanos;

        private Entry(boolean active, long updatedAtNanos, long cooldownNanos) {
            this.active = active;
            this.updatedAtNanos = updatedAtNanos;
            this.cooldownNanos = cooldownNanos;
        }
    }

    private static final class ConnectionKey {
        private final Player player;

        private ConnectionKey(Player player) {
            this.player = player;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ConnectionKey)) {
                return false;
            }
            return this.player == ((ConnectionKey) obj).player;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(player);
        }
    }

    private static final class BlockSenderKey {
        private final Object worldKey;
        private final int x;
        private final int y;
        private final int z;

        private BlockSenderKey(Object worldKey, int x, int y, int z) {
            this.worldKey = worldKey;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof BlockSenderKey)) {
                return false;
            }
            BlockSenderKey other = (BlockSenderKey) obj;
            return x == other.x && y == other.y && z == other.z && Objects.equals(worldKey, other.worldKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(worldKey, x, y, z);
        }
    }

    public static final class Claim implements AutoCloseable {
        private final Map<Object, Entry> entries;
        private final Object key;
        private final Entry entry;
        private final Map<String, Object[]> throttleMap;
        private final String identity;
        private final Object[] legacyEntry;
        private final long cooldownNanos;

        private Claim(Map<Object, Entry> entries, Object key, Entry entry, long cooldownNanos) {
            this.entries = entries;
            this.key = key;
            this.entry = entry;
            this.throttleMap = null;
            this.identity = null;
            this.legacyEntry = null;
            this.cooldownNanos = cooldownNanos;
        }

        private Claim(Map<String, Object[]> throttleMap, String identity, Object[] legacyEntry, long cooldownNanos) {
            this.entries = null;
            this.key = null;
            this.entry = null;
            this.throttleMap = throttleMap;
            this.identity = identity;
            this.legacyEntry = legacyEntry;
            this.cooldownNanos = cooldownNanos;
        }

        public boolean isCurrent() {
            if (entries != null) {
                synchronized (entries) {
                    return entries.get(key) == entry;
                }
            }
            synchronized (throttleMap) {
                return throttleMap.get(identity) == legacyEntry;
            }
        }

        public void cancel() {
            if (entries != null) {
                synchronized (entries) {
                    if (entries.get(key) == entry && entry.active) {
                        entries.remove(key);
                    }
                }
                return;
            }
            synchronized (throttleMap) {
                if (throttleMap.get(identity) == legacyEntry && Boolean.TRUE.equals(legacyEntry[0])) {
                    throttleMap.remove(identity);
                }
            }
        }

        @Override
        public void close() {
            if (entries != null) {
                synchronized (entries) {
                    if (entries.get(key) == entry && entry.active) {
                        long nowNanos = nanoTimeSupplier.getAsLong();
                        entry.active = false;
                        entry.updatedAtNanos = nowNanos;
                        entry.cooldownNanos = cooldownNanos;
                        if (entries.size() >= PRUNE_THRESHOLD) {
                            pruneExpiredLocked(entries, nowNanos, DEFAULT_MAX_IDLE_NANOS);
                        }
                    }
                }
                return;
            }
            synchronized (throttleMap) {
                if (throttleMap.get(identity) == legacyEntry && Boolean.TRUE.equals(legacyEntry[0])) {
                    long nowMillis = System.currentTimeMillis();
                    long nowNanos = nanoTimeSupplier.getAsLong();
                    throttleMap.put(identity, new Object[] { Boolean.FALSE, nowMillis, nowNanos, cooldownNanos });
                    if (throttleMap.size() >= PRUNE_THRESHOLD) {
                        pruneExpiredLocked(throttleMap, nowMillis, nowNanos, DEFAULT_MAX_IDLE_NANOS);
                    }
                }
            }
        }
    }
}
