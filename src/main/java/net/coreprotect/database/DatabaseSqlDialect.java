package net.coreprotect.database;

import java.util.Objects;

public final class DatabaseSqlDialect {

    private DatabaseSqlDialect() {
    }

    public static String rewrite(String sql, DatabaseType type) {
        Objects.requireNonNull(type, "type");
        if (!type.isDuckDB() && !type.isClickHouse()) {
            return sql;
        }
        return quoteIdentifier(sql, "user", type.isDuckDB() ? "\"user\"" : "`user`", type.isClickHouse());
    }

    private static String quoteIdentifier(String sql, String identifier, String replacement, boolean clickHouse) {
        if (sql == null || sql.isEmpty()) {
            return sql;
        }
        StringBuilder rewritten = new StringBuilder(sql.length() + 16);
        char quote = '\0';
        boolean backslashEscapes = false;
        for (int index = 0; index < sql.length();) {
            char character = sql.charAt(index);
            if (quote != '\0') {
                rewritten.append(character);
                index++;
                if (index < sql.length() && ((backslashEscapes && character == '\\') || (character == quote && sql.charAt(index) == quote))) {
                    rewritten.append(sql.charAt(index++));
                }
                else if (character == quote) {
                    quote = '\0';
                }
                continue;
            }
            if (character == '\'' || character == '"' || character == '`') {
                quote = character;
                backslashEscapes = clickHouse || (character == '\'' && index > 0 && isBoundary(sql, index - 2)
                        && (sql.charAt(index - 1) == 'e' || sql.charAt(index - 1) == 'E'));
                rewritten.append(character);
                index++;
                continue;
            }
            if (sql.regionMatches(true, index, identifier, 0, identifier.length())
                    && isBoundary(sql, index - 1) && isBoundary(sql, index + identifier.length())
                    && previousNonWhitespace(sql, index) != ':') {
                rewritten.append(replacement);
                index += identifier.length();
                continue;
            }
            rewritten.append(character);
            index++;
        }
        return rewritten.toString();
    }

    private static boolean isBoundary(String value, int index) {
        return index < 0 || index >= value.length() || (!Character.isLetterOrDigit(value.charAt(index)) && value.charAt(index) != '_');
    }

    private static char previousNonWhitespace(String value, int index) {
        for (int cursor = index - 1; cursor >= 0; cursor--) {
            if (!Character.isWhitespace(value.charAt(cursor))) {
                return value.charAt(cursor);
            }
        }
        return '\0';
    }
}
