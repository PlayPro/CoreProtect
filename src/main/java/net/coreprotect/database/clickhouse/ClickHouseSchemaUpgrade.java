package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class ClickHouseSchemaUpgrade {

    private ClickHouseSchemaUpgrade() {
        throw new IllegalStateException("Schema upgrade class");
    }

    public static void upgrade(Connection connection, String database, String prefix,
            ClickHouseWriterRegistration writerRegistration) throws SQLException {
        Objects.requireNonNull(connection, "connection");
        String validDatabase = ClickHouseIdentifiers.requireIdentifier(database, "ClickHouse database");
        String validPrefix = ClickHouseIdentifiers.requirePrefix(prefix);
        String storageMetadataRaw = validPrefix + "storage_metadata";
        String storageMetadataTable = ClickHouseIdentifiers.qualified(validDatabase, storageMetadataRaw);

        UUID datasetId;
        int version;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT dataset_id,schema_version FROM " + storageMetadataTable + " GROUP BY dataset_id,schema_version LIMIT 2");
                ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                return;
            }
            String rawDatasetId = result.getString(1);
            version = result.getInt(2);
            if (result.next()) {
                throw new SQLException("ClickHouse storage metadata has conflicting identities or schema versions");
            }
            if (version == ClickHouseSchema.VERSION) {
                return;
            }
            if (version < ClickHouseSchema.V5 || version > ClickHouseSchema.VERSION) {
                throw new SQLException("Unsupported ClickHouse schema version " + version + " for v5-to-v6 schema upgrade");
            }
            try {
                datasetId = UUID.fromString(rawDatasetId);
            }
            catch (IllegalArgumentException | NullPointerException exception) {
                throw new SQLException("Invalid ClickHouse storage metadata dataset_id: " + rawDatasetId, exception);
            }
        }
        if (datasetId.getMostSignificantBits() == 0L && datasetId.getLeastSignificantBits() == 0L) {
            throw new SQLException("ClickHouse storage metadata dataset_id cannot be zero");
        }

        if (writerRegistration == null || !writerRegistration.hasExclusiveCatalogLock()) {
            throw new SQLException("ClickHouse schema upgrade from v5 to v6 requires exclusive catalog ownership");
        }
        writerRegistration.verifyWriteOwnership(connection);

        UUID producerId = ClickHouseStorageIdentity.producerIdFor(datasetId);
        String retentionHighWaterRaw = validPrefix + "retention_high_water";
        String publicationReceiptRaw = validPrefix + "publication_receipt";
        String eventDataRaw = validPrefix + "event_data";
        String retentionHighWaterTable = ClickHouseIdentifiers.qualified(validDatabase, retentionHighWaterRaw);
        String publicationReceiptTable = ClickHouseIdentifiers.qualified(validDatabase, publicationReceiptRaw);
        String tmpReceiptTable = ClickHouseIdentifiers.qualified(validDatabase, validPrefix, "publication_receipt_v6_tmp");
        String eventDataTable = ClickHouseIdentifiers.qualified(validDatabase, eventDataRaw);

        requireCompletedMutations(connection, validDatabase, storageMetadataRaw, retentionHighWaterRaw, publicationReceiptRaw, eventDataRaw);

        upgradeStorageMetadata(connection, storageMetadataTable, datasetId, producerId);
        upgradeRetentionHighWater(connection, retentionHighWaterTable, datasetId, producerId);
        upgradePublicationReceipt(connection, validDatabase, publicationReceiptRaw, publicationReceiptTable, tmpReceiptTable, datasetId, producerId);
        upgradeEventData(connection, validDatabase, eventDataRaw, eventDataTable);

        writerRegistration.verifyWriteOwnership(connection);
        for (String ddl : ClickHouseSchema.compatibilityViewStatements(validDatabase, validPrefix)) {
            execute(connection, ddl);
        }
        ClickHouseSchema.validatePhysicalSchema(connection, validDatabase, validPrefix);

        try (PreparedStatement statement = connection.prepareStatement(
                "ALTER TABLE " + storageMetadataTable + " UPDATE schema_version=" + ClickHouseSchema.VERSION
                        + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) AND schema_version=" + ClickHouseSchema.V5
                        + " SETTINGS mutations_sync=2")) {
            statement.setString(1, datasetId.toString());
            statement.setString(2, producerId.toString());
            statement.execute();
        }

        ClickHouseStorageIdentity upgraded = ClickHouseStorageIdentity.load(connection, validDatabase, validPrefix);
        if (upgraded == null
                || upgraded.getSchemaVersion() != ClickHouseSchema.VERSION
                || !datasetId.equals(upgraded.getDatasetId())
                || !producerId.equals(upgraded.getProducerId())) {
            throw new SQLException("ClickHouse v5-to-v6 schema upgrade did not preserve and advance the storage identity");
        }
        writerRegistration.verifyWriteOwnership(connection);
    }

    private static void upgradeStorageMetadata(Connection connection, String table, UUID datasetId, UUID producerId) throws SQLException {
        execute(connection, "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + ClickHouseSchema.storageMetadataProducerColumnDefinition());
        if (hasRow(connection, "SELECT 1 FROM " + table + " WHERE producer_id=toUUID(?) LIMIT 1", ClickHouseSchema.ZERO_UUID)) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "ALTER TABLE " + table + " UPDATE producer_id=toUUID(?) WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) SETTINGS mutations_sync=2")) {
                statement.setString(1, producerId.toString());
                statement.setString(2, datasetId.toString());
                statement.setString(3, ClickHouseSchema.ZERO_UUID);
                statement.execute();
            }
        }
    }

    private static void upgradeRetentionHighWater(Connection connection, String table, UUID datasetId, UUID producerId) throws SQLException {
        List<String> datasetColumns = ClickHouseSchema.datasetColumnDefinitions();
        execute(connection, "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + datasetColumns.get(0)
                + ", ADD COLUMN IF NOT EXISTS " + datasetColumns.get(1));
        if (hasRow(connection, "SELECT 1 FROM " + table + " WHERE dataset_id=toUUID(?) OR producer_id=toUUID(?) LIMIT 1",
                ClickHouseSchema.ZERO_UUID, ClickHouseSchema.ZERO_UUID)) {
            if (hasRow(connection, "SELECT 1 FROM " + table + " WHERE dataset_id=toUUID(?) LIMIT 1", ClickHouseSchema.ZERO_UUID)) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "ALTER TABLE " + table + " UPDATE dataset_id=toUUID(?) WHERE dataset_id=toUUID(?) SETTINGS mutations_sync=2")) {
                    statement.setString(1, datasetId.toString());
                    statement.setString(2, ClickHouseSchema.ZERO_UUID);
                    statement.execute();
                }
            }
            if (hasRow(connection, "SELECT 1 FROM " + table + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) LIMIT 1",
                    datasetId.toString(), ClickHouseSchema.ZERO_UUID)) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "ALTER TABLE " + table + " UPDATE producer_id=toUUID(?) WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) SETTINGS mutations_sync=2")) {
                    statement.setString(1, producerId.toString());
                    statement.setString(2, datasetId.toString());
                    statement.setString(3, ClickHouseSchema.ZERO_UUID);
                    statement.execute();
                }
            }
        }
    }

    private static void upgradePublicationReceipt(Connection connection, String database, String rawTable,
            String qualifiedTable, String tmpTable, UUID datasetId, UUID producerId) throws SQLException {
        String sortingKey = readTableColumn(connection, database, rawTable, "sorting_key");
        if (sortingKey == null) {
            throw new SQLException("ClickHouse publication receipt table is missing: " + rawTable);
        }
        boolean sortingKeyMatches = ClickHouseSchema.normalizeKey(ClickHouseSchema.PUBLICATION_RECEIPT_SORTING_KEY)
                .equals(ClickHouseSchema.normalizeKey(sortingKey));
        boolean hasProducerColumn = hasColumn(connection, database, rawTable, "producer_id");
        boolean needsRebuild = !sortingKeyMatches || !hasProducerColumn
                || hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE dataset_id=toUUID(?) AND producer_id=toUUID(?) LIMIT 1",
                        datasetId.toString(), ClickHouseSchema.ZERO_UUID);
        if (!needsRebuild) {
            execute(connection, "DROP TABLE IF EXISTS " + tmpTable);
            return;
        }
        execute(connection, "DROP TABLE IF EXISTS " + tmpTable);
        execute(connection, ClickHouseSchema.createPublicationReceiptTable(tmpTable));
        String producerExpression = hasProducerColumn
                ? "if(producer_id!=toUUID('" + ClickHouseSchema.ZERO_UUID + "'),producer_id,if(dataset_id=toUUID(?),toUUID(?),toUUID('" + ClickHouseSchema.ZERO_UUID + "')))"
                : "if(dataset_id=toUUID(?),toUUID(?),toUUID('" + ClickHouseSchema.ZERO_UUID + "'))";
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO " + tmpTable + " (dataset_id,producer_id,batch_sequence,batch_id,partition_id,row_count)"
                        + " SELECT dataset_id," + producerExpression + ",batch_sequence,batch_id,partition_id,row_count FROM " + qualifiedTable)) {
            statement.setString(1, datasetId.toString());
            statement.setString(2, producerId.toString());
            statement.execute();
        }
        execute(connection, "EXCHANGE TABLES " + qualifiedTable + " AND " + tmpTable);
        execute(connection, "DROP TABLE IF EXISTS " + tmpTable);
    }

    private static void upgradeEventData(Connection connection, String database, String rawTable, String qualifiedTable) throws SQLException {
        List<String> datasetColumns = ClickHouseSchema.datasetColumnDefinitions();
        execute(connection, "ALTER TABLE " + qualifiedTable + " ADD COLUMN IF NOT EXISTS " + datasetColumns.get(0)
                + ", ADD COLUMN IF NOT EXISTS " + datasetColumns.get(1));
        String createQuery = readTableColumn(connection, database, rawTable, "create_table_query");
        if (createQuery == null) {
            throw new SQLException("ClickHouse event table is missing: " + rawTable);
        }
        boolean hasLegacyReceiptRows = hasRow(connection,
                "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind IN(1,2,3) LIMIT 1",
                ClickHouseSchema.BATCH_RECEIPT_FAMILY);
        boolean constraintDropped = false;
        if (hasLegacyReceiptRows) {
            if (hasRow(connection,
                    "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND ((lookup_kind=1 AND x NOT IN(1,2,3,4,5)) OR (lookup_kind=2 AND x NOT IN(17,18,19,20,21))) LIMIT 1",
                    ClickHouseSchema.BATCH_RECEIPT_FAMILY)) {
                throw new SQLException("Unsupported ClickHouse v5 _batch_receipt index row during v5-to-v6 schema upgrade");
            }
            execute(connection, "ALTER TABLE " + qualifiedTable + " DROP CONSTRAINT IF EXISTS coreprotect_write_version");
            constraintDropped = true;

            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind=1 LIMIT 1",
                    ClickHouseSchema.BATCH_RECEIPT_FAMILY)) {
                boolean hasExistingIndexRows = hasRow(connection,
                        "SELECT 1 FROM " + qualifiedTable + " WHERE family IN(" + ClickHouseLookupIndex.FAMILIES + ") AND lookup_kind=1 LIMIT 1");
                String selectColumns = "dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,"
                        + "transform(x,[1,2,3,4,5],[" + ClickHouseLookupIndex.FAMILIES + "],'') AS target_family,"
                        + "rowid,time,user_id,ifNull(user_id,toUInt32(0)) AS target_wid,y,wid_present,x_present,z_present,"
                        + "type,data,action,rolled_back,amount,entity_spawn_rowid,lookup_wid,lookup_x,lookup_z,write_version";
                String insertSql = "INSERT INTO " + qualifiedTable
                        + " (dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,family,rowid,time,user_id,wid,x,y,z,"
                        + "wid_present,x_present,z_present,type,data,action,rolled_back,amount,entity_spawn_rowid,lookup_kind,"
                        + "lookup_wid,lookup_x,lookup_z,write_version) ";
                if (hasExistingIndexRows) {
                    insertSql += "SELECT src.dataset_id,src.producer_id,src.batch_sequence,src.batch_id,src.batch_ordinal,"
                            + "target_family,rowid,src.time,src.user_id,src.target_wid,0,src.y,0,"
                            + "src.wid_present,src.x_present,src.z_present,src.type,src.data,src.action,src.rolled_back,"
                            + "src.amount,src.entity_spawn_rowid,1,src.lookup_wid,src.lookup_x,src.lookup_z,src.write_version"
                            + " FROM (SELECT " + selectColumns + " FROM " + qualifiedTable + " FINAL"
                            + " WHERE family='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND lookup_kind=1 AND x IN(1,2,3,4,5)) AS src"
                            + " LEFT ANTI JOIN (SELECT family AS target_family,rowid FROM " + qualifiedTable
                            + " WHERE family IN(" + ClickHouseLookupIndex.FAMILIES + ") AND lookup_kind=1) AS existing"
                            + " USING(target_family,rowid)";
                }
                else {
                    insertSql += "SELECT dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,"
                            + "transform(x,[1,2,3,4,5],[" + ClickHouseLookupIndex.FAMILIES + "],''),"
                            + "rowid,time,user_id,ifNull(user_id,toUInt32(0)),0,y,0,"
                            + "wid_present,x_present,z_present,type,data,action,rolled_back,amount,entity_spawn_rowid,1,"
                            + "lookup_wid,lookup_x,lookup_z,write_version"
                            + " FROM " + qualifiedTable + " FINAL"
                            + " WHERE family='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND lookup_kind=1 AND x IN(1,2,3,4,5)";
                }
                execute(connection, insertSql + " SETTINGS max_partitions_per_insert_block=0,max_threads=1,max_insert_threads=1,max_bytes_before_external_sort=67108864");
            }

            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind=2 LIMIT 1",
                    ClickHouseSchema.BATCH_RECEIPT_FAMILY)) {
                execute(connection, "INSERT INTO " + qualifiedTable
                        + " (dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,family,rowid,time,wid,x,z,rolled_back,lookup_kind,lookup_wid,lookup_x,lookup_z,write_version)"
                        + " SELECT dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,"
                        + "transform(x,[17,18,19,20,21],[" + ClickHouseLookupIndex.FAMILIES + "],''),"
                        + "rowid,time,0,0,0,rolled_back,2,lookup_wid,lookup_x,lookup_z,write_version"
                        + " FROM " + qualifiedTable + " FINAL"
                        + " WHERE family='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND lookup_kind=2 AND x IN(17,18,19,20,21)"
                        + " SETTINGS max_partitions_per_insert_block=0,max_threads=1,max_insert_threads=1,max_bytes_before_external_sort=67108864");
            }

            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind=3 LIMIT 1",
                    ClickHouseSchema.BATCH_RECEIPT_FAMILY)) {
                execute(connection, "INSERT INTO " + qualifiedTable
                        + " (dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,family,wid,x,z,rowid,lookup_kind,status,write_version)"
                        + " SELECT dataset_id,producer_id,batch_sequence,batch_id,batch_ordinal,'version',"
                        + "reinterpretAsUInt32(reverse(substring(UUIDToNum(batch_id),1,4))),"
                        + "reinterpretAsInt32(reverse(substring(UUIDToNum(batch_id),5,4))),"
                        + "reinterpretAsInt32(reverse(substring(UUIDToNum(batch_id),9,4))),"
                        + "toUInt64(reinterpretAsUInt32(reverse(substring(UUIDToNum(batch_id),13,4)))),"
                        + "3,status,write_version"
                        + " FROM " + qualifiedTable + " FINAL"
                        + " WHERE family='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND lookup_kind=3"
                        + " SETTINGS max_partitions_per_insert_block=0");
            }

            execute(connection, "ALTER TABLE " + qualifiedTable + " DELETE WHERE family='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY
                    + "' AND lookup_kind IN(1,2,3) SETTINGS mutations_sync=2");
            if (hasRow(connection, "SELECT 1 FROM " + qualifiedTable + " WHERE family=? AND lookup_kind IN(1,2,3) LIMIT 1",
                    ClickHouseSchema.BATCH_RECEIPT_FAMILY)) {
                throw new SQLException("Failed to remove legacy ClickHouse v5 _batch_receipt index rows during v5-to-v6 schema upgrade");
            }
        }
        if (constraintDropped || !hasWriteVersionConstraint(createQuery, ClickHouseSchema.VERSION)) {
            if (!constraintDropped) {
                execute(connection, "ALTER TABLE " + qualifiedTable + " DROP CONSTRAINT IF EXISTS coreprotect_write_version");
            }
            execute(connection, "ALTER TABLE " + qualifiedTable + " ADD CONSTRAINT IF NOT EXISTS coreprotect_write_version CHECK write_version=" + ClickHouseSchema.VERSION);
        }
    }

    private static void requireCompletedMutations(Connection connection, String database, String storageMetadataTable,
            String retentionHighWaterTable, String publicationReceiptTable, String eventDataTable) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM system.mutations WHERE database=? AND table IN(?,?,?,?) AND NOT is_done LIMIT 1")) {
            statement.setString(1, database);
            statement.setString(2, storageMetadataTable);
            statement.setString(3, retentionHighWaterTable);
            statement.setString(4, publicationReceiptTable);
            statement.setString(5, eventDataTable);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    throw new SQLException("ClickHouse v5-to-v6 schema upgrade requires unfinished mutations to complete first");
                }
            }
        }
    }

    private static boolean hasWriteVersionConstraint(String createQuery, int version) {
        String normalized = ClickHouseSchema.normalizeSql(createQuery);
        String prefix = "constraintcoreprotect_write_versioncheckwrite_version=" + version;
        int index = normalized.indexOf(prefix);
        while (index >= 0) {
            int after = index + prefix.length();
            if (after == normalized.length() || !Character.isDigit(normalized.charAt(after))) {
                return true;
            }
            index = normalized.indexOf(prefix, index + 1);
        }
        return false;
    }

    private static String readTableColumn(Connection connection, String database, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + column + " FROM system.tables WHERE database=? AND name=? LIMIT 2")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                String value = result.getString(1);
                if (result.next()) {
                    throw new SQLException("ClickHouse table metadata is ambiguous: " + table);
                }
                return value;
            }
        }
    }

    private static boolean hasColumn(Connection connection, String database, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM system.columns WHERE database=? AND table=? AND name=? LIMIT 1")) {
            statement.setString(1, database);
            statement.setString(2, table);
            statement.setString(3, column);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static boolean hasRow(Connection connection, String sql, String... uuidParameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < uuidParameters.length; index++) {
                statement.setString(index + 1, uuidParameters[index]);
            }
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
