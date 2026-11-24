package net.coreprotect.utility;

import java.util.Objects;

import org.bukkit.command.CommandSender;

import net.coreprotect.command.CommandThrottle;
import net.coreprotect.config.ConfigHandler;

public final class LookupThrottle {
    private static final ThreadLocal<Claim> CURRENT_LOOKUP = new ThreadLocal<>();

    private LookupThrottle() {
    }

    public static Claim acquire(CommandSender sender, long cooldownMillis) {
        if (sender == null) {
            return null;
        }
        CommandThrottle.Claim claim = CommandThrottle.tryAcquire(sender, cooldownMillis);
        return claim == null ? null : new Claim(sender.getName(), claim);
    }

    public static Claim acquire(String name, long cooldownMillis) {
        CommandThrottle.Claim claim = CommandThrottle.tryAcquire(name, cooldownMillis);
        return claim == null ? null : new Claim(name, claim);
    }

    public static void publish(String name, Runnable update) {
        Object lock = ConfigHandler.lookupThrottle != null ? ConfigHandler.lookupThrottle : LookupThrottle.class;
        synchronized (lock) {
            Claim claim = CURRENT_LOOKUP.get();
            if (claim == null || (Objects.equals(claim.name, name) && claim.isCurrent())) {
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
