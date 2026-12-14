package net.coreprotect.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.MessageFilterParser;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.command.ui.UiFlag;

public final class CommandArguments {
    private static final Set<String> USER_KEYS = Set.of("u:", "user:", "users:", "p:");
    private static final Set<String> LIST_KEYS = Set.of("i:", "include:", "b:", "block:", "blocks:", "item:", "items:", "type:", "e:", "exclude:");
    private static final Set<String> SINGLE_KEYS = Set.of(
            "a:", "action:", "t:", "time:", "r:", "radius:",
            "c:", "coord:", "coords:", "cord:", "cords:", "coordinate:", "coordinates:", "cordinate:", "cordinates:", "location:", "position:"
    );
    private static final Set<String> FILTER_KEYS = Set.of("f:", "filter:");
    private static final Set<String> PAGINATION_KEYS = Set.of("rows:", "row:", "limit:", "page:");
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

    public static final class UiFlagResult {
        public final String[] args;
        public final UiFlag flag;

        public UiFlagResult(String[] args, UiFlag flag) {
            this.args = args == null ? new String[0] : args;
            this.flag = flag == null ? UiFlag.DEFAULT : flag;
        }
    }

    public static UiFlagResult extractUiFlags(String[] rawArgs) {
        if (rawArgs == null || rawArgs.length == 0) {
            return new UiFlagResult(new String[0], UiFlag.DEFAULT);
        }
        UiFlag flag = UiFlag.DEFAULT;
        List<String> filtered = null;
        for (int i = 0; i < rawArgs.length; i++) {
            String arg = rawArgs[i];
            String trimmed = arg == null ? "" : arg.trim();
            if ("#chat".equalsIgnoreCase(trimmed)) {
                flag = UiFlag.FORCE_CHAT;
                if (filtered == null) {
                    filtered = new ArrayList<>(rawArgs.length);
                    for (int j = 0; j < i; j++) {
                        filtered.add(rawArgs[j]);
                    }
                }
                continue;
            }
            if ("#ui".equalsIgnoreCase(trimmed)) {
                flag = UiFlag.FORCE_UI;
                if (filtered == null) {
                    filtered = new ArrayList<>(rawArgs.length);
                    for (int j = 0; j < i; j++) {
                        filtered.add(rawArgs[j]);
                    }
                }
                continue;
            }
            if (filtered != null) {
                filtered.add(arg);
            }
        }
        String[] resultArgs = filtered == null ? rawArgs : filtered.toArray(new String[0]);
        return new UiFlagResult(resultArgs, flag);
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
        if ("#chat".equals(normalized) || "#ui".equals(normalized)) {
            return true;
        }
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

    public static String findUnknownKeyValueArgument(String[] args, boolean allowMessageFilter, boolean allowPaginationKeys) {
        if (args == null || args.length <= 1) {
            return null;
        }
        KeyContinuation continuation = KeyContinuation.NONE;
        for (int index = 1; index < args.length; index++) {
            String raw = args[index];
            String normalized = normalize(raw);
            if (normalized.isEmpty()) {
                continue;
            }
            if (continuation == KeyContinuation.LIST) {
                if (!startsWithKey(normalized, VALUE_KEYS)) {
                    continuation = normalized.endsWith(",") ? KeyContinuation.LIST : KeyContinuation.NONE;
                    continue;
                }
                continuation = KeyContinuation.NONE;
            }
            else if (continuation == KeyContinuation.USER) {
                if (!isLookupTerminator(normalized)) {
                    continuation = normalized.endsWith(",") ? KeyContinuation.USER : KeyContinuation.NONE;
                    continue;
                }
                continuation = KeyContinuation.NONE;
            }
            else if (continuation == KeyContinuation.SINGLE_RADIUS) {
                continuation = KeyContinuation.NONE;
                if (!startsWithKey(normalized, VALUE_KEYS) && (normalized.indexOf(':') < 0 || normalized.startsWith("#"))) {
                    continue;
                }
            }
            else if (continuation == KeyContinuation.SINGLE_PAGE) {
                continuation = KeyContinuation.NONE;
                if (!startsWithKey(normalized, VALUE_KEYS) && (normalized.indexOf(':') < 0 || isPageRowsPair(normalized))) {
                    continue;
                }
            }
            else if (continuation == KeyContinuation.SINGLE) {
                continuation = KeyContinuation.NONE;
                if (!startsWithKey(normalized, VALUE_KEYS) && normalized.indexOf(':') < 0) {
                    continue;
                }
            }

            if (normalized.indexOf(':') < 0) {
                continue;
            }

            String matchedPrefix = findMatchingPrefix(normalized, USER_KEYS);
            if (matchedPrefix != null) {
                String value = normalized.substring(matchedPrefix.length());
                if (value.isEmpty() || value.endsWith(",")) {
                    continuation = KeyContinuation.USER;
                }
                continue;
            }

            matchedPrefix = findMatchingPrefix(normalized, LIST_KEYS);
            if (matchedPrefix != null) {
                String value = normalized.substring(matchedPrefix.length());
                if (value.isEmpty() || value.endsWith(",")) {
                    continuation = KeyContinuation.LIST;
                }
                continue;
            }

            matchedPrefix = findMatchingPrefix(normalized, SINGLE_KEYS);
            if (matchedPrefix != null) {
                if (normalized.length() == matchedPrefix.length()) {
                    continuation = (matchedPrefix.equals("r:") || matchedPrefix.equals("radius:"))
                            ? KeyContinuation.SINGLE_RADIUS
                            : KeyContinuation.SINGLE;
                }
                continue;
            }

            if (allowMessageFilter && findMatchingPrefix(normalized, FILTER_KEYS) != null) {
                continue;
            }

            if (allowPaginationKeys) {
                matchedPrefix = findMatchingPrefix(normalized, PAGINATION_KEYS);
                if (matchedPrefix != null) {
                    if (normalized.length() == matchedPrefix.length()) {
                        continuation = "page:".equals(matchedPrefix) ? KeyContinuation.SINGLE_PAGE : KeyContinuation.SINGLE;
                    }
                    continue;
                }
            }

            return raw.trim();
        }
        return null;
    }

    private static boolean isPageRowsPair(String normalized) {
        int colon = normalized.indexOf(':');
        if (colon <= 0 || colon >= normalized.length() - 1 || normalized.indexOf(':', colon + 1) >= 0) {
            return false;
        }
        return isAsciiDigits(normalized, 0, colon) && isAsciiDigits(normalized, colon + 1, normalized.length());
    }

    private static boolean isAsciiDigits(String value, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return start < end;
    }

    private static boolean startsWithKey(String normalized, Iterable<String> keys) {
        return findMatchingPrefix(normalized, keys) != null;
    }

    private static String findMatchingPrefix(String normalized, Iterable<String> prefixes) {
        for (String prefix : prefixes) {
            if (normalized.startsWith(prefix)) {
                return prefix;
            }
        }
        return null;
    }

    private enum KeyContinuation {
        NONE,
        LIST,
        USER,
        SINGLE,
        SINGLE_PAGE,
        SINGLE_RADIUS
    }

    static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT).replace("\\", "").replace("'", "");
    }
}
