package net.coreprotect.patch.script;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.patch.Patch;
import net.coreprotect.utility.ErrorReporter;

public class __2_25_0 {

    private static final int MYSQL_DUPLICATE_KEY_NAME = 1061;

    protected static boolean patchClickHouse(Statement statement) {
        return true;
    }

    protected static boolean patchDuckDB(Statement statement) {
        return true;
    }

    protected static boolean patch(Statement statement) {
        if (Config.getGlobal().MYSQL) {
            if (!createEntityInteractionTable(statement)
                    || !createMySQLPrefixIndex(statement, ConfigHandler.prefix + "chat", "message_prefix_index", "message(16)")
                    || !createMySQLPrefixIndex(statement, ConfigHandler.prefix + "command", "message_prefix_index", "message(16)")) {
                return false;
            }
            for (int line = 1; line <= 8; line++) {
                if (!createMySQLPrefixIndex(statement, ConfigHandler.prefix + "sign", "line_" + line + "_prefix_index", "line_" + line + "(16)")) {
                    return false;
                }
            }
            return widenMySQLEntityData(statement, ConfigHandler.prefix + "entity") && upgradeLegacySchema(statement);
        }

        Connection connection = null;
        boolean autoCommit = true;
        try {
            connection = statement.getConnection();
            autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            if (!createEntityInteractionTable(statement)) {
                connection.rollback();
                return false;
            }
            String[] indexQueries = new String[10];
            indexQueries[0] = "CREATE INDEX IF NOT EXISTS chat_message_prefix_index ON " + ConfigHandler.prefix + "chat(substr(message,1,16) COLLATE NOCASE)";
            indexQueries[1] = "CREATE INDEX IF NOT EXISTS command_message_prefix_index ON " + ConfigHandler.prefix + "command(substr(message,1,16) COLLATE NOCASE)";
            for (int line = 1; line <= 8; line++) {
                indexQueries[line + 1] = "CREATE INDEX IF NOT EXISTS sign_line_" + line + "_prefix_index ON " + ConfigHandler.prefix + "sign(substr(line_" + line + ",1,16) COLLATE NOCASE)";
            }
            for (String query : indexQueries) {
                statement.executeUpdate(query);
                if (!Patch.continuePatch()) {
                    connection.rollback();
                    return false;
                }
            }
            if (!upgradeLegacySchema(statement)) {
                connection.rollback();
                return false;
            }
            connection.commit();
            return true;
        }
        catch (Exception e) {
            rollback(connection);
            ErrorReporter.report(e);
            return false;
        }
        finally {
            restoreAutoCommit(connection, autoCommit);
        }
    }

    private static boolean createEntityInteractionTable(Statement statement) {
        String table = ConfigHandler.prefix + "entity_interaction";
        try {
            if (Config.getGlobal().MYSQL) {
                String indexes = ", INDEX(wid,x,z,time), INDEX(entity_spawn_rowid,time), INDEX(user,time), INDEX(type,time), INDEX(action,time)";
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + table + "(rowid int NOT NULL AUTO_INCREMENT,PRIMARY KEY(rowid), time int, user int, entity_spawn_rowid int NOT NULL, wid int, x int, y int, z int, type int, action tinyint, metadata mediumblob, rolled_back tinyint" + indexes + ") ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4");
            }
            else {
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + table + " (time INTEGER, user INTEGER, entity_spawn_rowid INTEGER NOT NULL, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, action INTEGER, metadata BLOB, rolled_back INTEGER)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS entity_interaction_index ON " + table + "(wid,x,z,time)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS entity_interaction_spawn_index ON " + table + "(entity_spawn_rowid,time)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS entity_interaction_user_index ON " + table + "(user,time)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS entity_interaction_type_index ON " + table + "(type,time)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS entity_interaction_action_index ON " + table + "(action,time)");
            }
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean createMySQLPrefixIndex(Statement statement, String table, String index, String column) {
        try {
            statement.executeUpdate("CREATE INDEX " + index + " ON " + table + "(" + column + ")");
            return true;
        }
        catch (SQLException e) {
            if (e.getErrorCode() == MYSQL_DUPLICATE_KEY_NAME) {
                return true;
            }

            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean widenMySQLEntityData(Statement statement, String table) {
        try {
            MySqlColumnPatch.widenBlob(statement, table, "data");
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    static void addSignRollbackColumn(Statement statement, DatabaseType databaseType) throws SQLException {
        String table = ConfigHandler.prefix + "sign";
        String query = databaseType.isMySQL() ? "SHOW COLUMNS FROM " + table : "PRAGMA table_info('" + table + "')";
        String columnName = databaseType.isMySQL() ? "Field" : "name";
        try (ResultSet columns = statement.executeQuery(query)) {
            while (columns.next()) {
                if ("rolled_back".equalsIgnoreCase(columns.getString(columnName))) {
                    return;
                }
            }
        }
        catch (Exception ignored) {
        }
        String type = databaseType.isSQLite() ? "INTEGER" : "TINYINT";
        try {
            statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN rolled_back " + type + " DEFAULT 0");
        }
        catch (SQLException e) {
            if (!databaseType.isMySQL() || e.getErrorCode() != 1060) {
                throw e;
            }
        }
    }

    private static void widenMySQLArt(Statement statement) throws SQLException {
        String table = ConfigHandler.prefix + "art_map";
        String type = MySqlColumnPatch.type(statement, table, "art");
        if (type.equals("text") || type.equals("mediumtext") || type.equals("longtext")) {
            return;
        }
        if (!type.startsWith("varchar(") && !type.startsWith("char(") && !type.equals("tinytext")) {
            throw new SQLException("Unsupported MySQL " + table + ".art type: " + type);
        }
        MySqlColumnPatch.widen(statement, table, "art", type, "TEXT");
    }

    private static void widenMySQLSignText(Statement statement) throws SQLException {
        String table = ConfigHandler.prefix + "sign";
        Map<String, String> types = new LinkedHashMap<>();
        try (ResultSet columns = statement.executeQuery("SHOW COLUMNS FROM " + table + " WHERE Field LIKE 'line_%'")) {
            while (columns.next()) {
                String field = columns.getString("Field");
                if (field != null) {
                    types.put(field.toLowerCase(Locale.ROOT), columns.getString("Type"));
                }
            }
        }
        Map<String, String> changes = new LinkedHashMap<>();
        for (int line = 1; line <= 8; line++) {
            String column = "line_" + line;
            String existingType = types.get(column);
            if (existingType == null) {
                throw new SQLException("Missing MySQL column " + table + "." + column);
            }
            String type = existingType.strip().toLowerCase(Locale.ROOT);
            if (type.equals("text") || type.equals("mediumtext") || type.equals("longtext")) {
                continue;
            }
            if (!type.startsWith("varchar(") && !type.startsWith("char(") && !type.equals("tinytext")) {
                throw new SQLException("Unsupported MySQL " + table + "." + column + " type: " + existingType);
            }
            changes.put(column, type);
        }
        MySqlColumnPatch.widen(statement, table, changes, "TEXT");
    }

    // Keep CE 25.0 upgrades and the later 25.1 patch on the same schema migration path.
    static boolean upgradeLegacySchema(Statement statement) {
        try {
            if (Config.getGlobal().MYSQL) {
                widenMySQLSignText(statement);
                MySqlColumnPatch.widenBlob(statement, ConfigHandler.prefix + "block", "meta");
                widenMySQLArt(statement);
            }
            addSignRollbackColumn(statement, Config.getGlobal().MYSQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static void rollback(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.rollback();
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static void restoreAutoCommit(Connection connection, boolean autoCommit) {
        if (connection == null) {
            return;
        }
        try {
            connection.setAutoCommit(autoCommit);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }
}
