package net.coreprotect.database.rollback;

import java.util.concurrent.atomic.AtomicBoolean;

import org.bukkit.Location;
import org.bukkit.World;

import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;

public final class RollbackDiagnostics {

    private final String actor;
    private final String operation;
    private final AtomicBoolean reported = new AtomicBoolean();

    public RollbackDiagnostics(String actor, int rollbackType, int preview) {
        this(actor, resolveOperation(rollbackType, preview));
    }

    public RollbackDiagnostics(String actor, String operation) {
        this.actor = (actor == null || actor.isEmpty()) ? "#server" : actor;
        this.operation = (operation == null || operation.isEmpty()) ? "rollback" : operation;
    }

    public boolean report(String reason, Throwable failure) {
        return report(reason, (String) null, failure);
    }

    public boolean report(String reason, String worldName, Throwable failure) {
        StringBuilder details = new StringBuilder("user: ").append(actor)
                .append(", operation: ").append(operation);
        if (worldName != null && !worldName.isEmpty()) {
            details.append(", location: ").append(worldName);
        }
        return reportDetails(reason, details.toString(), failure);
    }

    public boolean report(String reason, Location location, Throwable failure) {
        if (location == null) {
            return report(reason, (String) null, failure);
        }
        return report(reason, location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ(), failure);
    }

    public boolean report(String reason, World world, Integer x, Integer y, Integer z, Throwable failure) {
        StringBuilder details = new StringBuilder("user: ").append(actor)
                .append(", operation: ").append(operation);
        if (world != null || (x != null && y != null && z != null)) {
            String worldName = world != null && world.getName() != null ? world.getName() : "unknown";
            details.append(", location: ").append(worldName);
            if (x != null && y != null && z != null) {
                details.append(' ').append(x).append(' ').append(y).append(' ').append(z);
            }
        }
        return reportDetails(reason, details.toString(), failure);
    }

    boolean reportDetails(String reason, String details, Throwable failure) {
        if (!reported.compareAndSet(false, true)) {
            return false;
        }
        String safeReason = (reason == null || reason.isEmpty()) ? "Rollback or restore failed" : reason;
        String safeDetails = (details == null || details.isEmpty())
                ? ("user: " + actor + ", operation: " + operation)
                : details;
        Chat.console("Rollback or restore failed: " + safeReason + " (" + safeDetails + ").");
        if (failure != null) {
            ErrorReporter.report(failure);
        }
        return true;
    }

    public boolean hasReported() {
        return reported.get();
    }

    public String actor() {
        return actor;
    }

    public String operation() {
        return operation;
    }

    private static String resolveOperation(int rollbackType, int preview) {
        if (preview == 2) {
            return "preview-cancel";
        }
        if (preview > 0) {
            return "preview";
        }
        return rollbackType == 1 ? "restore" : "rollback";
    }
}
