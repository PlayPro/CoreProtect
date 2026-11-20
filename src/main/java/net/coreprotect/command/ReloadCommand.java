package net.coreprotect.command;

import java.util.List;
import java.util.concurrent.CancellationException;

import org.bukkit.command.CommandSender;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.Database;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.language.Phrase;
import net.coreprotect.thread.NetworkHandler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;

public class ReloadCommand {

    private static final long CONNECTION_DRAIN_TIMEOUT_MILLIS = 60_000L;

    protected static void runCommand(final CommandSender player, boolean permission, String[] args) {
        if (permission) {
            if (args.length > 1) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, args[1]));
                return;
            }
            if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
                return;
            }
            if (ConfigHandler.purgeRunning) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
                return;
            }
            if (Consumer.isDatabaseReloadRunning()) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_IN_PROGRESS));
                return;
            }
            LookupThrottle.Claim claim = LookupThrottle.acquire(player.getName(), 100);
            if (claim == null) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
                return;
            }

            try {
                new Thread(() -> {
                    try {
                        performReload(player);
                    }
                    catch (Exception e) {
                        ErrorReporter.report(e);
                    }
                    finally {
                        claim.close();
                    }
                }).start();
            }
            catch (RuntimeException | Error e) {
                claim.close();
                throw e;
            }
        }
        else {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
        }
    }

    static boolean performReload(CommandSender player) throws InterruptedException {
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return false;
        }
        final boolean resumePersistenceAfterCancellation = !Consumer.isDatabaseReloadPaused();
        boolean resumePersistence = resumePersistenceAfterCancellation;
        Consumer.OperationStartResult startResult = Consumer.beginDatabaseReload();
        if (startResult != Consumer.OperationStartResult.STARTED) {
            Phrase phrase = startResult == Consumer.OperationStartResult.PURGE_RUNNING ? Phrase.PURGE_IN_PROGRESS
                    : startResult == Consumer.OperationStartResult.ROLLBACK_RUNNING ? Phrase.ROLLBACK_IN_PROGRESS
                            : startResult == Consumer.OperationStartResult.RELOAD_RUNNING ? Phrase.RELOAD_IN_PROGRESS
                                    : startResult == Consumer.OperationStartResult.PERSISTENCE_HALTED ? Phrase.DATABASE_PERSISTENCE_HALTED
                                            : Phrase.DATABASE_BUSY;
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(phrase));
            return false;
        }
        long deadline = System.nanoTime() + CONNECTION_DRAIN_TIMEOUT_MILLIS * 1_000_000L;
        try {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_STARTED));
            if (!Consumer.lockDatabaseReload(CONNECTION_DRAIN_TIMEOUT_MILLIS)) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (!Database.awaitConnectionDrain(remainingMillis(deadline))) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            resumePersistence = false;
            ConfigHandler.ReloadSnapshot previousSnapshot = ConfigHandler.captureReloadSnapshot();
            boolean initialized;
            try {
                initialized = ConfigHandler.performInitialization(false);
            }
            catch (CancellationException e) {
                resumePersistence = resumePersistenceAfterCancellation;
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (!initialized) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            EntitySpawnTracking.invalidateDatabaseVerification();
            DuckDBRecovery.reset();
            resumePersistence = true;
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_SUCCESS));
            List<String> notes = ConfigHandler.configNotes(previousSnapshot, ConfigHandler.captureReloadSnapshot());
            for (String note : notes) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + note);
            }

            NetworkHandler.stopThreads(2_000L);
            NetworkHandler.startThread(new NetworkHandler(false, Config.getGlobal().CHECK_UPDATES));
            return true;
        }
        finally {
            Consumer.endDatabaseReload(resumePersistence);
        }
    }

    private static long remainingMillis(long deadline) {
        return Math.max(0L, (deadline - System.nanoTime()) / 1_000_000L);
    }
}
