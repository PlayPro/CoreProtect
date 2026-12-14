package net.coreprotect.patch.script;

import java.sql.Statement;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;

public interface PatchScript {

    String version();

    default String minimumPluginVersion() {
        return version();
    }

    boolean apply(Statement statement, DatabaseType databaseType);

    default boolean apply(Statement statement) {
        return apply(statement, ConfigHandler.databaseType);
    }
}
