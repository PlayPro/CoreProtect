package net.coreprotect.patch.script;

import java.sql.Statement;

import net.coreprotect.config.ConfigFile;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.patch.Patch;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;

public class __2_21_0 implements PatchScript {

    @Override
    public String version() {
        return "2.21.0";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        try {
            String table = ConfigHandler.prefix + "item";
            boolean mysql = databaseType != null && databaseType.isMySQL();
            if (LegacyPatchSchema.columns(statement, databaseType, table).containsKey("rolled_back")) {
                Chat.console(Phrase.build(Phrase.PATCH_SKIP_UPDATE, table, Selector.FIRST, Selector.FIRST));
            }
            else {
                statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN rolled_back " + (mysql ? "TINYINT DEFAULT 0;" : "INTEGER DEFAULT 0;"));
            }

            if (!Patch.continuePatch()) {
                return false;
            }

            ConfigFile.modifyLine("language.yml", "LOOKUP_VIEW_PAGE: \"To view a page, type \\\"{0}\\\".\"", null);
            ConfigFile.modifyLine("language.yml", "PREVIEW_CONTAINER: \"You can't preview container transactions.\"", null);
            ConfigFile.sortFile("language.yml");
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    protected static boolean patch(Statement statement) {
        return new __2_21_0().apply(statement);
    }

}
