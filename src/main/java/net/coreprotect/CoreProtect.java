package net.coreprotect;

import java.io.File;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.services.PluginInitializationService;
import net.coreprotect.services.ShutdownService;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;

/**
 * Main class for the CoreProtect plugin
 */
public final class CoreProtect extends JavaPlugin {

    private static CoreProtect instance;
    /**
     * Get the instance of CoreProtect
     *
     * @return This CoreProtect instance
     */
    public static CoreProtect getInstance() {
        return instance;
    }

    private final CoreProtectAPI api = new CoreProtectAPI(this);
    private volatile CoreProtectRuntime runtime = CoreProtectRuntime.forPlugin(this);

    /**
     * Get the CoreProtect API
     *
     * @return The CoreProtect API
     */
    public CoreProtectAPI getAPI() {
        return api;
    }

    /**
     * Get the instance-scoped CoreProtect runtime.
     *
     * @return The plugin runtime
     */
    public CoreProtectRuntime getRuntime() {
        return runtime;
    }

    @Override
    public void onEnable() {
        // Set plugin instance and data folder path
        instance = this;
        if (this.runtime == null) {
            this.runtime = CoreProtectRuntime.forPlugin(this);
        }
        ConfigHandler.path = this.getDataFolder().getPath() + File.separator;

        // Initialize plugin using the initialization service
        boolean initialized = PluginInitializationService.initializePlugin(this);

        // Disable plugin if initialization failed
        if (!initialized) {
            Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.ENABLE_FAILED, ConfigHandler.EDITION_NAME));
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        CoreProtectRuntime activeRuntime = this.runtime;
        if (activeRuntime != null) {
            activeRuntime.beginShutdown();
        }
        try {
            ShutdownService.safeShutdown(this);
            ErrorReporter.shutdownAndDrain(2_000L);
        }
        finally {
            if (activeRuntime != null) {
                activeRuntime.markEnableFailed();
                activeRuntime.completeLegacyShutdownCleanup();
                CoreProtectRuntime.unbindActive(activeRuntime);
            }
        }
    }

    public boolean isAdvancedChestsEnabled() {
        Plugin advancedChests = getServer().getPluginManager().getPlugin("AdvancedChests");
        return advancedChests != null && advancedChests.isEnabled();
    }
}
