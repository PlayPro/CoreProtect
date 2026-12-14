package net.coreprotect.patch.script;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;

final class LegacyPatchSchema {

    private LegacyPatchSchema() {
    }

    static Map<String, String> columns(Statement statement, String table) throws SQLException {
        return columns(statement, ConfigHandler.databaseType, table);
    }

    static Map<String, String> columns(Statement statement, DatabaseType databaseType, String table) throws SQLException {
        boolean mysql = databaseType != null && databaseType.isMySQL();
        String query = mysql ? "SHOW COLUMNS FROM " + table : "PRAGMA table_info('" + table + "')";
        Map<String, String> columns = new LinkedHashMap<>();
        try (ResultSet rows = statement.executeQuery(query)) {
            while (rows.next()) {
                columns.put(rows.getString(mysql ? "Field" : "name").toLowerCase(Locale.ROOT), rows.getString(mysql ? "Type" : "type"));
            }
        }
        if (columns.isEmpty()) {
            throw new SQLException("Unable to inspect legacy table " + table);
        }
        return columns;
    }

    static void ensureColumn(Statement statement, String table, String column, String definition) throws SQLException {
        ensureColumn(statement, ConfigHandler.databaseType, table, column, definition);
    }

    static void ensureColumn(Statement statement, DatabaseType databaseType, String table, String column, String definition) throws SQLException {
        if (!columns(statement, databaseType, table).containsKey(column.toLowerCase(Locale.ROOT))) {
            statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    static List<String> mysqlIndexColumns(Statement statement, String table, String name) throws SQLException {
        Map<Integer, String> positions = new TreeMap<>();
        try (ResultSet rows = statement.executeQuery("SHOW INDEX FROM " + table + " WHERE Key_name='" + name + "'")) {
            while (rows.next()) {
                positions.put(rows.getInt("Seq_in_index"), rows.getString("Column_name").toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(positions.values());
    }

    static void ensureMySQLIndex(Statement statement, String table, String name, List<String> columns) throws SQLException {
        List<String> existing = mysqlIndexColumns(statement, table, name);
        if (!existing.equals(lowercaseColumns(columns))) {
            String drop = existing.isEmpty() ? "" : "DROP INDEX " + name + ", ";
            statement.executeUpdate("ALTER TABLE " + table + " " + drop + "ADD INDEX " + name + " (" + String.join(",", columns) + ")");
        }
    }

    static void ensureSQLiteIndex(Statement statement, String table, String name, List<String> columns) throws SQLException {
        ensureSQLiteIndex(statement, ConfigHandler.databaseType, table, name, columns);
    }

    static void ensureSQLiteIndex(Statement statement, DatabaseType databaseType, String table, String name, List<String> columns) throws SQLException {
        Map<Integer, String> positions = new TreeMap<>();
        try (ResultSet rows = statement.executeQuery("PRAGMA index_info('" + name + "')")) {
            while (rows.next()) {
                String columnName = rows.getString("name");
                positions.put(rows.getInt("seqno"), columnName != null ? columnName.toLowerCase(Locale.ROOT) : "");
            }
        }
        if (!List.copyOf(positions.values()).equals(lowercaseColumns(columns))) {
            LegacyPatchTransaction.run(statement, databaseType, () -> {
                statement.executeUpdate("DROP INDEX IF EXISTS " + name);
                statement.executeUpdate("CREATE INDEX " + name + " ON " + table + " (" + String.join(",", columns) + ")");
            });
        }
    }

    private static List<String> lowercaseColumns(List<String> columns) {
        List<String> normalized = new ArrayList<>(columns.size());
        for (String column : columns) {
            normalized.add(column.toLowerCase(Locale.ROOT));
        }
        return List.copyOf(normalized);
    }
}
