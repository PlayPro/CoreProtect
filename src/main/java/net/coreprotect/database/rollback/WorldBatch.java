package net.coreprotect.database.rollback;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import net.coreprotect.CoreProtect;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;

public final class WorldBatch<T> {

    public static final long WATCHDOG_INTERVAL_MILLIS = 250L;

    private static final ScheduledExecutorService WATCHDOG_SCHEDULER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "coreprotect-rollback-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    private final CompletableFuture<T> completion;
    private final RollbackDiagnostics diagnostics;
    private final BooleanSupplier externalCancelled;
    private final Plugin plugin;
    private final boolean pluginEnabledAtStart;
    private final Server server;
    private final boolean stoppingAtStart;
    private final CoreProtectRuntime runtime;
    private final boolean runtimeActiveAtStart;
    private final List<TrackedWorld> trackedWorlds;
    private final AtomicBoolean aborted = new AtomicBoolean();
    private final ScheduledFuture<?> watchdog;

    public WorldBatch(CompletableFuture<T> completion, Collection<World> worlds, RollbackDiagnostics diagnostics, BooleanSupplier externalCancelled) {
        this.completion = completion;
        this.diagnostics = diagnostics;
        this.externalCancelled = externalCancelled;
        this.plugin = CoreProtect.getInstance();
        this.pluginEnabledAtStart = safeIsPluginEnabled(plugin);
        this.server = safeServer();
        this.stoppingAtStart = safeIsServerStopping(server);
        this.runtime = CoreProtectRuntime.hasBoundActiveRuntime() ? CoreProtectRuntime.active() : null;
        this.runtimeActiveAtStart = runtime != null && !runtime.isShuttingDown() && !runtime.isAdmissionClosed();
        this.trackedWorlds = captureTrackedWorlds(server, worlds);
        this.watchdog = WATCHDOG_SCHEDULER.scheduleWithFixedDelay(this::checkLiveness, WATCHDOG_INTERVAL_MILLIS, WATCHDOG_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        completion.whenComplete((ignored, error) -> this.watchdog.cancel(false));
    }

    public boolean canRun() {
        if (aborted.get() || completion.isDone()) {
            return false;
        }
        checkLiveness();
        return !aborted.get() && !completion.isDone();
    }

    public boolean isAborted() {
        return aborted.get();
    }

    public boolean isWatchdogDone() {
        return watchdog.isDone();
    }

    public T await(long stallTimeoutMillis, IntSupplier progressSupplier) throws InterruptedException, ExecutionException, TimeoutException {
        int lastProgress = progressSupplier != null ? progressSupplier.getAsInt() : 0;
        long lastProgressTimeNanos = System.nanoTime();
        long stallTimeoutNanos = stallTimeoutMillis > 0L ? TimeUnit.MILLISECONDS.toNanos(stallTimeoutMillis) : 0L;

        while (true) {
            try {
                return completion.get(WATCHDOG_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException timeout) {
                checkLiveness();
                if (completion.isDone()) {
                    return completion.get();
                }
                if (progressSupplier != null) {
                    int currentProgress = progressSupplier.getAsInt();
                    if (currentProgress != lastProgress) {
                        lastProgress = currentProgress;
                        lastProgressTimeNanos = System.nanoTime();
                    }
                    else if (stallTimeoutNanos > 0L && (System.nanoTime() - lastProgressTimeNanos) >= stallTimeoutNanos) {
                        throw timeout;
                    }
                }
                else if (stallTimeoutNanos > 0L && (System.nanoTime() - lastProgressTimeNanos) >= stallTimeoutNanos) {
                    throw timeout;
                }
            }
        }
    }

    void checkLiveness() {
        if (aborted.get() || completion.isDone()) {
            watchdog.cancel(false);
            return;
        }
        if (externalCancelled != null && externalCancelled.getAsBoolean()) {
            abort("Rollback or restore cancelled", null, new CancellationException("Rollback cancelled"), false);
            return;
        }
        if (pluginEnabledAtStart && !safeIsPluginEnabled(plugin)) {
            String message = "Plugin disabled before rollback completed";
            abort(message, null, new IllegalStateException(message), true);
            return;
        }
        if (!stoppingAtStart && safeIsServerStopping(server)) {
            String message = "Server stopped before rollback completed";
            abort(message, null, new IllegalStateException(message), true);
            return;
        }
        if (runtimeActiveAtStart && (runtime.isShuttingDown() || runtime.isAdmissionClosed())) {
            String message = "Plugin shutdown started before rollback completed";
            abort(message, null, new IllegalStateException(message), true);
            return;
        }
        if (server != null) {
            for (TrackedWorld tracked : trackedWorlds) {
                if (safeGetWorld(server, tracked.uid) == null) {
                    String message = "World stopped before rollback completed";
                    abort(message, tracked.name, new IllegalStateException(message + ": " + tracked.name), true);
                    return;
                }
            }
        }
    }

    private void abort(String reason, String worldName, Throwable failure, boolean reportDiagnostics) {
        if (aborted.compareAndSet(false, true)) {
            try {
                if (reportDiagnostics && diagnostics != null) {
                    diagnostics.report(reason, worldName, failure);
                }
            }
            finally {
                completion.completeExceptionally(failure);
                watchdog.cancel(false);
            }
        }
    }

    private static List<TrackedWorld> captureTrackedWorlds(Server server, Collection<World> worlds) {
        if (server == null || worlds == null || worlds.isEmpty()) {
            return Collections.emptyList();
        }
        List<TrackedWorld> result = new ArrayList<>();
        for (World world : worlds) {
            if (world == null) {
                continue;
            }
            try {
                UUID uid = world.getUID();
                if (uid != null && server.getWorld(uid) == world) {
                    result.add(new TrackedWorld(uid, world.getName()));
                }
            }
            catch (RuntimeException | LinkageError ignored) {
                // Ignore unstubbed mock worlds.
            }
        }
        return result.isEmpty() ? Collections.emptyList() : result;
    }

    private static Server safeServer() {
        try {
            return Bukkit.getServer();
        }
        catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static boolean safeIsPluginEnabled(Plugin plugin) {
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

    private static boolean safeIsServerStopping(Server server) {
        if (server == null || PaperAdapter.ADAPTER == null) {
            return false;
        }
        try {
            return PaperAdapter.ADAPTER.isStopping(server);
        }
        catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static World safeGetWorld(Server server, UUID uid) {
        try {
            return server.getWorld(uid);
        }
        catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static final class TrackedWorld {
        private final UUID uid;
        private final String name;

        private TrackedWorld(UUID uid, String name) {
            this.uid = uid;
            this.name = name;
        }
    }
}
