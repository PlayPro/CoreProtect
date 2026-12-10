package net.coreprotect.database.clickhouse;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class ClickHouseSchemaUpgrade {

    private ClickHouseSchemaUpgrade() {
        throw new IllegalStateException("Schema upgrade class");
    }

    public static void upgrade(Connection connection, String database, String prefix,
            ClickHouseWriterRegistration writerRegistration) throws SQLException {
        upgradeAndReport(connection, database, prefix, writerRegistration);
    }

    static boolean upgradeAndReport(Connection connection, String database, String prefix,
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
                return false;
            }
            String rawDatasetId = result.getString(1);
            version = result.getInt(2);
            if (result.next()) {
                throw new SQLException("ClickHouse storage metadata has conflicting identities or schema versions");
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

        String eventDataRaw = validPrefix + "event_data";
        String eventDataTable = ClickHouseIdentifiers.qualified(validDatabase, eventDataRaw);
        String sortingKey = ClickHouseSchema.normalizeKey(readTableColumn(connection, validDatabase, eventDataRaw, "sorting_key"));
        boolean legacySortingKey = ClickHouseSchema.normalizeKey(ClickHouseSchema.EVENT_PRIMARY_KEY).equals(sortingKey);
        boolean upgradedSortingKey = ClickHouseSchema.normalizeKey(ClickHouseSchema.UPGRADED_EVENT_SORTING_KEY).equals(sortingKey);
        boolean needsSortingKeyUpgrade = legacySortingKey || (upgradedSortingKey && !hasMaterializedLookupKey(connection, validDatabase, eventDataRaw));
        if (!legacySortingKey && !upgradedSortingKey && !ClickHouseSchema.normalizeKey(ClickHouseSchema.EVENT_SORTING_KEY).equals(sortingKey)) {
            throw new SQLException("ClickHouse event table has an incompatible sorting key: " + eventDataRaw);
        }
        StartupIndexStatus startupIndexes = version == ClickHouseSchema.VERSION
                ? readStartupIndexStatus(connection, validDatabase, eventDataRaw)
                : null;
        boolean needsStartupIndexes = startupIndexes != null && startupIndexes.needsUpgrade();
        if (version == ClickHouseSchema.VERSION && !needsSortingKeyUpgrade && !needsStartupIndexes) {
            return false;
        }
        if (writerRegistration == null || !writerRegistration.hasExclusiveCatalogLock()) {
            throw new SQLException("ClickHouse event schema upgrade requires exclusive catalog ownership");
        }
        writerRegistration.verifyWriteOwnership(connection);

        UUID producerId = ClickHouseStorageIdentity.producerIdFor(datasetId);
        String retentionHighWaterRaw = validPrefix + "retention_high_water";
        String publicationReceiptRaw = validPrefix + "publication_receipt";
        String retentionHighWaterTable = ClickHouseIdentifiers.qualified(validDatabase, retentionHighWaterRaw);
        String publicationReceiptTable = ClickHouseIdentifiers.qualified(validDatabase, publicationReceiptRaw);
        String tmpReceiptTable = ClickHouseIdentifiers.qualified(validDatabase, validPrefix, "publication_receipt_v6_tmp");

        requireCompletedMutations(connection, validDatabase, storageMetadataRaw, retentionHighWaterRaw, publicationReceiptRaw, eventDataRaw);
        if (needsSortingKeyUpgrade) {
            if (legacySortingKey) {
                execute(connection, "ALTER TABLE " + eventDataTable + " ADD COLUMN IF NOT EXISTS "
                        + ClickHouseSchema.LOOKUP_KIND_KEY_COLUMN + " UInt8 CODEC(ZSTD(3)), MODIFY ORDER BY " + ClickHouseSchema.UPGRADED_EVENT_SORTING_KEY);
            }
            repairUnmaterializedLookupKeys(connection, validDatabase, eventDataRaw, eventDataTable, version);
            execute(connection, "ALTER TABLE " + eventDataTable + " MODIFY COLUMN " + ClickHouseSchema.LOOKUP_KIND_KEY_COLUMN
                    + " " + ClickHouseSchema.LOOKUP_KIND_KEY_DEFINITION + " CODEC(ZSTD(3))");
            writerRegistration.verifyWriteOwnership(connection);
        }
        if (version == ClickHouseSchema.VERSION) {
            boolean upgradedIndexes = false;
            if (needsStartupIndexes) {
                upgradedIndexes = ensureStartupIndexes(connection, eventDataTable, startupIndexes);
                writerRegistration.verifyWriteOwnership(connection);
            }
            return upgradedIndexes;
        }

        upgradeStorageMetadata(connection, storageMetadataTable, datasetId, producerId);
        upgradeRetentionHighWater(connection, retentionHighWaterTable, datasetId, producerId);
        upgradePublicationReceipt(connection, validDatabase, publicationReceiptRaw, publicationReceiptTable, tmpReceiptTable, datasetId, producerId);
        upgradeEventData(connection, validDatabase, eventDataRaw, eventDataTable);
        boolean upgradedIndexes = ensureStartupIndexes(connection, eventDataTable, readStartupIndexStatus(connection, validDatabase, eventDataRaw));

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
        return upgradedIndexes;
    }

    private static void repairUnmaterializedLookupKeys(Connection connection, String database, String rawTable, String table, int version) throws SQLException {
        String lookupRows = "family!='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "' AND lookup_kind!=0";
        String key = ClickHouseSchema.LOOKUP_KIND_KEY_COLUMN;
        String incorrect = lookupRows + " AND " + key + "!=lookup_kind";
        String check = "SELECT 1 FROM " + table + " WHERE " + incorrect + " LIMIT 1";
        String createQuery = readTableColumn(connection, database, rawTable, "create_table_query");
        int writeVersion = hasWriteVersionConstraint(createQuery, ClickHouseSchema.VERSION) ? ClickHouseSchema.VERSION : version;
        boolean rekey = hasRow(connection, check);
        if (rekey) {
            String columns = String.join(",", ClickHouseSchema.EVENT_COLUMNS);
            String revision = "dataset_id,producer_id,family,wid,x,z,time,rowid,batch_id,batch_sequence,batch_ordinal,lookup_kind";
            execute(connection, "ALTER TABLE " + table + " DROP CONSTRAINT IF EXISTS coreprotect_write_version");
            execute(connection, "INSERT INTO " + table + " (" + columns + "," + key + ") SELECT src.*,src.lookup_kind"
                    + " FROM (SELECT " + columns + " FROM " + table + " FINAL WHERE " + incorrect + ") AS src"
                    + " LEFT ANTI JOIN (SELECT " + revision + " FROM " + table + " WHERE " + lookupRows
                    + " AND " + key + "=lookup_kind) AS copied USING(" + revision + ")"
                    + " SETTINGS max_partitions_per_insert_block=0,max_threads=1,max_insert_threads=1,max_bytes_before_external_sort=67108864");
            execute(connection, "ALTER TABLE " + table + " DELETE WHERE " + incorrect + " SETTINGS mutations_sync=2");
            if (hasRow(connection, check)) {
                throw new SQLException("ClickHouse event data still contains rows with an invalid lookup sorting key");
            }
        }
        if (rekey || !hasWriteVersionConstraint(createQuery, writeVersion)) {
            execute(connection, "ALTER TABLE " + table + " ADD CONSTRAINT IF NOT EXISTS coreprotect_write_version CHECK write_version=" + writeVersion);
        }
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

    private static boolean hasMaterializedLookupKey(Connection connection, String database, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT default_kind,default_expression FROM system.columns"
                + " WHERE database=? AND table=? AND name='" + ClickHouseSchema.LOOKUP_KIND_KEY_COLUMN + "'")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && "MATERIALIZED".equals(result.getString(1))
                        && "lookup_kind".equals(ClickHouseSchema.normalizeSql(result.getString(2)));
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

    private static StartupIndexStatus readStartupIndexStatus(Connection connection, String database, String table) throws SQLException {
        Map<String, Long> compressedBytes = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name,data_compressed_bytes FROM system.data_skipping_indices WHERE database=? AND table=? AND name IN('"
                        + ClickHouseSchema.IDENTITY_INDEX[0] + "','" + ClickHouseSchema.ROWID_MINMAX_INDEX[0] + "')")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String name = result.getString(1);
                    if (name != null) {
                        compressedBytes.put(name, result.getLong(2));
                    }
                }
            }
        }
        boolean hasAllIndexes = true;
        boolean allMaterialized = true;
        for (String[] definition : ClickHouseSchema.V6_STARTUP_SKIPPING_INDEX_DEFINITIONS) {
            Long bytes = compressedBytes.get(definition[0]);
            if (bytes == null) {
                hasAllIndexes = false;
                allMaterialized = false;
            }
            else if (bytes.longValue() <= 0L) {
                allMaterialized = false;
            }
        }
        boolean hasActiveParts = !allMaterialized && hasActiveParts(connection, database, table);
        return new StartupIndexStatus(compressedBytes, hasAllIndexes, hasActiveParts);
    }

    private static boolean ensureStartupIndexes(Connection connection, String eventDataTable, StartupIndexStatus status) throws SQLException {
        boolean changed = false;
        for (String[] definition : ClickHouseSchema.V6_STARTUP_SKIPPING_INDEX_DEFINITIONS) {
            String indexName = definition[0];
            Long bytes = status.compressedBytes.get(indexName);
            if (bytes == null) {
                execute(connection, "ALTER TABLE " + eventDataTable + " ADD INDEX IF NOT EXISTS "
                        + indexName + " " + definition[1] + " TYPE " + definition[2] + " GRANULARITY " + definition[3]);
                changed = true;
            }
            if (status.hasActiveParts && (bytes == null || bytes.longValue() <= 0L)) {
                execute(connection, "ALTER TABLE " + eventDataTable + " MATERIALIZE INDEX " + indexName + " SETTINGS mutations_sync=2");
                changed = true;
            }
        }
        return changed;
    }

    private static boolean hasActiveParts(Connection connection, String database, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM system.parts WHERE database=? AND table=? AND active LIMIT 1")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static final class StartupIndexStatus {

        private final Map<String, Long> compressedBytes;
        private final boolean hasAllIndexes;
        private final boolean hasActiveParts;

        private StartupIndexStatus(Map<String, Long> compressedBytes, boolean hasAllIndexes, boolean hasActiveParts) {
            this.compressedBytes = compressedBytes;
            this.hasAllIndexes = hasAllIndexes;
            this.hasActiveParts = hasActiveParts;
        }

        private boolean needsUpgrade() {
            if (!hasAllIndexes) {
                return true;
            }
            if (!hasActiveParts) {
                return false;
            }
            for (String[] definition : ClickHouseSchema.V6_STARTUP_SKIPPING_INDEX_DEFINITIONS) {
                Long bytes = compressedBytes.get(definition[0]);
                if (bytes == null || bytes.longValue() <= 0L) {
                    return true;
                }
            }
            return false;
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
