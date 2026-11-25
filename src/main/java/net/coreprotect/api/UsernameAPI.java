package net.coreprotect.api;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.coreprotect.api.result.UsernameResult;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.DatabaseUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.StringUtils;

/**
 * Provides API methods for username history lookups.
 */
public class UsernameAPI {

    private UsernameAPI() {
        throw new IllegalStateException("API class");
    }

    public static List<UsernameResult> performLookup(String user, int offset) {
        return performLookup(LookupOptions.builder().user(user).time(Math.max(0, offset)).build());
    }

    public static List<UsernameResult> performLookup(LookupOptions options) {
        List<UsernameResult> result = new ArrayList<>();

        if (!Config.getGlobal().API_ENABLED) {
            return result;
        }

        if (options == null) {
            options = LookupOptions.builder().build();
        }

        if (CoreProtectRuntime.isReadGated() && !CoreProtectRuntime.active().canAcquireUnscopedRead()) {
            return result;
        }

        try (Connection connection = CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(false, 1000))) {
            if (connection == null) {
                return result;
            }

            Set<String> uuids = getUuids(connection, options.getUser());
            if (uuids == null) {
                return result;
            }

            Set<String> includedUuids = getUuids(connection, options.getUsers());
            if (includedUuids != null && includedUuids.isEmpty() && !options.getUsers().isEmpty()) {
                return result;
            }

            Set<String> excludedUuids = getUuids(connection, options.getExcludeUsers());
            if (excludedUuids == null) {
                return result;
            }

            long nowSeconds = System.currentTimeMillis() / 1000L;
            int checkTime = 0;
            if (options.getTimeSeconds() > 0L) {
                checkTime = LookupFilter.clampToInt(Math.max(0L, nowSeconds - options.getTimeSeconds()));
            }
            Integer checkEndTime = null;
            if (options.getEndTime() > 0L) {
                checkEndTime = Integer.valueOf(LookupFilter.clampToInt(Math.max(0L, nowSeconds - options.getEndTime())));
            }

            StringBuilder query = new StringBuilder("SELECT time,uuid," + ConfigHandler.databaseType.getUserColumn() + " FROM ");
            query.append(ConfigHandler.prefix).append("username_log WHERE time > ?");
            if (checkEndTime != null) {
                query.append(" AND time <= ?");
            }
            appendUuidFilter(query, uuids, false);
            appendUuidFilter(query, includedUuids, false);
            appendUuidFilter(query, excludedUuids, true);
            query.append(" ORDER BY ").append(ConfigHandler.getDescendingEventOrder());
            if (options.hasLimit()) {
                query.append(" LIMIT ").append(options.getLimitCount()).append(" OFFSET ").append(options.getLimitOffset());
            }

            try (PreparedStatement statement = connection.prepareStatement(query.toString())) {
                int parameterIndex = 1;
                statement.setInt(parameterIndex++, checkTime);
                if (checkEndTime != null) {
                    statement.setInt(parameterIndex++, checkEndTime);
                }
                for (String uuid : uuids) {
                    statement.setString(parameterIndex++, uuid);
                }
                if (includedUuids != null) {
                    for (String uuid : includedUuids) {
                        statement.setString(parameterIndex++, uuid);
                    }
                }
                for (String uuid : excludedUuids) {
                    statement.setString(parameterIndex++, uuid);
                }

                try (ResultSet results = statement.executeQuery()) {
                    while (results.next()) {
                        result.add(parseUsernameResult(connection, results));
                    }
                }
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }

        return result;
    }

    private static void appendUuidFilter(StringBuilder query, Set<String> uuids, boolean excluded) {
        if (uuids == null || uuids.isEmpty()) {
            return;
        }
        query.append(excluded ? " AND uuid NOT IN (" : " AND uuid IN (");
        for (int index = 0; index < uuids.size(); index++) {
            if (index > 0) {
                query.append(",");
            }
            query.append("?");
        }
        query.append(")");
    }

    private static Set<String> getUuids(Connection connection, String user) throws Exception {
        Set<String> result = new LinkedHashSet<>();

        if (user == null || user.isEmpty() || user.equalsIgnoreCase("#global")) {
            return result;
        }

        String normalizedUser = StringUtils.normalizeUsername(user);
        String userMatch = DatabaseUtils.caseInsensitiveEquals(ConfigHandler.databaseType.getUserColumn());
        for (String table : List.of("user", "username_log")) {
            try (PreparedStatement statement = connection.prepareStatement("SELECT uuid FROM " + ConfigHandler.prefix + table + " WHERE " + userMatch)) {
                statement.setString(1, normalizedUser);
                try (ResultSet results = statement.executeQuery()) {
                    while (results.next()) {
                        String uuid = UserStatement.normalizeUuid(results.getString("uuid"));
                        if (uuid != null) {
                            result.add(uuid);
                        }
                    }
                }
            }
        }

        if (looksLikeUuid(user)) {
            result.add(user);
        }

        return result.isEmpty() ? null : result;
    }

    private static Set<String> getUuids(Connection connection, List<String> users) throws Exception {
        Set<String> result = new LinkedHashSet<>();
        for (String user : users) {
            Set<String> matches = getUuids(connection, user);
            if (matches != null) {
                if (matches.isEmpty()) {
                    // An empty name or #global matches every user.
                    return null;
                }
                result.addAll(matches);
            }
        }
        return result;
    }

    private static boolean looksLikeUuid(String value) {
        return value.length() == 36 && value.charAt(8) == '-' && value.charAt(13) == '-' && value.charAt(18) == '-' && value.charAt(23) == '-';
    }

    private static UsernameResult parseUsernameResult(Connection connection, ResultSet results) throws Exception {
        String uuid = results.getString("uuid");
        String username = results.getString("user");
        String player = UserStatement.getNameByUuid(connection, uuid);
        if (player == null) {
            player = username;
        }

        return new UsernameResult(results.getLong("time"), uuid, username, player);
    }
}
