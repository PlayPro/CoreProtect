package net.coreprotect.api;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;

import net.coreprotect.api.result.ItemResult;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.DatabaseUtils;

/**
 * Provides API methods for world item transaction lookups.
 */
public class ItemAPI {

    private ItemAPI() {
        throw new IllegalStateException("API class");
    }

    public static List<ItemResult> performLookup(LookupOptions options) {
        return LookupFilter.execute(options, (connection, filter, selected, result) -> {
            StringBuilder query = new StringBuilder("SELECT time," + ConfigHandler.databaseType.getUserColumn() + ",wid,x,y,z,type,data,amount,action,rolled_back FROM ");
            query.append(filter.table(connection, "item", "")).append(' ');
            if (filter.hasLocation() && !ConfigHandler.databaseType.isDuckDB()) {
                query.append(WorldUtils.getWidIndex("item"));
            }
            filter.appendWhere(query);
            filter.appendRollbackWhere(query, "", true);
            filter.appendMaterialWhere(query);
            if (selected.getItemActions().isEmpty()) {
                query.append(" AND action NOT IN (")
                        .append(ItemTransactionActions.BREAK).append(",")
                        .append(ItemTransactionActions.DESTROY).append(",")
                        .append(ItemTransactionActions.CREATE).append(",")
                        .append(ItemTransactionActions.SELL).append(",")
                        .append(ItemTransactionActions.BUY).append(")");
            }
            else {
                LookupFilter.appendActionWhere(query, "", selected.getItemActions().stream().mapToInt(ItemAction::id).toArray());
            }
            query.append(" ORDER BY ").append(ConfigHandler.getDescendingEventOrder());
            filter.appendLimit(query);

            try (PreparedStatement statement = connection.prepareStatement(query.toString())) {
                filter.bind(statement);

                try (ResultSet results = statement.executeQuery()) {
                    while (results.next()) {
                        result.add(parseItemResult(connection, results));
                    }
                }
            }
        });
    }

    private static ItemResult parseItemResult(Connection connection, ResultSet results) throws Exception {
        int userId = results.getInt("user");
        String username = UserStatement.getName(connection, userId);

        return new ItemResult(
                results.getLong("time"), username, WorldUtils.getWorldName(results.getInt("wid")),
                results.getInt("x"), results.getInt("y"), results.getInt("z"),
                results.getInt("type"), results.getInt("amount"), DatabaseUtils.getBytes(results, "data"),
                results.getInt("action"), results.getInt("rolled_back")
        );
    }
}
