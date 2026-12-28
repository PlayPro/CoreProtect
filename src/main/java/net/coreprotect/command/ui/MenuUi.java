package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.ApplyCommand;
import net.coreprotect.command.CancelCommand;
import net.coreprotect.command.CommandHandler;
import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.ReloadCommand;
import net.coreprotect.command.StatusCommand;
import net.coreprotect.command.TeleportCommand;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.model.lookup.LookupSessionStore;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.model.rollback.SavedRollbackStore;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Extensions;
import net.coreprotect.utility.VersionUtils;

public final class MenuUi {

    private static final String WIKI_BLOCKS_URL = "https://coreprotect.net/wiki-blocks";
    private static final String WIKI_ENTITIES_URL = "https://coreprotect.net/wiki-entities";

    private MenuUi() {
    }

    public static boolean showLauncher(Player player, String label) {
        if (player == null || UiDeliveryMode.resolve(player, UiContext.current(), false) != UiDeliveryMode.DIALOG) {
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        String safeLabel = resolveLabel(label, player);
        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_MENU))
                .columns(2);

        boolean canRollback = player.hasPermission("coreprotect.rollback");
        boolean canRestore = player.hasPermission("coreprotect.restore");
        boolean canRollbackOrRestore = canRollback || canRestore;

        SavedRollbackStore rollbackStore = ConfigHandler.savedRollbackStore();
        long rollbackGeneration = rollbackStore.generation();
        List<Object> savedRollback = rollbackStore.resolveForCommand(player, ConfigHandler.lastRollback);
        SavedRollbackEntry savedEntry = savedRollback != null ? rollbackStore.entryFor(player, savedRollback) : null;

        boolean canInspect = player.hasPermission("coreprotect.inspect");
        if (canInspect) {
            boolean inspecting = isInspecting(player);
            screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_INSPECTOR_STATUS, inspecting ? Selector.FIRST : Selector.SECOND));
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_TOGGLE_INSPECTOR),
                    UiAction.callback((p, r) -> toggleInspector(p, safeLabel))));
        }

        if (player.hasPermission("coreprotect.lookup")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_PERFORM_LOOKUP),
                    Phrase.build(Phrase.HELP_LOOKUP_COMMAND),
                    UiAction.callback((p, r) -> {
                        if (!UiNavigation.openLookupBuilder(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        if (canRollback) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_PERFORM_ROLLBACK),
                    Phrase.build(Phrase.HELP_ROLLBACK_COMMAND),
                    UiAction.callback((p, r) -> {
                        if (!UiNavigation.openRollbackBuilder(p, safeLabel, false, null)) {
                            closeUi(p);
                        }
                    })));
        }

        if (canRestore) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_PERFORM_RESTORE),
                    Phrase.build(Phrase.HELP_RESTORE_COMMAND),
                    UiAction.callback((p, r) -> {
                        if (!UiNavigation.openRollbackBuilder(p, safeLabel, true, null)) {
                            closeUi(p);
                        }
                    })));
        }

        if (player.hasPermission("coreprotect.lookup.near")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_LOOKUP_NEAR),
                    Phrase.build(Phrase.HELP_NEAR_COMMAND),
                    UiAction.callback((p, r) -> runNearLookup(p, safeLabel))));
        }

        if (player.hasPermission("coreprotect.teleport")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_TELEPORT),
                    Phrase.build(Phrase.HELP_TELEPORT),
                    UiAction.callback((p, r) -> {
                        if (!TeleportCommand.openForm(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        if (player.hasPermission("coreprotect.status")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_STATUS),
                    Phrase.build(Phrase.HELP_STATUS),
                    UiAction.callback((p, r) -> StatusCommand.openFromUi(p, safeLabel))));
        }

        if (hasAnyAdminTool(player)) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_ADMIN),
                    UiAction.callback((p, r) -> {
                        if (!showAdminTools(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        if (player.hasPermission("coreprotect.help")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_REFERENCE),
                    Phrase.build(Phrase.HELP_LIST),
                    UiAction.callback((p, r) -> {
                        if (!showReferenceIndex(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        String identity = ConfigHandler.sessionIdentity(player);
        long lookupGeneration = ConfigHandler.lookupSessionStore().generation();
        LookupSessionStore.Session lookupSession = ConfigHandler.resolveLookupSession(identity);
        long inspectGeneration = ConfigHandler.inspectSessionStore().generation();
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(identity);

        boolean canResumeLookup = lookupSession != null && LookupCommand.canResumeStandardLookup(player, lookupSession.request());
        boolean canResumeInspect = canInspect && inspectSession != null && isSupportedInspectType(inspectSession.type());
        boolean preferInspect = canResumeInspect && (!canResumeLookup
                || (inspectSession.updatedAt() >= lookupSession.updatedAt()
                        && !Integer.valueOf(LookupSession.STANDARD_LOOKUP).equals(ConfigHandler.lookupType.get(identity))));

        if (preferInspect || canResumeLookup) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_REOPEN_LOOKUP),
                    UiAction.callback((p, r) -> reopenLastLookup(p, safeLabel, preferInspect, lookupSession, lookupGeneration, inspectSession, inspectGeneration))));
        }

        if (canRollbackOrRestore && savedRollback != null && !isPreviewSavedRollback(savedRollback, savedEntry)) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_UNDO),
                    Phrase.build(Phrase.HELP_UNDO_COMMAND),
                    UiAction.callback((p, r) -> {
                        if (!UiNavigation.openUndoConfirmation(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        if (canRollbackOrRestore && savedRollback != null && savedEntry != null && savedEntry.isPreview()) {
            String[] savedArgs = savedRollback.size() >= 3 && savedRollback.get(2) instanceof String[]
                    ? (String[]) savedRollback.get(2)
                    : new String[0];
            boolean wasRestore = isRestoreSubcommand(savedArgs);
            screen.addBody(Color.RED + Phrase.build(Phrase.UI_PENDING_PREVIEW, wasRestore ? Selector.SECOND : Selector.FIRST));
            UiScope.addTarget(screen, savedEntry.target(), true);
            String previewSummary = formatPreviewSummary(savedArgs);
            if (!previewSummary.isEmpty()) {
                screen.addBody(Color.GREY + previewSummary);
            }
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_APPLY_PREVIEW),
                    UiAction.callback((p, r) -> handlePreviewAction(p, savedEntry, rollbackGeneration, true))));
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_CANCEL_PREVIEW),
                    UiAction.callback((p, r) -> handlePreviewAction(p, savedEntry, rollbackGeneration, false))));
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_ADJUST_FILTERS),
                    UiAction.callback((p, r) -> adjustPreviewFilters(p, safeLabel, wasRestore, savedArgs, savedEntry, rollbackGeneration))));
        }

        UiScreen built = screen
                .exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null))
                .build();

        if (built.buttons().isEmpty()) {
            return false;
        }
        return UiNavigation.show(player, built);
    }

    public static boolean showAdminTools(Player player, String label) {
        if (player == null || UiDeliveryMode.resolve(player, UiContext.current(), false) != UiDeliveryMode.DIALOG) {
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        String safeLabel = resolveLabel(label, player);
        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_ADMIN))
                .columns(2);

        if (player.hasPermission("coreprotect.purge")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_PURGE_DATA),
                    Phrase.build(Phrase.HELP_PURGE_COMMAND),
                    UiAction.callback((p, r) -> {
                        if (!UiNavigation.openPurgeBuilder(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        if (player.hasPermission("coreprotect.reload")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_RELOAD_CONFIG),
                    Phrase.build(Phrase.HELP_RELOAD_COMMAND),
                    UiAction.callback((p, r) -> {
                        if (!ReloadCommand.openConfirmation(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        if (canMigrateDatabase(player)) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_MIGRATE_DB),
                    "/" + safeLabel + " migrate-db",
                    UiAction.callback((p, r) -> {
                        if (!showMigrateDatabaseGuide(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }

        if (canNetworkDebug(player)) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_NETWORK_DEBUG),
                    "/" + safeLabel + " network-debug",
                    UiAction.callback((p, r) -> {
                        if (!canNetworkDebug(p)) {
                            Chat.sendMessage(p, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                            PaperAdapter.ADAPTER.closeUi(p);
                            return;
                        }
                        PaperAdapter.ADAPTER.closeUi(p);
                        CommandHandler.getInstance().onCommand(p, LookupCommand.commandForLabel("co"), safeLabel, new String[] { "network-debug" });
                    })));
        }

        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_BACK),
                UiAction.callback((p, r) -> showLauncher(p, safeLabel))));
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return UiNavigation.show(player, screen.build());
    }

    public static boolean showMigrateDatabaseGuide(Player player, String label) {
        if (player == null || UiDeliveryMode.resolve(player, UiContext.current(), false) != UiDeliveryMode.DIALOG) {
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        if (!canMigrateDatabase(player)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            closeUi(player);
            return false;
        }

        String safeLabel = resolveLabel(label, player);
        DatabaseType activeType = ConfigHandler.databaseType;
        String activeName = activeType != null ? activeType.getDisplayName() : Phrase.build(Phrase.STATUS_INITIALIZED);

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_MIGRATE_DB))
                .columns(2)
                .closeOnAction(false);

        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.USING_DATABASE, Color.WHITE + activeName + Color.DARK_AQUA));
        screen.addBody(Color.RED + Phrase.build(Phrase.COMMAND_CONSOLE));
        screen.addBody(Color.GREY + Phrase.build(Phrase.UI_NOTE_MIGRATE_CONSOLE));

        for (DatabaseType candidate : new DatabaseType[] { DatabaseType.SQLITE, DatabaseType.MYSQL, DatabaseType.DUCKDB, DatabaseType.CLICKHOUSE }) {
            if (candidate == activeType) {
                continue;
            }
            String engineArg = candidate.name().toLowerCase(Locale.ROOT);
            String baseCmd = safeLabel + " migrate-db " + engineArg;
            String validatedCmd = baseCmd + " --full-validation";
            screen.addButton(copySyntaxButton(baseCmd));
            screen.addButton(copySyntaxButton(validatedCmd));
        }

        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_BACK),
                UiAction.callback((p, r) -> showAdminTools(p, safeLabel))));
        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_MENU),
                UiAction.callback((p, r) -> showLauncher(p, safeLabel))));
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return UiNavigation.show(player, screen.build());
    }

    public static boolean showReferenceIndex(Player player, String label) {
        if (player == null || UiDeliveryMode.resolve(player, UiContext.current(), false) != UiDeliveryMode.DIALOG) {
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        if (!player.hasPermission("coreprotect.help")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            closeUi(player);
            return false;
        }

        String safeLabel = resolveLabel(label, player);
        String root = "/" + safeLabel;

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_REFERENCE))
                .columns(2);

        screen.addBody(Color.DARK_AQUA + root + " help <command> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_COMMAND));
        screen.addBody(Color.GREY + root + " consumer <pause|resume> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_CONSUMER_COMMAND) + " (" + Phrase.build(Phrase.COMMAND_CONSOLE) + ")");

        addTopicButton(screen, "Parameters", "params", safeLabel);
        addTopicButton(screen, "Lookup", "lookup", safeLabel);
        addTopicButton(screen, "Rollback", "rollback", safeLabel);
        addTopicButton(screen, "Restore", "restore", safeLabel);
        addTopicButton(screen, "Inspect", "inspect", safeLabel);
        addTopicButton(screen, "Near", "near", safeLabel);
        addTopicButton(screen, "Page", "page", safeLabel);
        addTopicButton(screen, "Purge", "purge", safeLabel);
        addTopicButton(screen, "Teleport", "teleport", safeLabel);
        addTopicButton(screen, "Status", "status", safeLabel);
        addTopicButton(screen, "Reload", "reload", safeLabel);
        addTopicButton(screen, "Users (u:)", "u", safeLabel);
        addTopicButton(screen, "Time (t:)", "t", safeLabel);
        addTopicButton(screen, "Radius (r:)", "r", safeLabel);
        addTopicButton(screen, "Coords (c:)", "c:", safeLabel);
        addTopicButton(screen, "Action (a:)", "a", safeLabel);
        addTopicButton(screen, "Include (i:)", "i:", safeLabel);
        addTopicButton(screen, "Exclude (e:)", "e", safeLabel);
        addTopicButton(screen, "Filter (f:)", "f", safeLabel);

        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_MENU),
                UiAction.callback((p, r) -> showLauncher(p, safeLabel))));
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return UiNavigation.show(player, screen.build());
    }

    public static boolean showHelpTopic(Player player, String label, String rawTopic) {
        if (player == null || UiDeliveryMode.resolve(player, UiContext.current(), false) != UiDeliveryMode.DIALOG) {
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        String safeLabel = resolveLabel(label, player);
        String root = "/" + safeLabel;
        String topicOriginal = rawTopic == null ? "" : rawTopic;
        String topic = topicOriginal.toLowerCase(Locale.ROOT).replaceAll("[^a-zA-Z]", "");

        if (topic.equals("reference") || topic.equals("ref")) {
            return showReferenceIndex(player, safeLabel);
        }

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.HELP_HEADER, "CoreProtect"))
                .columns(2)
                .closeOnAction(false);

        boolean matched = true;
        if (topic.equals("help")) {
            screen.addBody(Color.DARK_AQUA + root + " help " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_LIST));
            screen.addButton(copySyntaxButton(root + " help params"));
        }
        else if (topic.equals("inspect") || topic.equals("inspector") || topic.equals("in") || (topic.equals("i") && !topicOriginal.contains(":"))) {
            screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.HELP_INSPECT_1));
            screen.addBody("* " + Phrase.build(Phrase.HELP_INSPECT_2));
            screen.addBody("* " + Phrase.build(Phrase.HELP_INSPECT_3));
            screen.addBody("* " + Phrase.build(Phrase.HELP_INSPECT_4));
            screen.addBody("* " + Phrase.build(Phrase.HELP_INSPECT_5));
            screen.addBody("* " + Phrase.build(Phrase.HELP_INSPECT_6));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_INSPECT_7).replace("/co i", root + " i"));
            if (player.hasPermission("coreprotect.inspect")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_TOGGLE_INSPECTOR),
                        UiAction.callback((p, r) -> {
                            toggleInspectorState(p);
                            closeUi(p);
                        })));
            }
            screen.addButton(copySyntaxButton(root + " i"));
        }
        else if (topic.equals("params") || topic.equals("param") || topic.equals("parameters") || topic.equals("parameter")) {
            appendParamsLines(screen, root, "lookup", Selector.FIRST, true);
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup u:Notch t:1h r:10"));
        }
        else if (topic.equals("rollback") || topic.equals("rollbacks") || topic.equals("rb") || topic.equals("ro")) {
            appendParamsLines(screen, root, "rollback", Selector.SECOND, false);
            if (player.hasPermission("coreprotect.rollback")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_TITLE_PERFORM_ROLLBACK),
                        UiAction.callback((p, r) -> {
                            if (!UiNavigation.openRollbackBuilder(p, safeLabel, false, null)) {
                                closeUi(p);
                            }
                        })));
            }
            screen.addButton(copySyntaxButton(root + " rollback u:Notch t:1h r:10 #preview"));
        }
        else if (topic.equals("restore") || topic.equals("restores") || topic.equals("re") || topic.equals("rs")) {
            appendParamsLines(screen, root, "restore", Selector.THIRD, false);
            if (player.hasPermission("coreprotect.restore")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_TITLE_PERFORM_RESTORE),
                        UiAction.callback((p, r) -> {
                            if (!UiNavigation.openRollbackBuilder(p, safeLabel, true, null)) {
                                closeUi(p);
                            }
                        })));
            }
            screen.addButton(copySyntaxButton(root + " restore u:Notch t:1h r:10 #preview"));
        }
        else if (topic.equals("lookup") || topic.equals("lookups") || topic.equals("l")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup <params>");
            screen.addBody(Color.DARK_AQUA + root + " l <params> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_LOOKUP_1));
            screen.addBody(Color.DARK_AQUA + root + " lookup <page[:rows]> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_LOOKUP_2));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_PARAMETER, root + " help params"));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup t:1h r:10"));
        }
        else if (topic.equals("page") || topic.equals("pg")) {
            screen.addBody(Color.DARK_AQUA + root + " page <page[:rows]> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_LOOKUP_2));
            screen.addButton(copySyntaxButton(root + " page 1:10"));
        }
        else if (topic.equals("near")) {
            screen.addBody(Color.DARK_AQUA + root + " near " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_NEAR_COMMAND));
            if (player.hasPermission("coreprotect.lookup.near")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_LOOKUP_NEAR),
                        UiAction.callback((p, r) -> runNearLookup(p, safeLabel))));
            }
            screen.addButton(copySyntaxButton(root + " near"));
        }
        else if (topic.equals("purge") || topic.equals("purges")) {
            screen.addBody(Color.DARK_AQUA + root + " purge " + Color.GREY + "<params> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_PURGE_1));
            screen.addRow(Color.DARK_AQUA + "t:<time>", Color.WHITE + Phrase.build(Phrase.HELP_PURGE_3));
            screen.addRow(Color.DARK_AQUA + "r:<world/radius>", Color.WHITE + Phrase.build(Phrase.HELP_PURGE_4));
            screen.addRow(Color.DARK_AQUA + "c:<x,y,z>", Color.WHITE + Phrase.build(Phrase.HELP_COORDINATES));
            screen.addRow(Color.DARK_AQUA + "i:<include>", Color.WHITE + Phrase.build(Phrase.HELP_PURGE_5));
            screen.addRow(Color.DARK_AQUA + "e:<exclude>", Color.WHITE + Phrase.build(Phrase.HELP_PURGE_6));
            screen.addRow(Color.DARK_AQUA + "a:kill", Color.WHITE + Phrase.build(Phrase.HELP_PURGE_7));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_PURGE_2, root + " purge t:30d"));
            if (player.hasPermission("coreprotect.purge")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_OPEN_TOOL, Phrase.build(Phrase.UI_ACTION_PURGE_DATA)),
                        UiAction.callback((p, r) -> {
                            if (!UiNavigation.openPurgeBuilder(p, safeLabel)) {
                                closeUi(p);
                            }
                        })));
            }
            screen.addButton(copySyntaxButton(root + " purge t:30d"));
        }
        else if (topic.equals("reload")) {
            screen.addBody(Color.DARK_AQUA + root + " reload " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_RELOAD_COMMAND));
            if (player.hasPermission("coreprotect.reload")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_OPEN_TOOL, Phrase.build(Phrase.UI_ACTION_RELOAD_CONFIG)),
                        UiAction.callback((p, r) -> {
                            if (!ReloadCommand.openConfirmation(p, safeLabel)) {
                                closeUi(p);
                            }
                        })));
            }
            screen.addButton(copySyntaxButton(root + " reload"));
        }
        else if (topic.equals("status") || topic.equals("stats") || topic.equals("version")) {
            screen.addBody(Color.DARK_AQUA + root + " status " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_STATUS));
            if (player.hasPermission("coreprotect.status")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_OPEN_TOOL, Phrase.build(Phrase.UI_TITLE_STATUS)),
                        UiAction.callback((p, r) -> StatusCommand.openFromUi(p, safeLabel))));
            }
            screen.addButton(copySyntaxButton(root + " status"));
        }
        else if (topic.equals("teleport") || topic.equals("tp")) {
            screen.addBody(Color.DARK_AQUA + root + " teleport <world> <x> <y> <z> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_TELEPORT));
            if (player.hasPermission("coreprotect.teleport")) {
                screen.addButton(UiButton.of(
                        Phrase.build(Phrase.UI_ACTION_OPEN_TOOL, Phrase.build(Phrase.UI_ACTION_TELEPORT)),
                        UiAction.callback((p, r) -> {
                            if (!TeleportCommand.openForm(p, safeLabel)) {
                                closeUi(p);
                            }
                        })));
            }
            screen.addButton(copySyntaxButton(root + " teleport world 0 64 0"));
        }
        else if (LocationParser.stripCoordinatePrefix(topic + ":") != null) {
            screen.addBody(Color.DARK_AQUA + root + " lookup r:<radius> c:<x,y,z> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_COORDINATES));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup r:10 c:0,64,0"));
        }
        else if (topic.equals("u") || topic.equals("user") || topic.equals("users") || topic.equals("uuser") || topic.equals("uusers")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup u:<users> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_USER_1));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_USER_2));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup u:Notch t:1h"));
        }
        else if (topic.equals("t") || topic.equals("time") || topic.equals("ttime")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup t:<time> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_TIME_1));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_TIME_2));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup t:1h"));
        }
        else if (topic.equals("r") || topic.equals("radius") || topic.equals("rradius")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup r:<radius> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_RADIUS_1));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_RADIUS_2));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup r:10 t:1h"));
        }
        else if (topic.equals("a") || topic.equals("action") || topic.equals("actions") || topic.equals("aaction")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup a:<action> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_ACTION_1));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_ACTION_2));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup a:block t:1h"));
        }
        else if (topic.equals("f") || topic.equals("filter") || topic.equals("ffilter")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup a:<chat|command|sign> f:<filter> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_FILTER_1));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_FILTER_2));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup a:chat f:hello"));
        }
        else if (topic.equals("i") || topic.equals("include") || topic.equals("iinclude") || topic.equals("b") || topic.equals("block") || topic.equals("blocks") || topic.equals("bblock") || topic.equals("bblocks")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup i:<include> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_INCLUDE_1));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_INCLUDE_2));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.LINK_WIKI_BLOCK, WIKI_BLOCKS_URL));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.LINK_WIKI_ENTITY, WIKI_ENTITIES_URL));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup i:stone t:1h"));
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_WIKI_BLOCKS), WIKI_BLOCKS_URL, UiAction.openUrl(WIKI_BLOCKS_URL)));
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_WIKI_ENTITIES), WIKI_ENTITIES_URL, UiAction.openUrl(WIKI_ENTITIES_URL)));
        }
        else if (topic.equals("e") || topic.equals("exclude") || topic.equals("eexclude")) {
            screen.addBody(Color.DARK_AQUA + root + " lookup e:<exclude> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_EXCLUDE_1));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_EXCLUDE_2));
            screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.LINK_WIKI_BLOCK, WIKI_BLOCKS_URL));
            addOpenLookupButtonIfPermitted(screen, player, safeLabel);
            screen.addButton(copySyntaxButton(root + " lookup e:stone t:1h"));
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_WIKI_BLOCKS), WIKI_BLOCKS_URL, UiAction.openUrl(WIKI_BLOCKS_URL)));
        }
        else {
            matched = false;
            screen.addBody(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.HELP_NO_INFO, Color.WHITE, root + " help " + topicOriginal)));
        }

        if (matched) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_BACK),
                    UiAction.callback((p, r) -> showReferenceIndex(p, safeLabel))));
        }
        else {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_REFERENCE),
                    UiAction.callback((p, r) -> showReferenceIndex(p, safeLabel))));
        }
        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_MENU),
                UiAction.callback((p, r) -> showLauncher(p, safeLabel))));
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return UiNavigation.show(player, screen.build());
    }

    private static void appendParamsLines(UiScreen.Builder screen, String root, String command, String selector, boolean includeFilter) {
        screen.addBody(Color.DARK_AQUA + root + " " + command + " " + Color.GREY + "<params> " + Color.WHITE + "- " + Phrase.build(Phrase.HELP_PARAMS_1, selector));
        screen.addRow(Color.DARK_AQUA + "u:<users>", Color.WHITE + Phrase.build(Phrase.HELP_PARAMS_2, selector));
        screen.addRow(Color.DARK_AQUA + "t:<time>", Color.WHITE + Phrase.build(Phrase.HELP_PARAMS_3, selector));
        screen.addRow(Color.DARK_AQUA + "r:<radius>", Color.WHITE + Phrase.build(Phrase.HELP_PARAMS_4, selector));
        screen.addRow(Color.DARK_AQUA + "c:<x,y,z>", Color.WHITE + Phrase.build(Phrase.HELP_COORDINATES));
        screen.addRow(Color.DARK_AQUA + "a:<action>", Color.WHITE + Phrase.build(Phrase.HELP_PARAMS_5, selector));
        screen.addRow(Color.DARK_AQUA + "i:<include>", Color.WHITE + Phrase.build(Phrase.HELP_PARAMS_6, selector));
        screen.addRow(Color.DARK_AQUA + "e:<exclude>", Color.WHITE + Phrase.build(Phrase.HELP_PARAMS_7, selector));
        if (includeFilter) {
            screen.addRow(Color.DARK_AQUA + "f:<filter>", Color.WHITE + Phrase.build(Phrase.HELP_FILTER_1));
        }
        screen.addBody(Color.GREY + Color.ITALIC + Phrase.build(Phrase.HELP_PARAMETER, root + " help <param>"));
    }

    private static void addOpenLookupButtonIfPermitted(UiScreen.Builder screen, Player player, String safeLabel) {
        if (player.hasPermission("coreprotect.lookup")) {
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_TITLE_PERFORM_LOOKUP),
                    UiAction.callback((p, r) -> {
                        if (!UiNavigation.openLookupBuilder(p, safeLabel)) {
                            closeUi(p);
                        }
                    })));
        }
    }

    private static void addTopicButton(UiScreen.Builder screen, String title, String topic, String label) {
        screen.addButton(UiButton.of(title, UiAction.callback((p, r) -> showHelpTopic(p, label, topic))));
    }

    private static UiButton copySyntaxButton(String syntax) {
        return UiButton.of(syntax, Phrase.build(Phrase.UI_ACTION_COPY_COMMAND), UiAction.suggestOrCopy(syntax));
    }

    private static void handlePreviewAction(Player player, SavedRollbackEntry expectedEntry, long expectedGeneration, boolean apply) {
        if (!player.hasPermission("coreprotect.rollback") && !player.hasPermission("coreprotect.restore")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            PaperAdapter.ADAPTER.closeUi(player);
            return;
        }

        SavedRollbackStore store = ConfigHandler.savedRollbackStore();
        List<Object> currentCompat = store.resolveForCommand(player, ConfigHandler.lastRollback);
        SavedRollbackEntry currentEntry = currentCompat != null ? store.entryFor(player, currentCompat) : null;
        if (expectedEntry == null
                || store.generation() != expectedGeneration
                || currentCompat == null
                || currentCompat != expectedEntry.compatList()
                || currentEntry != expectedEntry
                || !expectedEntry.isPreview()
                || !store.isOriginCurrent(player, currentCompat)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_ROLLBACK, Selector.FIRST));
            PaperAdapter.ADAPTER.closeUi(player);
            return;
        }

        if (!CoreProtectRuntime.checkCommandReadiness(player, true)) {
            PaperAdapter.ADAPTER.closeUi(player);
            return;
        }

        PaperAdapter.ADAPTER.closeUi(player);
        if (apply) {
            ApplyCommand.applySavedPreview(player, null, currentCompat);
        }
        else {
            CancelCommand.cancelPreview(player, null, currentCompat);
        }
    }

    private static void adjustPreviewFilters(Player player, String label, boolean restore, String[] savedArgs, SavedRollbackEntry expectedEntry, long expectedGeneration) {
        String requiredPerm = restore ? "coreprotect.restore" : "coreprotect.rollback";
        if (!player.hasPermission(requiredPerm)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            PaperAdapter.ADAPTER.closeUi(player);
            return;
        }
        UiFilterDraft.Builder builder = RollbackBuilderUi.draftFromArgs(savedArgs).toBuilder().preview(true);
        if (expectedEntry != null && expectedEntry.target() != null) {
            builder.area(expectedEntry.target().scope).window(expectedEntry.target().scope.startTime, expectedEntry.target().scope.endTime);
        }
        UiFilterDraft draft = builder.build();
        SavedRollbackStore store = ConfigHandler.savedRollbackStore();
        List<Object> currentCompat = store.resolveForCommand(player, ConfigHandler.lastRollback);
        SavedRollbackEntry currentEntry = currentCompat != null ? store.entryFor(player, currentCompat) : null;
        if (expectedEntry != null
                && store.generation() == expectedGeneration
                && currentCompat != null
                && currentCompat == expectedEntry.compatList()
                && currentEntry == expectedEntry
                && expectedEntry.isPreview()
                && store.isOriginCurrent(player, currentCompat)
                && CoreProtectRuntime.checkCommandReadiness(player, true, ignored -> {})) {
            try (UiContext.Scope ignored = UiContext.push(UiFlag.FORCE_CHAT)) {
                CancelCommand.cancelPreview(player, null, currentCompat);
            }
        }
        if (!UiNavigation.openRollbackBuilder(player, label, restore, draft)) {
            closeUi(player);
        }
    }

    private static void toggleInspector(Player player, String label) {
        if (!toggleInspectorState(player)) {
            return;
        }
        closeUi(player);
    }

    private static boolean toggleInspectorState(Player player) {
        if (!player.hasPermission("coreprotect.inspect")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            PaperAdapter.ADAPTER.closeUi(player);
            return false;
        }
        String playerName = player.getName();
        boolean enabled;
        synchronized (ConfigHandler.inspecting) {
            boolean wasEnabled = Boolean.TRUE.equals(ConfigHandler.inspecting.get(playerName));
            enabled = !wasEnabled;
            ConfigHandler.inspecting.put(playerName, enabled);
        }
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INSPECTOR_TOGGLED, enabled ? Selector.FIRST : Selector.SECOND));
        return true;
    }

    private static void reopenLastLookup(
            Player player,
            String label,
            boolean preferInspect,
            LookupSessionStore.Session expectedLookup,
            long expectedLookupGen,
            InspectSessionStore.InspectSession expectedInspect,
            long expectedInspectGen) {
        List<String> errors = new ArrayList<>();
        boolean resumed;
        if (preferInspect) {
            resumed = LookupCommand.resumeInspectSessionFromUi(
                    player,
                    label,
                    expectedInspect != null && expectedInspect.page() > 0 ? expectedInspect.page() : 1,
                    0,
                    expectedInspectGen,
                    errors::add);
        }
        else {
            int targetPage = expectedLookup != null && expectedLookup.request() != null ? Math.max(1, expectedLookup.request().page) : 1;
            int targetRows = expectedLookup != null && expectedLookup.request() != null ? expectedLookup.request().pageSize : 0;
            resumed = LookupCommand.resumeStandardLookupFromUi(
                    player,
                    label,
                    expectedLookup,
                    expectedLookupGen,
                    targetPage,
                    targetRows,
                    null,
                    null,
                    errors::add);
        }
        if (!resumed) {
            if (errors.isEmpty() || !LookupResultUi.showErrorCard(player, label, String.join("\n", errors), null)) {
                closeUi(player);
            }
        }
    }

    private static void runNearLookup(Player player, String label) {
        if (!player.hasPermission("coreprotect.lookup.near")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            closeUi(player);
            return;
        }
        List<String> errors = new ArrayList<>();
        String[] nearArgs = new String[] { "near", "r:5x5" };
        net.coreprotect.model.lookup.StandardLookupRequest request = LookupCommand.prepareStandardLookup(player, label, true, nearArgs, errors::add);
        if (request == null) {
            String err = errors.isEmpty() ? Phrase.build(Phrase.NO_RESULTS) : String.join("\n", errors);
            if (!LookupResultUi.showErrorCard(player, label, err, null)) {
                closeUi(player);
            }
            return;
        }
        try (UiContext.Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
            LookupCommand.startStandardLookup(player, LookupCommand.commandForLabel(label), request, null, label, null);
        }
    }

    private static void closeUi(Player player) {
        if (player != null && PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
    }

    public static boolean hasAnyLauncherPermission(CommandSender sender) {
        if (sender == null) {
            return false;
        }
        return sender.hasPermission("coreprotect.inspect")
                || sender.hasPermission("coreprotect.lookup")
                || sender.hasPermission("coreprotect.rollback")
                || sender.hasPermission("coreprotect.restore")
                || sender.hasPermission("coreprotect.lookup.near")
                || sender.hasPermission("coreprotect.teleport")
                || sender.hasPermission("coreprotect.status")
                || sender.hasPermission("coreprotect.help")
                || hasAnyAdminTool(sender);
    }

    private static boolean hasAnyAdminTool(CommandSender sender) {
        return sender.hasPermission("coreprotect.purge")
                || sender.hasPermission("coreprotect.reload")
                || canMigrateDatabase(sender)
                || canNetworkDebug(sender);
    }

    private static boolean canMigrateDatabase(CommandSender sender) {
        return sender.hasPermission("coreprotect.migrate")
                && VersionUtils.validDonationKey()
                && Extensions.hasDatabaseMigration();
    }

    private static boolean canNetworkDebug(CommandSender sender) {
        Config global = Config.getGlobal();
        return global != null && global.NETWORK_DEBUG && sender.hasPermission("coreprotect.networking");
    }

    private static boolean isInspecting(Player player) {
        synchronized (ConfigHandler.inspecting) {
            return Boolean.TRUE.equals(ConfigHandler.inspecting.get(player.getName()));
        }
    }

    private static boolean isSupportedInspectType(int type) {
        return type == 1 || type == 2 || type == 3 || type == 7 || type == 8 || type == 9;
    }

    private static boolean isRestoreSubcommand(String[] savedArgs) {
        if (savedArgs == null || savedArgs.length == 0 || savedArgs[0] == null) {
            return false;
        }
        String sub = savedArgs[0].toLowerCase(Locale.ROOT);
        return sub.equals("restore") || sub.equals("rs") || sub.equals("re");
    }

    private static boolean isPreviewSavedRollback(List<Object> savedRollback, SavedRollbackEntry entry) {
        if (entry != null) {
            return entry.isPreview();
        }
        if (savedRollback != null && savedRollback.size() >= 3 && savedRollback.get(2) instanceof String[]) {
            String[] savedArgs = (String[]) savedRollback.get(2);
            for (int i = 1; i < savedArgs.length; i++) {
                if (ActionParser.isPreviewArgument(savedArgs[i])) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String formatPreviewSummary(String[] savedArgs) {
        if (savedArgs == null || savedArgs.length <= 1) {
            return "";
        }
        UiFilterDraft draft = RollbackBuilderUi.draftFromArgs(savedArgs);
        List<String> parts = new ArrayList<>();
        if (!draft.users().isEmpty()) {
            parts.add("u:" + Chat.escapeComponentTags(draft.users()));
        }
        if (!draft.time().isEmpty()) {
            parts.add("t:" + Chat.escapeComponentTags(draft.time()));
        }
        if (!draft.radius().isEmpty()) {
            parts.add("r:" + Chat.escapeComponentTags(draft.radius()));
        }
        if (!draft.action().isEmpty()) {
            parts.add("a:" + Chat.escapeComponentTags(draft.action()));
        }
        return String.join(" ", parts);
    }

    private static String resolveLabel(String label, Player player) {
        return RollbackBuilderUi.resolveLabel(label, player);
    }
}
