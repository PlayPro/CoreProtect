package net.coreprotect.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.MessageFilterParser;
import net.coreprotect.command.parser.RollbackStateParser;

public final class CommandArguments {
    private static final Set<String> USER_KEYS = Set.of("u:", "user:", "users:", "p:");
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

    private CommandArguments() {
    }

    public static List<String> mergeSeparatedValues(List<String> args) {
        if (args == null || args.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> merged = new ArrayList<>(args.size());
        String pendingKey = null;
        for (String raw : args) {
            String token = raw == null ? "" : raw.trim();
            if (token.isEmpty()) {
                if (pendingKey != null) {
                    merged.add(pendingKey);
                    pendingKey = null;
                }
                continue;
            }
            String normalized = normalize(token);
            if (pendingKey != null) {
                if (!isLookupTerminator(normalized) || isSeparatedUserValue(pendingKey, normalized)) {
                    merged.add(pendingKey + token);
                    pendingKey = null;
                    continue;
                }
                merged.add(pendingKey);
                pendingKey = null;
            }
            if (isValueKey(normalized)) {
                pendingKey = token;
                continue;
            }
            merged.add(token);
        }
        if (pendingKey != null) {
            merged.add(pendingKey);
        }
        return merged;
    }

    public static boolean isLookupTerminator(String raw) {
        String normalized = normalize(raw);
        if (!normalized.isEmpty() && isReservedUserToken(normalized)) {
            return true;
        }
        for (String key : VALUE_KEYS) {
            if (normalized.startsWith(key)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> valueKeys() {
        return VALUE_KEYS;
    }

    private static boolean isValueKey(String normalized) {
        return VALUE_KEYS.contains(normalized);
    }

    private static boolean isSeparatedUserValue(String key, String value) {
        return !value.startsWith("#") && USER_KEYS.contains(normalize(key)) && isReservedUserToken(value);
    }

    private static boolean isReservedUserToken(String normalized) {
        if (normalized.contains(":")) {
            return false;
        }
        return "#global".equals(normalized)
                || "#container".equals(normalized)
                || ActionParser.isModifier(normalized)
                || RollbackStateParser.isModifier(normalized)
                || MessageFilterParser.isLookupTerminator(normalized);
    }

    public static boolean isCountFlag(String normalized) {
        return "#count".equals(normalized) || "#sum".equals(normalized) || "count".equals(normalized) || "sum".equals(normalized);
    }

    static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT).replace("\\", "").replace("'", "");
    }
}
