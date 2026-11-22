package net.coreprotect.patch.script;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;

final class LegacyPatchTransaction {

    private static final String SAVEPOINT_NAME = "legacy_patch";

    private LegacyPatchTransaction() {
    }

    @FunctionalInterface
    interface Work {
        void run() throws SQLException;
    }

    static void run(Statement statement, Work work) throws SQLException {
        DatabaseType databaseType = ConfigHandler.databaseType;
        if (!databaseType.isClickHouse()) {
            Connection connection = statement.getConnection();
            if (connection != null && !connection.getAutoCommit() && connection.getMetaData() != null) {
                if (databaseType.isDuckDB()) {
                    work.run();
                    return;
                }
                runWithSavepoint(statement, work);
                return;
            }
        }
        Database.beginTransaction(statement, databaseType);
        boolean readyToCommit = false;
        try {
            work.run();
            readyToCommit = true;
        }
        finally {
            if (!readyToCommit) {
                Database.rollbackTransaction(statement, databaseType);
            }
        }
        Database.commitTransaction(statement, databaseType);
    }

    private static void runWithSavepoint(Statement statement, Work work) throws SQLException {
        statement.execute("SAVEPOINT " + SAVEPOINT_NAME);
        try {
            work.run();
            statement.execute("RELEASE SAVEPOINT " + SAVEPOINT_NAME);
        }
        catch (Throwable failure) {
            try {
                statement.execute("ROLLBACK TO SAVEPOINT " + SAVEPOINT_NAME);
            }
            catch (Throwable rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            try {
                statement.execute("RELEASE SAVEPOINT " + SAVEPOINT_NAME);
            }
            catch (Throwable releaseFailure) {
                failure.addSuppressed(releaseFailure);
            }
            if (failure instanceof SQLException) {
                throw (SQLException) failure;
            }
            if (failure instanceof RuntimeException) {
                throw (RuntimeException) failure;
            }
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            throw new SQLException("Legacy patch savepoint failed", failure);
        }
    }
}
