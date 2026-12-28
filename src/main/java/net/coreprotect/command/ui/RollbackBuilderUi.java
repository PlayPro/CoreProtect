package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.entity.Player;

import net.coreprotect.command.RollbackRestoreCommand;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.UserParser;
import net.coreprotect.command.parser.WorldParser;
import net.coreprotect.config.Config;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatUtils;
import net.coreprotect.utility.Color;

public final class RollbackBuilderUi {

    static final List<String> ROLLBACK_ACTIONS = List.of(
            "block",
            "+block",
            "-block",
            "container",
            "+container",
            "-container",
            "inventory",
            "+inventory",
            "-inventory",
            "kill",
            "spawn",
            "sign");

    private RollbackBuilderUi() {
    }

    public static String formatCommandPreview(String label, boolean restore, UiFilterDraft draft) {
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        return "/" + safeLabel + " " + String.join(" ", buildArgs(restore, draft));
    }

    public static boolean open(Player player, String label, boolean restore, UiFilterDraft draft, String errorMessage) {
        return open(player, label, restore, draft, errorMessage, null);
    }

    public static boolean open(Player player, String label, boolean restore, UiFilterDraft draft, String errorMessage, Runnable onBack) {
        if (player == null) {
            return false;
        }
        String permission = restore ? "coreprotect.restore" : "coreprotect.rollback";
        if (!player.hasPermission(permission)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        String safeLabel = resolveLabel(label, player);
        UiFilterDraft effectiveDraft = normalizeDraft(draft);
        String title = Phrase.build(restore ? Phrase.UI_TITLE_PERFORM_RESTORE : Phrase.UI_TITLE_PERFORM_ROLLBACK);
        String commandPreview = formatCommandPreview(safeLabel, restore, effectiveDraft);
        String previewTemplate = Phrase.build(Phrase.UI_LABEL_ROLLBACK, restore ? Selector.SECOND : Selector.FIRST, "\0");

        UiScreen.Builder screen = UiScreen.builder(title)
                .columns(3);

        screen.addBody(LookupBuilderUi.buildPreviewLine(previewTemplate, commandPreview));

        if (errorMessage != null && !errorMessage.isBlank()) {
            for (String line : splitBannerLines(errorMessage)) {
                screen.addBody(UiBodyLine.of(Color.RED, line));
            }
        }

        LookupFilterEditors.Host editorHost = LookupFilterEditors.Host.rollback(safeLabel, restore, onBack);
        UiScope.addDraft(screen, effectiveDraft, editorHost);
        int defaultRadius = Config.getGlobal() != null ? Config.getGlobal().DEFAULT_RADIUS : 0;
        String radiusFallback = defaultRadius > 0
                ? ("r:" + defaultRadius)
                : "-";

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatCsvButtonLabel(Phrase.UI_FILTER_USERS, effectiveDraft.users()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_PLAYERS_OR_CAUSES) + " (u:)", effectiveDraft.users(), Phrase.build(Phrase.UI_MODE_ALL)),
                UiAction.callback((p, r) -> LookupFilterEditors.openUsersEditor(p, editorHost, effectiveDraft, null, null))));

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_TIME), effectiveDraft.time()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_TIME), effectiveDraft.time(), Phrase.build(Phrase.UI_ACTION_ANY_TIME)),
                UiAction.callback((p, r) -> LookupFilterEditors.openTimeEditor(p, editorHost, effectiveDraft, null, null, null))));

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_RADIUS), effectiveDraft.radius()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_RADIUS), effectiveDraft.radius(), radiusFallback),
                UiAction.callback((p, r) -> LookupFilterEditors.openRadiusEditor(p, editorHost, effectiveDraft, null, null, null))));

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatCsvButtonLabel(Phrase.UI_FILTER_ACTION, effectiveDraft.action()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_ACTION), effectiveDraft.action(), Phrase.build(Phrase.UI_MODE_ALL)),
                UiAction.callback((p, r) -> LookupFilterEditors.openActionEditor(p, editorHost, effectiveDraft))));

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatCsvButtonLabel(Phrase.UI_FILTER_INCLUDE, effectiveDraft.include()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_INCLUDE), effectiveDraft.include(), Phrase.build(Phrase.UI_MODE_ALL)),
                UiAction.callback((p, r) -> LookupFilterEditors.openIncludeEditor(p, editorHost, effectiveDraft, null, null))));

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatCsvButtonLabel(Phrase.UI_FILTER_EXCLUDE, effectiveDraft.exclude()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_EXCLUDE), effectiveDraft.exclude(), "-"),
                UiAction.callback((p, r) -> LookupFilterEditors.openExcludeEditor(p, editorHost, effectiveDraft, null, null))));

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatCoordinatesButtonLabel(effectiveDraft.coordinates()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_COORDINATES), effectiveDraft.coordinates(), Phrase.build(Phrase.UI_ACTION_USE_CURRENT_POS)),
                UiAction.callback((p, r) -> LookupFilterEditors.openCoordinatesEditor(p, editorHost, effectiveDraft, null, null))));

        boolean visual = supportsPreview(effectiveDraft);
        if (visual) {
            String previewStateText = Phrase.build(Phrase.UI_STATE_TOGGLE, effectiveDraft.preview() ? Selector.FIRST : Selector.SECOND);
            screen.addButton(UiButton.of(
                    LookupBuilderUi.formatToggleButtonLabel(Phrase.build(Phrase.UI_FILTER_PREVIEW), effectiveDraft.preview()),
                    LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_PREVIEW), previewStateText, previewStateText),
                    UiAction.callback((p, r) -> open(p, safeLabel, restore, effectiveDraft.toBuilder().preview(!effectiveDraft.preview()).build(), null, onBack))));
        }
        else {
            screen.addBody(Color.GOLD + Phrase.build(Phrase.UI_NOTE_NO_PREVIEW));
        }

        String verboseStateText = Phrase.build(Phrase.UI_STATE_TOGGLE, effectiveDraft.verbose() ? Selector.FIRST : Selector.SECOND);
        screen.addButton(UiButton.of(
                LookupBuilderUi.formatToggleButtonLabel(Phrase.build(Phrase.UI_FILTER_VERBOSE), effectiveDraft.verbose()),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_VERBOSE), verboseStateText, verboseStateText),
                UiAction.callback((p, r) -> open(p, safeLabel, restore, effectiveDraft.toBuilder().verbose(!effectiveDraft.verbose()).build(), null, onBack))));

        Phrase submit = visual && effectiveDraft.preview()
                ? (restore ? Phrase.UI_ACTION_PREVIEW_RESTORE : Phrase.UI_ACTION_PREVIEW_ROLLBACK)
                : Phrase.UI_ACTION_REVIEW_CHANGES;
        screen.addButton(UiButton.of(
                Color.GREEN + Phrase.build(submit),
                Color.GREY + commandPreview,
                UiAction.callback((p, r) -> submitDraft(p, safeLabel, restore, effectiveDraft, onBack))));

        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_CLEAR_ALL),
                UiAction.callback((p, r) -> open(p, safeLabel, restore, null, null, onBack))));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
            if (onBack != null) {
                onBack.run();
                return;
            }
            if (!UiNavigation.openMenu(p, safeLabel)) {
                PaperAdapter.ADAPTER.closeUi(p);
            }
        })));

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return UiNavigation.show(player, screen.build());
    }

    static boolean supportsPreview(UiFilterDraft draft) {
        String[] args = { "rollback", "a:" + normalizeActionId(draft.action()), "u:" + draft.users() };
        return RollbackRestoreCommand.supportsVisualPreview(ActionParser.parseAction(args), UserParser.parseUsers(args));
    }

    static void submitDraft(Player player, String label, boolean restore, UiFilterDraft submittedDraft, Runnable onBack) {
        String permission = restore ? "coreprotect.restore" : "coreprotect.rollback";
        if (!player.hasPermission(permission)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            PaperAdapter.ADAPTER.closeUi(player);
            return;
        }

        String[] args = buildArgs(restore, submittedDraft);
        List<String> errors = new ArrayList<>();
        RollbackRestoreCommand.PreparedRollback prepared = RollbackRestoreCommand.prepareForUi(player, args, submittedDraft, errors::add);
        if (prepared == null) {
            String errorText = errors.isEmpty() ? Phrase.build(Phrase.INVALID_PARAMETER, "") : String.join("\n", errors);
            open(player, label, restore, submittedDraft, errorText, onBack);
            return;
        }

        if (!preservesRecoveryFilters(submittedDraft, prepared.target().filters)) {
            open(player, label, restore, submittedDraft, Phrase.build(Phrase.UI_NOTE_NARROW), onBack);
            return;
        }

        if (ActionParser.parsePreview(args) == 1) {
            PaperAdapter.ADAPTER.closeUi(player);
            RollbackRestoreCommand.executePreparedRollback(player, null, prepared, UiContext.current());
            return;
        }

        openConfirmation(player, label, restore, submittedDraft, args, prepared, onBack);
    }

    static boolean preservesRecoveryFilters(UiFilterDraft draft, StandardLookupRequest.Filters actual) {
        StandardLookupRequest source = draft.recoverySource();
        if (source == null) {
            return true;
        }
        StandardLookupRequest.Filters expected = source.filters;
        UiFilterDraft original = LookupBuilderUi.draftFromRequest(source);
        if (original.action().equals(draft.action()) && (!expected.actions.equals(actual.actions) || expected.entityActions != actual.entityActions)) {
            return false;
        }
        if (original.users().equalsIgnoreCase(draft.users())) {
            if (actual.users.size() != expected.users.size()) {
                return false;
            }
            for (int index = 0; index < expected.users.size(); index++) {
                if (!expected.users.get(index).equalsIgnoreCase(actual.users.get(index))) {
                    return false;
                }
            }
        }
        if (original.include().equals(draft.include()) && (!actual.includedBlocks.containsAll(expected.includedBlocks)
                || !expected.includedBlocks.containsAll(actual.includedBlocks))) {
            return false;
        }
        return !original.exclude().equals(draft.exclude()) || (actual.excludedBlocks.keySet().containsAll(expected.excludedBlocks.keySet())
                && actual.excludedUsers.containsAll(expected.excludedUsers));
    }

    private static void openConfirmation(Player player, String label, boolean restore, UiFilterDraft draft, String[] args, RollbackRestoreCommand.PreparedRollback prepared, Runnable onBack) {
        String scope = (restore ? "restore:" : "rollback:") + String.join(" ", args);
        String token = UiTokenStore.issueToken(player, scope);
        if (token == null) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_ABORTED));
            PaperAdapter.ADAPTER.closeUi(player);
            return;
        }

        String title = Phrase.build(Phrase.UI_TITLE_CONFIRM_ROLLBACK, restore ? Selector.SECOND : Selector.FIRST);
        UiScreen.Builder screen = UiScreen.builder(title);
        screen.columns(2);
        screen.addBody(Color.RED + Phrase.build(Phrase.UI_TITLE_CONFIRM_ROLLBACK, restore ? Selector.SECOND : Selector.FIRST));
        screen.addBody(UiBodyLine.of(Color.DARK_AQUA + "/" + label + " ", String.join(" ", args)));
        if (!draft.users().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_USERS) + ":", Color.WHITE + Chat.escapeComponentTags(draft.users()));
        }
        UiScope.addTarget(screen, prepared.target(), false);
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
            String permission = restore ? "coreprotect.restore" : "coreprotect.rollback";
            if (!confirmedPlayer.hasPermission(permission)) {
                Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            if (!UiTokenStore.consumeToken(confirmedPlayer, token, scope)) {
                Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_ABORTED));
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            List<String> errors = new ArrayList<>();
            if (!prepared.revalidate(confirmedPlayer, errors::add)) {
                String errorText = errors.isEmpty() ? Phrase.build(Phrase.ROLLBACK_ABORTED) : String.join("\n", errors);
                open(confirmedPlayer, label, restore, draft, errorText, onBack);
                return;
            }
            PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
            RollbackRestoreCommand.executePreparedRollback(confirmedPlayer, null, prepared, UiContext.current());
        })));
        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((backPlayer, ignored) -> open(backPlayer, label, restore, draft, null, onBack))));
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CANCEL), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        if (!UiNavigation.show(player, screen.build())) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_ABORTED));
        }
    }

    public static String[] buildArgs(boolean restore, UiFilterDraft draft) {
        UiFilterDraft safeDraft = draft == null ? UiFilterDraft.EMPTY : draft;
        List<String> args = new ArrayList<>();
        args.add(restore ? "restore" : "rollback");

        String users = normalizeListValue(stripPrefix(safeDraft.users(), "u:", "user:", "users:", "p:"));
        if (!users.isEmpty()) {
            args.add("u:" + users);
        }

        String time = stripPrefix(safeDraft.time(), "t:", "time:");
        if (!time.isEmpty()) {
            args.add("t:" + time);
        }

        String radius = stripPrefix(safeDraft.radius(), "r:", "radius:");
        if (!radius.isEmpty() && !"default".equalsIgnoreCase(radius)) {
            args.add("r:" + radius);
        }

        String coordinates = stripPrefix(safeDraft.coordinates(), "c:", "coord:", "coords:", "cord:", "cords:", "coordinate:", "coordinates:", "cordinate:", "cordinates:", "location:", "position:");
        if (!coordinates.isEmpty()) {
            args.add("c:" + coordinates);
        }

        String action = normalizeActionId(safeDraft.action());
        if (!action.isEmpty()) {
            args.add("a:" + action);
        }

        String include = normalizeListValue(stripPrefix(safeDraft.include(), "i:", "include:", "b:", "block:", "blocks:", "item:", "items:", "type:"));
        if (!include.isEmpty()) {
            args.add("i:" + include);
        }

        String exclude = normalizeListValue(stripPrefix(safeDraft.exclude(), "e:", "exclude:"));
        if (!exclude.isEmpty()) {
            args.add("e:" + exclude);
        }

        if (safeDraft.preview() && supportsPreview(safeDraft)) {
            args.add("#preview");
        }

        boolean defaultVerbose = Config.getGlobal() != null && Config.getGlobal().VERBOSE;
        if (safeDraft.verbose()) {
            args.add("#verbose");
        }
        else if (defaultVerbose) {
            args.add("#silent");
        }

        return args.toArray(new String[0]);
    }

    public static UiFilterDraft draftFromArgs(String[] args) {
        if (args == null || args.length == 0) {
            boolean defaultVerbose = Config.getGlobal() != null && Config.getGlobal().VERBOSE;
            return UiFilterDraft.builder().preview(true).verbose(defaultVerbose).build();
        }
        List<String> users = UserParser.parseUsers(args);
        users.removeIf("#global"::equalsIgnoreCase);
        String userText = users.isEmpty() ? "" : String.join(",", users);
        String timeText = extractKeyValue(args, "t:", "time:");
        String radiusText = extractRadiusValue(args);
        String coordText = extractKeyValue(args, "c:", "coord:", "coords:", "cord:", "cords:", "coordinate:", "coordinates:", "cordinate:", "cordinates:", "location:", "position:");
        String actionText = normalizeActionId(extractKeyValue(args, "a:", "action:"));
        String includeText = extractListKeyValue(args, "i:", "include:", "b:", "block:", "blocks:", "item:", "items:", "type:");
        String excludeText = extractListKeyValue(args, "e:", "exclude:");
        boolean preview = ActionParser.parsePreview(args) == 1;
        boolean verbose = ActionParser.parseNoisy(args) == 1;

        return UiFilterDraft.builder()
                .users(userText)
                .time(timeText)
                .radius(radiusText)
                .coordinates(coordText)
                .action(actionText)
                .include(includeText)
                .exclude(excludeText)
                .preview(preview)
                .verbose(verbose)
                .build();
    }

    private static UiFilterDraft normalizeDraft(UiFilterDraft draft) {
        boolean defaultVerbose = Config.getGlobal() != null && Config.getGlobal().VERBOSE;
        if (draft == null) {
            return UiFilterDraft.builder()
                    .preview(true)
                    .verbose(defaultVerbose)
                    .build();
        }
        return draft.toBuilder()
                .action(normalizeActionId(draft.action()))
                .build();
    }

    private static String normalizeActionId(String rawAction) {
        String stripped = stripPrefix(rawAction, "a:", "action:");
        if (stripped.isEmpty() || "all".equalsIgnoreCase(stripped)) {
            return "";
        }
        if (stripped.startsWith("#")) {
            stripped = stripped.substring(1);
        }
        return stripped.toLowerCase(Locale.ROOT);
    }

    private static String extractRadiusValue(String[] args) {
        String last = "";
        int next = 0;
        for (int i = 1; i < args.length; i++) {
            String raw = args[i] == null ? "" : args[i].trim();
            String lower = raw.toLowerCase(Locale.ROOT);
            if ("r:".equals(lower) || "radius:".equals(lower)) {
                next = 1;
                continue;
            }
            String stripped = stripPrefixIfMatched(raw, "r:", "radius:");
            if (stripped != null) {
                last = stripped;
                next = 0;
            }
            else if (next == 1) {
                last = raw;
                next = 0;
            }
        }
        if (last.isEmpty()) {
            String worldName = WorldParser.parseWorldFilterName(args, true);
            if (worldName != null && !worldName.isEmpty()) {
                return "#" + worldName;
            }
        }
        return last;
    }

    private static String extractKeyValue(String[] args, String... prefixes) {
        String last = "";
        int next = 0;
        for (int i = 1; i < args.length; i++) {
            String raw = args[i] == null ? "" : args[i].trim();
            String lower = raw.toLowerCase(Locale.ROOT);
            boolean exactKey = false;
            for (String prefix : prefixes) {
                if (lower.equals(prefix)) {
                    exactKey = true;
                    break;
                }
            }
            if (exactKey) {
                next = 1;
                continue;
            }
            String stripped = stripPrefixIfMatched(raw, prefixes);
            if (stripped != null) {
                last = stripped;
                next = 0;
            }
            else if (next == 1) {
                last = raw;
                next = 0;
            }
        }
        return last;
    }

    private static String extractListKeyValue(String[] args, String... prefixes) {
        List<String> values = new ArrayList<>();
        boolean inList = false;
        for (int i = 1; i < args.length; i++) {
            String raw = args[i] == null ? "" : args[i].trim();
            if (raw.isEmpty()) {
                continue;
            }
            String stripped = stripPrefixIfMatched(raw, prefixes);
            if (stripped != null) {
                inList = true;
                appendSplitValues(values, stripped);
                inList = stripped.isEmpty() || stripped.endsWith(",");
                continue;
            }
            if (inList) {
                String normalized = ParserUtils.normalize(raw);
                if (normalized.indexOf(':') >= 0 && !normalized.startsWith("minecraft:")) {
                    inList = false;
                }
                else {
                    appendSplitValues(values, raw);
                    inList = raw.endsWith(",");
                }
            }
        }
        return String.join(",", values);
    }

    private static void appendSplitValues(List<String> dest, String rawList) {
        for (String part : rawList.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                dest.add(trimmed);
            }
        }
    }

    private static String stripPrefix(String raw, String... prefixes) {
        String trimmed = trimOrEmpty(raw);
        String stripped = stripPrefixIfMatched(trimmed, prefixes);
        return stripped != null ? stripped.trim() : trimmed;
    }

    private static String stripPrefixIfMatched(String raw, String... prefixes) {
        String lower = raw.toLowerCase(Locale.ROOT);
        for (String prefix : prefixes) {
            if (lower.startsWith(prefix)) {
                return raw.substring(prefix.length());
            }
        }
        return null;
    }

    private static String normalizeListValue(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String[] parts = value.split(",");
        List<String> cleaned = new ArrayList<>(parts.length);
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                cleaned.add(trimmed);
            }
        }
        return String.join(",", cleaned);
    }

    private static String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    static List<String> splitBannerLines(String rawError) {
        String[] rawLines = rawError.split("\n");
        List<String> lines = new ArrayList<>(rawLines.length);
        for (String rawLine : rawLines) {
            String plain = ChatUtils.stripFormatting(rawLine).trim();
            if (plain.startsWith("CoreProtect - ")) {
                plain = plain.substring("CoreProtect - ".length()).trim();
            }
            if (!plain.isEmpty()) {
                lines.add(plain);
            }
        }
        if (lines.isEmpty() && !rawError.trim().isEmpty()) {
            lines.add(rawError.trim());
        }
        return lines;
    }

    static String resolveLabel(String label, Player player) {
        if (label != null && !label.trim().isEmpty()) {
            return label.trim();
        }
        if (player != null) {
            if (player.hasPermission("coreprotect.co")) {
                return "co";
            }
            if (player.hasPermission("coreprotect.core")) {
                return "core";
            }
            if (player.hasPermission("coreprotect.coreprotect")) {
                return "coreprotect";
            }
        }
        return "co";
    }
}
