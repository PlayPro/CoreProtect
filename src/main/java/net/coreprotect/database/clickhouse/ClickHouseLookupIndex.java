package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.UUID;

public final class ClickHouseLookupIndex {

    public static final String FAMILIES = "'block','container','entity_container','item','entity_interaction'";
    public static final String METADATA_COLUMNS = "rowid,time,user_id,wid,x,y,z,wid_present,x_present,z_present,type,data,action,rolled_back,amount,entity_spawn_rowid";
    private static final String[] RETAINED_COLUMNS = ("dataset_id,producer_id,batch_sequence,batch_id,write_version,family," + METADATA_COLUMNS).split(",");
    private static final String LOOKUP_GATE = "family='version' AND lookup_kind=3";

    private ClickHouseLookupIndex() {
        throw new IllegalStateException("Lookup index class");
    }

    static boolean indexed(ClickHouseFamily family) {
        return family == ClickHouseFamily.BLOCK || family == ClickHouseFamily.CONTAINER
                || family == ClickHouseFamily.ENTITY_CONTAINER || family == ClickHouseFamily.ITEM
                || family == ClickHouseFamily.ENTITY_INTERACTION;
    }

    static boolean indexed(String family) {
        return "block".equals(family) || "container".equals(family)
                || "entity_container".equals(family) || "item".equals(family)
                || "entity_interaction".equals(family);
    }

    static int commitIndexedRow(ClickHouseRowBinaryBuffer rows, ClickHouseFamily family, int partition, int nextOrdinal, boolean state) throws SQLException {
        int start = rows.commitRow(family.getTableName() + (state ? " state update" : " event"), partition);
        try {
            return append(rows, family, partition, nextOrdinal, state) ? 2 : 1;
        }
        catch (SQLException | RuntimeException exception) {
            rows.restore(start);
            throw exception;
        }
    }

    static boolean append(ClickHouseRowBinaryBuffer rows, ClickHouseFamily family, int partition, int ordinal, boolean state) throws SQLException {
        if (!indexed(family)) {
            return false;
        }
        rows.beginRow(RETAINED_COLUMNS);
        rows.set("batch_ordinal", ordinal);
        rows.set("lookup_kind", state ? 2 : 1);
        rows.set("lookup_wid", rows.get("wid"));
        rows.set("lookup_x", rows.get("x"));
        rows.set("lookup_z", rows.get("z"));
        Object user = rows.get("user_id");
        rows.set("wid", state || user == null ? 0 : user);
        rows.set("x", 0);
        rows.set("z", 0);
        rows.commitRow("lookup index", partition);
        return true;
    }

    public static String ready(String table) {
        return "(SELECT ifNull(min(status),1) FROM " + table + " FINAL WHERE " + LOOKUP_GATE + ")";
    }

    public static void setReady(Connection connection, String table, UUID owner, boolean ready) throws SQLException {
        setReady(connection, table, owner, ready, ClickHouseSchema.VERSION);
    }

    public static void setReady(Connection connection, String table, UUID owner, boolean ready, int writeVersion) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        long high = owner.getMostSignificantBits();
        long low = owner.getLeastSignificantBits();
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + table
                + " (family,wid,x,z,rowid,lookup_kind,status,write_version,batch_id)"
                + " SETTINGS insert_deduplication_token='lookup_gate_" + UUID.randomUUID() + "'"
                + " VALUES ('version',?,?,?,?,3,?," + writeVersion + ",toUUID(?))")) {
            statement.setLong(1, high >>> 32);
            statement.setInt(2, (int) high);
            statement.setInt(3, (int) (low >>> 32));
            statement.setLong(4, low & 0xffff_ffffL);
            statement.setInt(5, ready ? 1 : 0);
            statement.setString(6, owner.toString());
            statement.executeUpdate();
        }
    }

    public static void setReady(Connection connection, String table, UUID datasetId, UUID producerId, UUID owner, boolean ready) throws SQLException {
        Objects.requireNonNull(datasetId, "datasetId");
        Objects.requireNonNull(producerId, "producerId");
        Objects.requireNonNull(owner, "owner");
        long high = owner.getMostSignificantBits();
        long low = owner.getLeastSignificantBits();
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + table
                + " (dataset_id,producer_id,family,wid,x,z,rowid,lookup_kind,status,write_version,batch_id)"
                + " SETTINGS insert_deduplication_token='lookup_gate_" + UUID.randomUUID() + "'"
                + " VALUES (toUUID(?),toUUID(?),'version',?,?,?,?,3,?," + ClickHouseSchema.VERSION + ",toUUID(?))")) {
            statement.setString(1, datasetId.toString());
            statement.setString(2, producerId.toString());
            statement.setLong(3, high >>> 32);
            statement.setInt(4, (int) high);
            statement.setInt(5, (int) (low >>> 32));
            statement.setLong(6, low & 0xffff_ffffL);
            statement.setInt(7, ready ? 1 : 0);
            statement.setString(8, owner.toString());
            statement.executeUpdate();
        }
    }

    static void recover(Connection connection, String database, String prefix, UUID owner) throws SQLException {
        recoverOwners(connection, database, prefix, null, null, List.of(owner), null);
    }

    static void recover(Connection connection, String database, String prefix, UUID datasetId, UUID producerId, UUID owner) throws SQLException {
        recoverOwners(connection, database, prefix, Objects.requireNonNull(datasetId, "datasetId"),
                Objects.requireNonNull(producerId, "producerId"), List.of(owner), null);
    }

    static void recoverStartup(Connection connection, String database, String prefix, UUID owner, UUID legacyOwner) throws SQLException {
        recoverStartup(connection, database, prefix, owner, legacyOwner, null);
    }

    static void recoverStartup(Connection connection, String database, String prefix, UUID owner, UUID legacyOwner,
            ClickHouseWriterRegistration writer) throws SQLException {
        recoverOwners(connection, database, prefix, null, null, List.of(owner, legacyOwner), writer);
    }

    static void recoverStartup(Connection connection, String database, String prefix, UUID datasetId, UUID producerId,
            UUID owner, UUID legacyOwner) throws SQLException {
        recoverStartup(connection, database, prefix, datasetId, producerId, owner, legacyOwner, null);
    }

    static void recoverStartup(Connection connection, String database, String prefix, UUID datasetId, UUID producerId,
            UUID owner, UUID legacyOwner, ClickHouseWriterRegistration writer) throws SQLException {
        recoverOwners(connection, database, prefix, Objects.requireNonNull(datasetId, "datasetId"),
                Objects.requireNonNull(producerId, "producerId"), List.of(owner, legacyOwner), writer);
    }

    static void recoverStale(Connection connection, String database, String prefix) throws SQLException {
        recoverOwners(connection, database, prefix, null, null, List.of(), null);
    }

    static void recoverStale(Connection connection, String database, String prefix, ClickHouseWriterRegistration writer) throws SQLException {
        Objects.requireNonNull(writer, "writer");
        if (!writer.hasExclusiveCatalogLock()) {
            throw new SQLException("Recovering all ClickHouse lookup gates requires the exclusive catalog lock");
        }
        recoverOwners(connection, database, prefix, null, null, List.of(), writer);
    }

    static void recoverStale(Connection connection, String database, String prefix, UUID datasetId, UUID producerId) throws SQLException {
        recoverOwners(connection, database, prefix, Objects.requireNonNull(datasetId, "datasetId"),
                Objects.requireNonNull(producerId, "producerId"), List.of(), null);
    }

    static void recoverStale(Connection connection, String database, String prefix, UUID datasetId, UUID producerId,
            ClickHouseWriterRegistration writer) throws SQLException {
        Objects.requireNonNull(writer, "writer");
        if (!writer.hasExclusiveCatalogLock()) {
            throw new SQLException("Recovering all ClickHouse lookup gates requires the exclusive catalog lock");
        }
        recoverOwners(connection, database, prefix, Objects.requireNonNull(datasetId, "datasetId"),
                Objects.requireNonNull(producerId, "producerId"), List.of(), writer);
    }

    private static void recoverOwners(Connection connection, String database, String prefix, UUID datasetId, UUID producerId,
            List<UUID> owners, ClickHouseWriterRegistration writer) throws SQLException {
        String tableName = prefix + "event_data";
        String table = ClickHouseIdentifiers.qualified(database, tableName);
        boolean scoped = datasetId != null && producerId != null;
        String scopeFilter = scoped
                ? " AND ((dataset_id=toUUID(?) AND producer_id=toUUID(?)) OR (dataset_id=toUUID('"
                        + ClickHouseSchema.ZERO_UUID + "') AND write_version<" + ClickHouseSchema.VERSION + "))"
                : "";
        String ownerFilter = "";
        if (!owners.isEmpty()) {
            StringJoiner placeholders = new StringJoiner(",", " AND batch_id IN(", ")");
            owners.forEach(owner -> placeholders.add("toUUID(?)"));
            ownerFilter = placeholders.toString();
        }
        List<UUID> closedGates = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT toString(batch_id) FROM " + table + " FINAL WHERE " + LOOKUP_GATE + " AND status=0" + scopeFilter + ownerFilter)) {
            int parameter = 1;
            if (scoped) {
                statement.setString(parameter++, datasetId.toString());
                statement.setString(parameter++, producerId.toString());
            }
            for (UUID owner : owners) {
                statement.setString(parameter++, owner.toString());
            }
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    closedGates.add(UUID.fromString(result.getString(1)));
                }
            }
        }
        if (closedGates.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM system.mutations WHERE database=? AND table=? AND NOT is_done LIMIT 1")) {
            statement.setString(1, database);
            statement.setString(2, tableName);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    throw new SQLException("ClickHouse maintenance has unfinished mutations; allow them to finish before restarting");
                }
            }
        }
        if (writer != null) {
            writer.verifyWriteOwnership(connection);
        }
        for (UUID owner : closedGates) {
            if (scoped) {
                setReady(connection, table, datasetId, producerId, owner, true);
            }
            else {
                setReady(connection, table, owner, true);
            }
        }
    }

    static String source(String table, String family, String predicate, String users, long startTime, long endTime, boolean state) {
        String filter = predicate.isEmpty() ? "" : " AND (" + predicate + ")";
        String metadata = "SELECT p.* REPLACE(p.lookup_wid AS wid,p.lookup_x AS x,p.lookup_z AS z) FROM "
                + table + " AS p WHERE p.family='" + family + "' AND p.lookup_kind=1"
                + actorFilter("p.wid", users) + timeBounds("p.time", startTime, endTime) + filter;
        if (state && !family.equals("entity_interaction")) {
            String updates = "SELECT rowid,rolled_back FROM " + table + " FINAL WHERE family='" + family
                    + "' AND lookup_kind=2 AND wid=0 AND x=0 AND z=0" + timeBounds("time", startTime, endTime);
            metadata = "SELECT base.* REPLACE(coalesce(state.rolled_back,base.rolled_back) AS rolled_back) FROM (" + metadata
                    + ") AS base LEFT ANY JOIN (" + updates + ") AS state USING(rowid)";
        }
        String fallback = ClickHouseSchema.eventSource(table, family, predicate) + actorFilter("user_id", users);
        return "SELECT * FROM (" + metadata + ") WHERE " + ready(table) + "=1 UNION ALL SELECT * FROM ("
                + fallback + ") WHERE " + ready(table) + "!=1";
    }

    private static String actorFilter(String column, String users) {
        if (users == null || users.isEmpty()) {
            return "";
        }
        StringJoiner valid = new StringJoiner(",", " AND " + column + " IN(", ")");
        boolean hasToken = false;
        boolean hasValid = false;
        for (String token : users.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            hasToken = true;
            long id = Long.parseLong(trimmed);
            if (id >= 0 && id <= 0xffff_ffffL) {
                valid.add(Long.toString(id));
                hasValid = true;
            }
        }
        if (!hasToken) {
            return "";
        }
        return hasValid ? valid.toString() : " AND 1=0";
    }

    private static String timeBounds(String column, long startTime, long endTime) {
        return (startTime > 0 ? " AND " + column + ">" + startTime : "")
                + (endTime > 0 ? " AND " + column + "<=" + endTime : "");
    }
}
