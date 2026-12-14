package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.UUID;

final class ClickHouseCatalogLock {

    private static final String OWNER_PREFIX = "coreprotect-writer:";
    private static final String EXCLUSIVE_WRITER_SUFFIX = "exclusive_writer";

    private final String database;
    private final String table;
    private final String owner;
    private final String tableUuid;
    private final boolean recovered;

    private ClickHouseCatalogLock(String database, String table, String owner, String tableUuid, boolean recovered) {
        this.database = database;
        this.table = table;
        this.owner = owner;
        this.tableUuid = tableUuid;
        this.recovered = recovered;
    }

    static ClickHouseCatalogLock acquire(Connection connection, String database, String prefix, UUID installation) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(installation, "installation");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        String table = validatedPrefix + EXCLUSIVE_WRITER_SUFFIX;
        String qualified = ClickHouseIdentifiers.qualified(database, table);
        String owner = OWNER_PREFIX + installation;
        Marker marker = read(connection, database, table);
        boolean recovered = marker != null;
        if (marker == null) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS " + qualified + " (marker UInt8) ENGINE=MergeTree ORDER BY marker COMMENT '" + owner + "'");
            }
            marker = read(connection, database, table);
        }
        if (marker == null || !owner.equals(marker.owner)) {
            throw new SQLException("The ClickHouse CoreProtect database is locked by another installation. Expected owner " + owner + " for " + qualified + ".");
        }
        return new ClickHouseCatalogLock(database, table, owner, marker.uuid, recovered);
    }

    static void requireSharedAccess(Connection connection, String database, String prefix) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        if (read(connection, database, validatedPrefix + EXCLUSIVE_WRITER_SUFFIX) != null) {
            throw new OwnershipException("ClickHouse shared access requires stopping the exclusive writer first.");
        }
    }

    void verify(Connection connection) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Marker marker = read(connection, database, table);
        if (marker == null || !owner.equals(marker.owner) || !tableUuid.equals(marker.uuid)) {
            throw new OwnershipException("The ClickHouse CoreProtect database lock is no longer owned by this installation.");
        }
    }

    void release(Connection connection) throws SQLException {
        verify(connection);
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE " + ClickHouseIdentifiers.qualified(database, table) + " SYNC");
        }
    }

    String database() {
        return database;
    }

    String table() {
        return table;
    }

    String owner() {
        return owner;
    }

    String tableUuid() {
        return tableUuid;
    }

    boolean recovered() {
        return recovered;
    }

    private static Marker read(Connection connection, String database, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT toString(uuid), comment FROM system.tables WHERE database=? AND name=? LIMIT 2")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                String rawUuid = result.getString(1);
                if (rawUuid == null) {
                    throw new SQLException("The ClickHouse CoreProtect database lock is ambiguous.");
                }
                UUID parsedUuid;
                try {
                    parsedUuid = UUID.fromString(rawUuid);
                }
                catch (IllegalArgumentException exception) {
                    throw new SQLException("The ClickHouse CoreProtect database lock is ambiguous.", exception);
                }
                if ((parsedUuid.getMostSignificantBits() == 0L && parsedUuid.getLeastSignificantBits() == 0L) || result.next()) {
                    throw new SQLException("The ClickHouse CoreProtect database lock is ambiguous.");
                }
                return new Marker(parsedUuid.toString(), result.getString(2));
            }
        }
    }

    private static final class Marker {

        private final String uuid;
        private final String owner;

        private Marker(String uuid, String owner) {
            this.uuid = uuid;
            this.owner = owner;
        }
    }

    static final class OwnershipException extends SQLException {

        private static final long serialVersionUID = 1L;

        OwnershipException(String message) {
            super(message);
        }
    }
}
