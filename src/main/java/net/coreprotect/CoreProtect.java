package net.coreprotect;

import java.io.File;
import java.io.IOException;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.PluginInitializationService;
import net.coreprotect.services.PluginDataGuard;
import net.coreprotect.services.ShutdownService;
import net.coreprotect.utility.Chat;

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

    private final CoreProtectAPI api = new CoreProtectAPI();
    private PluginDataGuard dataGuard;

    /**
     * Get the CoreProtect API
     *
     * @return The CoreProtect API
     */
    public CoreProtectAPI getAPI() {
        return api;
    }

    @Override
    public void onEnable() {
        // Set plugin instance and data folder path
        instance = this;
        ConfigHandler.path = this.getDataFolder().getPath() + File.separator;

        try {
            dataGuard = PluginDataGuard.acquire(getDataFolder().toPath());
        }
        catch (IOException e) {
            getLogger().severe("CoreProtect cannot safely load: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // Initialize plugin using the initialization service
        boolean initialized = PluginInitializationService.initializePlugin(this);

        // Disable plugin if initialization failed
        if (!initialized) {
            Chat.console(Phrase.build(Phrase.ENABLE_FAILED, ConfigHandler.EDITION_NAME));
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        if (dataGuard == null) {
            return;
        }
        boolean clean = false;
        try {
            clean = ShutdownService.safeShutdown(this);
        }
        finally {
            try {
                dataGuard.close(clean);
                if (!clean) {
                    getLogger().severe("CoreProtect did not finish draining its data; the next load will be blocked. Inspect the logs and backups.");
                }
            }
            catch (IOException e) {
                getLogger().severe("CoreProtect could not finish its data-directory guard: " + e.getMessage());
            }
            dataGuard = null;
        }
    }

    public boolean isAdvancedChestsEnabled() {
        Plugin advancedChests = getServer().getPluginManager().getPlugin("AdvancedChests");
        return advancedChests != null && advancedChests.isEnabled();
    }
}
