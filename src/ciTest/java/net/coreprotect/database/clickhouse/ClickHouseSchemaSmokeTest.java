package net.coreprotect.database.clickhouse;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

class ClickHouseSchemaSmokeTest {

    @Test
    void newEventTablesSortPrimaryAndLookupRowsSeparately() {
        String eventDdl = ClickHouseSchema.createStatements("history", "co_").get(3);

        assertTrue(eventDdl.contains("PRIMARY KEY " + ClickHouseSchema.EVENT_PRIMARY_KEY));
        assertTrue(eventDdl.contains("ORDER BY " + ClickHouseSchema.EVENT_SORTING_KEY));
        assertTrue(ClickHouseSchema.EVENT_SORTING_KEY.endsWith(",lookup_kind)"));
    }

    @Test
    void upgradedSortColumnMustBeMaterializedFromLookupKind() throws SQLException {
        String[][] expected = { { ClickHouseSchema.LOOKUP_KIND_KEY_COLUMN, ClickHouseSchema.LOOKUP_KIND_KEY_DEFINITION } };
        assertDoesNotThrow(() -> ClickHouseSchema.validateColumns(sortColumn("MATERIALIZED", "lookup_kind"), "co_event_data", expected));
        assertThrows(SQLException.class, () -> ClickHouseSchema.validateColumns(sortColumn("DEFAULT", "lookup_kind"), "co_event_data", expected));
        assertThrows(SQLException.class, () -> ClickHouseSchema.validateColumns(sortColumn("MATERIALIZED", "0"), "co_event_data", expected));
    }

    private ResultSet sortColumn(String kind, String expression) throws SQLException {
        ResultSet columns = mock(ResultSet.class);
        when(columns.next()).thenReturn(true, false);
        when(columns.getString(1)).thenReturn("lookup_kind_key");
        when(columns.getString(2)).thenReturn("UInt8");
        when(columns.getString(3)).thenReturn(kind);
        when(columns.getString(4)).thenReturn(expression);
        return columns;
    }
}
