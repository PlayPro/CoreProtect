package net.coreprotect.utility;

import net.coreprotect.command.CommandThrottle;
import net.coreprotect.config.ConfigHandler;

public final class LookupThrottle {
    private static final ThreadLocal<Claim> CURRENT_LOOKUP = new ThreadLocal<>();

    private LookupThrottle() {
    }

    public static Claim acquire(String name, long cooldownMillis) {
        CommandThrottle.Claim claim = CommandThrottle.tryAcquire(name, cooldownMillis);
        return claim == null ? null : new Claim(name, claim);
    }

    public static void publish(String name, Runnable update) {
        synchronized (ConfigHandler.lookupThrottle) {
            Claim claim = CURRENT_LOOKUP.get();
            if (claim == null || (claim.name.equals(name) && claim.isCurrent())) {
                update.run();
            }
        }
    }

    public static final class Claim implements AutoCloseable {
        private final String name;
        private final CommandThrottle.Claim delegate;

        private Claim(String name, CommandThrottle.Claim delegate) {
            this.name = name;
            this.delegate = delegate;
        }

        public boolean isCurrent() {
            return delegate.isCurrent();
        }

        public void runLookup(Runnable action) {
            if (!isCurrent()) {
                return;
            }
            CURRENT_LOOKUP.set(this);
            try {
                action.run();
            }
            finally {
                CURRENT_LOOKUP.remove();
                close();
            }
        }

        @Override
        public void close() {
            delegate.close();
        }
    }
}
