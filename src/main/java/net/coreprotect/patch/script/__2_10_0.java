package net.coreprotect.patch.script;

import java.sql.Statement;
import java.util.List;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.ErrorReporter;

public class __2_10_0 {

    protected static boolean patch(Statement statement) {
        try {
            String table = ConfigHandler.prefix + "user";
            boolean mysql = ConfigHandler.databaseType.isMySQL();
            LegacyPatchSchema.ensureColumn(statement, table, "uuid", mysql ? "varchar(64)" : "TEXT");
            if (mysql) {
                LegacyPatchSchema.ensureMySQLIndex(statement, table, "uuid", List.of("uuid"));
            }
            else {
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS uuid_index ON " + table + "(uuid);");
            }
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

}
