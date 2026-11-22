package net.coreprotect.patch.script;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.patch.Patch;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;

public class __2_24_1 implements PatchScript {

    @Override
    public String version() {
        return "2.24.1";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        if (databaseType != null && databaseType.isClickHouse()) {
            return patchClickHouse(statement);
        }
        if (databaseType != null && databaseType.isDuckDB()) {
            return patchDuckDB(statement);
        }
        if (databaseType == null || !databaseType.isMySQL()) {
            return true;
        }

        try {
            Integer[] last_version = Patch.getDatabaseVersion(statement.getConnection(), true);
            if (last_version[0] == 2 && last_version[1] == 24 && last_version[2] == 0) {
                if (!updateItemMetadataColumns(statement) || !updateSkullSkinColumn(statement)) {
                    return false;
                }
            }
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    protected static boolean patchClickHouse(Statement statement) {
        return true;
    }

    protected static boolean patchDuckDB(Statement statement) {
        return true;
    }

    protected static boolean patch(Statement statement) {
        DatabaseType databaseType = ConfigHandler.databaseType;
        if (Config.getGlobal().MYSQL && (databaseType == null || databaseType.isSQLite())) {
            databaseType = DatabaseType.MYSQL;
        }
        return new __2_24_1().apply(statement, databaseType);
    }

    private static boolean updateItemMetadataColumns(Statement statement) {
        return modifyColumn(statement, ConfigHandler.prefix + "container", "metadata", "mediumblob", "ALTER TABLE " + ConfigHandler.prefix + "container MODIFY metadata MEDIUMBLOB") &&
                modifyColumn(statement, ConfigHandler.prefix + "item", "data", "mediumblob", "ALTER TABLE " + ConfigHandler.prefix + "item MODIFY data MEDIUMBLOB");
    }

    private static boolean updateSkullSkinColumn(Statement statement) {
        return modifyColumn(statement, ConfigHandler.prefix + "skull", "skin", "text", "ALTER TABLE " + ConfigHandler.prefix + "skull MODIFY skin TEXT");
    }

    private static boolean modifyColumn(Statement statement, String table, String column, String dataType, String query) {
        if (hasColumnType(statement, table, column, dataType)) {
            return true;
        }

        return updateTable(statement, table, query);
    }

    private static boolean updateTable(Statement statement, String table, String query) {
        try {
            Chat.console(Phrase.build(Phrase.PATCH_TABLE_STARTED, table));
            statement.executeUpdate(query);
            Chat.console(Phrase.build(Phrase.PATCH_TABLE_COMPLETED, table));
            return true;
        }
        catch (Exception e) {
            Chat.console(Phrase.build(Phrase.PATCH_SKIP_UPDATE, table, Selector.FIRST, Selector.FIRST));
            ErrorReporter.report(e);
        }

        return false;
    }

    private static boolean hasColumnType(Statement statement, String table, String column, String dataType) {
        try (PreparedStatement preparedStatement = statement.getConnection().prepareStatement("SELECT DATA_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ? LIMIT 1")) {
            preparedStatement.setString(1, table);
            preparedStatement.setString(2, column);

            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                return resultSet.next() && dataType.equalsIgnoreCase(resultSet.getString("DATA_TYPE"));
            }
        }
        catch (Exception e) {
            return false;
        }
    }

}
