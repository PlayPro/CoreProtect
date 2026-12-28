package net.coreprotect.command.ui;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;
import java.util.function.ObjIntConsumer;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.GiveCommand;
import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.listener.player.inspector.InspectorUiSupport;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.lookup.LookupSessionStore;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.WorldUtils;

public final class LookupResultUi {

    private static final String KEY_PAGE = "page";
    private static final String KEY_ROWS = "rows";
    private static final long ROLLBACK_TIME_BUFFER_SECONDS = 3600L;
    private static final long SECONDS_PER_DAY = 86400L;

    private LookupResultUi() {
    }

    public static final class ChatLine {
        private final String message;
        private final String bypass;
        private final boolean component;

        private ChatLine(String message, String bypass, boolean component) {
            this.message = message == null ? "" : message;
            this.bypass = bypass;
            this.component = component;
        }

        public static ChatLine plain(String message) {
            return new ChatLine(message, null, false);
        }

        public static ChatLine component(String message) {
            return new ChatLine(message, null, true);
        }

        public static ChatLine component(String message, String bypass) {
            return new ChatLine(message, bypass, true);
        }

        public String message() {
            return message;
        }

        public String bypass() {
            return bypass;
        }

        public boolean isComponent() {
            return component;
        }

        public void send(CommandSender sender) {
            if (sender == null) {
                return;
            }
            if (component) {
                Chat.sendComponent(sender, message, bypass);
            }
            else {
                Chat.sendMessage(sender, message);
            }
        }
    }

    public static final class GiveItemSpec {
        private final int itemId;
        private final String displayName;

        public GiveItemSpec(int itemId, String displayName) {
            this.itemId = itemId;
            this.displayName = displayName == null ? "" : displayName;
        }

        public int itemId() {
            return itemId;
        }

        public String displayName() {
            return displayName;
        }
    }

    public static final class DetailRowSpec {
        private final String markup;
        private final String literalBypass;
        private final List<UiInlineAction> staticInlineActions;
        private final GiveItemSpec giveItemSpec;
        private final UiBodyLine subline;

        public DetailRowSpec(String markup, String literalBypass, List<UiInlineAction> staticInlineActions, GiveItemSpec giveItemSpec) {
            this(markup, literalBypass, staticInlineActions, giveItemSpec, null);
        }

        public DetailRowSpec(String markup, String literalBypass, List<UiInlineAction> staticInlineActions, GiveItemSpec giveItemSpec, UiBodyLine subline) {
            this.markup = markup == null ? "" : markup;
            this.literalBypass = literalBypass;
            this.staticInlineActions = staticInlineActions == null || staticInlineActions.isEmpty()
                    ? Collections.emptyList()
                    : List.copyOf(staticInlineActions);
            this.giveItemSpec = giveItemSpec;
            this.subline = subline;
        }

        public DetailRowSpec withSubline(UiBodyLine subline) {
            return new DetailRowSpec(markup, literalBypass, staticInlineActions, giveItemSpec, subline);
        }

        public UiBodyLine toBodyLine(Function<GiveItemSpec, UiInlineAction> giveActionFactory) {
            UiBodyLine base;
            if (giveItemSpec == null || giveActionFactory == null) {
                base = UiBodyLine.of(markup, literalBypass, staticInlineActions);
            }
            else {
                UiInlineAction giveAction = giveActionFactory.apply(giveItemSpec);
                if (giveAction == null) {
                    base = UiBodyLine.of(markup, literalBypass, staticInlineActions);
                }
                else {
                    List<UiInlineAction> combined = new ArrayList<>(staticInlineActions.size() + 1);
                    combined.addAll(staticInlineActions);
                    combined.add(giveAction);
                    base = UiBodyLine.of(markup, literalBypass, combined);
                }
            }
            return subline != null ? base.withSubline(subline) : base;
        }
    }

    static long resolveTotalMatchingRows(StandardLookupRequest request, LookupSessionStore.Session sessionEntry) {
        if (sessionEntry == null || sessionEntry.session() == null) {
            return -1L;
        }
        Long[] counts = sessionEntry.session().rowCounts();
        if (counts == null || counts.length == 0) {
            return -1L;
        }
        boolean summaryMode = request != null && request.outputMode == LookupOutputMode.SUMMARY;
        if (summaryMode && counts[0] != null && counts[0] >= 0L) {
            return counts[0];
        }
        if (counts.length > 4 && counts[4] != null && counts[4] >= 0L) {
            return counts[4];
        }
        return counts[0] != null && counts[0] >= 0L ? counts[0] : -1L;
    }

    static UiBodyLine buildPaginationLine(int currentPage, int totalPages, ObjIntConsumer<Player> onSelectPage) {
        int safeTotal = Math.max(1, totalPages);
        int safePage = Math.max(1, Math.min(safeTotal, currentPage));
        List<UiInlineAction> spans = new ArrayList<>();

        if (safePage > 1 && onSelectPage != null) {
            int prevPage = safePage - 1;
            spans.add(UiInlineAction.of(Color.WHITE + "◀ ", pageTooltip(prevPage), UiAction.callback((p, r) -> onSelectPage.accept(p, prevPage))));
        }

        spans.add(UiInlineAction.text(Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_PAGE, Color.WHITE + safePage + "/" + safeTotal)));

        if (safePage < safeTotal && onSelectPage != null) {
            int nextPage = safePage + 1;
            spans.add(UiInlineAction.of(Color.WHITE + " ▶ ", pageTooltip(nextPage), UiAction.callback((p, r) -> onSelectPage.accept(p, nextPage))));
        }
        else if (safeTotal > 1) {
            spans.add(UiInlineAction.text(" "));
        }

        if (safeTotal > 1) {
            spans.add(UiInlineAction.text(Color.GREY + "("));

            if (safePage > 3) {
                spans.add(pageNumberSpan(1, safePage, onSelectPage));
                if (safePage > 4 && safeTotal > 7) {
                    spans.add(UiInlineAction.text(Color.GREY + " ... "));
                }
                else {
                    spans.add(UiInlineAction.text(Color.GREY + " | "));
                }
            }

            int displayStart = Math.max(1, safePage - 2);
            int displayEnd = (int) Math.min(safeTotal, safePage + 2L);
            if (safePage > 999 || (safePage > 101 && safeTotal > 99999)) {
                displayStart = (displayStart + 1) < displayEnd ? (displayStart + 1) : displayStart;
                displayEnd = (displayEnd - 1) > displayStart ? (displayEnd - 1) : displayEnd;
                if (displayStart > (safeTotal - 3)) {
                    displayStart = Math.max(1, safeTotal - 3);
                }
            }
            else {
                if (displayStart > (safeTotal - 5)) {
                    displayStart = Math.max(1, safeTotal - 5);
                }
                if (displayEnd < 6) {
                    displayEnd = Math.min(6, safeTotal);
                }
            }

            if (safePage > 99999) {
                displayStart = (displayStart + 1) < displayEnd ? (displayStart + 1) : displayStart;
                displayEnd = (displayEnd - 1) >= displayStart ? (displayEnd - 1) : displayEnd;
                if (safePage == (safeTotal - 1)) {
                    displayEnd = safeTotal - 1;
                }
                if (displayStart < displayEnd) {
                    displayStart = displayEnd;
                }
            }

            if (safePage > 3 && displayStart == 1) {
                displayStart = 2;
            }

            for (int displayPage = displayStart; displayPage <= displayEnd; displayPage++) {
                if (displayPage > displayStart) {
                    spans.add(UiInlineAction.text(Color.GREY + " | "));
                }
                spans.add(pageNumberSpan(displayPage, safePage, onSelectPage));
            }

            if (displayEnd < safeTotal) {
                if (displayEnd < (safeTotal - 1)) {
                    spans.add(UiInlineAction.text(Color.GREY + " ... "));
                }
                else {
                    spans.add(UiInlineAction.text(Color.GREY + " | "));
                }
                spans.add(pageNumberSpan(safeTotal, safePage, onSelectPage));
            }

            spans.add(UiInlineAction.text(Color.GREY + ")"));
        }

        return UiBodyLine.of("", null, spans);
    }

    private static UiInlineAction pageNumberSpan(int pageNumber, int currentPage, ObjIntConsumer<Player> onSelectPage) {
        String text = String.valueOf(pageNumber);
        if (pageNumber == currentPage || onSelectPage == null) {
            return UiInlineAction.text(Color.WHITE + Color.UNDERLINE + text);
        }
        return UiInlineAction.of(Color.WHITE + text, pageTooltip(pageNumber), UiAction.callback((p, r) -> onSelectPage.accept(p, pageNumber)));
    }

    private static String pageTooltip(int targetPage) {
        return Color.GREY + Phrase.build(Phrase.LOOKUP_PAGE, String.valueOf(targetPage));
    }

    public static String formatResultsTitle(long totalMatchingRows, int currentPage, int totalPages) {
        String baseTitle = totalMatchingRows >= 0L
                ? Phrase.build(
                        Phrase.UI_RESULTS_FOUND_TITLE,
                        NumberFormat.getInstance().format(totalMatchingRows),
                        totalMatchingRows == 1L ? Selector.FIRST : Selector.SECOND)
                : Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect");
        if (totalPages > 1) {
            return baseTitle + " (" + Phrase.build(Phrase.LOOKUP_PAGE, currentPage + "/" + totalPages) + ")";
        }
        return baseTitle;
    }

    public static String formatHeaderWithFilters(long totalMatchingRows, StandardLookupRequest request, UiFilterDraft sourceDraft) {
        String countStr = NumberFormat.getInstance().format(Math.max(0L, totalMatchingRows));
        String rowsFound = Color.DARK_AQUA + Phrase.build(
                Phrase.LOOKUP_ROWS_FOUND,
                Color.WHITE + countStr + Color.DARK_AQUA,
                totalMatchingRows == 1L ? Selector.FIRST : Selector.SECOND);
        String chip = formatFilterChip(request, sourceDraft);
        if (chip.isEmpty()) {
            return rowsFound;
        }
        return rowsFound + Color.GREY + " · " + chip;
    }

    public static String formatFilterChip(StandardLookupRequest request, UiFilterDraft sourceDraft) {
        UiFilterDraft draft = buildEditDraft(request, sourceDraft);
        List<String> parts = new ArrayList<>();
        if (!draft.users().isEmpty()) {
            parts.add("u:" + Chat.escapeComponentTags(draft.users()));
        }
        if (!draft.time().isEmpty()) {
            parts.add("t:" + Chat.escapeComponentTags(draft.time()));
        }
        if (!draft.radius().isEmpty() && !"default".equalsIgnoreCase(draft.radius())) {
            parts.add("r:" + Chat.escapeComponentTags(draft.radius()));
        }
        else if (draft.nearMode()) {
            parts.add("r:5x5");
        }
        if (!draft.coordinates().isEmpty()) {
            parts.add("c:" + Chat.escapeComponentTags(draft.coordinates()));
        }
        if (!draft.action().isEmpty()) {
            parts.add("a:" + Chat.escapeComponentTags(draft.action()));
        }
        if (!draft.include().isEmpty()) {
            parts.add("i:" + Chat.escapeComponentTags(draft.include()));
        }
        if (!draft.exclude().isEmpty()) {
            parts.add("e:" + Chat.escapeComponentTags(draft.exclude()));
        }
        if (!draft.filter().isEmpty()) {
            parts.add("f:" + Chat.escapeComponentTags(draft.filter()));
        }
        if (!draft.rollbackState().isEmpty()) {
            parts.add(Chat.escapeComponentTags(draft.rollbackState()));
        }
        return String.join(" · ", parts);
    }

    public static void deliverToEntityThread(Player player, long requestSeq, UiFlag capturedFlag, Runnable uiTask, Runnable fallbackTask) {
        deliverToEntityThread(player, requestSeq, capturedFlag, uiTask, fallbackTask, null);
    }

    public static void deliverToEntityThread(Player player, long requestSeq, UiFlag capturedFlag, Runnable uiTask, Runnable fallbackTask, Runnable superseded) {
        if (player == null || uiTask == null) {
            return;
        }
        Util.SenderConnection connection = Util.captureSenderConnection(player);
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        Scheduler.executeEntityTask(plugin, player, () -> {
            if (!connection.isConnected()) {
                return;
            }
            if (CoreProtectRuntime.hasBoundActiveRuntime() && !CoreProtectRuntime.active().isReadyForCommand()) {
                return;
            }
            if (requestSeq > 0L && !UiTokenStore.isLatestRequest(player, requestSeq)) {
                if (superseded != null) {
                    superseded.run();
                }
                return;
            }
            try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                uiTask.run();
            }
        }, fallbackTask == null ? null : () -> {
            if (connection.isConnected() && (requestSeq <= 0 || UiTokenStore.isLatestRequest(player, requestSeq))) {
                fallbackTask.run();
            }
        });
    }

    public static boolean showStandardResults(
            Player player,
            String label,
            StandardLookupRequest request,
            LookupSessionStore.Session sessionEntry,
            long sessionGeneration,
            long requestSeq,
            String headerLine,
            int currentPage,
            int rowsPerPage,
            int totalPages,
            List<DetailRowSpec> rowSpecs,
            List<ChatLine> chatLines,
            UiFilterDraft sourceDraft) {
        return renderStandardResults(
                player,
                label,
                request,
                sessionEntry,
                sessionGeneration,
                requestSeq,
                headerLine,
                currentPage,
                rowsPerPage,
                totalPages,
                rowSpecs,
                chatLines,
                sourceDraft,
                null);
    }

    private static boolean renderStandardResults(
            Player player,
            String label,
            StandardLookupRequest request,
            LookupSessionStore.Session sessionEntry,
            long sessionGeneration,
            long requestSeq,
            String headerLine,
            int currentPage,
            int rowsPerPage,
            int totalPages,
            List<DetailRowSpec> rowSpecs,
            List<ChatLine> chatLines,
            UiFilterDraft sourceDraft,
            UiBodyLine statusBanner) {
        if (player == null || PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        String safeLabel = safeLabel(label);
        UiFilterDraft editDraft = buildEditDraft(request, sourceDraft);
        long screenSeq = UiTokenStore.nextRequestSeq(player);
        boolean canGive = player.hasPermission("coreprotect.give");

        Function<GiveItemSpec, UiInlineAction> giveActionFactory = spec -> {
            if (spec == null || !canGive) {
                return null;
            }
            String tooltip = Color.GREY + "/" + safeLabel + " give #" + spec.itemId();
            return UiInlineAction.of(" " + Color.GREY + "(↓)", tooltip, UiAction.callback((clicker, resp) -> {
                if (!UiTokenStore.isLatestRequest(clicker, screenSeq)) {
                    return;
                }
                Util.SenderConnection connection = Util.captureSenderConnection(clicker);
                UiFlag callbackFlag = UiContext.current();
                GiveCommand.giveItem(clicker, spec.itemId()).whenComplete((giveResult, error) -> {
                    if (error != null || giveResult == null || !connection.isConnected()) {
                        return;
                    }
                    deliverToEntityThread(clicker, screenSeq, callbackFlag, () -> {
                        UiBodyLine banner = giveResultBanner(giveResult, spec.displayName());
                        renderStandardResults(
                                clicker,
                                safeLabel,
                                request,
                                sessionEntry,
                                sessionGeneration,
                                requestSeq,
                                headerLine,
                                currentPage,
                                rowsPerPage,
                                totalPages,
                                rowSpecs,
                                chatLines,
                                sourceDraft,
                                banner);
                    }, null);
                });
            }));
        };

        long totalMatchingRows = resolveTotalMatchingRows(request, sessionEntry);

        List<UiBodyLine> body = new ArrayList<>();
        if (statusBanner != null) {
            body.add(statusBanner);
        }
        if (headerLine != null && !headerLine.isEmpty()) {
            body.add(UiBodyLine.of(headerLine));
        }
        if (rowSpecs != null) {
            for (DetailRowSpec spec : rowSpecs) {
                if (spec != null) {
                    body.add(spec.toBodyLine(giveActionFactory));
                }
            }
        }
        body.add(buildPaginationLine(currentPage, totalPages, (p, targetPage) ->
                resumeStandardPage(p, safeLabel, request, sessionEntry, sessionGeneration, targetPage, rowsPerPage, null, editDraft)));

        String title = formatResultsTitle(totalMatchingRows, currentPage, totalPages);

        UiScreen.Builder screen = UiScreen.builder(title)
                .body(body)
                .columns(2);

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PAGE_ROWS) + "…", UiAction.callback((p, r) ->
                openStandardPageRowsForm(p, safeLabel, request, sessionEntry, sessionGeneration, currentPage, rowsPerPage,
                        () -> renderStandardResults(p, safeLabel, request, sessionEntry, sessionGeneration, requestSeq,
                                headerLine, currentPage, rowsPerPage, totalPages, rowSpecs, chatLines, sourceDraft, null),
                        editDraft, null))));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS), UiAction.callback((p, r) ->
                openEditFilters(p, safeLabel, request, sessionEntry, sessionGeneration, editDraft,
                        () -> renderStandardResults(p, safeLabel, request, sessionEntry, sessionGeneration, requestSeq,
                                headerLine, currentPage, rowsPerPage, totalPages, rowSpecs, chatLines, sourceDraft, null)))));

        if (player.hasPermission("coreprotect.rollback") || player.hasPermission("coreprotect.restore")) {
            UiFilterDraft recovery = rollbackDraftFor(request, editDraft, resolveOldestResultTime(sessionEntry));
            if (recovery != null) {
                Runnable back = () -> renderStandardResults(player, safeLabel, request, sessionEntry, sessionGeneration, UiTokenStore.currentRequestSeq(player),
                        headerLine, currentPage, rowsPerPage, totalPages, rowSpecs, chatLines, sourceDraft, null);
                for (boolean restore : new boolean[] { false, true }) {
                    String permission = restore ? "coreprotect.restore" : "coreprotect.rollback";
                    if (!player.hasPermission(permission)) {
                        continue;
                    }
                    String action = recovery.preview()
                            ? Phrase.build(restore ? Phrase.UI_ACTION_PREVIEW_RESTORE : Phrase.UI_ACTION_PREVIEW_ROLLBACK)
                            : Phrase.build(Phrase.UI_ACTION_REVIEW, restore ? Selector.SECOND : Selector.FIRST);
                    screen.addButton(UiButton.of(action, UiAction.callback((p, r) -> {
                        if (!p.hasPermission(permission)) {
                            closeUiWithNoPermission(p);
                            return;
                        }
                        if (!canUseResults(p, safeLabel, request, sessionEntry, sessionGeneration)) {
                            return;
                        }
                        if (!RollbackBuilderUi.open(p, safeLabel, restore, recovery, null, back)) {
                            closeUi(p);
                        }
                    })));
                }
            }
            else if (hasRecoveryActions(request)) {
                screen.addBody(Color.GOLD + Phrase.build(Phrase.UI_NOTE_NARROW));
            }
        }

        if (chatLines != null && !chatLines.isEmpty()) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PRINT_CHAT), UiAction.callback((p, r) -> {
                if (!canUseResults(p, safeLabel, request, sessionEntry, sessionGeneration)) {
                    return;
                }
                for (ChatLine line : chatLines) {
                    line.send(p);
                }
                UiNavigation.close(p);
            })));
        }

        screen.addButton(menuButton(safeLabel));
        screen.exitButton(closeButton());
        return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
    }

    public static boolean showCount(
            Player player,
            String label,
            StandardLookupRequest request,
            LookupSessionStore.Session sessionEntry,
            long sessionGeneration,
            long requestSeq,
            long rows,
            UiFilterDraft sourceDraft) {
        if (player == null || PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        String safeLabel = safeLabel(label);
        UiFilterDraft editDraft = buildEditDraft(request, sourceDraft);
        String header = formatHeaderWithFilters(rows, request, sourceDraft);

        UiScreen.Builder screen = UiScreen.builder(formatResultsTitle(rows, 1, 1))
                .addBody(header)
                .columns(2);

        if (rows > 0L) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_VIEW_ROWS), UiAction.callback((p, r) ->
                    resumeStandardPage(p, safeLabel, request, sessionEntry, sessionGeneration, 1, 0, LookupOutputMode.DETAIL, editDraft))));
        }
        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS), UiAction.callback((p, r) ->
                openEditFilters(p, safeLabel, request, sessionEntry, sessionGeneration, editDraft,
                        () -> showCount(p, safeLabel, request, sessionEntry, sessionGeneration, requestSeq, rows, sourceDraft)))));
        screen.addButton(menuButton(safeLabel));
        screen.exitButton(closeButton());
        return UiNavigation.show(player, screen.build());
    }

    public static boolean showNoResults(
            Player player,
            String label,
            StandardLookupRequest request,
            LookupSessionStore.Session sessionEntry,
            long sessionGeneration,
            boolean pageOverflow,
            UiFilterDraft sourceDraft) {
        if (player == null || PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        String safeLabel = safeLabel(label);
        UiFilterDraft editDraft = buildEditDraft(request, sourceDraft);
        String message = pageOverflow
                ? Phrase.build(Phrase.NO_RESULTS_PAGE, Selector.FIRST)
                : Phrase.build(Phrase.NO_RESULTS);
        String chip = formatFilterChip(request, sourceDraft);

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect"))
                .addBody(UiBodyLine.of(Color.RED, message))
                .columns(2);
        if (!chip.isEmpty()) {
            screen.addBody(Color.GREY + chip);
        }

        if (pageOverflow && request != null) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.LOOKUP_PAGE, "1"), UiAction.callback((p, r) ->
                    resumeStandardPage(p, safeLabel, request, sessionEntry, sessionGeneration, 1, request.pageSize, null, editDraft))));
        }
        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS), UiAction.callback((p, r) ->
                openEditFilters(p, safeLabel, request, sessionEntry, sessionGeneration, editDraft,
                        () -> showNoResults(p, safeLabel, request, sessionEntry, sessionGeneration, pageOverflow, sourceDraft)))));
        screen.addButton(menuButton(safeLabel));
        screen.exitButton(closeButton());
        return UiNavigation.show(player, screen.build());
    }

    public static boolean showErrorCard(Player player, String label, String errorMessage, UiFilterDraft fallbackDraft) {
        if (player == null || PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        String safeLabel = safeLabel(label);
        String cleanError = LookupBuilderUi.stripCoreProtectPrefix(errorMessage);
        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect"))
                .addBody(UiBodyLine.of(Color.RED, cleanError))
                .columns(2);
        if (fallbackDraft != null) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_EDIT_FILTERS), UiAction.callback((p, r) ->
                    LookupBuilderUi.open(p, safeLabel, fallbackDraft, null))));
        }
        screen.addButton(menuButton(safeLabel));
        screen.exitButton(closeButton());
        return UiNavigation.show(player, screen.build());
    }

    public static boolean showInspectResults(
            Player player,
            String label,
            String title,
            List<UiBodyLine> rows,
            List<ChatLine> chatLines,
            int currentPage,
            int rowsPerPage,
            int totalPages,
            long inspectGeneration,
            boolean pageOverflow) {
        InspectSessionStore.InspectSession session = player != null
                ? ConfigHandler.resolveInspectSession(ConfigHandler.sessionIdentity(player))
                : null;
        return showInspectResults(player, label, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session);
    }

    public static boolean showInspectResults(
            Player player,
            String label,
            String title,
            List<UiBodyLine> rows,
            List<ChatLine> chatLines,
            int currentPage,
            int rowsPerPage,
            int totalPages,
            long inspectGeneration,
            boolean pageOverflow,
            InspectSessionStore.InspectSession session) {
        long totalRows = session != null && session.totalRows() >= 0 ? session.totalRows() : -1L;
        return showInspectResults(player, label, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session, totalRows);
    }

    public static boolean showInspectResults(
            Player player,
            String label,
            String title,
            List<UiBodyLine> rows,
            List<ChatLine> chatLines,
            int currentPage,
            int rowsPerPage,
            int totalPages,
            long inspectGeneration,
            boolean pageOverflow,
            InspectSessionStore.InspectSession session,
            long totalRows) {
        if (player == null || PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        String safeLabel = safeLabel(label);
        String effectiveTitle;
        if (!pageOverflow && totalRows >= 0L) {
            effectiveTitle = formatResultsTitle(totalRows, currentPage, totalPages);
        }
        else {
            effectiveTitle = (title == null || title.isEmpty()) ? Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect") : title;
            if (totalPages > 1) {
                effectiveTitle = effectiveTitle + " (" + Phrase.build(Phrase.LOOKUP_PAGE, currentPage + "/" + totalPages) + ")";
            }
        }

        List<UiBodyLine> body = new ArrayList<>(rows == null ? 1 : rows.size() + 1);
        if (rows != null) {
            body.addAll(rows);
        }
        if (!pageOverflow && totalPages > 0) {
            body.add(buildPaginationLine(currentPage, totalPages, (p, targetPage) ->
                    resumeInspectPage(p, safeLabel, targetPage, rowsPerPage, inspectGeneration)));
        }

        UiScreen.Builder screen = UiScreen.builder(effectiveTitle)
                .body(body)
                .columns(2);

        if (pageOverflow) {
            if (currentPage > 1) {
                screen.addButton(UiButton.of("◀ " + Phrase.build(Phrase.UI_ACTION_PREVIOUS), UiAction.callback((p, r) ->
                        resumeInspectPage(p, safeLabel, currentPage - 1, rowsPerPage, inspectGeneration))));
            }
            screen.addButton(UiButton.of(Phrase.build(Phrase.LOOKUP_PAGE, "1"), UiAction.callback((p, r) ->
                    resumeInspectPage(p, safeLabel, 1, rowsPerPage, inspectGeneration))));
        }

        Runnable backToInspect = () -> showInspectResults(player, safeLabel, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session, totalRows);

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PAGE_ROWS) + "…", UiAction.callback((p, r) ->
                openInspectPageRowsForm(p, safeLabel, currentPage, rowsPerPage, inspectGeneration,
                        () -> showInspectResults(p, safeLabel, title, rows, chatLines, currentPage, rowsPerPage, totalPages, inspectGeneration, pageOverflow, session, totalRows),
                        null))));

        if (session != null && session.type() == 1) {
            if (player.hasPermission("coreprotect.lookup") && player.hasPermission("coreprotect.lookup.container")) {
                UiFilterDraft containerLookupDraft = UiFilterDraft.builder()
                        .users("#container")
                        .inspection(session)
                        .time("7d")
                        .build();
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_LOOKUP_CONTAINER), UiAction.callback((p, r) -> {
                    if (!p.hasPermission("coreprotect.lookup") || !p.hasPermission("coreprotect.lookup.container")) {
                        closeUiWithNoPermission(p);
                        return;
                    }
                    if (!LookupBuilderUi.open(p, safeLabel, containerLookupDraft, null, backToInspect)) {
                        closeUi(p);
                    }
                })));
            }
            UiFilterDraft containerRollbackDraft = UiFilterDraft.builder()
                    .users("#container")
                    .inspection(session)
                    .time("1h")
                    .preview(false)
                    .build();
            if (player.hasPermission("coreprotect.rollback")) {
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_REVIEW, Selector.FIRST), UiAction.callback((p, r) -> {
                    if (!p.hasPermission("coreprotect.rollback")) {
                        closeUiWithNoPermission(p);
                        return;
                    }
                    if (!RollbackBuilderUi.open(p, safeLabel, false, containerRollbackDraft, null, backToInspect)) {
                        closeUi(p);
                    }
                })));
            }
            if (player.hasPermission("coreprotect.restore")) {
                screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_REVIEW, Selector.SECOND), UiAction.callback((p, r) -> {
                    if (!p.hasPermission("coreprotect.restore")) {
                        closeUiWithNoPermission(p);
                        return;
                    }
                    if (!RollbackBuilderUi.open(p, safeLabel, true, containerRollbackDraft, null, backToInspect)) {
                        closeUi(p);
                    }
                })));
            }
        }

        if (session != null && session.worldId() > 0 && player.hasPermission("coreprotect.lookup")) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_LOOKUP_AREA), UiAction.callback((p, r) -> {
                if (!p.hasPermission("coreprotect.lookup")) {
                    closeUiWithNoPermission(p);
                    return;
                }
                String name = WorldUtils.getWorldName(session.worldId());
                World world = name == null || name.isEmpty() ? null : Bukkit.getWorld(name);
                if (world == null) {
                    closeUi(p);
                    Chat.sendMessage(p, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_WORLD));
                    return;
                }
                Location center = new Location(world, session.x(), session.y(), session.z());
                Integer[] bounds = LocationParser.parseRadius(new String[] { "lookup", "r:5" }, p, center);
                UiFilterDraft areaDraft = UiFilterDraft.builder()
                        .radius("5")
                        .coordinates(session.x() + "," + session.y() + "," + session.z())
                        .area(new StandardLookupRequest.Scope(center, session.x(), session.y(), session.z(), session.worldId(), 0, null, 0, 0, bounds))
                        .build();
                if (!LookupBuilderUi.open(p, safeLabel, areaDraft, null, backToInspect)) {
                    closeUi(p);
                }
            })));
        }

        if (chatLines != null && !chatLines.isEmpty()) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_PRINT_CHAT), UiAction.callback((p, r) -> {
                for (ChatLine line : chatLines) {
                    line.send(p);
                }
                UiNavigation.close(p);
            })));
        }

        screen.addButton(menuButton(safeLabel));
        screen.exitButton(closeButton());
        return UiNavigation.show(player, screen.build());
    }

    private static void resumeStandardPage(
            Player player,
            String label,
            StandardLookupRequest request,
            LookupSessionStore.Session sessionEntry,
            long sessionGeneration,
            int targetPage,
            int targetRows,
            LookupOutputMode overrideMode,
            UiFilterDraft editDraft) {
        List<String> errors = new ArrayList<>();
        boolean started = LookupCommand.resumeStandardLookupFromUi(
                player,
                label,
                sessionEntry,
                sessionGeneration,
                targetPage,
                targetRows,
                overrideMode,
                editDraft,
                errors::add);
        if (!started) {
            if (errors.isEmpty() || !showErrorCard(player, label, String.join("\n", errors), null)) {
                closeUi(player);
            }
        }
    }

    private static void resumeInspectPage(Player player, String label, int targetPage, int targetRows, long inspectGeneration) {
        List<String> errors = new ArrayList<>();
        boolean started = LookupCommand.resumeInspectSessionFromUi(player, label, targetPage, targetRows, inspectGeneration, errors::add);
        if (!started) {
            if (errors.isEmpty() || !showErrorCard(player, label, String.join("\n", errors), null)) {
                closeUi(player);
            }
        }
    }

    private static void openEditFilters(
            Player player,
            String label,
            StandardLookupRequest request,
            LookupSessionStore.Session sessionEntry,
            long sessionGeneration,
            UiFilterDraft editDraft,
            Runnable backToResults) {
        if (canUseResults(player, label, request, sessionEntry, sessionGeneration)
                && !LookupBuilderUi.open(player, label, editDraft, null, backToResults)) {
            closeUi(player);
        }
    }

    static boolean canUseResults(Player player, String label, StandardLookupRequest request, LookupSessionStore.Session sessionEntry, long sessionGeneration) {
        String identity = ConfigHandler.sessionIdentity(player);
        LookupSessionStore.Session currentStore = ConfigHandler.resolveLookupSession(identity);
        if (sessionEntry != null) {
            if ((sessionGeneration >= 0L && ConfigHandler.lookupSessionStore().generation() != sessionGeneration)
                    || currentStore == null
                    || (currentStore != sessionEntry && currentStore.session() != sessionEntry.session())) {
                if (!showErrorCard(player, label, Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING), null)) {
                    closeUi(player);
                }
                return false;
            }
            if (!LookupCommand.canResumeStandardLookup(player, currentStore.request())) {
                closeUiWithNoPermission(player);
                return false;
            }
        }
        else if (request != null && !LookupCommand.canResumeStandardLookup(player, request)) {
            closeUiWithNoPermission(player);
            return false;
        }
        return true;
    }

    private static void closeUi(Player player) {
        if (player != null && PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
    }

    private static void closeUiWithNoPermission(Player player) {
        closeUi(player);
        if (player != null) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
        }
    }

    private static void openStandardPageRowsForm(
            Player player,
            String label,
            StandardLookupRequest request,
            LookupSessionStore.Session sessionEntry,
            long sessionGeneration,
            int currentPage,
            int currentRows,
            Runnable cancelReopen,
            UiFilterDraft editDraft,
            String errorMessage) {
        int fallbackRows = request != null
                ? LookupCommand.defaultStandardLookupRows(request.outputMode, request.filters != null ? request.filters.actions : null)
                : LookupCommand.DEFAULT_TWO_LINE_ROWS;
        int defaultRows = request != null && request.outputMode == LookupOutputMode.SUMMARY
                ? LookupCommand.DEFAULT_SUMMARY_ROWS
                : Config.lookupRows(player != null ? player.getWorld() : null, fallbackRows);
        openPageRowsForm(player, currentPage, currentRows, defaultRows, cancelReopen, errorMessage, (targetPage, targetRows) -> {
            UiFilterDraft nextDraft = (editDraft != null && targetRows > 0 && targetRows != currentRows)
                    ? editDraft.toBuilder().rows(targetRows).build()
                    : editDraft;
            resumeStandardPage(player, label, request, sessionEntry, sessionGeneration, targetPage, targetRows, null, nextDraft);
        });
    }

    private static void openInspectPageRowsForm(
            Player player,
            String label,
            int currentPage,
            int currentRows,
            long inspectGeneration,
            Runnable cancelReopen,
            String errorMessage) {
        openPageRowsForm(player, currentPage, currentRows, InspectorUiSupport.inspectorRows(player != null ? player.getWorld() : null), cancelReopen, errorMessage, (targetPage, targetRows) ->
                resumeInspectPage(player, label, targetPage, targetRows, inspectGeneration));
    }

    @FunctionalInterface
    private interface PageRowsSubmit {
        void submit(int page, int rows);
    }

    private static void openPageRowsForm(
            Player player,
            int currentPage,
            int currentRows,
            int defaultRows,
            Runnable cancelReopen,
            String errorMessage,
            PageRowsSubmit onSubmit) {
        if (player == null || PaperAdapter.ADAPTER == null) {
            return;
        }
        String pageInitial = Integer.toString(Math.max(1, currentPage));
        String rowsInitial = Integer.toString(Math.max(LookupCommand.MIN_UI_ROWS, Math.min(LookupCommand.MAX_UI_ROWS, currentRows > 0 ? currentRows : defaultRows)));

        UiForm.Builder form = UiForm.builder(Phrase.build(Phrase.UI_ACTION_PAGE_ROWS))
                .addInput(UiInput.text(KEY_PAGE, Phrase.build(Phrase.UI_FIELD_PAGE), pageInitial, 140, 16))
                .addInput(UiInput.text(KEY_ROWS, Phrase.build(Phrase.UI_FIELD_ROWS), rowsInitial, 140, 8))
                .submitLabel(Phrase.build(Phrase.UI_ACTION_SUBMIT))
                .cancelButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
                    if (cancelReopen != null) {
                        cancelReopen.run();
                    }
                    else {
                        UiNavigation.close(p);
                    }
                })))
                .submitHandler((p, response) -> {
                    String rawPage = response.getText(KEY_PAGE, "").trim();
                    String rawRows = response.getText(KEY_ROWS, "").trim();
                    int parsedPage = parsePositiveBoundedInt(rawPage, 1, Integer.MAX_VALUE);
                    int parsedRows = parsePositiveBoundedInt(rawRows, LookupCommand.MIN_UI_ROWS, LookupCommand.MAX_UI_ROWS);
                    if (parsedPage <= 0 || parsedRows <= 0) {
                        String badValue = parsedPage <= 0 ? rawPage : rawRows;
                        String err = Phrase.build(Phrase.INVALID_PARAMETER, badValue);
                        openPageRowsFormWithValues(p, rawPage, rawRows, cancelReopen, err, onSubmit);
                        return;
                    }
                    onSubmit.submit(parsedPage, parsedRows);
                });

        if (errorMessage != null && !errorMessage.isEmpty()) {
            form.addIntro(UiBodyLine.of(Color.RED, LookupBuilderUi.stripCoreProtectPrefix(errorMessage)));
        }

        UiNavigation.show(player, form.build());
    }

    private static void openPageRowsFormWithValues(
            Player player,
            String pageText,
            String rowsText,
            Runnable cancelReopen,
            String errorMessage,
            PageRowsSubmit onSubmit) {
        if (player == null || PaperAdapter.ADAPTER == null) {
            return;
        }
        UiForm.Builder form = UiForm.builder(Phrase.build(Phrase.UI_ACTION_PAGE_ROWS))
                .addIntro(UiBodyLine.of(Color.RED, LookupBuilderUi.stripCoreProtectPrefix(errorMessage)))
                .addInput(UiInput.text(KEY_PAGE, Phrase.build(Phrase.UI_FIELD_PAGE), pageText, 140, 16))
                .addInput(UiInput.text(KEY_ROWS, Phrase.build(Phrase.UI_FIELD_ROWS), rowsText, 140, 8))
                .submitLabel(Phrase.build(Phrase.UI_ACTION_SUBMIT))
                .cancelButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
                    if (cancelReopen != null) {
                        cancelReopen.run();
                    }
                    else {
                        UiNavigation.close(p);
                    }
                })))
                .submitHandler((p, response) -> {
                    String rawPage = response.getText(KEY_PAGE, "").trim();
                    String rawRows = response.getText(KEY_ROWS, "").trim();
                    int parsedPage = parsePositiveBoundedInt(rawPage, 1, Integer.MAX_VALUE);
                    int parsedRows = parsePositiveBoundedInt(rawRows, LookupCommand.MIN_UI_ROWS, LookupCommand.MAX_UI_ROWS);
                    if (parsedPage <= 0 || parsedRows <= 0) {
                        String badValue = parsedPage <= 0 ? rawPage : rawRows;
                        openPageRowsFormWithValues(p, rawPage, rawRows, cancelReopen, Phrase.build(Phrase.INVALID_PARAMETER, badValue), onSubmit);
                        return;
                    }
                    onSubmit.submit(parsedPage, parsedRows);
                });
        UiNavigation.show(player, form.build());
    }

    private static int parsePositiveBoundedInt(String raw, int min, int max) {
        if (raw == null || raw.isEmpty() || raw.length() > 10) {
            return -1;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        try {
            long value = Long.parseLong(raw);
            if (value < min || value > max) {
                return -1;
            }
            return (int) value;
        }
        catch (NumberFormatException e) {
            return -1;
        }
    }

    private static UiBodyLine giveResultBanner(GiveCommand.GiveResult result, String itemDisplayName) {
        switch (result) {
            case GIVEN: {
                String safeName = (itemDisplayName == null || itemDisplayName.isEmpty()) ? "item" : itemDisplayName;
                return UiBodyLine.of(Color.GREEN + Chat.escapeComponentTags(Phrase.build(Phrase.UI_ACTION_GIVEN, Color.WHITE + Chat.escapeComponentTags(safeName) + Color.GREEN)));
            }
            case INVENTORY_FULL:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.INVENTORY_FULL)));
            case INVALID_ITEM:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.INVALID_ITEM_ID)));
            case NO_PERMISSION:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.NO_PERMISSION)));
            case UNAVAILABLE:
            default:
                return UiBodyLine.of(Color.RED + Chat.escapeComponentTags(Phrase.build(Phrase.ACTION_NOT_SUPPORTED)));
        }
    }

    private static UiFilterDraft buildEditDraft(StandardLookupRequest request, UiFilterDraft sourceDraft) {
        if (request != null) {
            UiFilterDraft reconstructed = LookupBuilderUi.draftFromRequest(request);
            UiFilterDraft.Builder merged = reconstructed.toBuilder();
            if (sourceDraft != null) {
                if (request.filters != null && request.filters.users.contains("#container")) {
                    merged.inspection(sourceDraft.inspection());
                }
                if (!sourceDraft.coordinates().isEmpty() && reconstructed.coordinates().isEmpty()) {
                    merged.coordinates(sourceDraft.coordinates());
                }
                if (!sourceDraft.time().isEmpty() && LookupCommand.explicitTimeFor(request) == null) {
                    merged.time(sourceDraft.time());
                }
                if (sourceDraft.rows() > 0 && reconstructed.rows() <= 0) {
                    merged.rows(sourceDraft.rows());
                }
            }
            return merged.area(reconstructed.area()).window(reconstructed.startTime(), reconstructed.endTime()).build();
        }
        return sourceDraft != null ? sourceDraft : UiFilterDraft.EMPTY;
    }

    private static boolean hasRecoveryActions(StandardLookupRequest request) {
        if (request == null || request.filters == null || request.origin == StandardLookupRequest.Origin.INSPECT) {
            return false;
        }
        List<Integer> actions = request.filters.actions;
        return actions.isEmpty() || actions.contains(LookupActions.BLOCK_BREAK) || actions.contains(LookupActions.BLOCK_PLACE)
                || actions.contains(LookupActions.CONTAINER) || actions.contains(LookupActions.ENTITY_KILL)
                || actions.contains(LookupActions.ENTITY_SPAWN) || actions.contains(LookupActions.SIGN);
    }

    public static boolean isRollbackEligible(StandardLookupRequest request) {
        if (!hasRecoveryActions(request) || request.scope == null || !request.filters.messages.isEmpty()
                || request.filters.implicitNearBlocks || request.filters.users.contains("#container")
                || (request.rollbackState != null && request.rollbackState != LookupRollbackState.ANY)
                || (request.scope.radius() == null && request.filters.users.contains("#global"))) {
            return false;
        }
        if (request.filters.includedBlocks.stream().anyMatch(target -> LookupBuilderUi.formatTargetToken(target) == null)
                || request.filters.excludedBlocks.keySet().stream().anyMatch(target -> LookupBuilderUi.formatTargetToken(target) == null)) {
            return false;
        }
        if (request.filters.actions.isEmpty()) {
            return true;
        }
        String action = LookupBuilderUi.formatActionString(request.filters.actions);
        if (!RollbackBuilderUi.ROLLBACK_ACTIONS.contains(action)) {
            return false;
        }
        ActionParser.ParseResult converted = ActionParser.parseActions(new String[] { "rollback", "a:" + action }, false);
        return converted.getActions().equals(request.filters.actions) && converted.getEntityActionFilter() == request.filters.entityActions;
    }

    static long resolveOldestResultTime(LookupSessionStore.Session sessionEntry) {
        if (sessionEntry == null || sessionEntry.session() == null) {
            return 0L;
        }
        return Math.max(0L, sessionEntry.session().oldestResultTime());
    }

    public static String suggestedRollbackTime(long oldestResultTimeSeconds, long nowSeconds) {
        return oldestResultTimeSeconds <= 0 ? "" : suggestedRollbackDays(oldestResultTimeSeconds, nowSeconds) + "d";
    }

    private static long suggestedRollbackDays(long oldestResultTimeSeconds, long nowSeconds) {
        long elapsedSeconds = Math.max(0L, nowSeconds - oldestResultTimeSeconds);
        long bufferedSeconds = elapsedSeconds + ROLLBACK_TIME_BUFFER_SECONDS;
        return Math.max(1L, (bufferedSeconds + SECONDS_PER_DAY - 1L) / SECONDS_PER_DAY);
    }

    public static UiFilterDraft rollbackDraftFor(StandardLookupRequest request, UiFilterDraft editDraft) {
        return rollbackDraftFor(request, editDraft, 0L);
    }

    public static UiFilterDraft rollbackDraftFor(StandardLookupRequest request, UiFilterDraft editDraft, long oldestResultTimeSeconds) {
        if (!isRollbackEligible(request)) {
            return null;
        }
        UiFilterDraft base = buildEditDraft(request, editDraft);
        UiFilterDraft.Builder recovery = base.toBuilder()
                .nearMode(false)
                .recoverySource(request)
                .viewMode("")
                .rows(0)
                .preview(RollbackBuilderUi.supportsPreview(base));
        if (request.scope.startTime <= 0L && oldestResultTimeSeconds > 0L) {
            long now = request.scope.capturedAt;
            long days = suggestedRollbackDays(oldestResultTimeSeconds, now);
            recovery.time(days + "d").window(now - days * SECONDS_PER_DAY, now).suggestedTime(true);
        }
        return recovery.build();
    }

    private static UiButton menuButton(String label) {
        return UiButton.of(Phrase.build(Phrase.UI_ACTION_MENU), UiAction.callback((p, r) -> {
            if (!UiNavigation.openMenu(p, label) && PaperAdapter.ADAPTER != null) {
                UiNavigation.close(p);
            }
        }));
    }

    private static UiButton closeButton() {
        return UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null);
    }

    private static String safeLabel(String label) {
        return (label == null || label.trim().isEmpty()) ? "co" : label.trim();
    }
}
