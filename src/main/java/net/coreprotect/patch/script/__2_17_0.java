package net.coreprotect.patch.script;

import java.sql.Statement;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.ErrorReporter;

public class __2_17_0 {

    protected static boolean patch(Statement statement) {
        try {
            LegacyPatchSchema.ensureColumn(statement, ConfigHandler.prefix + "sign", "color", ConfigHandler.databaseType.isMySQL() ? "INT" : "INTEGER");
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

}
