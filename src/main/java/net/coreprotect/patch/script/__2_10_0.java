package net.coreprotect.patch.script;

import java.sql.Statement;
import java.util.List;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.utility.ErrorReporter;

public class __2_10_0 implements PatchScript {

    @Override
    public String version() {
        return "2.10.0";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        try {
            String table = ConfigHandler.prefix + "user";
            boolean mysql = databaseType != null && databaseType.isMySQL();
            LegacyPatchSchema.ensureColumn(statement, databaseType, table, "uuid", mysql ? "varchar(64)" : "TEXT");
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

    protected static boolean patch(Statement statement) {
        return new __2_10_0().apply(statement);
    }

}
