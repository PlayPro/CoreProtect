package net.coreprotect.model.lookup;

import java.util.List;
import java.util.Locale;

import net.coreprotect.command.CommandArguments;
import net.coreprotect.command.parser.TimeParser;

public final class PageRequest {
    public static final PageRequest INVALID = new PageRequest(false, 0, 0);

    public final boolean pageOnly;
    public final int page;
    public final int rows;

    private PageRequest(boolean pageOnly, int page, int rows) {
        this.pageOnly = pageOnly;
        this.page = page;
        this.rows = rows;
    }

    public static PageRequest fromArgs(List<String> args) {
        if (args == null || args.isEmpty()) {
            return INVALID;
        }

        List<String> merged = CommandArguments.mergeSeparatedValues(args);
        if (merged.isEmpty()) {
            return INVALID;
        }

        int page = 0;
        int rows = 0;
        int index = 0;
        for (String raw : merged) {
            String trimmed = raw == null ? "" : raw.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.isEmpty()) {
                index++;
                continue;
            }
            if (isPageKey(lower)) {
                String value = trimmed.substring("page:".length()).trim();
                if (value.contains(":")) {
                    String[] parts = value.split(":", -1);
                    if (parts.length != 2) {
                        return INVALID;
                    }
                    int parsedPage = TimeParser.parseRows(parts[0]);
                    int parsedRows = TimeParser.parseRows(parts[1]);
                    if (page > 0 || rows > 0 || parsedPage <= 0 || parsedRows <= 0) {
                        return INVALID;
                    }
                    page = parsedPage;
                    rows = parsedRows;
                }
                else {
                    int requested = TimeParser.parseRows(value);
                    if (page > 0 || requested <= 0) {
                        return INVALID;
                    }
                    page = requested;
                }
                index++;
                continue;
            }
            if (isRowsKey(lower)) {
                int requested = TimeParser.parseRows(stripKey(trimmed, "rows:", "row:", "limit:"));
                if (rows > 0 || requested <= 0) {
                    return INVALID;
                }
                rows = requested;
                index++;
                continue;
            }
            if (index == 0 && lower.contains(":")) {
                String[] parts = trimmed.split(":", -1);
                if (parts.length == 2) {
                    int parsedPage = TimeParser.parseRows(parts[0]);
                    int parsedRows = TimeParser.parseRows(parts[1]);
                    if (parsedPage > 0 && parsedRows > 0) {
                        page = parsedPage;
                        rows = parsedRows;
                        index++;
                        continue;
                    }
                }
            }
            if (index == 0) {
                int parsedPage = TimeParser.parseRows(trimmed);
                if (parsedPage > 0) {
                    page = parsedPage;
                    index++;
                    continue;
                }
            }
            return INVALID;
        }

        return page > 0 || rows > 0 ? new PageRequest(true, page, rows) : INVALID;
    }

    public static PageRequest extractFilteredPage(List<String> args) {
        if (args == null || args.isEmpty()) {
            return new PageRequest(false, 1, 0);
        }

        List<String> merged = CommandArguments.mergeSeparatedValues(args);
        int page = 0;
        int rows = 0;
        for (String raw : merged) {
            String trimmed = raw == null ? "" : raw.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (isPageKey(lower)) {
                String value = trimmed.substring("page:".length()).trim();
                if (value.contains(":")) {
                    String[] parts = value.split(":", -1);
                    if (parts.length != 2) {
                        return null;
                    }
                    int parsedPage = TimeParser.parseRows(parts[0]);
                    int parsedRows = TimeParser.parseRows(parts[1]);
                    if (page > 0 || rows > 0 || parsedPage <= 0 || parsedRows <= 0) {
                        return null;
                    }
                    page = parsedPage;
                    rows = parsedRows;
                }
                else {
                    int requested = TimeParser.parseRows(value);
                    if (page > 0 || requested <= 0) {
                        return null;
                    }
                    page = requested;
                }
                continue;
            }
            if (isRowsKey(lower)) {
                int requested = TimeParser.parseRows(stripKey(trimmed, "rows:", "row:", "limit:"));
                if (rows > 0 || requested <= 0) {
                    return null;
                }
                rows = requested;
            }
        }

        return new PageRequest(false, page > 0 ? page : 1, rows);
    }

    private static boolean isPageKey(String lower) {
        return lower.equals("page:") || lower.startsWith("page:");
    }

    private static boolean isRowsKey(String lower) {
        return lower.equals("rows:") || lower.startsWith("rows:")
                || lower.equals("row:") || lower.startsWith("row:")
                || lower.equals("limit:") || lower.startsWith("limit:");
    }

    private static String stripKey(String raw, String... keys) {
        String value = raw == null ? "" : raw.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        for (String key : keys) {
            if (lower.startsWith(key)) {
                return value.substring(key.length()).trim();
            }
        }
        return value;
    }
}
