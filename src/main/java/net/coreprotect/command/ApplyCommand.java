package net.coreprotect.command;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;

import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;

public class ApplyCommand {
    protected static void runCommand(CommandSender user, Command command, boolean permission, String[] args) {
        if (!permission) {
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return;
        }

        try {
            List<Object> savedRollback = ConfigHandler.savedRollbackStore().resolveForCommand(user, ConfigHandler.lastRollback);
            if (savedRollback != null) {
                long startTime = (Long) savedRollback.get(0);
                long endTime = (Long) savedRollback.get(1);
                String[] savedArgs = (String[]) savedRollback.get(2);
                Location location = (Location) savedRollback.get(3);
                List<String> appliedArgs = new ArrayList<>(savedArgs.length);
                if (savedArgs.length > 0) {
                    appliedArgs.add(savedArgs[0]);
                }
                boolean valid = false;
                for (int i = 1; i < savedArgs.length; i++) {
                    if (ActionParser.isPreviewArgument(savedArgs[i])) {
                        valid = true;
                    }
                    else {
                        appliedArgs.add(savedArgs[i]);
                    }
                }
                if (valid) {
                    RollbackRestoreCommand.runCommand(user, command, permission, appliedArgs.toArray(new String[0]), location, startTime, endTime, savedRollback);
                    return;
                }
            }
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.FIRST));
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }
}
