package net.coreprotect.command;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.model.lookup.PageRequest;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;

public class InspectCommand {
    protected static void runCommand(CommandSender player, boolean permission, String[] args) {
        runCommand(player, null, "co", permission, args);
    }

    public static boolean openInspectUi(Player player, String label) {
        if (player == null) {
            return false;
        }
        if (!player.hasPermission("coreprotect.inspect")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return false;
        }
        String name = ConfigHandler.sessionIdentity(player);
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
        if (inspectSession == null) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
            return false;
        }
        int targetPage = inspectSession.page() > 0 ? inspectSession.page() : 1;
        long generation = ConfigHandler.inspectSessionStore().generation();
        return LookupCommand.resumeInspectSessionFromUi(player, label, targetPage, 0, generation, message -> Chat.sendMessage(player, message));
    }

    protected static void runCommand(CommandSender player, Command command, String label, boolean permission, String[] args) {
        if (UiContext.current() == UiFlag.DEFAULT && args != null) {
            CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
            if (flagResult.flag != UiFlag.DEFAULT) {
                try (UiContext.Scope ignored = UiContext.push(flagResult.flag)) {
                    runCommand(player, command, label, permission, flagResult.args);
                }
                return;
            }
            args = flagResult.args;
        }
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
            if (args.length == 2 && "ui".equalsIgnoreCase(firstArg)) {
                Player targetPlayer = (Player) player;
                String name = ConfigHandler.sessionIdentity(player);
                InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
                if (inspectSession == null) {
                    Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return;
                }
                if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(targetPlayer)) {
                    Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
                    return;
                }
                if (UiContext.current() == UiFlag.FORCE_CHAT) {
                    Command resolvedCommand = command != null ? command : LookupCommand.commandForLabel(safeLabel);
                    LookupCommand.runPage(player, resolvedCommand, safeLabel, false, new String[] { "1" });
                    return;
                }
                int targetPage = inspectSession.page() > 0 ? inspectSession.page() : 1;
                long generation = ConfigHandler.inspectSessionStore().generation();
                LookupCommand.resumeInspectSessionFromUi(targetPlayer, safeLabel, targetPage, 0, generation, message -> Chat.sendMessage(player, message));
                return;
            }
            boolean numericEnableAlias = args.length == 2 && firstArg.equals("1");
            if (!numericEnableAlias) {
                List<String> subArgs = Arrays.asList(args).subList(1, args.length);
                if (PageRequest.fromArgs(subArgs).pageOnly) {
                    Command resolvedCommand = command != null ? command : LookupCommand.commandForLabel(safeLabel);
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
