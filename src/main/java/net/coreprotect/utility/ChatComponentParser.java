package net.coreprotect.utility;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ChatComponentParser {

    public static final char COLOR_CHAR = '\u00A7';
    public static final Pattern URL_PATTERN = Pattern.compile("(?i)\\b((?:https?://[a-z0-9.-]+|www\\.[a-z0-9-]+(?:\\.[a-z0-9-]+)+)(?::\\d+)?(?:[/?#][^\\s§]*)?)");

    private ChatComponentParser() {
        throw new IllegalStateException("Utility class");
    }

    public static void parseComponentMessage(String string, String bypass, boolean linkUrls, ComponentSink sink) {
        StringBuilder builder = new StringBuilder();
        Matcher matcher = Util.tagParser.matcher(string);
        while (matcher.find()) {
            String value = matcher.group(1);
            if (value != null) {
                if (builder.length() > 0) {
                    appendLegacyText(Chat.unescapeComponentTags(builder.toString()), linkUrls, null, true, sink);
                    builder.setLength(0);
                }

                String[] data = value.split("\\|", 3);
                if (data.length < 3) {
                    builder.append(Chat.COMPONENT_TAG_OPEN).append(value).append(Chat.COMPONENT_TAG_CLOSE);
                }
                else if (data[0].equals(Chat.COMPONENT_COMMAND)) {
                    sink.appendCommand(data[1], data[2]);
                }
                else if (data[0].equals(Chat.COMPONENT_POPUP)) {
                    sink.appendPopup(data[1], data[2]);
                }
                else {
                    builder.append(Chat.COMPONENT_TAG_OPEN).append(value).append(Chat.COMPONENT_TAG_CLOSE);
                }
            }
            else {
                builder.append(matcher.group(2));
            }
        }

        if (builder.length() > 0) {
            appendLegacyText(Chat.unescapeComponentTags(builder.toString()), linkUrls, null, true, sink);
        }

        if (bypass != null) {
            sink.appendBypass(bypass);
        }
    }

    public static LegacyStyle appendLegacyText(String text, boolean linkUrls, LegacyStyle initialStyle, boolean allowObfuscated, SegmentSink sink) {
        LegacyStyle style = initialStyle == null ? LegacyStyle.EMPTY : (allowObfuscated ? initialStyle : initialStyle.withoutObfuscated());
        if (text == null || text.isEmpty()) {
            return style;
        }

        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == COLOR_CHAR && i + 1 < text.length()) {
                if (isHexColor(text, i)) {
                    flushSegment(current, style, linkUrls, sink);
                    style = LegacyStyle.withHexColor(extractHexDigits(text, i));
                    i += 13;
                    continue;
                }
                char code = Character.toLowerCase(text.charAt(i + 1));
                if (code == 'r') {
                    flushSegment(current, style, linkUrls, sink);
                    style = LegacyStyle.EMPTY;
                    i++;
                    continue;
                }
                if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) {
                    flushSegment(current, style, linkUrls, sink);
                    style = LegacyStyle.withLegacyColor(code);
                    i++;
                    continue;
                }
                if (code == 'k' || code == 'l' || code == 'm' || code == 'n' || code == 'o') {
                    if (code == 'k' && !allowObfuscated) {
                        i++;
                        continue;
                    }
                    flushSegment(current, style, linkUrls, sink);
                    style = style.withFormat(code);
                    i++;
                    continue;
                }
            }
            if (!allowObfuscated && Character.toLowerCase(ch) == 'k'
                    && current.length() > 0 && current.charAt(current.length() - 1) == COLOR_CHAR) {
                current.setLength(current.length() - 1);
                continue;
            }
            current.append(ch);
        }

        flushSegment(current, style, linkUrls, sink);
        return style;
    }

    private static void flushSegment(StringBuilder current, LegacyStyle style, boolean linkUrls, SegmentSink sink) {
        if (current.length() == 0) {
            return;
        }
        String segment = current.toString();
        current.setLength(0);

        if (!linkUrls) {
            sink.appendText(segment, style);
            return;
        }

        Matcher matcher = URL_PATTERN.matcher(segment);
        int index = 0;
        while (matcher.find()) {
            int start = matcher.start(1);
            int end = trimUrlEnd(segment, start, matcher.end(1));
            if (end <= start) {
                continue;
            }

            String display = segment.substring(start, end);
            URI uri = parseHttpUri(display);
            if (uri == null) {
                continue;
            }

            if (start > index) {
                sink.appendText(segment.substring(index, start), style);
            }
            sink.appendUrl(display, uri.toString(), style);
            index = end;
        }

        if (index < segment.length()) {
            sink.appendText(segment.substring(index), style);
        }
    }

    private static boolean isHexColor(String text, int start) {
        if (start + 13 >= text.length() || Character.toLowerCase(text.charAt(start + 1)) != 'x') {
            return false;
        }
        for (int i = 0; i < 6; i++) {
            if (text.charAt(start + 2 + (i * 2)) != COLOR_CHAR || Character.digit(text.charAt(start + 3 + (i * 2)), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    private static String extractHexDigits(String text, int start) {
        StringBuilder hex = new StringBuilder(6);
        for (int i = 0; i < 6; i++) {
            hex.append(text.charAt(start + 3 + (i * 2)));
        }
        return hex.toString();
    }

    private static int trimUrlEnd(String text, int start, int end) {
        while (end > start) {
            char ch = text.charAt(end - 1);
            if (ch == '.' || ch == ',' || ch == ';' || ch == ':' || ch == '!' || ch == '?'
                    || ch == ']' || ch == '}' || ch == '"' || ch == '\'' || ch == '>') {
                end--;
            }
            else if (ch == ')' && hasUnmatchedClosingParen(text, start, end)) {
                end--;
            }
            else {
                break;
            }
        }
        return end;
    }

    private static boolean hasUnmatchedClosingParen(String text, int start, int end) {
        int balance = 0;
        for (int i = start; i < end; i++) {
            char ch = text.charAt(i);
            if (ch == '(') {
                balance++;
            }
            else if (ch == ')') {
                balance--;
            }
        }
        return balance < 0;
    }

    public static URI parseHttpUri(String display) {
        if (display == null) {
            return null;
        }
        String value = display.trim();
        if (value.isEmpty()) {
            return null;
        }
        boolean wasWww = value.regionMatches(true, 0, "www.", 0, 4);
        if (wasWww) {
            value = "https://" + value;
        }
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                    || host == null || host.isEmpty() || !hasAlphanumeric(host)) {
                return null;
            }
            if (wasWww) {
                int dotAfterWww = host.indexOf('.', 4);
                if (dotAfterWww <= 4 || dotAfterWww >= host.length() - 1) {
                    return null;
                }
            }
            return uri;
        }
        catch (URISyntaxException e) {
            return null;
        }
    }

    private static boolean hasAlphanumeric(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) {
                return true;
            }
        }
        return false;
    }

    public interface SegmentSink {
        void appendText(String text, LegacyStyle style);

        void appendUrl(String displayText, String url, LegacyStyle style);
    }

    public interface ComponentSink extends SegmentSink {
        void appendCommand(String rawCommand, String rawDisplay);

        void appendPopup(String rawHover, String rawDisplay);

        void appendBypass(String bypassText);
    }

    public static final class LegacyStyle {

        public static final LegacyStyle EMPTY = new LegacyStyle('\0', null, false, false, false, false, false);

        private final char legacyColorChar;
        private final String hexColor;
        private final boolean bold;
        private final boolean italic;
        private final boolean underlined;
        private final boolean strikethrough;
        private final boolean obfuscated;

        private LegacyStyle(char legacyColorChar, String hexColor, boolean bold, boolean italic, boolean underlined, boolean strikethrough, boolean obfuscated) {
            this.legacyColorChar = legacyColorChar;
            this.hexColor = hexColor;
            this.bold = bold;
            this.italic = italic;
            this.underlined = underlined;
            this.strikethrough = strikethrough;
            this.obfuscated = obfuscated;
        }

        public static LegacyStyle withLegacyColor(char code) {
            return new LegacyStyle(code, null, false, false, false, false, false);
        }

        public static LegacyStyle withHexColor(String hex) {
            return new LegacyStyle('\0', hex, false, false, false, false, false);
        }

        public LegacyStyle withoutObfuscated() {
            return obfuscated ? new LegacyStyle(legacyColorChar, hexColor, bold, italic, underlined, strikethrough, false) : this;
        }

        public LegacyStyle withFormat(char code) {
            switch (code) {
                case 'k':
                    return new LegacyStyle(legacyColorChar, hexColor, bold, italic, underlined, strikethrough, true);
                case 'l':
                    return new LegacyStyle(legacyColorChar, hexColor, true, italic, underlined, strikethrough, obfuscated);
                case 'm':
                    return new LegacyStyle(legacyColorChar, hexColor, bold, italic, underlined, true, obfuscated);
                case 'n':
                    return new LegacyStyle(legacyColorChar, hexColor, bold, italic, true, strikethrough, obfuscated);
                case 'o':
                    return new LegacyStyle(legacyColorChar, hexColor, bold, true, underlined, strikethrough, obfuscated);
                default:
                    return this;
            }
        }

        public char legacyColorChar() {
            return legacyColorChar;
        }

        public String hexColor() {
            return hexColor;
        }

        public boolean bold() {
            return bold;
        }

        public boolean italic() {
            return italic;
        }

        public boolean underlined() {
            return underlined;
        }

        public boolean strikethrough() {
            return strikethrough;
        }

        public boolean obfuscated() {
            return obfuscated;
        }
    }
}
