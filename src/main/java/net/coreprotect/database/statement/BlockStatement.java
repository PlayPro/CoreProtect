package net.coreprotect.database.statement;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.serialize.BlockMetaCodec;

public class BlockStatement {

    private BlockStatement() {
        throw new IllegalStateException("Database class");
    }

    public static void insert(ConsumerWriteBatch batch, int batchCount, int time, int id, int wid, int x, int y, int z, int type, int data, List<Object> meta, String blockData, int action, int rolledBack) {
        insertChecked(batch, batchCount, time, id, wid, x, y, z, type, data, meta, blockData, action, rolledBack);
    }

    public static boolean insertChecked(ConsumerWriteBatch batch, int batchCount, int time, int id, int wid, int x, int y, int z, int type, int data, List<Object> meta, String blockData, int action, int rolledBack) {
        try {
            byte[] bBlockData = BlockUtils.stringToByteData(blockData, type);
            byte[] byteData = serializeMetadata(meta);
            batch.addBlock(batchCount, time, id, wid, x, y, z, type, data, byteData, bBlockData, action, rolledBack);
            return true;
        }
        catch (Exception e) {
            Database.handleWriteFailure(e);
            return false;
        }
    }

    public static long insertImmediate(ConsumerWriteBatch batch, int time, int id, int wid, int x, int y, int z, int type, int data, List<Object> meta, String blockData, int action, int rolledBack) throws Exception {
        byte[] bBlockData = BlockUtils.stringToByteData(blockData, type);
        byte[] byteData = serializeMetadata(meta);
        return batch.addBlockReturningId(time, id, wid, x, y, z, type, data, byteData, bBlockData, action, rolledBack);
    }

    public static Map<Long, Integer> loadTypesByRowIds(Connection connection, Collection<Long> rowIds) throws SQLException {
        Map<Long, Integer> types = new HashMap<>();
        String query = "SELECT rowid AS id,type FROM " + ConfigHandler.prefix + "block WHERE rowid";
        StatementBatches.selectIn(connection, query, rowIds, PreparedStatement::setLong, row -> {
            int type = row.getInt("type");
            if (!row.wasNull()) {
                types.put(row.getLong("id"), type);
            }
        });
        return types;
    }

    public static byte[] serializeMetadata(List<Object> metadata) {
        return serializeMetadata(metadata, ConfigHandler.databaseType);
    }

    public static byte[] serializeMetadata(List<Object> metadata, DatabaseType databaseType) {
        if (metadata == null) {
            return null;
        }
        try {
            return serializeMetadataStrict(metadata, databaseType);
        }
        catch (Exception exception) {
            if (databaseType.isColumnar()) {
                throw new IllegalArgumentException("Unable to encode " + databaseType.getDisplayName() + " block metadata", exception);
            }
            ErrorReporter.report(exception, ConfigHandler.EDITION_BRANCH.contains("-dev"));
            return null;
        }
    }

    public static byte[] transcodeMetadata(byte[] metadata, DatabaseType targetType) throws Exception {
        if (metadata == null) {
            return null;
        }
        byte[] canonical = BlockMetaCodec.isEncoded(metadata) ? BlockMetaCodec.canonicalize(metadata) : BlockMetaCodec.fromLegacy(metadata);
        return targetType.isColumnar() ? canonical : BlockMetaCodec.toLegacy(canonical);
    }

    public static List<Object> deserializeMetadata(byte[] metadata) {
        if (metadata == null) {
            return null;
        }
        try {
            return deserializeMetadataStrict(metadata);
        }
        catch (Exception exception) {
            ErrorReporter.report(exception);
            return null;
        }
    }

    private static byte[] serializeMetadataStrict(List<Object> metadata, DatabaseType databaseType) {
        if (databaseType.isColumnar()) {
            return BlockMetaCodec.encode(metadata);
        }
        byte[] result = ItemUtils.convertByteData(metadata);
        if (result == null) {
            throw new IllegalArgumentException("Unable to serialize legacy block metadata");
        }
        return result;
    }

    private static List<Object> deserializeMetadataStrict(byte[] metadata) throws Exception {
        return BlockMetaCodec.isEncoded(metadata) ? BlockMetaCodec.decode(metadata) : BlockMetaCodec.decodeLegacy(metadata);
    }
}
