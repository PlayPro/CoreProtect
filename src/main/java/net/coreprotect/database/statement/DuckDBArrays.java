package net.coreprotect.database.statement;

import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public final class DuckDBArrays implements AutoCloseable {
    private final Connection connection;
    private final List<Array> arrays = new ArrayList<>();

    public DuckDBArrays(Connection connection) {
        this.connection = connection;
    }

    public Array create(String type, Object[] values) throws SQLException {
        Array array = connection.createArrayOf(type, values);
        arrays.add(array);
        return array;
    }

    @Override
    public void close() {
        for (Array array : arrays) {
            try {
                array.free();
            }
            catch (SQLException ignored) {
            }
        }
        arrays.clear();
    }
}
