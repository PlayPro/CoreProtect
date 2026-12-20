package net.coreprotect.services;

import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.PurgeCommand;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.entity.VehicleDestroyListener;
import net.coreprotect.listener.player.EntityInteractionListener;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.listener.player.PlayerQuitListener;
import net.coreprotect.listener.player.inspector.BaseInspector;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.thread.NetworkHandler;
import net.coreprotect.thread.TickTimeMonitor;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Extensions;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.Teleport;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.VersionUtils;

/**
 * Service responsible for handling plugin shutdown operations
 */
public class ShutdownService {

    private static final long ALERT_INTERVAL_MS = 30 * 1000; // 30 seconds
    private static final long MAX_SHUTDOWN_WAIT_MS = 15 * 60 * 1000; // 15 minutes
    private static final long DB_UNREACHABLE_TIMEOUT_MS = 5 * 60 * 1000; // 5 minutes

    private ShutdownService() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Safely shuts down the plugin, ensuring all data is saved
     *
     * @param plugin
     *            The CoreProtect plugin instance
     */
    public static void safeShutdown(Plugin plugin) {
        CoreProtectRuntime runtime = plugin instanceof CoreProtect ? ((CoreProtect) plugin).getRuntime() : null;
        boolean runtimeActive = runtime != null && runtime.wasEverActivated();
        boolean wasActive = runtimeActive || ConfigHandler.serverRunning || ConfigHandler.converterRunning || Consumer.isRunning();
        boolean loggingComplete = false;
        try {
            if (runtime != null) {
                runtime.beginShutdown();
                runtime.runtimeFlags().setShutdownDrainRunning(true);
            }
            ConfigHandler.shutdownDrainRunning = true;
            try {
                Consumer.blockDatabaseReloadForShutdown();
                if (ConfigHandler.worldeditEnabled) {
                    VersionUtils.unloadWorldEdit();
                }
                Extensions.stopBackgroundService();
                PluginInitializationService.disableMetrics();

                // Log disconnections of online players if server is stopping
                Server server = plugin.getServer();
                boolean serverStopping = server != null && PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.isStopping(server);
                if (ConfigHandler.serverRunning && serverStopping) {
                    for (Player player : server.getOnlinePlayers()) {
                        PlayerQuitListener.queuePlayerQuit(player);
                    }
                }

                // Revert any temporary teleport blocks
                revertTeleportBlocks();

                if (ConfigHandler.serverRunning) {
                    EntitySpawnTracking.queueLoadedLocationsForShutdown();
                }

                VehicleDestroyListener.flushPendingRemovalsForShutdown();
                EntityInteractionListener.flushPendingInteractions();
                InventoryChangeListener.flushPendingTransactionsForShutdown();

                long shutdownTime = System.currentTimeMillis();
                PurgeCommand.cancelForShutdown();
                waitForMaintenanceCompletion(shutdownTime);
                ConfigHandler.serverRunning = false;
                Consumer.wakeConsumer();
                if (runtime != null) {
                    runtime.runtimeFlags().setServerRunning(false);
                }
                long nextAlertTime = System.currentTimeMillis() + ALERT_INTERVAL_MS;

                if (wasActive) {
                    if (ConfigHandler.converterRunning) {
                        Chat.console(Phrase.build(Phrase.FINISHING_CONVERSION));
                    }
                    else if (!Consumer.isPersistenceHalted()) {
                        Chat.console(Phrase.build(Phrase.FINISHING_LOGGING));
                    }
                }

                loggingComplete = waitForPendingOperations(shutdownTime, nextAlertTime);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                loggingComplete = false;
            }
            catch (Exception e) {
                loggingComplete = false;
                ErrorReporter.report(e);
            }
            finally {
                ConfigHandler.shutdownDrainRunning = false;
                ConfigHandler.serverRunning = false;
                if (runtime != null) {
                    runtime.runtimeFlags().setShutdownDrainRunning(false);
                    runtime.runtimeFlags().setServerRunning(false);
                }
                DuckDBRecovery.shutdown(runtime);
                TickTimeMonitor.shutdown();
                CacheHandler.stopThread(2000L);
                NetworkHandler.stopThreads(2000L);
                UpdateCheckService.reset();
                DonationKeyService.reset();
                BaseInspector.shutdown();
                ConfigHandler.performDisable();
            }

            if (wasActive && loggingComplete) {
                Chat.console(Phrase.build(Phrase.DISABLE_SUCCESS, "CoreProtect v" + plugin.getDescription().getVersion()));
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    /**
     * Waits for pending operations (consumer tasks or conversions) to complete
     *
     * @param shutdownTime
     *            The time when shutdown began
     * @param nextAlertTime
     *            The time for the next status message
     */
    static boolean waitForPendingOperations(long shutdownTime, long nextAlertTime) throws InterruptedException {
        while (Consumer.isRunning() || ConfigHandler.converterRunning || ConfigHandler.purgeRunning || ConfigHandler.migrationRunning
                || Consumer.isDatabaseReloadRunning() || Consumer.isBackgroundPurgeRunning() || PurgeCommand.isPurgeWorkerRunning()) {
            long currentTime = System.currentTimeMillis();

            if (!ConfigHandler.databaseReachable && (currentTime - shutdownTime) >= DB_UNREACHABLE_TIMEOUT_MS) {
                Chat.console(Phrase.build(Phrase.DATABASE_UNREACHABLE));
                return false;
            }
            if ((currentTime - shutdownTime) >= MAX_SHUTDOWN_WAIT_MS) {
                Chat.console(Phrase.build(Phrase.LOGGING_TIME_LIMIT));
                return false;
            }
            if (currentTime >= nextAlertTime) {
                if (!ConfigHandler.converterRunning) {
                    int consumerId = (Consumer.currentConsumer == 1) ? 1 : 0;
                    int consumerCount = Consumer.getConsumerSize(consumerId) + Process.getCurrentConsumerSize();
                    Chat.console(Phrase.build(Phrase.LOGGING_ITEMS, String.format("%,d", consumerCount)));
                }
                nextAlertTime = currentTime + ALERT_INTERVAL_MS;
            }
            Thread.sleep(100);
        }
        if (Consumer.isPersistenceHalted()) {
            return false;
        }
        if (Consumer.hasPendingConsumerData()) {
            Chat.console(Phrase.build(Phrase.DATABASE_QUEUE_LOSS));
            return false;
        }
        return true;
    }

    static void waitForMaintenanceCompletion(long shutdownTime) throws InterruptedException {
        long nextAlertTime = shutdownTime + ALERT_INTERVAL_MS;
        while (ConfigHandler.purgeRunning || ConfigHandler.migrationRunning
                || Consumer.isBackgroundPurgeRunning() || PurgeCommand.isPurgeWorkerRunning()
                || Consumer.isDatabaseReloadRunning()) {
            long currentTime = System.currentTimeMillis();
            if (!ConfigHandler.databaseReachable && (currentTime - shutdownTime) >= DB_UNREACHABLE_TIMEOUT_MS) {
                Chat.console(Phrase.build(Phrase.DATABASE_UNREACHABLE));
                return;
            }
            if ((currentTime - shutdownTime) >= MAX_SHUTDOWN_WAIT_MS) {
                Chat.console(Phrase.build(Phrase.LOGGING_TIME_LIMIT));
                return;
            }
            if (currentTime >= nextAlertTime) {
                int consumerId = (Consumer.currentConsumer == 1) ? 1 : 0;
                int consumerCount = Consumer.getConsumerSize(consumerId) + Process.getCurrentConsumerSize();
                Chat.console(Phrase.build(Phrase.LOGGING_ITEMS, String.format("%,d", consumerCount)));
                nextAlertTime = currentTime + ALERT_INTERVAL_MS;
            }
            Thread.sleep(100);
        }
    }

    /**
     * Reverts any blocks that were temporarily changed during player teleports
     */
    private static void revertTeleportBlocks() {
        if (Teleport.revertBlocks.isEmpty()) {
            return;
        }
        try {
            Teleport.revertAllBlocks();
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }
}
