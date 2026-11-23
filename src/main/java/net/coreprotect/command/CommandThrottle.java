package net.coreprotect.command;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import net.coreprotect.config.ConfigHandler;

public final class CommandThrottle {
    public static final long LOOKUP_MILLIS = 100L;
    public static final long LOOKUP_COMMAND_MILLIS = 50L;
    public static final long TELEPORT_MILLIS = 500L;
    public static final int PRUNE_THRESHOLD = 64;
    public static final long DEFAULT_MAX_IDLE_NANOS = TimeUnit.SECONDS.toNanos(60L);

    private CommandThrottle() {
    }

    public static Claim tryAcquire(String identity, long cooldownMillis) {
        return tryAcquire(ConfigHandler.lookupThrottle, identity, cooldownMillis);
    }

    public static Claim tryAcquire(Map<String, Object[]> throttleMap, String identity, long cooldownMillis) {
        Objects.requireNonNull(throttleMap, "throttleMap");
        Objects.requireNonNull(identity, "identity");
        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (throttleMap) {
            long nowMillis = System.currentTimeMillis();
            long nowNanos = System.nanoTime();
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

    public static boolean isThrottled(String identity, long cooldownMillis) {
        return isThrottled(ConfigHandler.lookupThrottle, identity, cooldownMillis);
    }

    public static boolean isTeleportThrottled(String identity, long cooldownMillis) {
        return isThrottled(ConfigHandler.teleportThrottle, identity, cooldownMillis);
    }

    public static boolean isThrottled(Map<String, Object[]> throttleMap, String identity, long cooldownMillis) {
        if (throttleMap == null || identity == null) {
            return false;
        }
        long clampedCooldownMillis = Math.max(0L, cooldownMillis);
        long cooldownNanos = TimeUnit.MILLISECONDS.toNanos(clampedCooldownMillis);
        synchronized (throttleMap) {
            Object[] state = throttleMap.get(identity);
            return isEntryThrottled(state, clampedCooldownMillis, cooldownNanos, System.currentTimeMillis(), System.nanoTime());
        }
    }

    public static void recordTeleport(String identity) {
        recordCompletion(ConfigHandler.teleportThrottle, identity, TimeUnit.MILLISECONDS.toNanos(TELEPORT_MILLIS));
    }

    public static void recordCompletion(Map<String, Object[]> throttleMap, String identity, long cooldownNanos) {
        if (throttleMap == null || identity == null) {
            return;
        }
        synchronized (throttleMap) {
            long nowMillis = System.currentTimeMillis();
            long nowNanos = System.nanoTime();
            if (throttleMap.size() >= PRUNE_THRESHOLD) {
                pruneExpiredLocked(throttleMap, nowMillis, nowNanos, DEFAULT_MAX_IDLE_NANOS);
            }
            throttleMap.put(identity, new Object[] { Boolean.FALSE, nowMillis, nowNanos, Math.max(0L, cooldownNanos) });
        }
    }

    public static void forgetPlayer(String identity) {
        if (identity == null) {
            return;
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
        pruneExpired(ConfigHandler.lookupThrottle, idleThresholdNanos);
    }

    public static void pruneExpired(Map<String, Object[]> throttleMap, long idleThresholdNanos) {
        if (throttleMap == null) {
            return;
        }
        synchronized (throttleMap) {
            pruneExpiredLocked(throttleMap, System.currentTimeMillis(), System.nanoTime(), Math.max(0L, idleThresholdNanos));
        }
    }

    public static void clear() {
        Map<String, Object[]> lookupMap = ConfigHandler.lookupThrottle;
        if (lookupMap != null) {
            synchronized (lookupMap) {
                lookupMap.clear();
            }
        }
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

    public static final class Claim implements AutoCloseable {
        private final Map<String, Object[]> throttleMap;
        private final String identity;
        private final Object[] entry;
        private final long cooldownNanos;

        private Claim(Map<String, Object[]> throttleMap, String identity, Object[] entry, long cooldownNanos) {
            this.throttleMap = throttleMap;
            this.identity = identity;
            this.entry = entry;
            this.cooldownNanos = cooldownNanos;
        }

        public boolean isCurrent() {
            synchronized (throttleMap) {
                return throttleMap.get(identity) == entry;
            }
        }

        @Override
        public void close() {
            synchronized (throttleMap) {
                if (isCurrent()) {
                    throttleMap.put(identity, new Object[] { Boolean.FALSE, System.currentTimeMillis(), System.nanoTime(), cooldownNanos });
                }
            }
        }
    }
}
