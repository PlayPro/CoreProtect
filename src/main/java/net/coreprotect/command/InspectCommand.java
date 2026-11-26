package net.coreprotect.command;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.lookup.PageRequest;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;

public class InspectCommand {
    protected static void runCommand(CommandSender player, boolean permission, String[] args) {
        runCommand(player, null, "co", permission, args);
    }

    protected static void runCommand(CommandSender player, Command command, String label, boolean permission, String[] args) {
        if (!permission) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return;
        }
        if (!(player instanceof Player)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_PLAYERS));
            return;
        }

        String safeLabel = (label == null || label.trim().isEmpty())
                ? (command != null && command.getName() != null && !command.getName().trim().isEmpty() ? command.getName().trim() : "co")
                : label.trim();

        if (args != null && args.length >= 2) {
            String firstArg = args[1] == null ? "" : args[1].trim();
            boolean numericEnableAlias = args.length == 2 && firstArg.equals("1");
            if (!numericEnableAlias) {
                List<String> subArgs = Arrays.asList(args).subList(1, args.length);
                if (PageRequest.fromArgs(subArgs).pageOnly) {
                    Command resolvedCommand = command != null ? command : new Command(safeLabel) {
                        @Override
                        public boolean execute(CommandSender sender, String commandLabel, String[] commandArgs) {
                            return false;
                        }
                    };
                    LookupCommand.runPage(player, resolvedCommand, safeLabel, false, subArgs.toArray(new String[0]));
                    return;
                }
            }
        }

        int commandValue = -1;
        String invalidParameter = args != null && args.length > 2 ? (args[2] == null ? "" : args[2]) : null;
        if (args != null && args.length == 2) {
            String rawArg = args[1] == null ? "" : args[1];
            switch (rawArg.toLowerCase(Locale.ROOT)) {
                case "on":
                case "enable":
                case "true":
                case "1":
                    commandValue = 1;
                    break;
                case "off":
                case "disable":
                case "false":
                case "0":
                    commandValue = 0;
                    break;
                case "toggle":
                    break;
                default:
                    invalidParameter = rawArg;
            }
        }
        if (invalidParameter != null) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, invalidParameter));
            return;
        }

        Map<String, Boolean> inspecting = ConfigHandler.inspecting;
        String playerName = player.getName();
        boolean wasEnabled;
        boolean enabled;
        synchronized (inspecting) {
            wasEnabled = Boolean.TRUE.equals(inspecting.get(playerName));
            enabled = commandValue < 0 ? !wasEnabled : commandValue == 1;
            inspecting.put(playerName, enabled);
        }
        Phrase phrase = enabled == wasEnabled ? Phrase.INSPECTOR_ERROR : Phrase.INSPECTOR_TOGGLED;
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(phrase, enabled ? Selector.FIRST : Selector.SECOND));
    }
}
