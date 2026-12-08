package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.entity.Player;

import net.coreprotect.command.PurgeCommand;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;

public final class PurgeUi {

    private static final String KEY_TIME = "time";
    private static final String KEY_RADIUS = "radius";
    private static final String KEY_COORDINATES = "coordinates";
    private static final String KEY_INCLUDE = "include";
    private static final String KEY_EXCLUDE = "exclude";
    private static final String KEY_KILLS = "kills";
    private static final String KEY_OPTIMIZE = "optimize";

    private PurgeUi() {
    }

    public static final class PurgeDraft {

        public static final PurgeDraft EMPTY = new PurgeDraft("", "", "", "", "", false, false);

        private final String time;
        private final String radius;
        private final String coordinates;
        private final String include;
        private final String exclude;
        private final boolean killsOnly;
        private final boolean optimize;

        public PurgeDraft(String time, String radius, String include, String exclude, boolean killsOnly, boolean optimize) {
            this(time, radius, "", include, exclude, killsOnly, optimize);
        }

        public PurgeDraft(String time, String radius, String coordinates, String include, String exclude, boolean killsOnly, boolean optimize) {
            this.time = time == null ? "" : time;
            this.radius = radius == null ? "" : radius;
            this.coordinates = coordinates == null ? "" : coordinates;
            this.include = include == null ? "" : include;
            this.exclude = exclude == null ? "" : exclude;
            this.killsOnly = killsOnly;
            this.optimize = optimize;
        }

        public String time() {
            return time;
        }

        public String radius() {
            return radius;
        }

        public String coordinates() {
            return coordinates;
        }

        public String include() {
            return include;
        }

        public String exclude() {
            return exclude;
        }

        public boolean killsOnly() {
            return killsOnly;
        }

        public boolean optimize() {
            return optimize;
        }
    }

    public static boolean open(Player player, String label, String errorMessage) {
        return open(player, label, PurgeDraft.EMPTY, errorMessage);
    }

    public static boolean open(Player player, String label, PurgeDraft draft, String errorMessage) {
        if (player == null) {
            return false;
        }
        if (!player.hasPermission("coreprotect.purge")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        String safeLabel = RollbackBuilderUi.resolveLabel(label, player);
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            return showStatusCard(player, safeLabel, Phrase.build(Phrase.UI_TITLE_PURGE_BUILDER), false, List.of(Phrase.build(Phrase.UPGRADE_IN_PROGRESS)));
        }
        if (ConfigHandler.purgeRunning || PurgeCommand.isPurgeWorkerRunning()) {
            return showStatusCard(player, safeLabel, Phrase.build(Phrase.UI_TITLE_PURGE_BUILDER), false, List.of(Phrase.build(Phrase.PURGE_IN_PROGRESS)));
        }
        if (Consumer.isDatabaseReloadRunning()) {
            return showStatusCard(player, safeLabel, Phrase.build(Phrase.UI_TITLE_PURGE_BUILDER), false, List.of(Phrase.build(Phrase.DATABASE_BUSY)));
        }

        PurgeDraft safeDraft = draft == null ? PurgeDraft.EMPTY : draft;

        UiForm.Builder form = UiForm.builder(Phrase.build(Phrase.UI_TITLE_PURGE_BUILDER));
        if (errorMessage != null && !errorMessage.isBlank()) {
            for (String line : RollbackBuilderUi.splitBannerLines(errorMessage)) {
                form.addIntro(UiBodyLine.of(Color.RED, line));
            }
        }
        form.addIntro(Color.GREY + Phrase.build(Phrase.HELP_PURGE_1));

        form.addInput(UiInput.text(KEY_TIME, Phrase.build(Phrase.UI_FIELD_TIME), safeDraft.time()));
        form.addInput(UiInput.text(KEY_RADIUS, Phrase.build(Phrase.UI_FIELD_RADIUS), safeDraft.radius()));
        form.addInput(UiInput.text(KEY_COORDINATES, Phrase.build(Phrase.UI_FIELD_COORDINATES), safeDraft.coordinates()));
        form.addInput(UiInput.text(KEY_INCLUDE, Phrase.build(Phrase.UI_FIELD_INCLUDE), safeDraft.include()));
        form.addInput(UiInput.text(KEY_EXCLUDE, Phrase.build(Phrase.UI_FIELD_EXCLUDE), safeDraft.exclude()));
        form.addInput(UiInput.bool(KEY_KILLS, Phrase.build(Phrase.HELP_PURGE_7) + " (a:kill)", safeDraft.killsOnly()));
        form.addInput(UiInput.bool(KEY_OPTIMIZE, Phrase.build(Phrase.UI_FIELD_OPTIMIZE), safeDraft.optimize()));

        form.submitLabel(Phrase.build(Phrase.UI_ACTION_SUBMIT));
        form.cancelButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_BACK),
                UiAction.callback((backPlayer, ignored) -> {
                    if (!MenuUi.showAdminTools(backPlayer, safeLabel) && !UiNavigation.openMenu(backPlayer, safeLabel)) {
                        PaperAdapter.ADAPTER.closeUi(backPlayer);
                    }
                })));
        form.submitHandler((submittedPlayer, response) -> handleSubmit(submittedPlayer, safeLabel, safeDraft, response));

        return PaperAdapter.ADAPTER.showUiForm(player, form.build());
    }

    private static void handleSubmit(Player player, String label, PurgeDraft previousDraft, UiResponse response) {
        if (!player.hasPermission("coreprotect.purge")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            PaperAdapter.ADAPTER.closeUi(player);
            return;
        }

        String rawCoords = response.getText(KEY_COORDINATES);
        PurgeDraft submitted = new PurgeDraft(
                trimOrEmpty(response.getText(KEY_TIME)),
                trimOrEmpty(response.getText(KEY_RADIUS)),
                rawCoords != null ? rawCoords.trim() : previousDraft.coordinates(),
                trimOrEmpty(response.getText(KEY_INCLUDE)),
                trimOrEmpty(response.getText(KEY_EXCLUDE)),
                response.getBoolean(KEY_KILLS, previousDraft.killsOnly()),
                response.getBoolean(KEY_OPTIMIZE, previousDraft.optimize()));

        String[] args = buildArgs(submitted);
        List<String> errors = new ArrayList<>();
        PurgeCommand.PreparedPurge prepared = PurgeCommand.validateAndPrepare(player, label, true, args, errors::add);
        if (prepared == null) {
            String errorText = errors.isEmpty() ? Phrase.build(Phrase.INVALID_PARAMETER, "") : String.join("\n", errors);
            open(player, label, submitted, errorText);
            return;
        }

        openConfirmation(player, label, prepared, submitted);
    }

    public static boolean openConfirmation(Player player, String label, PurgeCommand.PreparedPurge prepared, PurgeDraft backDraft) {
        if (player == null || prepared == null) {
            return false;
        }
        if (!player.hasPermission("coreprotect.purge")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        String safeLabel = RollbackBuilderUi.resolveLabel(label, player);
        String scope = "purge:" + String.join(" ", prepared.args());
        String token = UiTokenStore.issueToken(player, scope);
        if (token == null) {
            return false;
        }

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_CONFIRM_PURGE));
        screen.columns(2);
        screen.addBody(Color.RED + Phrase.build(Phrase.PURGE_NOTICE_2));
        screen.addBody(Color.GREY + Phrase.build(Phrase.PURGE_NOTICE_1));
        screen.addBody(UiBodyLine.of(Color.DARK_AQUA + "/" + safeLabel + " ", String.join(" ", prepared.args())));
        screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_WORLD) + ":", Color.WHITE + Chat.escapeComponentTags(prepared.worldName()));
        if (prepared.radius() != null && prepared.radius().length > 0 && prepared.radius()[0] != null) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_RADIUS) + ":", Color.WHITE + prepared.radius()[0]);
        }
        if (backDraft != null && !backDraft.coordinates().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_COORDINATES) + ":", Color.WHITE + Chat.escapeComponentTags(backDraft.coordinates()));
        }
        if (!prepared.timeDescription().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_TIME) + ":", Color.WHITE + Chat.escapeComponentTags(prepared.timeDescription()));
        }
        if (prepared.restrictCount() > 0 && !prepared.restrictTargets().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_INCLUDE) + ":", Color.WHITE + Chat.escapeComponentTags(prepared.restrictTargets()));
        }
        if (!prepared.excludeTargets().isEmpty()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_EXCLUDE) + ":", Color.WHITE + Chat.escapeComponentTags(prepared.excludeTargets()));
        }
        if (prepared.killsOnly()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_ACTION) + ":", Color.WHITE + "kill");
        }
        if (prepared.optimize()) {
            screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_OPTIMIZE) + ":", Color.WHITE + "true");
        }
        screen.addBody(Color.GREY + describeDatabaseEngineNote(ConfigHandler.databaseType));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CONFIRM), UiAction.callback((confirmedPlayer, ignored) -> {
            if (!confirmedPlayer.hasPermission("coreprotect.purge")) {
                Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            if (!UiTokenStore.consumeToken(confirmedPlayer, token, scope)) {
                Chat.sendMessage(confirmedPlayer, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_FAILED));
                PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                return;
            }
            List<String> errors = new ArrayList<>();
            PurgeCommand.PreparedPurge revalidated = PurgeCommand.validateAndPrepare(confirmedPlayer, safeLabel, true, prepared.args(), errors::add);
            if (revalidated == null) {
                if (backDraft != null) {
                    String errorText = errors.isEmpty() ? Phrase.build(Phrase.PURGE_FAILED) : String.join("\n", errors);
                    open(confirmedPlayer, safeLabel, backDraft, errorText);
                }
                else {
                    for (String error : errors) {
                        Chat.sendMessage(confirmedPlayer, error);
                    }
                    PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
                }
                return;
            }
            PaperAdapter.ADAPTER.closeUi(confirmedPlayer);
            PurgeCommand.executePreparedPurge(confirmedPlayer, revalidated, UiContext.current());
        })));

        if (backDraft != null) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((backPlayer, ignored) -> open(backPlayer, safeLabel, backDraft, null))));
        }
        else {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((menuPlayer, ignored) -> UiNavigation.openMenu(menuPlayer, safeLabel))));
        }
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CANCEL), null, UiButton.DEFAULT_EXIT_WIDTH, null));

        return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
    }

    public static String[] buildArgs(PurgeDraft draft) {
        PurgeDraft safeDraft = draft == null ? PurgeDraft.EMPTY : draft;
        List<String> args = new ArrayList<>();
        args.add("purge");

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

        String include = normalizeListValue(stripPrefix(safeDraft.include(), "i:", "include:", "b:", "block:", "blocks:", "item:", "items:", "type:"));
        if (!include.isEmpty()) {
            args.add("i:" + include);
        }

        String exclude = normalizeListValue(stripPrefix(safeDraft.exclude(), "e:", "exclude:"));
        if (!exclude.isEmpty()) {
            args.add("e:" + exclude);
        }

        if (safeDraft.killsOnly()) {
            args.add("a:kill");
        }
        if (safeDraft.optimize()) {
            args.add("#optimize");
        }
        return args.toArray(new String[0]);
    }

    public static boolean showStatusCard(Player player, String label, String title, boolean success, List<String> lines) {
        if (player == null || PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        String safeLabel = RollbackBuilderUi.resolveLabel(label, player);
        UiScreen.Builder screen = UiScreen.builder(title == null ? Phrase.build(Phrase.UI_TITLE_PURGE_COMPLETE) : title)
                .columns(2);
        if (lines != null) {
            for (String line : lines) {
                if (line != null && !line.isBlank()) {
                    screen.addBody(UiBodyLine.of(success ? Color.WHITE : Color.RED, line));
                }
            }
        }
        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_TITLE_ADMIN),
                UiAction.callback((p, r) -> {
                    if (!MenuUi.showAdminTools(p, safeLabel) && !UiNavigation.openMenu(p, safeLabel)) {
                        PaperAdapter.ADAPTER.closeUi(p);
                    }
                })));
        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_MENU),
                UiAction.callback((p, r) -> {
                    if (!UiNavigation.openMenu(p, safeLabel)) {
                        PaperAdapter.ADAPTER.closeUi(p);
                    }
                })));
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));
        return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
    }

    private static String describeDatabaseEngineNote(DatabaseType databaseType) {
        if (databaseType == null) {
            return Phrase.build(Phrase.UI_NOTE_PURGE_SQLITE);
        }
        switch (databaseType) {
            case DUCKDB:
                return Phrase.build(Phrase.UI_NOTE_PURGE_DUCKDB);
            case CLICKHOUSE:
                return Phrase.build(Phrase.UI_NOTE_PURGE_CLICKHOUSE);
            case SQLITE:
                return Phrase.build(Phrase.UI_NOTE_PURGE_SQLITE);
            case MYSQL:
            default:
                return Phrase.build(Phrase.UI_NOTE_PURGE_MYSQL);
        }
    }

    private static String stripPrefix(String raw, String... prefixes) {
        String trimmed = trimOrEmpty(raw);
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String prefix : prefixes) {
            if (lower.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return trimmed;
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
}
