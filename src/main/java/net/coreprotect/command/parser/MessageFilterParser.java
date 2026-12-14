package net.coreprotect.command.parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

public final class MessageFilterParser {
    public static final int MINIMUM_FILTER_CODE_POINTS = 3;

    private static final List<String> PAGINATION_ROW_KEYS = List.of(
            "limit:",
            "row:",
            "rows:"
    );

    private static final List<String> NON_PAGINATION_VALUE_KEYS = List.of(
            "a:",
            "action:",
            "b:",
            "block:",
            "blocks:",
            "c:",
            "coord:",
            "coords:",
            "cord:",
            "cords:",
            "coordinate:",
            "coordinates:",
            "cordinate:",
            "cordinates:",
            "e:",
            "exclude:",
            "f:",
            "filter:",
            "i:",
            "include:",
            "item:",
            "items:",
            "location:",
            "p:",
            "position:",
            "r:",
            "radius:",
            "t:",
            "time:",
            "type:",
            "u:",
            "user:",
            "users:"
    );

    private static final List<String> VALUE_KEYS = List.of(
            "a:",
            "action:",
            "b:",
            "block:",
            "blocks:",
            "c:",
            "coord:",
            "coords:",
            "cord:",
            "cords:",
            "coordinate:",
            "coordinates:",
            "cordinate:",
            "cordinates:",
            "e:",
            "exclude:",
            "f:",
            "filter:",
            "i:",
            "include:",
            "item:",
            "items:",
            "limit:",
            "location:",
            "p:",
            "page:",
            "position:",
            "r:",
            "radius:",
            "row:",
            "rows:",
            "t:",
            "time:",
            "type:",
            "u:",
            "user:",
            "users:"
    );

    private MessageFilterParser() {
        throw new IllegalStateException("Parser class");
    }

    public static ParseResult parse(String[] inputArguments) {
        if (inputArguments == null || inputArguments.length == 0) {
            return new ParseResult(new String[0], Collections.emptyList(), false);
        }

        List<String> arguments = new ArrayList<>(inputArguments.length);
        Set<String> filters = new LinkedHashSet<>();
        boolean specified = false;

        for (int index = 0; index < inputArguments.length; index++) {
            String argument = Objects.toString(inputArguments[index], "").trim();
            if (!isFilterParameter(argument)) {
                arguments.add(argument);
                continue;
            }

            specified = true;
            StringBuilder collected = new StringBuilder(argument);
            while (index + 1 < inputArguments.length && !isMessageFilterTerminator(inputArguments, index + 1)) {
                String next = Objects.toString(inputArguments[++index], "").trim();
                if (!next.isEmpty()) {
                    collected.append(' ').append(next);
                }
            }

            String merged = collected.toString();
            arguments.add(merged);
            addFilters(filters, value(merged));
        }

        return new ParseResult(arguments.toArray(new String[0]), new ArrayList<>(filters), specified);
    }

    private static boolean isMessageFilterTerminator(String[] args, int index) {
        String normalized = normalize(args[index]);
        if (isControl(normalized)) {
            return true;
        }
        for (String key : PAGINATION_ROW_KEYS) {
            if (normalized.startsWith(key)) {
                String inline = normalized.substring(key.length()).trim();
                if (!inline.isEmpty()) {
                    return TimeParser.parseRows(inline) > 0;
                }
                return index + 1 < args.length && TimeParser.parseRows(Objects.toString(args[index + 1], "").trim()) > 0;
            }
        }
        if (normalized.startsWith("page:")) {
            String inline = normalized.substring("page:".length()).trim();
            if (!inline.isEmpty()) {
                return isValidPageSpec(inline);
            }
            return index + 1 < args.length && isValidPageSpec(Objects.toString(args[index + 1], "").trim());
        }
        for (String key : NON_PAGINATION_VALUE_KEYS) {
            if (normalized.startsWith(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidPageSpec(String spec) {
        if (spec.isEmpty()) {
            return false;
        }
        if (spec.contains(":")) {
            String[] parts = spec.split(":", -1);
            return parts.length == 2 && TimeParser.parseRows(parts[0]) > 0 && TimeParser.parseRows(parts[1]) > 0;
        }
        return TimeParser.parseRows(spec) > 0;
    }

    public static boolean isLookupTerminator(String raw) {
        String normalized = normalize(raw);
        if (isControl(normalized)) {
            return true;
        }
        for (String key : VALUE_KEYS) {
            if (normalized.startsWith(key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFilterParameter(String raw) {
        String normalized = normalize(raw);
        return normalized.equals("f:") || normalized.startsWith("f:") || normalized.equals("filter:") || normalized.startsWith("filter:");
    }

    private static boolean isControl(String normalized) {
        return normalized.equals("#count") || normalized.equals("#sum") || normalized.equals("count") || normalized.equals("sum") || normalized.equals("#summary")
                || normalized.equals("n") || normalized.equals("noisy") || normalized.equals("v") || normalized.equals("verbose")
                || normalized.equals("#v") || normalized.equals("#verbose") || normalized.equals("#silent")
                || normalized.equals("#container") || normalized.equals("#preview") || normalized.equals("#preview_cancel") || normalized.equals("#preview-cancel")
                || normalized.equals("#chat") || normalized.equals("#ui")
                || RollbackStateParser.isModifier(normalized);
    }

    private static String normalize(String raw) {
        return Objects.toString(raw, "").trim().toLowerCase(Locale.ROOT);
    }

    private static String value(String argument) {
        int separator = argument.indexOf(':');
        return separator < 0 ? "" : argument.substring(separator + 1);
    }

    private static void addFilters(Set<String> filters, String value) {
        for (String part : value.split(",", -1)) {
            String filter = part.trim();
            if (!filter.isEmpty()) {
                filters.add(filter);
            }
        }
    }

    public static final class ParseResult {
        private final String[] arguments;
        private final List<String> filters;
        private final boolean specified;

        private ParseResult(String[] arguments, List<String> filters, boolean specified) {
            this.arguments = arguments;
            this.filters = Collections.unmodifiableList(filters);
            this.specified = specified;
        }

        public String[] getArguments() {
            return arguments.clone();
        }

        public List<String> getFilters() {
            return filters;
        }

        public boolean isSpecified() {
            return specified;
        }

        public boolean hasInvalidLength() {
            if (filters.isEmpty()) {
                return true;
            }
            for (String filter : filters) {
                int start = filter.startsWith("-") ? 1 : 0;
                if (filter.codePointCount(start, filter.length()) < MINIMUM_FILTER_CODE_POINTS) {
                    return true;
                }
            }
            return false;
        }
    }
}
