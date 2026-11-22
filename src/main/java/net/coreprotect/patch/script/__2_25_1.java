package net.coreprotect.patch.script;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.clickhouse.ClickHouseIdentifiers;
import net.coreprotect.database.clickhouse.ClickHouseJdbc;
import net.coreprotect.database.clickhouse.ClickHouseJdbcConfig;
import net.coreprotect.database.clickhouse.ClickHouseSchema;
import net.coreprotect.database.clickhouse.ClickHouseLookupIndex;
import net.coreprotect.database.clickhouse.ClickHouseWriterRegistration;
import net.coreprotect.utility.ErrorReporter;

public class __2_25_1 implements PatchScript {

    private static final String COPY_READ_SETTINGS = "max_threads=1,read_overflow_mode='throw',group_by_overflow_mode='throw',"
            + "sort_overflow_mode='throw',result_overflow_mode='throw',timeout_overflow_mode='throw'";
    private static final String MIGRATION_CLAIM = "coreprotect-25.1";

    @Override
    public String version() {
        return "2.25.1";
    }

    @Override
    public boolean apply(Statement statement, DatabaseType databaseType) {
        if (databaseType == null) {
            return true;
        }
        if (databaseType.isClickHouse()) {
            return patchClickHouse(statement);
        }
        if (databaseType.isDuckDB()) {
            return patchDuckDB(statement);
        }
        try {
            if (databaseType.isMySQL()) {
                widenMySQLSignText(statement);
                MySqlColumnPatch.widenBlob(statement, ConfigHandler.prefix + "block", "meta");
                widenMySQLArt(statement);
            }
            addSignRollbackColumn(statement, databaseType);
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    protected static boolean patchClickHouse(Statement statement) {
        try {
            Config config = Config.getGlobal();
            ClickHouseJdbcConfig jdbcConfig = new ClickHouseJdbcConfig(config.CLICKHOUSE_HOST, config.CLICKHOUSE_PORT,
                    config.CLICKHOUSE_DATABASE, config.CLICKHOUSE_USERNAME, config.CLICKHOUSE_PASSWORD, config.CLICKHOUSE_TLS);
            try (Connection connection = ClickHouseJdbc.openPatchConnection(jdbcConfig)) {
                upgradeClickHouseSchema(connection, config.CLICKHOUSE_DATABASE, ConfigHandler.prefix, null);
            }
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    public static void upgradeClickHouseSchema(Connection connection, String database, String prefix, UUID owner) throws SQLException {
        upgradeClickHouseSchema(connection, database, prefix, owner, null);
    }

    public static void upgradeClickHouseSchema(Connection connection, String database, String prefix, UUID owner,
            ClickHouseWriterRegistration writer) throws SQLException {
        String metadata = ClickHouseIdentifiers.qualified(database, prefix + "storage_metadata");
        int version = schemaVersion(connection, metadata);
        if (version == 0 || (version == ClickHouseSchema.VERSION && owner == null)) {
            return;
        }
        if ((version != 4 && version != ClickHouseSchema.VERSION) || owner == null) {
            throw new SQLException("ClickHouse schema " + version + " requires the 25.1 startup migration");
        }
        String sourceName = prefix + "event_data";
        String source = ClickHouseIdentifiers.qualified(database, sourceName);
        String lockName = prefix + "patch_25_1_lock";
        String lock = ClickHouseIdentifiers.qualified(database, lockName);
        String ownerPrefix = MIGRATION_CLAIM + ":" + owner + ":";
        String existingClaim = tableProperty(connection, database, lockName, "comment");
        if (version == ClickHouseSchema.VERSION && (existingClaim == null || !existingClaim.startsWith(ownerPrefix))) {
            return;
        }
        if (writer != null && !writer.hasExclusiveCatalogLock()) {
            throw new SQLException("ClickHouse 25.1 migration requires verified exclusive catalog ownership");
        }
        UUID sourceId = canonicalUuid(tableProperty(connection, database, sourceName, "uuid"));
        if (sourceId == null) {
            throw new SQLException("Invalid ClickHouse 25.1 source table UUID for " + source);
        }
        String comment = existingClaim == null ? ownerPrefix + sourceId : existingClaim;
        MigrationClaim claim = MigrationClaim.parse(comment);
        if (claim == null) {
            throw claimFailure("migration ownership record is invalid", lock, owner, sourceId, null);
        }
        if (!owner.equals(claim.owner)) {
            throw claimFailure("migration is owned by another CoreProtect installation", lock, owner, sourceId, comment);
        }
        if (!sourceId.equals(claim.source)) {
            throw claimFailure("original table identity changed", lock, owner, sourceId, comment);
        }
        if (writer != null) {
            writer.verifyWriteOwnership(connection);
        }
        if (existingClaim == null) {
            requireIdleDatabase(connection, source);
            execute(connection, "CREATE TABLE IF NOT EXISTS " + lock + " (marker UInt8) ENGINE=TinyLog COMMENT '" + comment + "'");
        }
        String actualClaim = tableProperty(connection, database, lockName, "comment");
        if (!comment.equals(actualClaim)) {
            throw claimFailure("migration ownership changed", lock, owner, sourceId, MigrationClaim.parse(actualClaim) == null ? null : actualClaim);
        }
        version = schemaVersion(connection, metadata);
        if (version != 4 && version != ClickHouseSchema.VERSION) {
            throw new SQLException("ClickHouse schema changed while acquiring the 25.1 migration lock");
        }
        if (!sourceId.toString().equals(tableProperty(connection, database, sourceName, "uuid"))) {
            throw new SQLException("ClickHouse 25.1 original table identity changed for " + source);
        }
        if (writer != null) {
            writer.verifyWriteOwnership(connection);
        }
        if (version == 4) {
            if (!hasLookupColumns(connection, database, sourceName)) {
                ClickHouseSchema.validateLegacyPhysicalSchema(connection, database, prefix);
            }
            requireIdleDatabase(connection, source);
            requireCompletedMutations(connection, database, sourceName);
            execute(connection, "ALTER TABLE " + source + " ADD CONSTRAINT IF NOT EXISTS coreprotect_25_1_fence CHECK 0");
            requireFence(connection, database, sourceName);
            awaitInserts(connection, database);
            for (String column : ClickHouseSchema.lookupColumnDefinitions()) {
                if (!column.startsWith("lookup_kind ")) {
                    execute(connection, "ALTER TABLE " + source + " ADD COLUMN IF NOT EXISTS " + column);
                }
            }
            String sortingKey = tableProperty(connection, database, sourceName, "sorting_key");
            if (!normalizeKey(ClickHouseSchema.EVENT_SORTING_KEY).equals(normalizeKey(sortingKey))) {
                execute(connection, "ALTER TABLE " + source + " ADD COLUMN IF NOT EXISTS "
                        + ClickHouseSchema.LOOKUP_KIND_COLUMN_DEFINITION + ", MODIFY ORDER BY " + ClickHouseSchema.EVENT_SORTING_KEY);
            }
            boolean buildEntityIndex;
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT sum(data_compressed_bytes) FROM system.data_skipping_indices WHERE database=? AND table=? AND name='entity_spawn_rowid_idx'")) {
                statement.setString(1, database);
                statement.setString(2, sourceName);
                try (ResultSet result = statement.executeQuery()) {
                    buildEntityIndex = !result.next() || result.getLong(1) == 0;
                }
            }
            execute(connection, "ALTER TABLE " + source + " ADD INDEX IF NOT EXISTS entity_spawn_rowid_idx entity_spawn_rowid TYPE bloom_filter(0.01) GRANULARITY 1");
            if (buildEntityIndex) {
                execute(connection, "ALTER TABLE " + source + " MATERIALIZE INDEX entity_spawn_rowid_idx SETTINGS mutations_sync=2");
            }
            execute(connection, "ALTER TABLE " + source + " ADD CONSTRAINT IF NOT EXISTS coreprotect_write_version CHECK write_version=" + ClickHouseSchema.VERSION);
            ensurePublicationReceipt(connection, database, prefix);
            ClickHouseSchema.validatePhysicalSchema(connection, database, prefix);
            if (writer != null) {
                writer.verifyWriteOwnership(connection);
            }
            execute(connection, "ALTER TABLE " + source + " DROP CONSTRAINT coreprotect_25_1_fence");
            ClickHouseLookupIndex.setReady(connection, source, claim.gateOwner, false);
            requireUniqueEvents(connection, source);
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(
                    "SELECT 1 FROM " + source + " WHERE lookup_kind IN(1,2) LIMIT 1")) {
                if (rows.next()) {
                    execute(connection, "ALTER TABLE " + source + " DELETE WHERE lookup_kind IN(1,2) SETTINGS mutations_sync=2");
                }
            }
            copyMetadata(connection, source, "tuple(" + tableProperty(connection, database, sourceName, "sorting_key") + ")", writer);
            if (writer != null) {
                writer.verifyWriteOwnership(connection);
            }
            ClickHouseLookupIndex.setReady(connection, source, claim.gateOwner, true);
        }
        else {
            ensurePublicationReceipt(connection, database, prefix);
        }
        ClickHouseSchema.validatePhysicalSchema(connection, database, prefix);
        if (writer != null) {
            writer.verifyWriteOwnership(connection);
        }
        for (String ddl : ClickHouseSchema.createStatements(database, prefix)) {
            if (ddl.startsWith("CREATE OR REPLACE VIEW ")) {
                execute(connection, ddl);
            }
        }
        execute(connection, "ALTER TABLE " + metadata + " UPDATE schema_version=" + ClickHouseSchema.VERSION
                + " WHERE schema_version=4 SETTINGS mutations_sync=2");
        if (schemaVersion(connection, metadata) != ClickHouseSchema.VERSION) {
            throw new SQLException("ClickHouse 25.1 schema version was not published");
        }
        if (writer != null) {
            writer.verifyWriteOwnership(connection);
        }
        execute(connection, "DROP TABLE " + lock);
    }

    private static void ensurePublicationReceipt(Connection connection, String database, String prefix) throws SQLException {
        String target = ClickHouseIdentifiers.qualified(database, prefix + "publication_receipt");
        for (String ddl : ClickHouseSchema.createStatements(database, prefix)) {
            if (ddl.startsWith("CREATE TABLE IF NOT EXISTS " + target + " ")) {
                execute(connection, ddl);
                return;
            }
        }
    }

    private static SQLException claimFailure(String reason, String lock, UUID owner, UUID source, String observedClaim) {
        String observed = observedClaim == null ? "" : " The current marker is " + observedClaim + ".";
        return new SQLException("ClickHouse 25.1 " + reason + " for " + lock + ". Expected local owner " + owner
                + " and source table UUID " + source + "." + observed + " Resume on the original installation or follow the DBA handoff procedure.");
    }

    private static UUID canonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return null;
        }
        try {
            UUID id = UUID.fromString(value);
            return value.equals(id.toString()) ? id : null;
        }
        catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static final class MigrationClaim {
        private final UUID owner;
        private final UUID source;
        private final UUID gateOwner;

        private MigrationClaim(UUID owner, UUID source, UUID gateOwner) {
            this.owner = owner;
            this.source = source;
            this.gateOwner = gateOwner;
        }

        private static MigrationClaim parse(String comment) {
            if (comment == null) {
                return null;
            }
            String[] fields = comment.split(":", 5);
            if ((fields.length != 3 && fields.length != 4) || !MIGRATION_CLAIM.equals(fields[0])) {
                return null;
            }
            UUID owner = canonicalUuid(fields[1]);
            UUID source = canonicalUuid(fields[2]);
            UUID gateOwner = fields.length == 4 ? canonicalUuid(fields[3]) : owner;
            return owner == null || source == null || gateOwner == null ? null : new MigrationClaim(owner, source, gateOwner);
        }
    }

    private static int schemaVersion(Connection connection, String metadata) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SELECT dataset_id,schema_version FROM " + metadata + " GROUP BY dataset_id,schema_version LIMIT 2")) {
            if (!result.next()) {
                return 0;
            }
            int version = result.getInt(2);
            if (result.next()) {
                throw new SQLException("ClickHouse storage metadata has conflicting identities or schema versions");
            }
            return version;
        }
    }

    private static boolean hasLookupColumns(Connection connection, String database, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM system.columns WHERE database=? AND table=? AND name IN('lookup_kind','lookup_wid','lookup_x','lookup_z','write_version')")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static String tableProperty(Connection connection, String database, String table, String property) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT " + property + " FROM system.tables WHERE database=? AND name=?")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    private static void requireFence(Connection connection, String database, String table) throws SQLException {
        String definition = tableProperty(connection, database, table, "create_table_query");
        if (definition == null || !normalizeDefinition(definition).contains("constraintcoreprotect_25_1_fencecheck0")) {
            throw new SQLException("ClickHouse 25.1 source table is not fenced: " + table);
        }
    }

    private static void requireIdleDatabase(Connection connection, String source) throws SQLException {
        String sql = "SELECT 1 FROM " + source + " FINAL WHERE family='database_lock' AND rowid=1"
                + " AND (status=2 OR (status=1 AND database_lock_time>=toUnixTimestamp(now())-15)) LIMIT 1";
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            if (result.next()) {
                throw new SQLException("ClickHouse 25.1 migration requires other CoreProtect installations using this database and prefix to be stopped");
            }
        }
    }

    private static void requireCompletedMutations(Connection connection, String database, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM system.mutations WHERE database=? AND table=? AND NOT is_done LIMIT 1")) {
            statement.setString(1, database);
            statement.setString(2, table);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    throw new SQLException("ClickHouse 25.1 migration requires unfinished mutations to complete first");
                }
            }
        }
    }

    private static void awaitInserts(Connection connection, String database) throws SQLException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(5);
        try (PreparedStatement statement = connection.prepareStatement("SELECT count() FROM system.processes WHERE query_kind='Insert' AND (current_database=? OR position(query,?)>0)")) {
            statement.setString(1, database);
            statement.setString(2, database);
            while (true) {
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next() && result.getLong(1) == 0) {
                        return;
                    }
                }
                if (System.nanoTime() >= deadline) {
                    throw new SQLException("ClickHouse inserts did not finish after the 25.1 write fence was installed");
                }
                try {
                    Thread.sleep(100);
                }
                catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Interrupted while fencing ClickHouse inserts", exception);
                }
            }
        }
    }

    private static void copyMetadata(Connection connection, String source, String key, ClickHouseWriterRegistration writer) throws SQLException {
        String columns = ClickHouseLookupIndex.METADATA_COLUMNS;
        String targets = columns.replace("wid,x,y,z,", "lookup_wid,lookup_x,y,lookup_z,");
        String families = "lookup_kind=0 AND family IN(" + ClickHouseLookupIndex.FAMILIES + ")";
        String lower = null;
        int ranges = 0;
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger("CoreProtect");
        logger.info("ClickHouse 25.1: building lookup metadata; existing event payloads are retained.");
        while (true) {
            if (writer != null) {
                writer.verifyWriteOwnership(connection);
            }
            String after = lower == null ? "" : " PREWHERE " + key + ">" + lower + " AND " + keyPrefix(lower, true);
            String upper = null;
            try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(
                    "SELECT toString(" + key + ") FROM " + source + after + " WHERE " + families
                            + " ORDER BY " + key + " LIMIT 1 OFFSET 1000000 SETTINGS " + COPY_READ_SETTINGS)) {
                if (result.next()) {
                    upper = result.getString(1);
                }
            }
            String range = after;
            if (upper != null) {
                range += (range.isEmpty() ? " PREWHERE " : " AND ") + key + "<=" + upper + " AND " + keyPrefix(upper, false);
            }
            if (writer != null) {
                writer.verifyWriteOwnership(connection);
            }
            String sourceRows = source + " FINAL" + range + " WHERE " + families;
            execute(connection, "INSERT INTO " + source + " (" + targets + ",family,wid,x,z,lookup_kind,write_version) SELECT " + columns
                    + ",family,ifNull(user_id,0),0,0,1," + ClickHouseSchema.VERSION + " FROM " + sourceRows
                    + " SETTINGS " + COPY_READ_SETTINGS + ",max_insert_threads=1,max_block_size=8192,min_insert_block_size_rows=1000000,"
                    + "min_insert_block_size_bytes=0,max_bytes_before_external_sort=67108864,max_partitions_per_insert_block=0,optimize_on_insert=0,insert_deduplicate=0");
            ranges++;
            logger.info("ClickHouse 25.1: copied lookup metadata range " + ranges + ".");
            if (upper == null) {
                break;
            }
            lower = upper;
        }
        logger.info("ClickHouse 25.1: verifying lookup metadata.");
        String indexed = "(SELECT p.* REPLACE(p.lookup_wid AS wid,p.lookup_x AS x,p.lookup_z AS z) FROM " + source
                + " AS p WHERE p.lookup_kind=1)";
        if (!fingerprint(connection, source + " FINAL WHERE " + families, columns).equals(fingerprint(connection, indexed, columns))) {
            throw new SQLException("ClickHouse 25.1 lookup metadata verification failed; original data remains intact");
        }
    }

    private static String keyPrefix(String key, boolean lower) {
        String[] columns = {
                "family",
                "wid",
                "x",
                "z",
                "if(family IN ('database_lock','user','version'),0,time)",
                "rowid",
                "if(family='" + ClickHouseSchema.BATCH_RECEIPT_FAMILY + "',toString(batch_id),'')"
        };
        java.util.StringJoiner branches = new java.util.StringJoiner(" OR ", "(", ")");
        String equal = "";
        for (int index = 0; index < columns.length; index++) {
            String value = "tupleElement(" + key + "," + (index + 1) + ")";
            String operator = lower ? ">" : "<";
            if (index == columns.length - 1) {
                operator += "=";
            }
            branches.add("(" + equal + columns[index] + operator + value + ")");
            equal += columns[index] + "=" + value + " AND ";
        }
        return branches.toString();
    }

    private static void requireUniqueEvents(Connection connection, String table) throws SQLException {
        String sql = "SELECT family FROM " + table + " FINAL"
                + " WHERE lookup_kind=0 AND family IN(" + ClickHouseLookupIndex.FAMILIES + ")"
                + " GROUP BY family HAVING count()!=groupBitmap(rowid) LIMIT 1 SETTINGS " + COPY_READ_SETTINGS + ",max_block_size=8192";
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            if (result.next()) {
                throw new SQLException("ClickHouse 25.1 migration found conflicting event identities: " + result.getString(1));
            }
        }
    }

    private static Map<String, String> fingerprint(Connection connection, String source, String columns) throws SQLException {
        Map<String, String> result = new LinkedHashMap<>();
        String hash = "cityHash64(tuple(" + columns + "))";
        String sql = "SELECT family,count(),sum(" + hash + "),groupBitXor(" + hash + ") FROM " + source + " GROUP BY family ORDER BY family SETTINGS " + COPY_READ_SETTINGS + ",max_block_size=8192";
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                result.put(rows.getString(1), rows.getString(2) + ":" + rows.getString(3) + ":" + rows.getString(4));
            }
        }
        return result;
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String normalizeKey(String value) {
        String normalized = normalizeDefinition(value);
        int offset = 0;
        while ((offset = normalized.indexOf("if((", offset)) >= 0) {
            int open = offset + 3;
            int depth = 0;
            int close = -1;
            for (int index = open; index < normalized.length(); index++) {
                char character = normalized.charAt(index);
                if (character == '(') {
                    depth++;
                }
                else if (character == ')' && --depth == 0) {
                    close = index;
                    break;
                }
            }
            if (close < 0 || close + 1 >= normalized.length() || normalized.charAt(close + 1) != ',') {
                offset = open + 1;
                continue;
            }
            normalized = normalized.substring(0, open) + normalized.substring(open + 1, close) + normalized.substring(close + 1);
        }
        if (normalized.startsWith("tuple(") && normalized.endsWith(")")) {
            normalized = normalized.substring("tuple".length());
        }
        if (normalized.startsWith("(") && normalized.endsWith(")")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized;
    }

    private static String normalizeDefinition(String value) {
        return value == null ? "" : value.replaceAll("[\\s`]", "").toLowerCase(Locale.ROOT);
    }

    private static void addSignRollbackColumn(Statement statement, DatabaseType databaseType) throws SQLException {
        String table = ConfigHandler.prefix + "sign";
        String query = databaseType.isMySQL() ? "SHOW COLUMNS FROM " + table : "PRAGMA table_info('" + table + "')";
        String columnName = databaseType.isMySQL() ? "Field" : "name";
        try (ResultSet columns = statement.executeQuery(query)) {
            while (columns.next()) {
                if ("rolled_back".equalsIgnoreCase(columns.getString(columnName))) {
                    return;
                }
            }
        }
        catch (Exception ignored) {
        }
        String type = databaseType.isSQLite() ? "INTEGER" : "TINYINT";
        try {
            statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN rolled_back " + type + " DEFAULT 0");
        }
        catch (SQLException e) {
            if (!databaseType.isMySQL() || e.getErrorCode() != 1060) {
                throw e;
            }
        }
    }

    protected static boolean patchDuckDB(Statement statement) {
        try {
            addSignRollbackColumn(statement, DatabaseType.DUCKDB);
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static void widenMySQLArt(Statement statement) throws SQLException {
        String table = ConfigHandler.prefix + "art_map";
        String type = MySqlColumnPatch.type(statement, table, "art");
        if (type.equals("text") || type.equals("mediumtext") || type.equals("longtext")) {
            return;
        }
        if (!type.startsWith("varchar(") && !type.startsWith("char(") && !type.equals("tinytext")) {
            throw new SQLException("Unsupported MySQL " + table + ".art type: " + type);
        }
        MySqlColumnPatch.widen(statement, table, "art", type, "TEXT");
    }

    private static void widenMySQLSignText(Statement statement) throws SQLException {
        String table = ConfigHandler.prefix + "sign";
        Map<String, String> types = new LinkedHashMap<>();
        try (ResultSet columns = statement.executeQuery("SHOW COLUMNS FROM " + table + " WHERE Field LIKE 'line_%'")) {
            while (columns.next()) {
                types.put(columns.getString("Field").toLowerCase(Locale.ROOT), columns.getString("Type"));
            }
        }
        Map<String, String> changes = new LinkedHashMap<>();
        for (int line = 1; line <= 8; line++) {
            String column = "line_" + line;
            String existingType = types.get(column);
            if (existingType == null) {
                throw new SQLException("Missing MySQL column " + table + "." + column);
            }
            String type = existingType.toLowerCase(Locale.ROOT);
            if (type.equals("text") || type.equals("mediumtext") || type.equals("longtext")) {
                continue;
            }
            if (!type.startsWith("varchar(") && !type.startsWith("char(") && !type.equals("tinytext")) {
                throw new SQLException("Unsupported MySQL " + table + "." + column + " type: " + existingType);
            }
            changes.put(column, type);
        }
        MySqlColumnPatch.widen(statement, table, changes, "TEXT");
    }

    protected static boolean patch(Statement statement) {
        return new __2_25_1().apply(statement, Config.getGlobal().MYSQL ? DatabaseType.MYSQL : DatabaseType.SQLITE);
    }

}
