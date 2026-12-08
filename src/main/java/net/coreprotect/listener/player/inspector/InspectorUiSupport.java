package net.coreprotect.listener.player.inspector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.InspectCommand;
import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.TeleportCommand;
import net.coreprotect.command.ui.LookupResultUi;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiInlineAction;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatUtils;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.StringUtils;

public final class InspectorUiSupport {

    private static final Pattern PAGE_FRACTION_PATTERN = Pattern.compile("\\b(\\d+)/(\\d+)\\b");
    private static final Pattern HEADER_TITLE_PATTERN = Pattern.compile("^-----+\\s*(.*?)\\s*-----+");

    private InspectorUiSupport() {
    }

    public static int inspectorRows(World world) {
        int rows = Config.lookupRows(world, LookupCommand.DEFAULT_INSPECTOR_ROWS);
        return rows > 0 ? rows : LookupCommand.DEFAULT_INSPECTOR_ROWS;
    }

    public static int inspectorRows(Player player, Location location) {
        World world = null;
        if (location != null) {
            try {
                world = location.getWorld();
            }
            catch (IllegalArgumentException ignored) {
            }
        }
        if (world == null && player != null) {
            world = player.getWorld();
        }
        return inspectorRows(world);
    }

    public static String resolveLabel(Player player) {
        if (player == null) {
            return "co";
        }
        if (player.hasPermission("coreprotect.co")) {
            return "co";
        }
        if (player.hasPermission("coreprotect.core")) {
            return "core";
        }
        return player.hasPermission("coreprotect.coreprotect") ? "coreprotect" : "co";
    }

    public static boolean openInspectUi(Player player, String label) {
        return InspectCommand.openInspectUi(player, label);
    }

    public static boolean hasResults(String result) {
        if (result == null || result.isEmpty()) {
            return false;
        }
        String[] split = result.split("\n");
        List<String> lines = new ArrayList<>(split.length);
        for (String line : split) {
            if (line != null && !line.isEmpty()) {
                lines.add(line);
            }
        }
        return hasResults(lines);
    }

    public static boolean hasResults(List<String> results) {
        if (results == null || results.isEmpty()) {
            return false;
        }
        List<String> nonEmpty = new ArrayList<>(results.size());
        for (String line : results) {
            if (line != null && !line.isEmpty()) {
                nonEmpty.add(line);
            }
        }
        if (nonEmpty.size() < 2) {
            return false;
        }
        String first = nonEmpty.get(0);
        if (first.startsWith(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- ")) {
            return false;
        }
        return first.contains("----- " + Color.DARK_AQUA);
    }

    public static long acquireInspectRequestSeq(Player player) {
        if (player == null || UiDeliveryMode.resolve(player, UiFlag.DEFAULT, true) != UiDeliveryMode.DIALOG) {
            return 0L;
        }
        return UiTokenStore.nextRequestSeq(player);
    }

    public static void deliverBlockResult(Player player, String result, long inspectGeneration) {
        deliverBlockResult(player, result, inspectGeneration, 0L);
    }

    public static void deliverBlockResult(Player player, String result, long inspectGeneration, long preAcquiredRequestSeq) {
        if (player == null || result == null) {
            return;
        }
        UiDeliveryMode mode = UiDeliveryMode.resolve(player, UiFlag.DEFAULT, true);
        boolean hasRes = hasResults(result);
        if (mode == UiDeliveryMode.CHAT || !hasRes) {
            if (mode == UiDeliveryMode.CHAT && hasRes && canOfferOpenInUi(player)) {
                Chat.sendLookupComponents(player, injectOpenInUiHeader(result, resolveLabel(player)));
            }
            else {
                Chat.sendLookupComponents(player, result);
            }
            return;
        }
        long requestSeq = preAcquiredRequestSeq > 0L ? preAcquiredRequestSeq : UiTokenStore.nextRequestSeq(player);
        String label = resolveLabel(player);
        InspectSessionStore.InspectSession session = ConfigHandler.resolveInspectSession(ConfigHandler.sessionIdentity(player));
        int page = session != null && session.page() > 0 ? session.page() : 1;
        int limit = session != null && session.rowsPerPage() > 0 ? session.rowsPerPage() : inspectorRows(player.getWorld());
        InspectView view = parseLines(player, label, splitNonEmpty(result), false, page, limit, session);
        LookupResultUi.deliverToEntityThread(player, requestSeq, UiFlag.FORCE_UI, () -> {
            if (!LookupResultUi.showInspectResults(player, label, view.title, view.uiRows, view.chatLines, view.currentPage, view.rowsPerPage, view.totalPages, inspectGeneration, false, session, view.totalRows)) {
                sendChatLines(player, view.chatLines);
            }
        }, null);
    }

    public static void deliverListResult(Player player, List<String> results, boolean isSign, long inspectGeneration) {
        deliverListResult(player, results, isSign, inspectGeneration, 0L);
    }

    public static void deliverListResult(Player player, List<String> results, boolean isSign, long inspectGeneration, long preAcquiredRequestSeq) {
        if (player == null || results == null) {
            return;
        }
        UiDeliveryMode mode = UiDeliveryMode.resolve(player, UiFlag.DEFAULT, true);
        boolean hasRes = hasResults(results);
        if (mode == UiDeliveryMode.CHAT || !hasRes) {
            List<String> payload = (mode == UiDeliveryMode.CHAT && hasRes && canOfferOpenInUi(player))
                    ? injectOpenInUiHeader(results, resolveLabel(player))
                    : results;
            if (isSign) {
                Chat.sendSignLookupComponents(player, payload);
            }
            else {
                Chat.sendLookupComponents(player, payload);
            }
            return;
        }
        long requestSeq = preAcquiredRequestSeq > 0L ? preAcquiredRequestSeq : UiTokenStore.nextRequestSeq(player);
        String label = resolveLabel(player);
        InspectSessionStore.InspectSession session = ConfigHandler.resolveInspectSession(ConfigHandler.sessionIdentity(player));
        int page = session != null && session.page() > 0 ? session.page() : 1;
        int limit = session != null && session.rowsPerPage() > 0 ? session.rowsPerPage() : inspectorRows(player.getWorld());
        InspectView view = parseLines(player, label, results, isSign, page, limit, session);
        LookupResultUi.deliverToEntityThread(player, requestSeq, UiFlag.FORCE_UI, () -> {
            if (!LookupResultUi.showInspectResults(player, label, view.title, view.uiRows, view.chatLines, view.currentPage, view.rowsPerPage, view.totalPages, inspectGeneration, false, session, view.totalRows)) {
                sendChatLines(player, view.chatLines);
            }
        }, null);
    }

    public static void deliverThreadBlockResult(Player player, String commandLabel, String result, int page, int limit, long inspectGeneration, long requestSeq) {
        if (player == null || result == null) {
            return;
        }
        String label = (commandLabel == null || commandLabel.trim().isEmpty()) ? resolveLabel(player) : commandLabel.trim();
        UiFlag capturedFlag = UiContext.current();
        InspectSessionStore.InspectSession session = ConfigHandler.resolveInspectSession(ConfigHandler.sessionIdentity(player));
        if (hasResults(result)) {
            InspectView view = parseLines(player, label, splitNonEmpty(result), false, page, limit, session);
            LookupResultUi.deliverToEntityThread(player, requestSeq, capturedFlag, () -> {
                if (!LookupResultUi.showInspectResults(player, label, view.title, view.uiRows, view.chatLines, view.currentPage, view.rowsPerPage, view.totalPages, inspectGeneration, false, session, view.totalRows)) {
                    sendChatLines(player, view.chatLines);
                }
            }, null);
            return;
        }
        if (capturedFlag == UiFlag.FORCE_UI) {
            deliverEmptyInspectCard(player, label, splitNonEmpty(result), page, limit, inspectGeneration, requestSeq, capturedFlag, session);
            return;
        }
        Chat.sendLookupComponents(player, result);
    }

    public static void deliverThreadListResult(Player player, String commandLabel, List<String> results, boolean isSign, int page, int limit, long inspectGeneration, long requestSeq) {
        if (player == null || results == null) {
            return;
        }
        String label = (commandLabel == null || commandLabel.trim().isEmpty()) ? resolveLabel(player) : commandLabel.trim();
        UiFlag capturedFlag = UiContext.current();
        InspectSessionStore.InspectSession session = ConfigHandler.resolveInspectSession(ConfigHandler.sessionIdentity(player));
        if (hasResults(results)) {
            InspectView view = parseLines(player, label, results, isSign, page, limit, session);
            LookupResultUi.deliverToEntityThread(player, requestSeq, capturedFlag, () -> {
                if (!LookupResultUi.showInspectResults(player, label, view.title, view.uiRows, view.chatLines, view.currentPage, view.rowsPerPage, view.totalPages, inspectGeneration, false, session, view.totalRows)) {
                    sendChatLines(player, view.chatLines);
                }
            }, null);
            return;
        }
        if (capturedFlag == UiFlag.FORCE_UI) {
            deliverEmptyInspectCard(player, label, results, page, limit, inspectGeneration, requestSeq, capturedFlag, session);
            return;
        }
        if (isSign) {
            Chat.sendSignLookupComponents(player, results);
        }
        else {
            Chat.sendLookupComponents(player, results);
        }
    }

    private static void deliverEmptyInspectCard(Player player, String label, List<String> lines, int page, int limit, long inspectGeneration, long requestSeq, UiFlag capturedFlag, InspectSessionStore.InspectSession session) {
        String first = (lines != null && !lines.isEmpty() && lines.get(0) != null && !lines.get(0).isEmpty())
                ? lines.get(0)
                : Phrase.build(Phrase.NO_RESULTS_PAGE, Selector.SECOND);
        String stripped = ChatUtils.stripFormatting(first);
        String clean = stripped;
        if (clean.startsWith("CoreProtect - ")) {
            clean = clean.substring("CoreProtect - ".length());
        }
        boolean pageOverflow = page > 1 || stripped.contains(ChatUtils.stripFormatting(Phrase.build(Phrase.NO_RESULTS_PAGE, Selector.SECOND)));
        List<UiBodyLine> body = Collections.singletonList(UiBodyLine.of(Color.RED, clean));
        List<LookupResultUi.ChatLine> chatLines = Collections.singletonList(LookupResultUi.ChatLine.plain(first));
        LookupResultUi.deliverToEntityThread(player, requestSeq, capturedFlag, () -> {
            if (!LookupResultUi.showInspectResults(player, label, Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect"), body, chatLines, page, limit, pageOverflow ? page : 0, inspectGeneration, pageOverflow, session, -1L)) {
                Chat.sendMessage(player, first);
            }
        }, null);
    }

    private static boolean canOfferOpenInUi(Player player) {
        if (player == null || PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }
        Config config = player.getWorld() != null ? Config.getConfig(player.getWorld()) : Config.getGlobal();
        if (config == null) {
            config = Config.getGlobal();
        }
        return config != null && config.COMMAND_UI;
    }

    public static void sendChatBlockResult(CommandSender sender, String result, String commandLabel) {
        if (sender == null || result == null) {
            return;
        }
        if (sender instanceof Player && UiContext.current() != UiFlag.FORCE_CHAT && hasResults(result) && canOfferOpenInUi((Player) sender)) {
            String label = (commandLabel == null || commandLabel.trim().isEmpty()) ? resolveLabel((Player) sender) : commandLabel.trim();
            Chat.sendLookupComponents(sender, injectOpenInUiHeader(result, label));
            return;
        }
        Chat.sendLookupComponents(sender, result);
    }

    public static void sendChatListResult(CommandSender sender, List<String> results, boolean isSign, String commandLabel) {
        if (sender == null || results == null) {
            return;
        }
        List<String> payload = results;
        if (sender instanceof Player && UiContext.current() != UiFlag.FORCE_CHAT && hasResults(results) && canOfferOpenInUi((Player) sender)) {
            String label = (commandLabel == null || commandLabel.trim().isEmpty()) ? resolveLabel((Player) sender) : commandLabel.trim();
            payload = injectOpenInUiHeader(results, label);
        }
        if (isSign) {
            Chat.sendSignLookupComponents(sender, payload);
        }
        else {
            Chat.sendLookupComponents(sender, payload);
        }
    }

    static String appendOpenInUiToHeader(String headerLine, String label) {
        if (headerLine == null || headerLine.isEmpty()) {
            return headerLine;
        }
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        String command = "/" + safeLabel + " inspect ui";
        String openUiComponent = " " + Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND
                + "|" + Chat.escapeComponent(command)
                + "|" + Color.GREY + "☰" + Chat.COMPONENT_TAG_CLOSE;
        return headerLine + openUiComponent;
    }

    private static String injectOpenInUiHeader(String result, String label) {
        int newline = result.indexOf('\n');
        if (newline < 0) {
            return appendOpenInUiToHeader(result, label);
        }
        return appendOpenInUiToHeader(result.substring(0, newline), label) + result.substring(newline);
    }

    private static List<String> injectOpenInUiHeader(List<String> results, String label) {
        List<String> updated = new ArrayList<>(results.size());
        boolean patchedHeader = false;
        for (String line : results) {
            if (!patchedHeader && line != null && !line.isEmpty()) {
                updated.add(appendOpenInUiToHeader(line, label));
                patchedHeader = true;
            }
            else {
                updated.add(line);
            }
        }
        return updated;
    }

    private static List<String> splitNonEmpty(String result) {
        if (result == null || result.isEmpty()) {
            return Collections.emptyList();
        }
        String[] split = result.split("\n");
        List<String> lines = new ArrayList<>(split.length);
        for (String line : split) {
            if (line != null && !line.isEmpty()) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static InspectView parseLines(Player player, String label, List<String> rawLines, boolean isSign, int defaultPage, int defaultLimit, InspectSessionStore.InspectSession session) {
        List<UiBodyLine> uiRows = new ArrayList<>();
        List<LookupResultUi.ChatLine> chatLines = new ArrayList<>();
        String title = Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect");
        int currentPage = Math.max(1, defaultPage);
        int totalPages = currentPage;
        int rowsPerPage = defaultLimit > 0 ? defaultLimit : inspectorRows(player != null ? player.getWorld() : null);

        int endIndex = rawLines.size();
        if (endIndex >= 2) {
            String secondLast = rawLines.get(endIndex - 2);
            String last = rawLines.get(endIndex - 1);
            if ("-----".equals(ChatUtils.stripFormatting(secondLast).trim())) {
                int[] parsedPages = parsePageFraction(last);
                if (parsedPages != null) {
                    currentPage = parsedPages[0];
                    totalPages = parsedPages[1];
                }
                endIndex -= 2;
            }
        }

        int dataRowCount = 0;

        for (int i = 0; i < rawLines.size(); i++) {
            String line = rawLines.get(i);
            if (line == null || line.isEmpty()) {
                continue;
            }
            if (i == 0) {
                chatLines.add(LookupResultUi.ChatLine.component(line));
                String extractedTitle = extractHeaderTitle(line);
                if (extractedTitle != null && !extractedTitle.isEmpty()) {
                    title = extractedTitle;
                }
                uiRows.add(buildSessionLocationHeader(player, label, title, session));
                continue;
            }
            if (isSign && i < endIndex) {
                String[] parts = line.split("\n", 2);
                if (!parts[0].isEmpty()) {
                    chatLines.add(LookupResultUi.ChatLine.component(parts[0], parts.length == 2 ? parts[1] : null));
                    uiRows.add(UiBodyLine.of(sanitizeSignPrefix(parts[0]), parts.length == 2 ? parts[1] : null));
                    dataRowCount++;
                }
            }
            else {
                chatLines.add(LookupResultUi.ChatLine.component(line));
                if (i < endIndex) {
                    uiRows.add(UiBodyLine.of(line));
                    dataRowCount++;
                }
            }
        }

        int resolvedTotalPages = Math.max(currentPage, totalPages);
        long totalRows = (session != null && session.totalRows() >= 0)
                ? session.totalRows()
                : (resolvedTotalPages == 1 && dataRowCount > 0 ? dataRowCount : -1L);
        return new InspectView(title, uiRows, chatLines, currentPage, rowsPerPage, resolvedTotalPages, totalRows);
    }

    private static UiBodyLine buildSessionLocationHeader(Player player, String label, String sectionTitle, InspectSessionStore.InspectSession session) {
        String safeTitle = (sectionTitle == null || sectionTitle.isEmpty()) ? Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect") : sectionTitle;
        String bannerPrefix = Color.WHITE + "----- " + Color.DARK_AQUA + safeTitle + Color.WHITE + " -----";
        if (session == null || session.worldId() <= 0) {
            return UiBodyLine.of(bannerPrefix);
        }
        int wid = session.worldId();
        int x = session.x();
        int y = session.y();
        int z = session.z();
        String coordsDisplay = "(x" + x + "/y" + y + "/z" + z + ")";
        boolean canTeleport = player != null && player.hasPermission("coreprotect.teleport");
        if (!canTeleport) {
            return UiBodyLine.of(bannerPrefix + " " + Color.GREY + coordsDisplay);
        }
        double tx = x + 0.50;
        double tz = z + 0.50;
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        String teleportCmd = "/" + safeLabel + " teleport wid:" + wid + " " + tx + " " + y + " " + tz;
        UiInlineAction tpAction = UiInlineAction.of(
                Color.GREY + coordsDisplay,
                Color.GREY + StringUtils.hoverCommandFilter(teleportCmd),
                UiAction.callback((clicker, ignored) -> TeleportCommand.teleportFromUi(clicker, safeLabel, wid, tx, y, tz)));
        return UiBodyLine.of(bannerPrefix + " ", null, Collections.singletonList(tpAction));
    }

    private static String extractHeaderTitle(String headerLine) {
        String withoutComponent = headerLine;
        int compIdx = withoutComponent.indexOf(Chat.COMPONENT_TAG_OPEN);
        if (compIdx >= 0) {
            withoutComponent = withoutComponent.substring(0, compIdx);
        }
        String stripped = ChatUtils.stripFormatting(withoutComponent).trim();
        Matcher matcher = HEADER_TITLE_PATTERN.matcher(stripped);
        if (matcher.find()) {
            String candidate = matcher.group(1).trim();
            if (!candidate.isEmpty()) {
                return candidate;
            }
        }
        return null;
    }

    private static String sanitizeSignPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return "";
        }
        int firstClose = prefix.indexOf(Chat.COMPONENT_TAG_CLOSE);
        if (firstClose < 0) {
            return Chat.escapeComponentTags(prefix);
        }
        int splitAt = firstClose + Chat.COMPONENT_TAG_CLOSE.length();
        return prefix.substring(0, splitAt) + Chat.escapeComponentTags(prefix.substring(splitAt));
    }

    private static int[] parsePageFraction(String pageNavLine) {
        if (pageNavLine == null || pageNavLine.isEmpty()) {
            return null;
        }
        String stripped = ChatUtils.stripFormatting(pageNavLine);
        Matcher matcher = PAGE_FRACTION_PATTERN.matcher(stripped);
        if (matcher.find()) {
            try {
                int page = Integer.parseInt(matcher.group(1));
                int total = Integer.parseInt(matcher.group(2));
                if (page >= 1 && total >= 1) {
                    return new int[] { page, total };
                }
            }
            catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static void sendChatLines(Player player, List<LookupResultUi.ChatLine> chatLines) {
        if (chatLines == null) {
            return;
        }
        for (LookupResultUi.ChatLine line : chatLines) {
            line.send(player);
        }
    }

    private static final class InspectView {
        private final String title;
        private final List<UiBodyLine> uiRows;
        private final List<LookupResultUi.ChatLine> chatLines;
        private final int currentPage;
        private final int rowsPerPage;
        private final int totalPages;
        private final long totalRows;

        private InspectView(String title, List<UiBodyLine> uiRows, List<LookupResultUi.ChatLine> chatLines, int currentPage, int rowsPerPage, int totalPages, long totalRows) {
            this.title = title;
            this.uiRows = uiRows;
            this.chatLines = chatLines;
            this.currentPage = currentPage;
            this.rowsPerPage = rowsPerPage;
            this.totalPages = totalPages;
            this.totalRows = totalRows;
        }
    }
}
