package net.coreprotect.patch.script;

import java.sql.Statement;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.patch.Patch;
import net.coreprotect.utility.ErrorReporter;

public class __2_23_1 implements PatchScript {

    @Override
    public String version() {
        return "2.23.1";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        try {
            LegacyPatchSchema.ensureColumn(statement, databaseType, ConfigHandler.prefix + "skull", "skin", "TEXT");
            return (databaseType != null && databaseType.isMySQL()) || Patch.continuePatch();
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    protected static boolean patch(Statement statement) {
        return new __2_23_1().apply(statement);
    }

}
