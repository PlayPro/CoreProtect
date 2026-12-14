package net.coreprotect.patch.script;

import java.sql.Statement;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.utility.ErrorReporter;

public class __2_23_0 implements PatchScript {

    @Override
    public String version() {
        return "2.23.0";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        try {
            if (databaseType != null && databaseType.isMySQL()) {
                statement.executeUpdate("ALTER TABLE " + ConfigHandler.prefix + "skull MODIFY owner VARCHAR(255)");
            }
            return new __2_23_1().apply(statement, databaseType);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    protected static boolean patch(Statement statement) {
        return new __2_23_0().apply(statement);
    }

}
