package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.config.Config;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.action.SessionActions;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.WorldUtils;

public final class LookupBuilderUi {

    private static final int BUTTON_CONTENT_LENGTH = 16 - ": ".length();
    private static final Map<Integer, String> PERMISSION_ACTION_KEYS = orderedPermissionActions();

    private LookupBuilderUi() {
    }

    public static String formatCommandPreview(String label, UiFilterDraft draft) {
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        String[] args = synthesizeArgs(draft, 1, 0);
        return "/" + safeLabel + " " + String.join(" ", args);
    }

    private static Map<Integer, String> orderedPermissionActions() {
        Map<Integer, String> map = new LinkedHashMap<>();
        map.put(LookupActions.INTERACTION, "click");
        map.put(LookupActions.ENTITY_KILL, "kill");
        map.put(LookupActions.ENTITY_SPAWN, "spawn");
        map.put(LookupActions.CHAT, "chat");
        map.put(LookupActions.COMMAND, "command");
        map.put(LookupActions.SESSION, "session");
        map.put(LookupActions.USERNAME, "username");
        map.put(LookupActions.SIGN, "sign");
        return Collections.unmodifiableMap(map);
    }

    public static boolean open(Player player, String label) {
        return open(player, label, null, null, null);
    }

    public static boolean open(Player player, String label, UiFilterDraft draft) {
        return open(player, label, draft, null, null);
    }

    public static boolean open(Player player, String label, UiFilterDraft draft, String errorMessage) {
        return open(player, label, draft, errorMessage, null);
    }

    public static boolean open(Player player, String label, UiFilterDraft draft, String errorMessage, Runnable onBack) {
        UiFilterDraft effectiveDraft = draft == null ? UiFilterDraft.EMPTY : draft;
        return openHub(player, label, effectiveDraft, errorMessage, onBack);
    }

    private static boolean openHub(Player player, String label, UiFilterDraft effectiveDraft, String errorMessage, Runnable onBack) {
        if (player == null || UiDeliveryMode.resolve(player, UiContext.current(), false) != UiDeliveryMode.DIALOG) {
            return false;
        }
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();

        boolean hasLookup = player.hasPermission("coreprotect.lookup");
        boolean hasNear = player.hasPermission("coreprotect.lookup.near");
        if (effectiveDraft.nearMode() ? (!hasNear && !hasLookup) : !hasLookup) {
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return false;
        }

        List<UiInput.Option> actionOptions = buildActionOptions(player, effectiveDraft.action(), effectiveDraft.nearMode());
        if (actionOptions.isEmpty()) {
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return false;
        }

        String commandPreview = formatCommandPreview(safeLabel, effectiveDraft);
        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_PERFORM_LOOKUP))
                .columns(3);

        screen.addBody(buildPreviewLine(commandPreview));

        if (errorMessage != null && !errorMessage.trim().isEmpty()) {
            for (String line : errorMessage.split("\n")) {
                String clean = stripCoreProtectPrefix(line).trim();
                if (!clean.isEmpty()) {
                    screen.addBody(UiBodyLine.of(Color.RED, clean));
                }
            }
        }

        boolean allowSpatialScope = hasLookup;
        LookupFilterEditors.Host editorHost = LookupFilterEditors.Host.lookup(safeLabel, onBack);
        UiScope.addDraft(screen, effectiveDraft, editorHost);

        screen.addButton(UiButton.of(
                formatCsvButtonLabel(Phrase.UI_FILTER_USERS, effectiveDraft.users()),
                filterTooltip(Phrase.build(Phrase.UI_FIELD_PLAYERS_OR_CAUSES) + " (u:)", effectiveDraft.users(), Phrase.build(Phrase.UI_MODE_ALL)),
                UiAction.callback((p, r) -> LookupFilterEditors.openUsersEditor(p, editorHost, effectiveDraft, null, null))));

        screen.addButton(UiButton.of(
                formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_TIME), effectiveDraft.time()),
                filterTooltip(Phrase.build(Phrase.UI_FIELD_TIME), effectiveDraft.time(), Phrase.build(Phrase.UI_ACTION_ANY_TIME)),
                UiAction.callback((p, r) -> LookupFilterEditors.openTimeEditor(p, editorHost, effectiveDraft, null, null, null))));

        if (allowSpatialScope) {
            screen.addButton(UiButton.of(
                    formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_RADIUS), effectiveDraft.radius()),
                    filterTooltip(Phrase.build(Phrase.UI_FIELD_RADIUS), effectiveDraft.radius(), "-"),
                    UiAction.callback((p, r) -> LookupFilterEditors.openRadiusEditor(p, editorHost, effectiveDraft, null, null, null))));
        }

        screen.addButton(UiButton.of(
                formatCsvButtonLabel(Phrase.UI_FILTER_ACTION, effectiveDraft.action()),
                filterTooltip(Phrase.build(Phrase.UI_FIELD_ACTION), effectiveDraft.action(), Phrase.build(Phrase.UI_MODE_ALL)),
                UiAction.callback((p, r) -> LookupFilterEditors.openActionEditor(p, editorHost, effectiveDraft))));

        screen.addButton(UiButton.of(
                formatCsvButtonLabel(Phrase.UI_FILTER_INCLUDE, effectiveDraft.include()),
                filterTooltip(Phrase.build(Phrase.UI_FIELD_INCLUDE), effectiveDraft.include(), Phrase.build(Phrase.UI_MODE_ALL)),
                UiAction.callback((p, r) -> LookupFilterEditors.openIncludeEditor(p, editorHost, effectiveDraft, null, null))));

        screen.addButton(UiButton.of(
                formatCsvButtonLabel(Phrase.UI_FILTER_EXCLUDE, effectiveDraft.exclude()),
                filterTooltip(Phrase.build(Phrase.UI_FIELD_EXCLUDE), effectiveDraft.exclude(), "-"),
                UiAction.callback((p, r) -> LookupFilterEditors.openExcludeEditor(p, editorHost, effectiveDraft, null, null))));

        if (allowSpatialScope) {
            screen.addButton(UiButton.of(
                    formatCoordinatesButtonLabel(effectiveDraft.coordinates()),
                    filterTooltip(Phrase.build(Phrase.UI_FIELD_COORDINATES), effectiveDraft.coordinates(), Phrase.build(Phrase.UI_ACTION_USE_CURRENT_POS)),
                    UiAction.callback((p, r) -> LookupFilterEditors.openCoordinatesEditor(p, editorHost, effectiveDraft, null, null))));
        }

        screen.addButton(UiButton.of(
                formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_TEXT), effectiveDraft.filter()),
                filterTooltip(Phrase.build(Phrase.UI_FIELD_FILTER), effectiveDraft.filter(), "-"),
                UiAction.callback((p, r) -> LookupFilterEditors.openTextFilterEditor(p, editorHost, effectiveDraft, null, null))));

        String outputSummary = describeOutputSummary(effectiveDraft);
        screen.addButton(UiButton.of(
                formatOutputButtonLabel(effectiveDraft),
                filterTooltip(Phrase.build(Phrase.UI_FILTER_OUTPUT), outputSummary, Phrase.build(Phrase.UI_MODE_DETAIL)),
                UiAction.callback((p, r) -> LookupFilterEditors.openOutputEditor(p, editorHost, effectiveDraft, null, null))));

        screen.addButton(UiButton.of(
                Color.GREEN + Phrase.build(Phrase.UI_TITLE_PERFORM_LOOKUP),
                Color.GREY + commandPreview,
                UiAction.callback((p, r) -> submitDraft(p, safeLabel, effectiveDraft, onBack))));

        UiFilterDraft clearDraft = effectiveDraft.nearMode()
                ? UiFilterDraft.builder().nearMode(true).build()
                : UiFilterDraft.EMPTY;
        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_CLEAR_ALL),
                UiAction.callback((p, r) -> openHub(p, safeLabel, clearDraft, null, onBack))));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
            if (onBack != null) {
                onBack.run();
                return;
            }
            if (!UiNavigation.openMenu(p, safeLabel)) {
                if (PaperAdapter.ADAPTER != null) {
                    PaperAdapter.ADAPTER.closeUi(p);
                }
            }
        })));

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return UiNavigation.show(player, screen.build());
    }

    private static UiBodyLine buildPreviewLine(String commandPreview) {
        return buildPreviewLine(Phrase.build(Phrase.UI_LABEL_LOOKUP, "\0"), commandPreview);
    }

    static UiBodyLine buildPreviewLine(String template, String commandPreview) {
        int split = template.indexOf('\0');
        String prefix = split >= 0 ? template.substring(0, split) : (template + " ");
        String suffix = (split >= 0 && split + 1 < template.length()) ? template.substring(split + 1) : null;
        UiInlineAction copySpan = UiInlineAction.of(
                Color.DARK_AQUA + commandPreview,
                Color.GREY + Phrase.build(Phrase.UI_ACTION_COPY_COMMAND),
                UiAction.suggestOrCopy(commandPreview));
        return UiBodyLine.of(
                Color.GREY + prefix,
                null,
                List.of(copySpan),
                suffix == null || suffix.isEmpty() ? null : Color.GREY + suffix);
    }

    static String formatToggleButtonLabel(String baseLabel, boolean enabled) {
        String state = Phrase.build(Phrase.UI_STATE_TOGGLE, enabled ? Selector.FIRST : Selector.SECOND);
        String caption = LookupFilterEditors.truncateButton(baseLabel, Math.max(4, BUTTON_CONTENT_LENGTH - state.length()));
        return formatValue(caption, state, 0, enabled ? Color.DARK_AQUA : Color.GREY);
    }

    static String formatCoordinatesButtonLabel(String coordinates) {
        return coordinates == null || coordinates.isEmpty() ? Phrase.build(Phrase.UI_FILTER_COORDINATES)
                : formatFilterButtonLabel("XYZ", coordinates);
    }

    static String formatFilterButtonLabel(String baseLabel, String value) {
        return formatValue(baseLabel, value, 0, Color.DARK_AQUA);
    }

    static String formatCsvButtonLabel(Phrase field, String csv) {
        String label = Phrase.build(field);
        if (csv == null || csv.isEmpty()) {
            return label;
        }
        String first = "";
        int count = 0;
        for (String part : csv.split(",")) {
            String value = part.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (count == 0) {
                first = value;
            }
            count++;
        }
        return count == 0 ? label : formatValue(label, first, count - 1, Color.DARK_AQUA);
    }

    private static String formatValue(String label, String value, int additional, String color) {
        if (value == null || value.isEmpty()) {
            return label;
        }
        String suffix = additional > 0 ? " +" + additional : "";
        int available = BUTTON_CONTENT_LENGTH - suffix.length();
        String caption = LookupFilterEditors.truncateButton(label, available - Math.min(4, value.length()));
        String shown = LookupFilterEditors.truncateButton(value, available - caption.length());
        return caption + ": " + color + shown + suffix;
    }

    private static String formatOutputButtonLabel(UiFilterDraft draft) {
        List<String> parts = new ArrayList<>(3);
        String mode = draft.viewMode().trim().toUpperCase(Locale.ROOT);
        if (LookupOutputMode.SUMMARY.name().equals(mode)) {
            parts.add("#summary");
        }
        else if (LookupOutputMode.COUNT.name().equals(mode)) {
            parts.add("#count");
        }
        if (!draft.rollbackState().isEmpty()) {
            parts.add(draft.rollbackState());
        }
        if (draft.rows() > 0) {
            parts.add("rows:" + draft.rows());
        }
        String label = Phrase.build(Phrase.UI_FILTER_OUTPUT);
        return parts.isEmpty() ? label : formatValue(label, parts.get(0), parts.size() - 1, Color.DARK_AQUA);
    }

    private static String describeOutputSummary(UiFilterDraft draft) {
        List<String> parts = new ArrayList<>(3);
        String mode = draft.viewMode().trim().toUpperCase(Locale.ROOT);
        if (LookupOutputMode.SUMMARY.name().equals(mode)) {
            parts.add(Phrase.build(Phrase.UI_MODE_SUMMARY));
        }
        else if (LookupOutputMode.COUNT.name().equals(mode)) {
            parts.add(Phrase.build(Phrase.UI_MODE_COUNT));
        }
        if ("#rolledback".equalsIgnoreCase(draft.rollbackState())) {
            parts.add(Phrase.build(Phrase.UI_MODE_ROLLED_BACK));
        }
        else if ("#restored".equalsIgnoreCase(draft.rollbackState())) {
            parts.add(Phrase.build(Phrase.UI_MODE_NOT_ROLLED_BACK));
        }
        if (draft.rows() > 0) {
            parts.add("rows:" + draft.rows());
        }
        return String.join(" · ", parts);
    }

    static String filterTooltip(String fieldLabel, String currentValue, String emptyFallback) {
        String shown = (currentValue == null || currentValue.isEmpty()) ? emptyFallback : currentValue;
        return Color.WHITE + fieldLabel + "\n" + currentValue(shown);
    }

    static String currentValue(String value) {
        String color = "-".equals(value) ? Color.GREY : Color.DARK_AQUA;
        return Color.GREY + Phrase.build(Phrase.UI_LABEL_CURRENT, color + value);
    }

    private static void submitDraft(Player player, String label, UiFilterDraft submitted, Runnable onBack) {
        String[] args = synthesizeArgs(submitted, 1, 0);
        List<String> errors = new ArrayList<>();
        boolean hasLookupPerm = player.hasPermission("coreprotect.lookup")
                || (submitted.nearMode() && player.hasPermission("coreprotect.lookup.near"));
        try (UiContext.Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
            StandardLookupRequest request = LookupCommand.prepareStandardLookup(player, label, hasLookupPerm, args, errors::add, submitted);
            if (request == null) {
                String errorBanner = errors.isEmpty()
                        ? Phrase.build(Phrase.INVALID_PARAMETER, "")
                        : String.join("\n", errors);
                openHub(player, label, submitted, errorBanner, onBack);
                return;
            }
            LookupCommand.startStandardLookup(player, LookupCommand.commandForLabel(label), request, null, label, submitted);
        }
    }

    static int parseBoundedRows(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 4) {
            return -1;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        try {
            int val = Integer.parseInt(raw);
            return (val >= LookupCommand.MIN_UI_ROWS && val <= LookupCommand.MAX_UI_ROWS) ? val : -1;
        }
        catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String[] synthesizeArgs(UiFilterDraft draft) {
        return synthesizeArgs(draft, 1, 0);
    }

    public static String[] synthesizeArgs(UiFilterDraft draft, int page, int rows) {
        UiFilterDraft safe = draft == null ? UiFilterDraft.EMPTY : draft;
        List<String> args = new ArrayList<>();
        args.add(safe.nearMode() ? "near" : "lookup");

        String users = normalizeUsers(safe.users());
        if (!users.isEmpty()) {
            args.add("u:" + users);
        }

        String time = normalizeTime(safe.time());
        if (!time.isEmpty()) {
            args.add("t:" + time);
        }

        String radius = normalizeRadius(safe.radius());
        if (!radius.isEmpty() && !"default".equalsIgnoreCase(radius)) {
            args.add("r:" + radius);
        }

        String coordinates = normalizeCoordinates(safe.coordinates());
        if (!coordinates.isEmpty()) {
            args.add("c:" + coordinates);
        }

        String rollbackState = safe.rollbackState().trim();
        if (!rollbackState.isEmpty()) {
            args.add(rollbackState);
        }

        String action = stripOptionalPrefix(safe.action(), "action:", "a:").trim();
        if (!action.isEmpty()) {
            args.add("a:" + action);
        }

        String include = normalizeInclude(safe.include());
        if (!include.isEmpty()) {
            args.add("i:" + include);
        }

        String exclude = normalizeExclude(safe.exclude());
        if (!exclude.isEmpty()) {
            args.add("e:" + exclude);
        }

        String filter = normalizeFilter(safe.filter());
        if (!filter.isEmpty()) {
            args.add("f:" + filter);
        }

        String viewMode = safe.viewMode().trim().toUpperCase(Locale.ROOT);
        if (LookupOutputMode.SUMMARY.name().equals(viewMode)) {
            args.add("#summary");
        }
        else if (LookupOutputMode.COUNT.name().equals(viewMode)) {
            args.add("#count");
        }

        if (page > 1) {
            args.add("page:" + page);
        }
        int effectiveRows = rows > 0 ? rows : safe.rows();
        if (effectiveRows > 0) {
            args.add("rows:" + effectiveRows);
        }
        return args.toArray(new String[0]);
    }

    public static List<UiInput.Option> buildActionOptions(Player player, String selectedAction, boolean nearMode) {
        if (player == null) {
            return Collections.emptyList();
        }
        String selected = selectedAction == null ? "" : selectedAction.trim();
        List<OptionSpec> specs = new ArrayList<>();

        boolean canBlock = player.hasPermission("coreprotect.lookup.block");
        boolean canContainer = player.hasPermission("coreprotect.lookup.container");
        boolean canInventory = player.hasPermission("coreprotect.lookup.inventory");
        boolean canItem = player.hasPermission("coreprotect.lookup.item");

        if (canBlock || (nearMode && !player.isPermissionSet("coreprotect.lookup.block"))) {
            specs.add(new OptionSpec("", Phrase.build(Phrase.UI_MODE_ALL)));
        }
        if (canBlock) {
            specs.add(new OptionSpec("block", "block"));
            specs.add(new OptionSpec("+block", "+block"));
            specs.add(new OptionSpec("-block", "-block"));
        }
        if (canContainer) {
            specs.add(new OptionSpec("container", "container"));
            specs.add(new OptionSpec("+container", "+container"));
            specs.add(new OptionSpec("-container", "-container"));
        }
        if (canInventory) {
            specs.add(new OptionSpec("inventory", "inventory"));
            specs.add(new OptionSpec("+inventory", "+inventory"));
            specs.add(new OptionSpec("-inventory", "-inventory"));
        }
        if (canItem) {
            specs.add(new OptionSpec("item", "item"));
            specs.add(new OptionSpec("+item", "+item"));
            specs.add(new OptionSpec("-item", "-item"));
        }

        for (Map.Entry<Integer, String> entry : PERMISSION_ACTION_KEYS.entrySet()) {
            String permission = LookupCommand.LOOKUP_ACTION_PERMISSIONS.get(entry.getKey());
            if (permission != null && player.hasPermission(permission)) {
                String actionKey = entry.getValue();
                specs.add(new OptionSpec(actionKey, actionKey));
            }
        }

        boolean matchedSelected = false;
        for (OptionSpec spec : specs) {
            if (spec.id.equalsIgnoreCase(selected)) {
                matchedSelected = true;
                break;
            }
        }
        if (!matchedSelected && !selected.isEmpty()) {
            ActionParser.ParseResult parsed = ActionParser.parseActions(new String[] { "lookup", "a:" + selected }, true);
            List<Integer> actions = parsed.getActions();
            if (parsed.getIncompatibleAction() == null && !actions.contains(-1) && LookupCommand.hasLookupActionPermissions(player, actions)) {
                specs.add(new OptionSpec(selected, selected));
                matchedSelected = true;
            }
        }

        if (specs.isEmpty()) {
            return Collections.emptyList();
        }
        List<UiInput.Option> options = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            OptionSpec spec = specs.get(i);
            boolean initial = matchedSelected ? spec.id.equalsIgnoreCase(selected) : (i == 0);
            options.add(UiInput.option(spec.id, spec.display, initial));
        }
        return options;
    }

    static List<UiInput.Option> buildRollbackStateOptions(String selectedState) {
        String normalized = selectedState == null ? "" : selectedState.trim().toLowerCase(Locale.ROOT);
        boolean rolledBack = "#rolledback".equals(normalized) || "rolledback".equals(normalized) || "#rb".equals(normalized);
        boolean restored = "#restored".equals(normalized) || "restored".equals(normalized) || "#active".equals(normalized);
        boolean any = !rolledBack && !restored;
        List<UiInput.Option> options = new ArrayList<>(3);
        options.add(UiInput.option("", Phrase.build(Phrase.UI_MODE_ALL), any));
        options.add(UiInput.option("#rolledback", Phrase.build(Phrase.UI_MODE_ROLLED_BACK), rolledBack));
        options.add(UiInput.option("#restored", Phrase.build(Phrase.UI_MODE_NOT_ROLLED_BACK), restored));
        return options;
    }

    static List<UiInput.Option> buildViewModeOptions(String selectedMode) {
        String normalized = selectedMode == null ? "" : selectedMode.trim().toUpperCase(Locale.ROOT);
        boolean isSummary = LookupOutputMode.SUMMARY.name().equals(normalized);
        boolean isCount = LookupOutputMode.COUNT.name().equals(normalized);
        boolean isDetail = !isSummary && !isCount;
        List<UiInput.Option> options = new ArrayList<>(3);
        options.add(UiInput.option(LookupOutputMode.DETAIL.name(), Phrase.build(Phrase.UI_MODE_DETAIL), isDetail));
        options.add(UiInput.option(LookupOutputMode.SUMMARY.name(), Phrase.build(Phrase.UI_MODE_SUMMARY), isSummary));
        options.add(UiInput.option(LookupOutputMode.COUNT.name(), Phrase.build(Phrase.UI_MODE_COUNT), isCount));
        return options;
    }

    public static UiFilterDraft draftFromRequest(StandardLookupRequest request) {
        if (request == null) {
            return UiFilterDraft.EMPTY;
        }
        StandardLookupRequest.Scope scope = request.scope;
        StandardLookupRequest.Filters filters = request.filters;

        Integer[] radiusArr = scope != null ? scope.radius() : null;
        String radius = filters != null && filters.users.contains("#container") ? "" : formatRadius(scope);

        String users = "";
        if (filters != null && filters.users != null && !filters.users.isEmpty()) {
            if (filters.users.size() == 1 && "#global".equals(filters.users.get(0)) && radiusArr != null) {
                users = "";
            }
            else {
                users = String.join(",", filters.users);
            }
        }

        String explicitTime = LookupCommand.explicitTimeFor(request);
        String time = (explicitTime != null && !explicitTime.isEmpty())
                ? explicitTime
                : (scope != null ? formatTimeRange(scope.startTime, scope.endTime) : "");

        String coordinates = "";
        String explicitCoords = LookupCommand.explicitCoordinatesFor(request);
        if (explicitCoords != null && !explicitCoords.isEmpty()) {
            coordinates = explicitCoords;
        }

        String rollbackState = "";
        if (request.rollbackState == LookupRollbackState.ROLLED_BACK) {
            rollbackState = "#rolledback";
        }
        else if (request.rollbackState == LookupRollbackState.NOT_ROLLED_BACK) {
            rollbackState = "#restored";
        }

        String action = filters != null ? (filters.implicitNearBlocks ? "" : formatActionString(filters.actions)) : "";
        String include = filters != null ? formatTargets(filters.includedBlocks) : "";
        String exclude = filters != null ? formatExcluded(filters.excludedBlocks.keySet(), filters.excludedUsers, filters.actions) : "";
        String filter = (filters != null && filters.messages != null) ? String.join(",", filters.messages) : "";
        String viewMode = request.outputMode != null ? request.outputMode.name() : LookupOutputMode.DETAIL.name();

        int explicitRows = LookupCommand.explicitRowsFor(request);
        return UiFilterDraft.builder()
                .users(users)
                .time(time)
                .radius(radius)
                .coordinates(coordinates)
                .rollbackState(rollbackState)
                .action(action)
                .include(include)
                .exclude(exclude)
                .filter(filter)
                .viewMode(viewMode)
                .rows(explicitRows >= LookupCommand.MIN_UI_ROWS && explicitRows <= LookupCommand.MAX_UI_ROWS ? explicitRows : 0)
                .nearMode(request.origin == StandardLookupRequest.Origin.NEAR)
                .area(scope)
                .window(scope == null ? 0 : scope.startTime, scope == null ? 0 : scope.endTime > 0 ? scope.endTime : scope.capturedAt)
                .build();
    }

    private static String formatRadius(StandardLookupRequest.Scope scope) {
        if (scope == null) {
            return "";
        }
        Integer[] r = scope.radius();
        if (r != null && r.length >= 7) {
            if (r.length >= 8 && r[7] != null && r[7] != 0) {
                return "#worldedit";
            }
            return formatDimensions(r);
        }
        if (scope.pendingWorldName != null && !scope.pendingWorldName.isEmpty()) {
            return "#" + scope.pendingWorldName;
        }
        if (scope.explicitWorldId > 0) {
            String worldName = WorldUtils.getWorldName(scope.explicitWorldId);
            if (worldName != null && !worldName.isEmpty()) {
                return "#" + worldName;
            }
            return "#global";
        }
        return "#global";
    }

    static String formatDimensions(Integer[] r) {
        int rx = (int) Math.max(0L, ((long) r[2] - r[1]) / 2L);
        int rz = (int) Math.max(0L, ((long) r[6] - r[5]) / 2L);
        if (r[3] != null && r[4] != null) {
            int ry = (int) Math.max(0L, ((long) r[4] - r[3]) / 2L);
            if (rx == rz) {
                return rx + "x" + ry;
            }
            return rx + "x" + ry + "x" + rz;
        }
        if (rx == rz) {
            return Integer.toString(rx);
        }
        int max = (r[0] != null && r[0] > 0) ? r[0] : Math.max(rx, rz);
        return Integer.toString(max);
    }

    private static String formatTimeRange(long startTime, long endTime) {
        if (startTime <= 0L) {
            return "";
        }
        long now = System.currentTimeMillis() / 1000L;
        long startAgo = Math.max(1L, now - startTime);
        if (endTime <= 0L) {
            return formatDuration(startAgo);
        }
        long endAgo = Math.max(1L, now - endTime);
        if (startAgo > endAgo) {
            return formatDuration(startAgo) + "-" + formatDuration(endAgo);
        }
        if (endAgo > startAgo) {
            return formatDuration(endAgo) + "-" + formatDuration(startAgo);
        }
        return formatDuration(startAgo);
    }

    private static String formatDuration(long totalSeconds) {
        long remaining = Math.max(1L, totalSeconds);
        StringBuilder out = new StringBuilder();
        long[] unitSeconds = { 31536000L, 2592000L, 604800L, 86400L, 3600L, 60L, 1L };
        String[] unitSuffixes = { "y", "mo", "w", "d", "h", "m", "s" };
        for (int i = 0; i < unitSeconds.length; i++) {
            long count = remaining / unitSeconds[i];
            if (count > 0L) {
                out.append(count).append(unitSuffixes[i]);
                remaining %= unitSeconds[i];
            }
        }
        return out.length() == 0 ? "1s" : out.toString();
    }

    static String formatActionString(List<Integer> actions) {
        if (actions == null || actions.isEmpty()) {
            return "";
        }
        List<Integer> filtered = new ArrayList<>(actions.size());
        for (Integer action : actions) {
            if (action != null && action != LookupActions.INSPECT_CONTAINER) {
                filtered.add(action);
            }
        }
        if (filtered.isEmpty()) {
            return "";
        }
        boolean hasBreak = filtered.contains(LookupActions.BLOCK_BREAK);
        boolean hasPlace = filtered.contains(LookupActions.BLOCK_PLACE);
        boolean hasContainer = filtered.contains(LookupActions.CONTAINER);
        boolean hasItem = filtered.contains(LookupActions.ITEM);

        if (filtered.size() == 2 && hasBreak && hasPlace) {
            return "block";
        }
        if (filtered.size() == 1 && hasPlace) {
            return "+block";
        }
        if (filtered.size() == 1 && hasBreak) {
            return "-block";
        }
        if (hasContainer && hasItem) {
            if (filtered.contains(ItemTransactionActions.ADD)) {
                return "-inventory";
            }
            if (filtered.contains(ItemTransactionActions.REMOVE)) {
                return "+inventory";
            }
            if (filtered.size() == 2) {
                return "inventory";
            }
        }
        if (hasContainer && !hasItem) {
            if (filtered.contains(ItemTransactionActions.ADD)) {
                return "+container";
            }
            if (filtered.contains(ItemTransactionActions.REMOVE)) {
                return "-container";
            }
            if (filtered.size() == 1) {
                return "container";
            }
        }
        if (hasItem && !hasContainer) {
            if (filtered.contains(ItemTransactionActions.ADD)) {
                return "+item";
            }
            if (filtered.contains(ItemTransactionActions.REMOVE)) {
                return "-item";
            }
            if (filtered.size() == 1) {
                return "item";
            }
        }
        if (filtered.contains(LookupActions.SESSION)) {
            if (filtered.contains(SessionActions.LOGIN)) {
                return "+session";
            }
            if (filtered.contains(SessionActions.LOGOUT)) {
                return "-session";
            }
            if (filtered.size() == 1) {
                return "session";
            }
        }
        if (filtered.size() == 1) {
            String key = PERMISSION_ACTION_KEYS.get(filtered.get(0));
            if (key != null) {
                return key;
            }
        }
        List<String> parts = new ArrayList<>();
        for (Integer action : filtered) {
            String name = LookupActions.getActionString(action);
            if (!"unknown".equals(name)) {
                parts.add("place".equals(name) ? "+block" : ("break".equals(name) ? "-block" : name));
            }
        }
        return String.join(",", parts);
    }

    private static String formatTargets(List<Object> targets) {
        if (targets == null || targets.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(targets.size());
        for (Object target : targets) {
            String token = formatTargetToken(target);
            if (token != null && !token.isEmpty()) {
                parts.add(token);
            }
        }
        return String.join(",", parts);
    }

    private static String formatExcluded(Set<Object> excludedBlocks, List<String> excludedUsers, List<Integer> actions) {
        boolean inventoryLookup = actions != null && LookupActions.isInventoryLookup(actions);
        List<String> parts = new ArrayList<>();
        if (excludedBlocks != null) {
            for (Object target : excludedBlocks) {
                if (inventoryLookup && (target == Material.FIRE || target == Material.WATER || target == Material.FARMLAND)) {
                    continue;
                }
                String token = formatTargetToken(target);
                if (token != null && !token.isEmpty()) {
                    parts.add(token);
                }
            }
        }
        if (excludedUsers != null) {
            for (String user : excludedUsers) {
                if (inventoryLookup && "#hopper".equals(user)) {
                    continue;
                }
                if (user != null && !user.isEmpty()) {
                    parts.add(user);
                }
            }
        }
        return String.join(",", parts);
    }

    static String formatTargetToken(Object target) {
        if (target instanceof Material) {
            return ((Material) target).name().toLowerCase(Locale.ROOT);
        }
        if (target instanceof EntityType) {
            return ((EntityType) target).name().toLowerCase(Locale.ROOT);
        }
        if (target instanceof String) {
            String text = (String) target;
            return text.startsWith("minecraft:") ? text.substring("minecraft:".length()) : text;
        }
        return null;
    }

    static String normalizeUsers(String raw) {
        return normalizeCsv(stripOptionalPrefix(raw, "users:", "user:", "u:", "p:"));
    }

    static String normalizeTime(String raw) {
        return stripOptionalPrefix(raw, "time:", "t:").trim().replaceAll("\\s+", "");
    }

    static String normalizeRadius(String raw) {
        return stripOptionalPrefix(raw, "radius:", "r:").trim();
    }

    static String normalizeCoordinates(String raw) {
        return stripOptionalPrefix(raw,
                "coordinates:", "coordinate:", "cordinates:", "cordinate:", "position:", "location:",
                "coords:", "coord:", "cords:", "cord:", "c:").trim();
    }

    static String normalizeInclude(String raw) {
        return normalizeCsv(stripOptionalPrefix(raw, "include:", "blocks:", "block:", "items:", "item:", "type:", "i:", "b:"));
    }

    static String normalizeExclude(String raw) {
        return normalizeCsv(stripOptionalPrefix(raw, "exclude:", "e:"));
    }

    static String normalizeFilter(String raw) {
        return stripOptionalPrefix(raw, "filter:", "f:").trim();
    }

    private static String stripOptionalPrefix(String raw, String... prefixes) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : prefixes) {
            if (lower.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return trimmed;
    }

    private static String normalizeCsv(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        String trimmed = raw.trim();
        String[] parts = trimmed.contains(",") ? trimmed.split(",") : trimmed.split("\\s+");
        List<String> tokens = new ArrayList<>(parts.length);
        for (String part : parts) {
            String token = part.trim();
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return String.join(",", tokens);
    }

    static String stripCoreProtectPrefix(String message) {
        if (message == null) {
            return "";
        }
        String coloredPrefix = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- ";
        if (message.startsWith(coloredPrefix)) {
            return message.substring(coloredPrefix.length());
        }
        String plainPrefix = "CoreProtect - ";
        if (message.startsWith(plainPrefix)) {
            return message.substring(plainPrefix.length());
        }
        return message;
    }

    private static final class OptionSpec {
        private final String id;
        private final String display;

        private OptionSpec(String id, String display) {
            this.id = id;
            this.display = display;
        }
    }
}
