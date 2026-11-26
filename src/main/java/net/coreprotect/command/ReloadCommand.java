package net.coreprotect.command;

import java.util.List;
import java.util.concurrent.CancellationException;

import org.bukkit.command.CommandSender;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;

public class ReloadCommand {

    protected static void runCommand(final CommandSender player, boolean permission, String[] args) {
        if (permission) {
            if (args != null && args.length > 1) {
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
            if (!CoreProtectRuntime.checkCommandReadiness(player, false)) {
                return;
            }
            LookupThrottle.Claim claim = LookupThrottle.acquire(player, 100);
            if (claim == null) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
                return;
            }

            try {
                new Thread(() -> {
                    try {
                        performReload(player, claim::close);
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
        return performReload(player, null);
    }

    static boolean performReload(CommandSender player, Runnable beforeCompletionOutput) throws InterruptedException {
        return CoreProtectRuntime.active().performLegacyReload(player, beforeCompletionOutput);
    }
}
