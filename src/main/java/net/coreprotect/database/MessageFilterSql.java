package net.coreprotect.database;

import java.util.Collection;
import java.util.Locale;

public final class MessageFilterSql {

    public static final String SQLITE_LOWER_FUNCTION = "coreprotect_lower";

    private MessageFilterSql() {
    }

    public static boolean hasUnicodeCase(String value) {
        return value != null && value.codePoints().anyMatch(character -> character > 127
                && (Character.toLowerCase(character) != Character.toUpperCase(character) || character == '\u00DF'));
    }

    public static boolean anyHasUnicodeCase(Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return false;
        }
        for (String value : values) {
            if (hasUnicodeCase(value)) {
                return true;
            }
        }
        return false;
    }

    public static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT).replace('\u03C2', '\u03C3');
    }

    public static String sqliteLower(String expression) {
        return SQLITE_LOWER_FUNCTION + "(" + expression + ")";
    }

    public static String sqliteLike(String expression) {
        return sqliteLower(expression) + " LIKE " + sqliteLower("?") + " ESCAPE '~'";
    }

    public static String sqliteNotLike(String expression) {
        return sqliteLower(expression) + " NOT LIKE " + sqliteLower("?") + " ESCAPE '~'";
    }
}
