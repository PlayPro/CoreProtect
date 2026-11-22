package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class ClickHouseStartupReconciler {

    private static final String LEGACY_PRE_V6_PREDICATE = "(dataset_id=toUUID('" + ClickHouseSchema.ZERO_UUID + "') AND write_version<" + ClickHouseSchema.VERSION + ")";
    private static final String LEGACY_OR_CURRENT_EVENT_PREDICATE = "((dataset_id=toUUID(?) AND producer_id=toUUID(?)) OR (dataset_id=toUUID('"
            + ClickHouseSchema.ZERO_UUID + "') AND producer_id=toUUID('" + ClickHouseSchema.ZERO_UUID + "') AND write_version<" + ClickHouseSchema.VERSION + "))";

    private ClickHouseStartupReconciler() {
        throw new IllegalStateException("Utility class");
    }

    public static ClickHouseHighWaterMarks readRemote(Connection connection, String database, String prefix, UUID datasetId, UUID producerId) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(datasetId, "datasetId");
        Objects.requireNonNull(producerId, "producerId");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        String eventTable = table(database, validatedPrefix, "event_data");
        String retentionHighWater = table(database, validatedPrefix, "retention_high_water");
        String publicationReceipt = table(database, validatedPrefix, "publication_receipt");
        rejectDifferentDataset(connection, eventTable, datasetId, true);
        rejectDifferentDataset(connection, retentionHighWater, datasetId, false);
        rejectDifferentDataset(connection, publicationReceipt, datasetId, false);
        rejectDifferentProducer(connection, eventTable, datasetId, producerId, true);
        rejectDifferentProducer(connection, retentionHighWater, datasetId, producerId, false);
        rejectDifferentProducer(connection, publicationReceipt, datasetId, producerId, false);
        return new ClickHouseHighWaterMarks(
                readBatchSequence(connection, eventTable, retentionHighWater, publicationReceipt, datasetId, producerId),
                readRawRowIds(connection, eventTable, retentionHighWater, datasetId, producerId));
    }

    private static void rejectDifferentDataset(Connection connection, String table, UUID datasetId, boolean allowPreV6Legacy) throws SQLException {
        String sql = "SELECT toString(dataset_id) FROM " + table
                + " WHERE dataset_id!=toUUID(?)"
                + (allowPreV6Legacy ? " AND NOT " + LEGACY_PRE_V6_PREDICATE : "")
                + " LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, datasetId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    throw new SQLException("ClickHouse table namespace is already assigned to dataset " + resultSet.getString(1));
                }
            }
        }
    }

    private static void rejectDifferentProducer(Connection connection, String table, UUID datasetId, UUID producerId, boolean eventData) throws SQLException {
        String scope = eventData
                ? "(dataset_id=toUUID(?) OR write_version>=" + ClickHouseSchema.VERSION + " OR producer_id!=toUUID('" + ClickHouseSchema.ZERO_UUID + "'))"
                : "dataset_id=toUUID(?)";
        String sql = "SELECT toString(producer_id) FROM " + table
                + " WHERE " + scope + " AND producer_id!=toUUID(?) LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, datasetId.toString());
            statement.setString(2, producerId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    throw new SQLException("ClickHouse dataset " + datasetId + " is already written by producer " + resultSet.getString(1));
                }
            }
        }
    }

    private static long readBatchSequence(Connection connection, String eventTable, String retentionHighWater, String publicationReceipt, UUID datasetId, UUID producerId) throws SQLException {
        String sql = "SELECT max(batch_sequence) FROM ("
                + "SELECT batch_sequence FROM " + eventTable + " WHERE " + LEGACY_OR_CURRENT_EVENT_PREDICATE + " UNION ALL "
                + "SELECT batch_sequence FROM " + retentionHighWater + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) UNION ALL "
                + "SELECT batch_sequence FROM " + publicationReceipt + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?))";
        String dataset = datasetId.toString();
        String producer = producerId.toString();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, dataset);
            statement.setString(2, producer);
            statement.setString(3, dataset);
            statement.setString(4, producer);
            statement.setString(5, dataset);
            statement.setString(6, producer);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? requireNonNegative(resultSet.getLong(1), "batch sequence") : 0;
            }
        }
    }

    private static Map<ClickHouseFamily, Long> readRawRowIds(Connection connection, String eventTable, String retentionHighWater, UUID datasetId, UUID producerId) throws SQLException {
        String sql = "SELECT family,max(rowid) FROM ("
                + "SELECT family,rowid FROM " + eventTable + " WHERE family!='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND lookup_kind<3 AND " + LEGACY_OR_CURRENT_EVENT_PREDICATE + " UNION ALL "
                + "SELECT family,rowid FROM " + retentionHighWater + " WHERE family!='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND dataset_id=toUUID(?) AND producer_id=toUUID(?)) GROUP BY family";
        Map<ClickHouseFamily, Long> rowIds = new EnumMap<>(ClickHouseFamily.class);
        String dataset = datasetId.toString();
        String producer = producerId.toString();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, dataset);
            statement.setString(2, producer);
            statement.setString(3, dataset);
            statement.setString(4, producer);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    putMax(rowIds, resultSet.getString(1), resultSet.getLong(2));
                }
            }
        }
        return rowIds;
    }

    private static void putMax(Map<ClickHouseFamily, Long> rowIds, String familyName, long rowId) throws SQLException {
        ClickHouseFamily family;
        try {
            family = ClickHouseFamily.fromTableName(familyName);
        }
        catch (IllegalArgumentException exception) {
            throw new SQLException("Unknown ClickHouse event family in identity storage", exception);
        }
        rowIds.merge(family, requireNonNegative(rowId, "compatibility row ID"), Math::max);
    }

    private static long requireNonNegative(long value, String name) throws SQLException {
        if (value < 0) {
            throw new SQLException("ClickHouse " + name + " exceeds the supported signed 64-bit range");
        }
        return value;
    }

    private static String table(String database, String prefix, String suffix) {
        return ClickHouseIdentifiers.qualified(database, prefix, suffix);
    }

}
