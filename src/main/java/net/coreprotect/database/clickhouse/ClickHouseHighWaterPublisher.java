package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

final class ClickHouseHighWaterPublisher {

    private final ClickHouseJdbc jdbc;
    private final ClickHouseNativeClient nativeClient;
    private final ClickHouseWriterRegistration writerRegistration;
    private final String table;

    ClickHouseHighWaterPublisher(ClickHouseJdbc jdbc, ClickHouseNativeClient nativeClient, ClickHouseWriterRegistration writerRegistration, String database, String prefix) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.nativeClient = Objects.requireNonNull(nativeClient, "nativeClient");
        this.writerRegistration = Objects.requireNonNull(writerRegistration, "writerRegistration");
        String validatedPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        table = ClickHouseIdentifiers.qualified(database, validatedPrefix, "retention_high_water");
    }

    void publish(ClickHouseBatchIdentity identity, Map<ClickHouseFamily, Long> marks) throws SQLException {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(marks, "marks");
        if (marks.isEmpty()) {
            return;
        }

        try (ClickHouseRowBinaryBuffer rows = encode(identity, marks)) {
            try {
                ClickHouseBatchPublisher.publishWithRetry("ClickHouse high-water batch", () -> {
                    try {
                        writerRegistration.verifyWriteOwnership();
                    }
                    catch (ClickHouseCatalogLock.OwnershipException exception) {
                        throw new OwnershipAbortException(exception);
                    }
                    nativeClient.insert(table, ClickHouseSchema.RETENTION_HIGH_WATER_COLUMNS, rows.openStream(), identity, "high_water");
                }, () -> {
                    Status status = readStatus(identity);
                    if (status.matches(marks)) {
                        return ClickHouseBatchPublisher.Reconciliation.COMPLETE;
                    }
                    return status.isRetryableSubsetOf(marks) ? ClickHouseBatchPublisher.Reconciliation.RETRY : ClickHouseBatchPublisher.Reconciliation.CONFLICT;
                }, () -> new SQLException("ClickHouse high-water batch is partial or conflicting for batch sequence " + identity.getBatchSequence()));
            }
            catch (OwnershipAbortException exception) {
                throw exception.cause;
            }
        }
    }

    private static final class OwnershipAbortException extends RuntimeException {

        private static final long serialVersionUID = 1L;
        private final ClickHouseCatalogLock.OwnershipException cause;

        private OwnershipAbortException(ClickHouseCatalogLock.OwnershipException cause) {
            super(cause);
            this.cause = cause;
        }
    }

    private ClickHouseRowBinaryBuffer encode(ClickHouseBatchIdentity identity, Map<ClickHouseFamily, Long> marks) throws SQLException {
        ClickHouseRowBinaryBuffer rows = new ClickHouseRowBinaryBuffer(ClickHouseSchema.RETENTION_HIGH_WATER_COLUMNS, ClickHouseSchema.RETENTION_HIGH_WATER_COLUMN_TYPES);
        try {
            LocalDateTime recordedAt = LocalDateTime.now(ZoneOffset.UTC);
            for (Map.Entry<ClickHouseFamily, Long> mark : marks.entrySet()) {
                rows.beginRow();
                rows.set("dataset_id", identity.getDatasetId());
                rows.set("producer_id", identity.getProducerId());
                rows.set("batch_sequence", identity.getBatchSequence());
                rows.set("family", mark.getKey().getTableName());
                rows.set("rowid", mark.getValue());
                rows.set("recorded_at", recordedAt);
                rows.commitRow("retention high-water row");
            }
            rows.seal();
            return rows;
        }
        catch (SQLException | RuntimeException exception) {
            rows.close();
            throw exception;
        }
    }

    private Status readStatus(ClickHouseBatchIdentity identity) throws SQLException {
        String sql = "SELECT family,rowid,count() FROM " + table
                + " WHERE dataset_id=? AND producer_id=? AND batch_sequence=? GROUP BY family,rowid";
        EnumMap<ClickHouseFamily, Long> values = new EnumMap<>(ClickHouseFamily.class);
        boolean conflicting = false;
        try (Connection connection = jdbc.openConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, identity.getDatasetId());
            statement.setObject(2, identity.getProducerId());
            statement.setLong(3, identity.getBatchSequence());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    ClickHouseFamily family;
                    try {
                        family = ClickHouseFamily.fromTableName(resultSet.getString(1));
                    }
                    catch (IllegalArgumentException exception) {
                        throw new SQLDataException("Unknown ClickHouse family in high-water reconciliation", exception);
                    }
                    if (resultSet.getLong(3) != 1L || values.put(family, resultSet.getLong(2)) != null) {
                        conflicting = true;
                    }
                }
            }
        }
        return new Status(values, conflicting);
    }

    private static final class Status {

        private final Map<ClickHouseFamily, Long> values;
        private final boolean conflicting;

        private Status(Map<ClickHouseFamily, Long> values, boolean conflicting) {
            this.values = values;
            this.conflicting = conflicting;
        }

        private boolean matches(Map<ClickHouseFamily, Long> expected) {
            return !conflicting && values.equals(expected);
        }

        private boolean isRetryableSubsetOf(Map<ClickHouseFamily, Long> expected) {
            if (conflicting || values.size() >= expected.size()) {
                return values.isEmpty() && !conflicting;
            }
            for (Map.Entry<ClickHouseFamily, Long> value : values.entrySet()) {
                if (!value.getValue().equals(expected.get(value.getKey()))) {
                    return false;
                }
            }
            return true;
        }
    }
}
