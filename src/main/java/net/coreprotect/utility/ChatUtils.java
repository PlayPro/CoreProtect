package net.coreprotect.utility;

import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import org.bukkit.command.ConsoleCommandSender;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public class ChatUtils {

    private static final DecimalFormatSymbols ROOT_DECIMAL_SYMBOLS = DecimalFormatSymbols.getInstance(Locale.ROOT);
    private static final ThreadLocal<DecimalFormat> TIME_DECIMAL_FORMAT = ThreadLocal.withInitial(() -> new DecimalFormat("0.00", ROOT_DECIMAL_SYMBOLS));
    private static final ThreadLocal<DecimalFormat> COORDINATE_DECIMAL_FORMAT = ThreadLocal.withInitial(() -> new DecimalFormat("#.##", ROOT_DECIMAL_SYMBOLS));
    private static final DateTimeFormatter TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ROOT);
    private static final Pattern HEX_FORMATTING_PATTERN = Pattern.compile("(?i)\u00A7x(?:\u00A7[0-9a-f]){6}");
    private static final Pattern LEGACY_FORMATTING_PATTERN = Pattern.compile("(?i)\u00A7[0-9a-fk-orx]");

    private ChatUtils() {
        throw new IllegalStateException("Utility class");
    }

    public static String getCoordinates(String command, int worldId, int x, int y, int z, boolean displayWorld, boolean italic) {
        String display = Color.GREY + (italic ? Color.ITALIC : "") + formatCoordinates(worldId, x, y, z, displayWorld);
        return getCoordinateComponent(command, worldId, x, y, z, display);
    }

    public static String getCoordinateTooltip(int worldId, int x, int y, int z, String label, boolean italic) {
        String tooltip = Color.GREY + label + ": " + Color.WHITE + formatCoordinates(worldId, x, y, z, true);
        return createTooltip(Color.GREY + (italic ? Color.ITALIC : "") + " ⓘ", tooltip);
    }

    private static String formatCoordinates(int worldId, int x, int y, int z, boolean displayWorld) {
        String world = displayWorld ? "/" + WorldUtils.getWorldName(worldId) : "";
        return "(x" + x + "/y" + y + "/z" + z + world + ")";
    }

    private static String getCoordinateComponent(String command, int worldId, int x, int y, int z, String display) {
        StringBuilder message = new StringBuilder(Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND);
        DecimalFormat decimalFormat = COORDINATE_DECIMAL_FORMAT.get();
        String commandText = "/" + command + " teleport wid:" + worldId + " " + decimalFormat.format(x + 0.50) + " " + y + " " + decimalFormat.format(z + 0.50);
        message.append("|").append(Chat.escapeComponent(commandText)).append("|");
        message.append(Chat.escapeComponentTags(display));

        return message.append(Chat.COMPONENT_TAG_CLOSE).toString();
    }

    public static String getPageNavigation(String command, int page, int totalPages) {
        StringBuilder message = new StringBuilder();
        String escapedCommand = Chat.escapeComponent(command);

        // back arrow
        String backArrow = "";
        if (page > 1) {
            backArrow = "◀ ";
            backArrow = Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND + "|/" + escapedCommand + " l " + (page - 1) + "|" + backArrow + Chat.COMPONENT_TAG_CLOSE;
        }

        // next arrow
        String nextArrow = " ";
        if (page < totalPages) {
            nextArrow = " ▶ ";
            nextArrow = Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND + "|/" + escapedCommand + " l " + (page + 1) + "|" + nextArrow + Chat.COMPONENT_TAG_CLOSE;
        }

        StringBuilder pagination = new StringBuilder();
        if (totalPages > 1) {
            pagination.append(Color.GREY + "(");
            if (page > 3) {
                pagination.append(Color.WHITE + Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND + "|/" + escapedCommand + " l " + 1 + "|" + "1 " + Chat.COMPONENT_TAG_CLOSE);
                if (page > 4 && totalPages > 7) {
                    pagination.append(Color.GREY + "... ");
                }
                else {
                    pagination.append(Color.GREY + "| ");
                }
            }

            int displayStart = (page - 2) < 1 ? 1 : (page - 2);
            int displayEnd = (int) Math.min(totalPages, page + 2L);
            if (page > 999 || (page > 101 && totalPages > 99999)) { // limit to max 5 page numbers
                displayStart = (displayStart + 1) < displayEnd ? (displayStart + 1) : displayStart;
                displayEnd = (displayEnd - 1) > displayStart ? (displayEnd - 1) : displayEnd;
                if (displayStart > (totalPages - 3)) {
                    displayStart = (totalPages - 3) < 1 ? 1 : (totalPages - 3);
                }
            }
            else { // display at least 7 page numbers
                if (displayStart > (totalPages - 5)) {
                    displayStart = (totalPages - 5) < 1 ? 1 : (totalPages - 5);
                }
                if (displayEnd < 6) {
                    displayEnd = 6 > totalPages ? totalPages : 6;
                }
            }

            if (page > 99999) { // limit to max 3 page numbers
                displayStart = (displayStart + 1) < displayEnd ? (displayStart + 1) : displayStart;
                displayEnd = (displayEnd - 1) >= displayStart ? (displayEnd - 1) : displayEnd;
                if (page == (totalPages - 1)) {
                    displayEnd = totalPages - 1;
                }
                if (displayStart < displayEnd) {
                    displayStart = displayEnd;
                }
            }

            if (page > 3 && displayStart == 1) {
                displayStart = 2;
            }

            for (long displayPage = displayStart; displayPage <= displayEnd; displayPage++) {
                if (page != displayPage) {
                    pagination.append(Color.WHITE + Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND + "|/" + escapedCommand + " l " + displayPage + "|" + displayPage + (displayPage < totalPages ? " " : "") + Chat.COMPONENT_TAG_CLOSE);
                }
                else {
                    pagination.append(Color.WHITE + Color.UNDERLINE + displayPage + Color.RESET + (displayPage < totalPages ? " " : ""));
                }
                if (displayPage < displayEnd) {
                    pagination.append(Color.GREY + "| ");
                }
            }

            if (displayEnd < totalPages) {
                if (displayEnd < (totalPages - 1)) {
                    pagination.append(Color.GREY + "... ");
                }
                else {
                    pagination.append(Color.GREY + "| ");
                }
                if (page != totalPages) {
                    pagination.append(Color.WHITE + Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND + "|/" + escapedCommand + " l " + totalPages + "|" + totalPages + Chat.COMPONENT_TAG_CLOSE);
                }
                else {
                    pagination.append(Color.WHITE + Color.UNDERLINE + totalPages);
                }
            }

            pagination.append(Color.GREY + ")");
        }

        return message.append(Color.WHITE + backArrow + Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_PAGE, Color.WHITE + page + "/" + totalPages) + nextArrow + pagination).toString();
    }

    public static String getTimeSince(long resultTime, long currentTime, boolean component) {
        StringBuilder message = new StringBuilder();
        double timeSince = currentTime - (resultTime + 0.00);
        if (timeSince < 0.00) {
            timeSince = 0.00;
        }

        DecimalFormat decimalFormat = TIME_DECIMAL_FORMAT.get();

        // minutes
        timeSince = timeSince / 60;
        if (timeSince < 60.0) {
            message.append(Phrase.build(Phrase.LOOKUP_TIME, decimalFormat.format(timeSince) + Phrase.build(Phrase.TIME_UNITS, Selector.FIRST)));
        }

        // hours
        if (message.length() == 0) {
            timeSince = timeSince / 60;
            if (timeSince < 24.0) {
                message.append(Phrase.build(Phrase.LOOKUP_TIME, decimalFormat.format(timeSince) + Phrase.build(Phrase.TIME_UNITS, Selector.SECOND)));
            }
        }

        // days
        if (message.length() == 0) {
            timeSince = timeSince / 24;
            message.append(Phrase.build(Phrase.LOOKUP_TIME, decimalFormat.format(timeSince) + Phrase.build(Phrase.TIME_UNITS, Selector.THIRD)));
        }

        if (component) {
            String formattedTimestamp = TIMESTAMP_FORMATTER.format(Instant.ofEpochSecond(resultTime).atZone(ZoneId.systemDefault()));

            return Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_POPUP + "|" + Chat.escapeComponent(Color.GREY + formattedTimestamp) + "|" + Chat.escapeComponentTags(Color.GREY + message.toString()) + Chat.COMPONENT_TAG_CLOSE;
        }

        return message.toString();
    }

    public static String createTooltip(String phrase, String tooltip) {
        String safePhrase = phrase == null ? "" : phrase;
        if (tooltip == null || tooltip.isBlank()) {
            return Chat.escapeComponentTags(safePhrase);
        }

        StringBuilder message = new StringBuilder(Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_POPUP);

        // tooltip
        message.append("|").append(Chat.escapeComponent(tooltip)).append("|");

        // chat output
        message.append(Chat.escapeComponentTags(safePhrase));

        return message.append(Chat.COMPONENT_TAG_CLOSE).toString();
    }

    public static String normalizeTooltipType(String typeName) {
        if (typeName == null || typeName.isEmpty()) {
            return null;
        }
        String normalized = typeName.toLowerCase(Locale.ROOT);
        if ("unknown".equals(normalized)) {
            return normalized;
        }
        return normalized.indexOf(':') >= 0 ? normalized : "minecraft:" + normalized;
    }

    public static String buildDetailsTooltip(String itemTooltip, String typeName, Integer slot, String dataText, boolean rolledBack) {
        List<String> lines = new ArrayList<>();
        if (itemTooltip != null && !itemTooltip.isEmpty()) {
            lines.add(itemTooltip);
        }
        if (typeName != null && !typeName.isEmpty()) {
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_TYPE, Color.WHITE + typeName));
        }
        if (slot != null && slot >= 0) {
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_SLOT, Color.WHITE + slot));
        }
        if (dataText != null && !dataText.isEmpty()) {
            String safeData = dataText.length() > 240 ? dataText.substring(0, 240) + "..." : dataText;
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_DATA, Color.WHITE + safeData));
        }
        if (rolledBack) {
            lines.add(Color.GREY + Phrase.build(Phrase.LOOKUP_TOOLTIP_ROLLED_BACK, Color.WHITE));
        }
        return String.join("\n", lines);
    }

    public static String createGiveItemComponent(String phrase, String command, Integer itemId) {
        if (itemId == null) {
            return "";
        }

        return Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_COMMAND + "|" + Chat.escapeComponent("/" + command + " give #" + itemId) + "|" + Chat.escapeComponentTags(phrase) + Chat.COMPONENT_TAG_CLOSE;
    }

    // This theoretically initializes the component code, to prevent gson adapter errors
    public static void sendConsoleComponentStartup(ConsoleCommandSender consoleSender, String string) {
        Chat.sendComponent(consoleSender, Color.RESET + "[CoreProtect] " + string + Chat.COMPONENT_TAG_OPEN + Chat.COMPONENT_POPUP + "| | " + Chat.COMPONENT_TAG_CLOSE);
    }

    public static String filterComponent(boolean condition, String component) {
        return condition ? component : "";
    }

    public static String stripFormatting(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String current = text;
        while (true) {
            String stripped = HEX_FORMATTING_PATTERN.matcher(current).replaceAll("");
            stripped = LEGACY_FORMATTING_PATTERN.matcher(stripped).replaceAll("");
            if (stripped.equals(current)) {
                return stripped;
            }
            current = stripped;
        }
    }
}
