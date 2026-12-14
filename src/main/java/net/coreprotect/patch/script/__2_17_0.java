package net.coreprotect.patch.script;

import java.sql.Statement;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.utility.ErrorReporter;

public class __2_17_0 implements PatchScript {

    @Override
    public String version() {
        return "2.17.0";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        try {
            boolean mysql = databaseType != null && databaseType.isMySQL();
            LegacyPatchSchema.ensureColumn(statement, databaseType, ConfigHandler.prefix + "sign", "color", mysql ? "INT" : "INTEGER");
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    protected static boolean patch(Statement statement) {
        return new __2_17_0().apply(statement);
    }

}
