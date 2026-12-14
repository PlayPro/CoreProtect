package net.coreprotect.database;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import org.duckdb.DuckDBConnection;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.process.Process;

final class DuckDBDatabase {

    private static DuckDBConnection rootConnection;

    private DuckDBDatabase() {
        throw new IllegalStateException("Database class");
    }

    static synchronized void open() throws Exception {
        if (rootConnection != null && !rootConnection.isClosed()) {
            return;
        }

        Class.forName("org.duckdb.DuckDBDriver");
        if (ConfigHandler.duckdb == null || ConfigHandler.duckdb.trim().isEmpty()) {
            throw new IllegalArgumentException("Database path cannot be null or empty");
        }
        Path candidate = Paths.get(ConfigHandler.duckdb);
        final Path databasePath = (candidate.isAbsolute() || ConfigHandler.path == null || ConfigHandler.path.trim().isEmpty())
                ? candidate.toAbsolutePath().normalize()
                : Paths.get(ConfigHandler.path).resolve(candidate).toAbsolutePath().normalize();
        Path parent = databasePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Properties properties = new Properties();
        properties.setProperty("default_block_size", Integer.toString(Database.DUCKDB_BLOCK_SIZE));
        properties.setProperty("memory_limit", ConfigHandler.duckdbMemoryLimit);
        properties.setProperty("threads", Integer.toString(ConfigHandler.duckdbThreads));
        properties.setProperty("temp_directory", databasePath.toString() + ".tmp");
        properties.setProperty("max_temp_directory_size", ConfigHandler.duckdbMaxTempDirectorySize);
        properties.setProperty("enable_external_access", "false");
        properties.setProperty("allow_unsigned_extensions", "false");
        properties.setProperty("allow_community_extensions", "false");
        properties.setProperty("autoload_known_extensions", "false");
        properties.setProperty("autoinstall_known_extensions", "false");
        DuckDBConnection connection = DuckDBNativeSupport.openDatabase(() -> (DuckDBConnection) java.sql.DriverManager.getConnection("jdbc:duckdb:" + databasePath.toString(), properties));
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET wal_autocheckpoint = '" + Database.DUCKDB_WAL_AUTOCHECKPOINT + "'");
        }
        catch (Exception exception) {
            try {
                connection.close();
            }
            catch (Exception closeException) {
                exception.addSuppressed(closeException);
            }
            throw exception;
        }
        rootConnection = connection;
    }

    static synchronized Connection getConnection() throws Exception {
        open();
        return rootConnection.duplicate();
    }

    static synchronized boolean isOpen() {
        try {
            return rootConnection != null && !rootConnection.isClosed();
        }
        catch (SQLException e) {
            return false;
        }
    }

    static synchronized void close() throws Exception {
        DuckDBConnection connection = rootConnection;
        rootConnection = null;
        try {
            if (connection != null) {
                connection.close();
            }
        }
        finally {
            DuckDBSpatialIndex.reset();
        }
    }

    static void createTables(String prefix, Connection forceConnection, boolean purge) throws Exception {
        Connection connection = forceConnection != null ? forceConnection : getConnection();
        try {
            try (Statement statement = connection.createStatement()) {
                for (String table : Database.DATABASE_TABLES) {
                    if (!table.equals("database_lock")) {
                        statement.executeUpdate("CREATE SEQUENCE IF NOT EXISTS " + sequence(prefix, table) + " START 1");
                    }
                }

                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "art_map (" + rowId(prefix, "art_map") + ", id INTEGER, art VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "block (" + rowId(prefix, "block") + ", time INTEGER, \"user\" INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data INTEGER, meta BLOB, blockdata BLOB, action TINYINT, rolled_back TINYINT)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "chat (" + rowId(prefix, "chat") + ", time INTEGER, \"user\" INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, message VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "command (" + rowId(prefix, "command") + ", time INTEGER, \"user\" INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, message VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "container (" + rowId(prefix, "container") + ", time INTEGER, \"user\" INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data INTEGER, amount INTEGER, metadata BLOB, action TINYINT, rolled_back TINYINT)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_container (" + rowId(prefix, "entity_container") + ", time INTEGER, \"user\" INTEGER, entity_spawn_rowid INTEGER NOT NULL, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data INTEGER, amount INTEGER, metadata BLOB, action TINYINT, rolled_back TINYINT)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_interaction (" + rowId(prefix, "entity_interaction") + ", time INTEGER, \"user\" INTEGER, entity_spawn_rowid INTEGER NOT NULL, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, action TINYINT, metadata BLOB, rolled_back TINYINT)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "item (" + rowId(prefix, "item") + ", time INTEGER, \"user\" INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, type INTEGER, data BLOB, amount INTEGER, action TINYINT, rolled_back TINYINT)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "database_lock (rowid INTEGER PRIMARY KEY, status TINYINT, time INTEGER)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity (" + rowId(prefix, "entity") + ", time INTEGER, data BLOB)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_spawn (" + rowId(prefix, "entity_spawn") + ", time INTEGER, block_rowid BIGINT, kill_rowid INTEGER, uuid VARCHAR, wid INTEGER, current_wid INTEGER, origin_x DOUBLE, origin_y DOUBLE, origin_z DOUBLE, x DOUBLE, y DOUBLE, z DOUBLE, yaw FLOAT, pitch FLOAT, data BLOB, removed TINYINT)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "entity_map (" + rowId(prefix, "entity_map") + ", id INTEGER, entity VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "material_map (" + rowId(prefix, "material_map") + ", id INTEGER, material VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "blockdata_map (" + rowId(prefix, "blockdata_map") + ", id INTEGER, data_hash VARCHAR, data VARCHAR)");
                ensureBlockDataHashSchema(statement, prefix);
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "session (" + rowId(prefix, "session") + ", time INTEGER, \"user\" INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, action TINYINT)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "sign (" + rowId(prefix, "sign") + ", time INTEGER, \"user\" INTEGER, wid INTEGER, x INTEGER, y INTEGER, z INTEGER, action TINYINT, color INTEGER, color_secondary INTEGER, data TINYINT, waxed TINYINT, face TINYINT, line_1 VARCHAR, line_2 VARCHAR, line_3 VARCHAR, line_4 VARCHAR, line_5 VARCHAR, line_6 VARCHAR, line_7 VARCHAR, line_8 VARCHAR, rolled_back TINYINT DEFAULT 0)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "skull (" + rowId(prefix, "skull") + ", time INTEGER, owner VARCHAR, skin VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "user (" + rowId(prefix, "user") + ", time INTEGER, \"user\" VARCHAR, uuid VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "username_log (" + rowId(prefix, "username_log") + ", time INTEGER, uuid VARCHAR, \"user\" VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "version (" + rowId(prefix, "version") + ", time INTEGER, version VARCHAR)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + prefix + "world (" + rowId(prefix, "world") + ", id INTEGER, world VARCHAR)");
                DuckDBSpatialIndex.createTable(prefix, statement);
                validateEntityDataColumns(connection, prefix);

                if (!purge && forceConnection == null) {
                    initialize(prefix, statement);
                }
            }
        }
        finally {
            if (forceConnection == null) {
                connection.close();
            }
        }
    }

    static void ensureBlockDataHashSchema(Statement statement, String prefix) throws SQLException {
        statement.executeUpdate("ALTER TABLE " + prefix + "blockdata_map ADD COLUMN IF NOT EXISTS data_hash VARCHAR");
        statement.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS " + prefix + "blockdata_map_hash_index ON " + prefix + "blockdata_map (data_hash)");
    }

    private static void validateEntityDataColumns(Connection connection, String prefix) throws SQLException {
        String entityTable = prefix + "entity";
        String entitySpawnTable = prefix + "entity_spawn";
        Map<String, String> types = new HashMap<>();
        String query = "SELECT table_name,data_type FROM information_schema.columns "
                + "WHERE table_schema=current_schema() AND table_name IN (?,?) AND column_name='data'";
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            statement.setString(1, entityTable);
            statement.setString(2, entitySpawnTable);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    types.put(resultSet.getString(1), resultSet.getString(2));
                }
            }
        }
        for (String table : new String[] { entityTable, entitySpawnTable }) {
            String type = types.get(table);
            if (!"BLOB".equalsIgnoreCase(type)) {
                throw new SQLException("Unsupported DuckDB " + table + ".data format: " + (type == null ? "missing" : type) + " (expected BLOB)");
            }
        }
    }

    private static void initialize(String prefix, Statement statement) throws Exception {
        try (ResultSet resultSet = statement.executeQuery("SELECT 1 FROM " + prefix + "database_lock WHERE rowid=1 LIMIT 1")) {
            if (!resultSet.next()) {
                int timestamp = (int) (System.currentTimeMillis() / 1000L);
                statement.executeUpdate("INSERT INTO " + prefix + "database_lock (rowid,status,time) VALUES (1,0," + timestamp + ")");
                Process.lastLockUpdate = 0;
            }
        }
    }

    private static String rowId(String prefix, String table) {
        String type = table.equals("block") || table.equals("container") || table.equals("item") ? "BIGINT" : "INTEGER";
        return "rowid " + type + " NOT NULL DEFAULT nextval('" + sequence(prefix, table) + "')";
    }

    private static String sequence(String prefix, String table) {
        return prefix + table + "_rowid_seq";
    }
}
