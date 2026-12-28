package net.coreprotect.command;

import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.ui.RollbackBuilderUi;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiButton;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFilterDraft;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiNavigation;
import net.coreprotect.command.ui.UiScreen;
import net.coreprotect.command.ui.UiScope;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.model.rollback.SavedRollbackStore;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;

public class UndoCommand {
    protected static void runCommand(CommandSender user, Command command, boolean permission, String[] args) {
        CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
        args = flagResult.args;
        UiFlag activeFlag = UiContext.current();
        if (activeFlag == UiFlag.DEFAULT && flagResult.flag != UiFlag.DEFAULT) {
            activeFlag = flagResult.flag;
        }

        try (UiContext.Scope ignored = UiContext.push(activeFlag)) {
            if (!permission) {
                Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return;
            }
            if (args != null && args.length > 1) {
                Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, args[1]));
                return;
            }

            try {
                List<Object> savedRollback = ConfigHandler.savedRollbackStore().resolveForCommand(user, ConfigHandler.lastRollback);
                if (savedRollback != null) {
                    executeSavedUndo(user, command, permission, savedRollback);
                }
                else {
                    Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.SECOND));
                }
            }
            catch (Exception e) {
                ErrorReporter.report(e);
            }
        }
    }

    public static boolean openConfirmation(Player player, String label) {
        if (player == null) {
            return false;
        }
        SavedRollbackStore store = ConfigHandler.savedRollbackStore();
        long generation = store.generation();
        List<Object> savedRollback = store.resolveForCommand(player, ConfigHandler.lastRollback);
        SavedRollbackEntry entry = savedRollback != null ? store.entryFor(player, savedRollback) : null;
        return openConfirmationInternal(player, label, savedRollback, entry, generation, entry != null);
    }

    public static boolean openConfirmation(Player player, String label, SavedRollbackEntry expectedEntry, long expectedGeneration) {
        if (player == null) {
            return false;
        }
        SavedRollbackStore store = ConfigHandler.savedRollbackStore();
        List<Object> savedRollback = store.resolveForCommand(player, ConfigHandler.lastRollback);
        SavedRollbackEntry currentEntry = savedRollback != null ? store.entryFor(player, savedRollback) : null;
        if (expectedEntry == null
                || store.generation() != expectedGeneration
                || savedRollback == null
                || savedRollback != expectedEntry.compatList()
                || currentEntry != expectedEntry
                || !store.isOriginCurrent(player, savedRollback)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.SECOND));
            PaperAdapter.ADAPTER.closeUi(player);
            return false;
        }
        return openConfirmationInternal(player, label, savedRollback, expectedEntry, expectedGeneration, true);
    }

    private static boolean openConfirmationInternal(Player player, String label, List<Object> savedRollback, SavedRollbackEntry expectedEntry, long expectedGeneration, boolean requireTypedEntry) {
        if (!player.hasPermission("coreprotect.rollback") && !player.hasPermission("coreprotect.restore")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        SavedRollbackStore store = ConfigHandler.savedRollbackStore();
        if (savedRollback == null
                || store.generation() != expectedGeneration
                || (requireTypedEntry && store.entryFor(player, savedRollback) != expectedEntry)
                || !store.isOriginCurrent(player, savedRollback)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.SECOND));
            PaperAdapter.ADAPTER.closeUi(player);
            return false;
        }

        if (!CoreProtectRuntime.checkCommandReadiness(player, true)) {
            PaperAdapter.ADAPTER.closeUi(player);
            return false;
        }

        String[] savedArgs = savedRollback.size() >= 3 && savedRollback.get(2) instanceof String[]
                ? (String[]) savedRollback.get(2)
                : new String[0];
        boolean preview = isPreview(savedArgs, expectedEntry);
        String subcommand = (savedArgs.length > 0 && savedArgs[0] != null) ? savedArgs[0].toLowerCase(Locale.ROOT) : "";
        boolean wasRestore = subcommand.equals("restore") || subcommand.equals("rs") || subcommand.equals("re");
        boolean wasRollback = subcommand.equals("rollback") || subcommand.equals("rb") || subcommand.equals("ro");
        if (!wasRestore && !wasRollback) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.SECOND));
            return false;
        }

        String token = UiTokenStore.issueToken(player, "undo");
        if (token == null) {
            return false;
        }

        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        UiFilterDraft draft = RollbackBuilderUi.draftFromArgs(savedArgs);
        String timeRange = TimeParser.parseTimeString(savedArgs);
        if (timeRange.isEmpty()) {
            timeRange = draft.time();
        }
        String users = draft.users().isEmpty() ? "#global" : draft.users();

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_CONFIRM_UNDO));
        screen.columns(2);
        if (preview) {
            screen.addBody(Color.RED + Phrase.build(Phrase.UI_PENDING_PREVIEW, wasRestore ? Selector.SECOND : Selector.FIRST));
            screen.addBody(Color.WHITE + Phrase.build(Phrase.UI_ACTION_CANCEL_PREVIEW));
        }
        else {
            String undoDescription = wasRestore
                    ? Phrase.build(Phrase.HELP_ROLLBACK_COMMAND)
                    : Phrase.build(Phrase.HELP_RESTORE_COMMAND);
            screen.addBody(Color.WHITE + undoDescription);
        }
        screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_USERS) + ":", Color.WHITE + Chat.escapeComponentTags(users));
        if (expectedEntry != null && expectedEntry.target() != null) {
            UiScope.addTarget(screen, expectedEntry.target(), false);
        }
        else if (!timeRange.isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_TIME) + ":", Color.WHITE + Chat.escapeComponentTags(timeRange));
        }
        if (!draft.radius().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_RADIUS) + ":", Color.WHITE + Chat.escapeComponentTags(draft.radius()));
        }
        if (!draft.coordinates().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_COORDINATES) + ":", Color.WHITE + Chat.escapeComponentTags(draft.coordinates()));
        }
        if (!draft.action().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_ACTION) + ":", Color.WHITE + Chat.escapeComponentTags(draft.action()));
        }
        if (!draft.include().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_INCLUDE) + ":", Color.WHITE + Chat.escapeComponentTags(draft.include()));
        }
        if (!draft.exclude().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_EXCLUDE) + ":", Color.WHITE + Chat.escapeComponentTags(draft.exclude()));
        }

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CONFIRM), UiAction.callback((confirmedPlayer, ignored) -> {
            if (!confirmedPlayer.hasPermission("coreprotect.rollback") && !confirmedPlayer.hasPermission("coreprotect.restore")) {
                Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            if (!UiTokenStore.consumeToken(confirmedPlayer, token, "undo")) {
                Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.SECOND));
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            SavedRollbackStore currentStore = ConfigHandler.savedRollbackStore();
            List<Object> currentCompat = currentStore.resolveForCommand(confirmedPlayer, ConfigHandler.lastRollback);
            SavedRollbackEntry currentEntry = currentCompat != null ? currentStore.entryFor(confirmedPlayer, currentCompat) : null;
            if (currentStore.generation() != expectedGeneration
                    || currentCompat == null
                    || currentCompat != savedRollback
                    || (requireTypedEntry && currentEntry != expectedEntry)
                    || !currentStore.isOriginCurrent(confirmedPlayer, currentCompat)) {
                Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.SECOND));
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            if (!CoreProtectRuntime.checkCommandReadiness(confirmedPlayer, true)) {
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
            executeSavedUndo(confirmedPlayer, null, true, currentCompat);
        })));
        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((backPlayer, ignored) -> {
            if (!UiNavigation.openMenu(backPlayer, safeLabel)) {
                PaperAdapter.ADAPTER.closeUi(backPlayer);
            }
        })));
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CANCEL), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return UiNavigation.show(player, screen.build());
    }

    private static boolean isPreview(String[] savedArgs, SavedRollbackEntry entry) {
        if (entry != null && entry.isPreview()) {
            return true;
        }
        for (int i = 1; i < savedArgs.length; i++) {
            if (ActionParser.isPreviewArgument(savedArgs[i])) {
                return true;
            }
        }
        return false;
    }

    private static void executeSavedUndo(CommandSender user, Command command, boolean permission, List<Object> savedRollback) {
        long startTime = (Long) savedRollback.get(0);
        long endTime = (Long) savedRollback.get(1);
        String[] savedArgs = (String[]) savedRollback.get(2);
        Location location = (Location) savedRollback.get(3);
        for (int i = 1; i < savedArgs.length; i++) {
            if (ActionParser.isPreviewArgument(savedArgs[i])) {
                CancelCommand.cancelPreview(user, command, savedRollback);
                return;
            }
        }
        String[] undoArgs = savedArgs.clone();
        boolean valid = true;
        String subcommand = (undoArgs.length > 0 && undoArgs[0] != null) ? undoArgs[0].toLowerCase(Locale.ROOT) : "";
        if (subcommand.equals("rollback") || subcommand.equals("rb") || subcommand.equals("ro")) {
            undoArgs[0] = "restore";
        }
        else if (subcommand.equals("restore") || subcommand.equals("rs") || subcommand.equals("re")) {
            undoArgs[0] = "rollback";
        }
        else {
            valid = false;
        }
        if (valid) {
            RollbackRestoreCommand.runCommand(user, command, permission, undoArgs, location, startTime, endTime, savedRollback);
        }
    }
}
