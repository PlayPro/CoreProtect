package net.coreprotect.database;

import java.sql.Statement;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

import net.coreprotect.CoreProtect;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.rollback.Rollback;
import net.coreprotect.database.rollback.RollbackComplete;
import net.coreprotect.database.rollback.RollbackDiagnostics;
import net.coreprotect.database.rollback.RollbackProcessor;
import net.coreprotect.database.rollback.RollbackSectionLoader;
import net.coreprotect.database.rollback.WorldBatch;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.lookup.EntityLookupContext;
import net.coreprotect.model.rollback.RollbackRowSnapshot;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.thread.Scheduler;

public class ContainerRollback extends Rollback {

    public static boolean performContainerRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, final Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType) {
        return performContainerRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, null);
    }

    public static boolean performContainerRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, final Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, BooleanSupplier admission) {
        return performContainerRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, admission, null, null);
    }

    public static boolean performContainerRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, final Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, BooleanSupplier admission, RollbackRowSnapshot replaySnapshot, RollbackRowSnapshot.Builder captureBuilder) {
        return performContainerRollbackRestore(statement, user, checkUuids, checkUsers, timeString, restrictList, excludeList, excludeUserList, actionList, location, radius, startTime, endTime, restrictWorld, lookup, verbose, rollbackType, admission, replaySnapshot, captureBuilder, null);
    }

    public static boolean performContainerRollbackRestore(Statement statement, CommandSender user, List<String> checkUuids, List<String> checkUsers, String timeString, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, final Location location, Integer[] radius, long startTime, long endTime, boolean restrictWorld, boolean lookup, boolean verbose, final int rollbackType, BooleanSupplier admission, RollbackRowSnapshot replaySnapshot, RollbackRowSnapshot.Builder captureBuilder, Supplier<SavedRollbackEntry> beforeCompletionOutput) {
        String userString = user == null ? "#server" : user.getName();
        RollbackDiagnostics diagnostics = new RollbackDiagnostics(userString, rollbackType, 0);
        try {
            long timeStart = System.currentTimeMillis();
            if (replaySnapshot != null && replaySnapshot.isEmpty()) {
                if (Consumer.isPersistenceHalted()) {
                    sendAborted(user, "Database persistence halted before container rollback updates could be queued.");
                    return false;
                }
                if (location == null || location.getWorld() == null || (admission != null && !admission.getAsBoolean())) {
                    return false;
                }
                long timeFinish = System.currentTimeMillis();
                double totalSeconds = (timeFinish - timeStart) / 1000.0;
                SavedRollbackEntry completed = beforeCompletionOutput != null ? beforeCompletionOutput.get() : null;
                if (user != null) {
                    RollbackComplete.output(user, location, checkUsers, restrictList, excludeList, excludeUserList, actionList, timeString, -1, totalSeconds, 0, 0, 0, rollbackType, radius, verbose, restrictWorld, 0, completed);
                }
                return true;
            }

            final List<Object[]> lookupList = replaySnapshot != null
                    ? Lookup.performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, EntityActionFilter.DEFAULT, EntityLookupContext.legacy(Collections.emptySet(), Collections.emptySet()), location, radius, null, startTime, endTime, -1, -1, restrictWorld, lookup, null, replaySnapshot)
                    : Lookup.performLookupRaw(statement, user, checkUuids, checkUsers, restrictList, excludeList, excludeUserList, actionList, location, radius, null, startTime, endTime, -1, -1, restrictWorld, lookup);
            if (lookupList == null) {
                sendAborted(user, "Unable to load container rollback records from the database.");
                return false;
            }
            if (rollbackType == 1) {
                Collections.reverse(lookupList);
            }
            if (Consumer.isPersistenceHalted()) {
                sendAborted(user, "Database persistence halted before container rollback updates could be queued.");
                return false;
            }

            if (location == null || location.getWorld() == null || (admission != null && !admission.getAsBoolean())) {
                return false;
            }
            CompletableFuture<Integer> completion = new CompletableFuture<>();
            AtomicBoolean started = new AtomicBoolean();
            AtomicBoolean cancelled = new AtomicBoolean();
            int itemCount;
            try (RollbackSectionLoader sectionLoader = new RollbackSectionLoader(CoreProtect.getInstance())) {
                WorldBatch<Integer> worldBatch = new WorldBatch<>(completion, Collections.singletonList(location.getWorld()), diagnostics, cancelled::get);
                Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> {
                    if (!started.compareAndSet(false, true)) {
                        return;
                    }
                    if (!worldBatch.canRun()) {
                        completion.completeExceptionally(new CancellationException("Container rollback cancelled before execution"));
                        return;
                    }
                    try {
                        if (Consumer.isPersistenceHalted()) {
                            throw new IllegalStateException("Database persistence halted before the container could be modified");
                        }

                        World world = location.getWorld();
                        int chunkX = location.getBlockX() >> 4;
                        int chunkZ = location.getBlockZ() >> 4;
                        try (RollbackSectionLoader.Pin pin = sectionLoader.pin(world, chunkX, chunkZ)) {
                            if (!world.isChunkLoaded(chunkX, chunkZ)) {
                                world.getChunkAt(chunkX, chunkZ);
                            }
                            int count = RollbackProcessor.replayContainerRows(world, location.getBlock(), lookupList, rollbackType, userString, () -> cancelled.get() || !worldBatch.canRun(), captureBuilder);
                            completion.complete(count);
                        }
                    }
                    catch (Exception e) {
                        completion.completeExceptionally(e);
                    }
                    catch (Error e) {
                        completion.completeExceptionally(e);
                        throw e;
                    }
                }, location, 0);

                try {
                    itemCount = worldBatch.await(300_000L, null);
                }
                catch (TimeoutException | InterruptedException | CancellationException e) {
                    cancelled.set(true);
                    if (!started.compareAndSet(false, true)) {
                        completion.handle((count, error) -> null).join();
                    }
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    sendAborted(user, e instanceof TimeoutException ? "Timed out waiting for the container task." : "Interrupted while waiting for the container task.");
                    return false;
                }
            }
            long timeFinish = System.currentTimeMillis();
            double totalSeconds = (timeFinish - timeStart) / 1000.0;

            SavedRollbackEntry completed = beforeCompletionOutput != null ? beforeCompletionOutput.get() : null;
            if (user != null) {
                int file = -1;
                if (itemCount > 0) {
                    file = 1;
                }
                int blockCount = 0;
                int entityCount = 0;

                RollbackComplete.output(user, location, checkUsers, restrictList, excludeList, excludeUserList, actionList, timeString, file, totalSeconds, itemCount, blockCount, entityCount, rollbackType, radius, verbose, restrictWorld, 0, completed);
            }
            return true;
        }
        catch (Exception e) {
            diagnostics.report("Container rollback task failed", location, e);
            sendAborted(user);
            return false;
        }
    }

}
