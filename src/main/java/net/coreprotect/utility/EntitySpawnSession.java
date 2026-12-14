package net.coreprotect.utility;

import java.util.function.BooleanSupplier;

public final class EntitySpawnSession {

    static final Object LOCK = new Object();
    private static volatile long session = 1L;

    private EntitySpawnSession() {
        throw new IllegalStateException("Utility class");
    }

    public static long current() {
        return session;
    }

    static long advance() {
        synchronized (LOCK) {
            return ++session;
        }
    }

    public static boolean tryCommit(long expectedSession, BooleanSupplier action) {
        synchronized (LOCK) {
            if (session != expectedSession) {
                return false;
            }
            return action.getAsBoolean();
        }
    }

    public static void applyCommit(long expectedSession, Runnable action) {
        synchronized (LOCK) {
            if (session == expectedSession) {
                action.run();
            }
        }
    }
}
