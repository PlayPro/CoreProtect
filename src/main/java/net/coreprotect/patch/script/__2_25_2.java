package net.coreprotect.patch.script;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBSpatialIndex;
import net.coreprotect.utility.ErrorReporter;

public class __2_25_2 implements PatchScript {

    @Override
    public String version() {
        return "2.25.2";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        if (databaseType != null && databaseType.isDuckDB()) {
            return patchDuckDB(statement);
        }
        return true;
    }

    protected static boolean patchClickHouse(Statement statement) {
        return true;
    }

    protected static boolean patch(Statement statement) {
        return true;
    }

    protected static boolean patchDuckDB(Statement statement) {
        Connection connection = null;
        boolean wasAutoCommit = false;
        boolean restoreAutoCommit = false;
        boolean transactionStarted = false;
        try {
            connection = statement.getConnection();
            String prefix = ConfigHandler.prefix;
            String table = prefix + "entity_spawn";
            if (hasUniqueConstraint(connection, table)) {
                long highWater = sequenceHighWater(connection, statement, table);
                long nextRowId = Math.max(1L, Math.addExact(highWater, 1L));
                String sequence = table + "_rowid_seq";
                Long standardCurrent = sequenceCurrentValue(connection, sequence);
                String stagingTable = table + "_new";
                wasAutoCommit = connection.getAutoCommit();
                if (wasAutoCommit) {
                    connection.setAutoCommit(false);
                    restoreAutoCommit = true;
                    transactionStarted = true;
                }

                statement.executeUpdate("DROP TABLE IF EXISTS " + stagingTable);
                if (standardCurrent == null) {
                    statement.executeUpdate("CREATE SEQUENCE IF NOT EXISTS " + sequence + " START " + nextRowId);
                    statement.executeUpdate("CREATE TABLE " + stagingTable + " (rowid INTEGER NOT NULL DEFAULT nextval('" + sequence + "'), time INTEGER, block_rowid BIGINT, kill_rowid INTEGER, uuid VARCHAR, wid INTEGER, current_wid INTEGER, origin_x DOUBLE, origin_y DOUBLE, origin_z DOUBLE, x DOUBLE, y DOUBLE, z DOUBLE, yaw FLOAT, pitch FLOAT, data BLOB, removed TINYINT)");
                    statement.executeUpdate("INSERT INTO " + stagingTable + " SELECT rowid,time,block_rowid,kill_rowid,uuid,wid,current_wid,origin_x,origin_y,origin_z,x,y,z,yaw,pitch,data,removed FROM " + table);
                    statement.executeUpdate("DROP TABLE " + table);
                    statement.executeUpdate("ALTER TABLE " + stagingTable + " RENAME TO " + table);
                }
                else if (standardCurrent >= highWater) {
                    statement.executeUpdate("CREATE TABLE " + stagingTable + " (rowid INTEGER NOT NULL DEFAULT nextval('" + sequence + "'), time INTEGER, block_rowid BIGINT, kill_rowid INTEGER, uuid VARCHAR, wid INTEGER, current_wid INTEGER, origin_x DOUBLE, origin_y DOUBLE, origin_z DOUBLE, x DOUBLE, y DOUBLE, z DOUBLE, yaw FLOAT, pitch FLOAT, data BLOB, removed TINYINT)");
                    statement.executeUpdate("INSERT INTO " + stagingTable + " SELECT rowid,time,block_rowid,kill_rowid,uuid,wid,current_wid,origin_x,origin_y,origin_z,x,y,z,yaw,pitch,data,removed FROM " + table);
                    statement.executeUpdate("DROP TABLE " + table);
                    statement.executeUpdate("ALTER TABLE " + stagingTable + " RENAME TO " + table);
                }
                else {
                    statement.executeUpdate("CREATE TABLE " + stagingTable + " (rowid INTEGER NOT NULL, time INTEGER, block_rowid BIGINT, kill_rowid INTEGER, uuid VARCHAR, wid INTEGER, current_wid INTEGER, origin_x DOUBLE, origin_y DOUBLE, origin_z DOUBLE, x DOUBLE, y DOUBLE, z DOUBLE, yaw FLOAT, pitch FLOAT, data BLOB, removed TINYINT)");
                    statement.executeUpdate("INSERT INTO " + stagingTable + " SELECT rowid,time,block_rowid,kill_rowid,uuid,wid,current_wid,origin_x,origin_y,origin_z,x,y,z,yaw,pitch,data,removed FROM " + table);
                    statement.executeUpdate("DROP TABLE " + table);
                    statement.executeUpdate("DROP SEQUENCE IF EXISTS " + sequence);
                    statement.executeUpdate("CREATE SEQUENCE " + sequence + " START " + nextRowId);
                    statement.executeUpdate("ALTER TABLE " + stagingTable + " ALTER rowid SET DEFAULT nextval('" + sequence + "')");
                    statement.executeUpdate("ALTER TABLE " + stagingTable + " RENAME TO " + table);
                }

                if (wasAutoCommit) {
                    connection.commit();
                    transactionStarted = false;
                    connection.setAutoCommit(true);
                    restoreAutoCommit = false;
                }
            }

            DuckDBSpatialIndex.repairEmptyGaps(connection, prefix);
            return true;
        }
        catch (Exception e) {
            if (transactionStarted) {
                rollback(connection);
            }
            ErrorReporter.report(e);
            return false;
        }
        finally {
            if (restoreAutoCommit) {
                restoreAutoCommit(connection, true);
            }
        }
    }

    private static boolean hasUniqueConstraint(Connection connection, String table) throws SQLException {
        String query = "SELECT 1 FROM duckdb_constraints() WHERE database_name = current_database() AND schema_name = current_schema() AND lower(table_name) = lower(?) AND constraint_type = 'UNIQUE' LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            statement.setString(1, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private static long sequenceHighWater(Connection connection, Statement statement, String table) throws SQLException {
        long maxRowId = 0L;
        try (ResultSet resultSet = statement.executeQuery("SELECT COALESCE(MAX(rowid), 0) FROM " + table)) {
            if (resultSet.next()) {
                maxRowId = Math.max(0L, resultSet.getLong(1));
            }
        }
        long maxSeqValue = 0L;
        String query = "SELECT MAX(CASE WHEN last_value IS NULL THEN start_value - increment_by ELSE last_value END) "
                + "FROM duckdb_sequences() WHERE database_name = current_database() AND schema_name = current_schema() "
                + "AND (lower(sequence_name) = lower(?) OR lower(sequence_name) = lower(?))";
        try (PreparedStatement preparedStatement = connection.prepareStatement(query)) {
            preparedStatement.setString(1, table + "_rowid_seq");
            preparedStatement.setString(2, table + "_migrated_rowid_seq");
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                if (resultSet.next()) {
                    long value = resultSet.getLong(1);
                    if (!resultSet.wasNull()) {
                        maxSeqValue = Math.max(0L, value);
                    }
                }
            }
        }
        return Math.max(0L, Math.max(maxRowId, maxSeqValue));
    }

    private static Long sequenceCurrentValue(Connection connection, String sequenceName) throws SQLException {
        String query = "SELECT CASE WHEN last_value IS NULL THEN start_value - increment_by ELSE last_value END "
                + "FROM duckdb_sequences() WHERE database_name = current_database() AND schema_name = current_schema() "
                + "AND lower(sequence_name) = lower(?) LIMIT 1";
        try (PreparedStatement preparedStatement = connection.prepareStatement(query)) {
            preparedStatement.setString(1, sequenceName);
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                if (resultSet.next()) {
                    return resultSet.getLong(1);
                }
                return null;
            }
        }
    }

    private static void rollback(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.rollback();
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static void restoreAutoCommit(Connection connection, boolean autoCommit) {
        if (connection == null) {
            return;
        }
        try {
            connection.setAutoCommit(autoCommit);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }
}
