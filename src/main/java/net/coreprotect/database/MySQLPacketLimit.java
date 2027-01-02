package net.coreprotect.database;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Sizes batched MySQL inserts so that they stay within max_allowed_packet.
 * <p>
 * Connector/J is meant to split rewritten batches itself, but since 8.0.29 it counts any byte[] in a server-prepared statement as about 20 bytes. It also sizes a batch for the binary protocol before falling back to longer escaped text, which happens above 65,535 placeholders. The sizes here hold for both protocols.
 */
public final class MySQLPacketLimit {

    // Covers the packet header and the statement text outside of the row values.
    private static final int STATEMENT_RESERVE = 4096;
    // Covers a number or null in either protocol, with its type and separator.
    private static final int COLUMN_SIZE = 28;
    private static final int ROW_OVERHEAD = 8;
    private static final int VALUE_OVERHEAD = 12;

    private MySQLPacketLimit() {
        throw new IllegalStateException("Database class");
    }

    /**
     * Returns the total row size that one statement can hold on this connection.
     */
    public static long maximumBatchSize(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery("SELECT @@SESSION.max_allowed_packet")) {
            if (!resultSet.next()) {
                throw new SQLException("MySQL did not report max_allowed_packet");
            }
            long limit = resultSet.getLong(1);
            // Connector/J reports its own packet limit here, which can be lower than the server's.
            int driverLimit = statement.getMaxFieldSize();
            return (driverLimit > 0 ? Math.min(limit, driverLimit) : limit) - STATEMENT_RESERVE;
        }
    }

    /**
     * Returns the most space a row can need. Only byte[] and String values add to the size, so others can be left out.
     */
    public static long rowSize(int columnCount, Object... values) {
        long size = ROW_OVERHEAD + (long) columnCount * COLUMN_SIZE;
        for (Object value : values) {
            if (value instanceof byte[]) {
                // Hexadecimal and backslash escapes can both double the length.
                size += VALUE_OVERHEAD + 2L * ((byte[]) value).length;
            }
            else if (value instanceof String) {
                // A character needs at most three bytes in UTF-8, or two when escaped.
                size += VALUE_OVERHEAD + 3L * ((String) value).length();
            }
        }
        return size;
    }

}
