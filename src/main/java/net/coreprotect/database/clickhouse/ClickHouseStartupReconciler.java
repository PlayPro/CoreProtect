package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.UUID;

public final class ClickHouseStartupReconciler {

    private static final String LEGACY_PRE_V6_PREDICATE = "(dataset_id=toUUID('" + ClickHouseSchema.ZERO_UUID + "') AND write_version<" + ClickHouseSchema.VERSION + ")";
    private static final String LEGACY_OR_CURRENT_EVENT_PREDICATE = "((dataset_id=toUUID(?) AND producer_id=toUUID(?)) OR (dataset_id=toUUID('"
            + ClickHouseSchema.ZERO_UUID + "') AND producer_id=toUUID('" + ClickHouseSchema.ZERO_UUID + "') AND write_version<" + ClickHouseSchema.VERSION + "))";
    private static final String RESERVATION_SEQUENCES_IN = reservationSequencesIn();
    private static final String UNKNOWN_FAMILY_PREDICATE = unknownFamilyPredicate();

    private ClickHouseStartupReconciler() {
        throw new IllegalStateException("Utility class");
    }

    public static ClickHouseHighWaterMarks readRemote(Connection connection, String database, String prefix, UUID datasetId, UUID producerId) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(datasetId, "datasetId");
        Objects.requireNonNull(producerId, "producerId");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        String eventTable = table(database, validatedPrefix, "event_data");
        String identityReservation = table(database, validatedPrefix, "identity_reservation");
        String retentionHighWater = table(database, validatedPrefix, "retention_high_water");
        String publicationReceipt = table(database, validatedPrefix, "publication_receipt");
        rejectDifferentDataset(connection, eventTable, datasetId, true);
        rejectDifferentDataset(connection, retentionHighWater, datasetId, false);
        rejectDifferentDataset(connection, publicationReceipt, datasetId, false);
        rejectDifferentProducer(connection, eventTable, datasetId, producerId, true);
        rejectDifferentProducer(connection, retentionHighWater, datasetId, producerId, false);
        rejectDifferentProducer(connection, publicationReceipt, datasetId, producerId, false);
        ReservationFloors reservationFloors = readReservationFloors(connection, identityReservation);
        return new ClickHouseHighWaterMarks(
                readBatchSequence(connection, eventTable, retentionHighWater, publicationReceipt, datasetId, producerId, reservationFloors.batchSequence),
                readRawRowIds(connection, eventTable, retentionHighWater, datasetId, producerId, reservationFloors.rowIds));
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

    private static ReservationFloors readReservationFloors(Connection connection, String identityReservation) throws SQLException {
        String sql = "SELECT sequence,max(block_start) FROM " + identityReservation
                + " WHERE sequence IN(" + RESERVATION_SEQUENCES_IN + ") GROUP BY sequence";
        long batchSequence = 0L;
        Map<ClickHouseFamily, Long> rowIds = new EnumMap<>(ClickHouseFamily.class);
        try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                String sequence = resultSet.getString(1);
                long blockStart = resultSet.getLong(2);
                if (blockStart < 0 || blockStart > Long.MAX_VALUE - ClickHouseIdentityReservation.BLOCK_SIZE) {
                    throw new SQLException("ClickHouse identity reservation for " + sequence + " exceeds the supported signed 64-bit range");
                }
                long topEnd = blockStart + ClickHouseIdentityReservation.BLOCK_SIZE;
                if (ClickHouseIdentityReservation.BATCH_SEQUENCE.equals(sequence)) {
                    batchSequence = Math.max(batchSequence, topEnd);
                }
                else {
                    putMax(rowIds, sequence, topEnd);
                }
            }
        }
        return new ReservationFloors(batchSequence, rowIds);
    }

    private static long readBatchSequence(Connection connection, String eventTable, String retentionHighWater, String publicationReceipt,
            UUID datasetId, UUID producerId, long reservedBatchFloor) throws SQLException {
        String dataset = datasetId.toString();
        String producer = producerId.toString();
        String metadataSql = "SELECT max(batch_sequence) FROM ("
                + "SELECT max(batch_sequence) AS batch_sequence FROM " + retentionHighWater + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) UNION ALL "
                + "SELECT max(batch_sequence) AS batch_sequence FROM " + publicationReceipt + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?))";
        long floor = reservedBatchFloor;
        try (PreparedStatement statement = connection.prepareStatement(metadataSql)) {
            statement.setString(1, dataset);
            statement.setString(2, producer);
            statement.setString(3, dataset);
            statement.setString(4, producer);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    floor = Math.max(floor, requireNonNegative(resultSet.getLong(1), "batch sequence"));
                }
            }
        }
        String eventSql = "SELECT max(batch_sequence) FROM " + eventTable
                + " WHERE batch_sequence>? AND " + LEGACY_OR_CURRENT_EVENT_PREDICATE;
        try (PreparedStatement statement = connection.prepareStatement(eventSql)) {
            statement.setLong(1, floor);
            statement.setString(2, dataset);
            statement.setString(3, producer);
            try (ResultSet resultSet = statement.executeQuery()) {
                long eventMax = resultSet.next() ? requireNonNegative(resultSet.getLong(1), "batch sequence") : 0L;
                return Math.max(floor, eventMax);
            }
        }
    }

    private static Map<ClickHouseFamily, Long> readRawRowIds(Connection connection, String eventTable, String retentionHighWater,
            UUID datasetId, UUID producerId, Map<ClickHouseFamily, Long> reservedRowIds) throws SQLException {
        Map<ClickHouseFamily, Long> rowIds = new EnumMap<>(ClickHouseFamily.class);
        String dataset = datasetId.toString();
        String producer = producerId.toString();
        String retentionSql = "SELECT family,max(rowid) FROM " + retentionHighWater
                + " WHERE family!='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND dataset_id=toUUID(?) AND producer_id=toUUID(?) GROUP BY family";
        try (PreparedStatement statement = connection.prepareStatement(retentionSql)) {
            statement.setString(1, dataset);
            statement.setString(2, producer);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    putMax(rowIds, resultSet.getString(1), resultSet.getLong(2));
                }
            }
        }
        for (Map.Entry<ClickHouseFamily, Long> entry : reservedRowIds.entrySet()) {
            rowIds.merge(entry.getKey(), entry.getValue(), Math::max);
        }

        String eventSql = buildEventRowIdQuery(eventTable);
        try (PreparedStatement statement = connection.prepareStatement(eventSql)) {
            int parameter = 1;
            for (ClickHouseFamily family : ClickHouseFamily.values()) {
                statement.setLong(parameter++, rowIds.getOrDefault(family, 0L));
                statement.setString(parameter++, dataset);
                statement.setString(parameter++, producer);
            }
            statement.setString(parameter++, dataset);
            statement.setString(parameter, producer);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    putMax(rowIds, resultSet.getString(1), resultSet.getLong(2));
                }
            }
        }
        return rowIds;
    }

    private static String buildEventRowIdQuery(String eventTable) {
        StringJoiner branches = new StringJoiner(" UNION ALL ");
        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            branches.add("SELECT family,max(rowid) AS rowid FROM " + eventTable
                    + " WHERE family='" + family.getTableName() + "' AND rowid>? AND lookup_kind<3 AND " + LEGACY_OR_CURRENT_EVENT_PREDICATE
                    + " GROUP BY family");
        }
        branches.add("SELECT family,max(rowid) AS rowid FROM " + eventTable
                + " WHERE " + UNKNOWN_FAMILY_PREDICATE + " AND lookup_kind<3 AND " + LEGACY_OR_CURRENT_EVENT_PREDICATE
                + " GROUP BY family");
        return "SELECT family,max(rowid) FROM (" + branches + ") GROUP BY family";
    }

    private static String reservationSequencesIn() {
        StringJoiner sequences = new StringJoiner(",");
        sequences.add("'" + ClickHouseIdentityReservation.BATCH_SEQUENCE + "'");
        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            sequences.add("'" + family.getTableName() + "'");
        }
        return sequences.toString();
    }

    private static String unknownFamilyPredicate() {
        StringJoiner predicate = new StringJoiner(" AND ");
        predicate.add("family!='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "'");
        for (ClickHouseFamily family : ClickHouseFamily.values()) {
            predicate.add("family!='" + family.getTableName() + "'");
        }
        return predicate.toString();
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

    private static final class ReservationFloors {

        private final long batchSequence;
        private final Map<ClickHouseFamily, Long> rowIds;

        private ReservationFloors(long batchSequence, Map<ClickHouseFamily, Long> rowIds) {
            this.batchSequence = batchSequence;
            this.rowIds = rowIds;
        }
    }

}
