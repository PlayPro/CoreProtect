package net.coreprotect.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import org.junit.jupiter.api.Test;

class RelationalConsumerWriteBatchTest {

    private final PreparedStatement insert = mock(PreparedStatement.class);

    @Test
    void mysqlBatchesAreSplitBeforeTheyExceedThePacketLimit() throws Exception {
        // Each row can need just over 10,000 bytes, so 419 fit in 4 MiB.
        addContainers(DatabaseType.MYSQL, 420, new byte[4700]);
        verify(insert, times(420)).addBatch();
        verify(insert, times(1)).executeBatch();
    }

    @Test
    void otherBatchesAreNotSplitBySize() throws Exception {
        addContainers(DatabaseType.SQLITE, 999, new byte[4700]);
        verify(insert, never()).executeBatch();
    }

    @Test
    void rowSizeCoversEscapedValues() {
        assertEquals(8 + 28 * 3 + 12 + 2 * 100 + 12 + 3 * 10, MySQLPacketLimit.rowSize(3, 1, new byte[100], "0123456789"));
        assertEquals(8 + 28 * 2, MySQLPacketLimit.rowSize(2, null, null));
    }

    private void addContainers(DatabaseType databaseType, int rows, byte[] metadata) throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet packetLimit = mock(ResultSet.class);
        when(connection.createStatement()).thenReturn(statement);
        when(connection.prepareStatement(anyString())).thenReturn(insert);
        when(statement.executeQuery("SELECT @@SESSION.max_allowed_packet")).thenReturn(packetLimit);
        when(packetLimit.next()).thenReturn(true);
        when(packetLimit.getLong(1)).thenReturn(4194304L);
        try (RelationalConsumerWriteBatch batch = new RelationalConsumerWriteBatch(connection, databaseType)) {
            for (int row = 0; row < rows; row++) {
                batch.addContainer(row, 0, 1, 1, row, 64, 0, 1, 0, 1, metadata, 1, 0);
            }
        }
    }

}
