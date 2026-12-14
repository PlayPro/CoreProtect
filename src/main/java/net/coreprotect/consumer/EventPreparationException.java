package net.coreprotect.consumer;

import java.io.InterruptedIOException;
import java.sql.DataTruncation;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLNonTransientException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.util.Locale;

import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.utility.Throwables;

public final class EventPreparationException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private final Object entry;

    public EventPreparationException(Object entry, Exception cause) {
        super("Failed to prepare consumer entry", cause);
        this.entry = entry;
    }

    public Object entry() {
        return entry;
    }

    public static EventPreparationException find(Throwable failure) {
        return (EventPreparationException) Throwables.find(failure, EventPreparationException.class::isInstance);
    }

    public boolean isPermanent(boolean columnar) {
        return isPermanent(columnar ? DatabaseType.CLICKHOUSE : DatabaseType.SQLITE);
    }

    public boolean isPermanent(DatabaseType databaseType) {
        return shouldLimitRetries(getCause(), databaseType);
    }

    public static boolean shouldLimitRetries(Throwable failure, DatabaseType databaseType) {
        if (failure == null) {
            return false;
        }
        RetryEvidence evidence = new RetryEvidence();
        boolean transientFailure = Throwables.anyMatch(failure, current -> {
            if (isTransientFailure(current, databaseType)) {
                return true;
            }
            if (current instanceof IllegalArgumentException
                    || current instanceof ClassCastException
                    || current instanceof NullPointerException
                    || current instanceof IndexOutOfBoundsException
                    || current instanceof ArithmeticException
                    || current instanceof DataTruncation
                    || (current instanceof SQLNonTransientException && !(current instanceof SQLNonTransientConnectionException))
                    || (current instanceof SQLException && isPermanentSqlFailure((SQLException) current, databaseType))) {
                evidence.permanent = true;
            }
            evidence.sqlFailure |= current instanceof SQLException;
            return false;
        });
        if (transientFailure) {
            return false;
        }
        return evidence.permanent || !evidence.sqlFailure;
    }

    private static boolean isTransientFailure(Throwable failure, DatabaseType databaseType) {
        if (failure instanceof SQLNonTransientConnectionException
                || failure instanceof SQLTransientException
                || failure instanceof SQLRecoverableException
                || failure instanceof InterruptedException
                || failure instanceof InterruptedIOException) {
            return true;
        }
        if (failure instanceof SQLException) {
            SQLException sql = (SQLException) failure;
            String sqlState = sql.getSQLState();
            if (sqlState != null && (sqlState.startsWith("08") || sqlState.startsWith("40")
                    || sqlState.startsWith("HYT") || sqlState.equals("57014"))) {
                return true;
            }
            if (databaseType == DatabaseType.SQLITE) {
                return Process.isSqliteBusyException(sql);
            }
            if (databaseType == DatabaseType.DUCKDB) {
                return isDuckDBTransientOrFatalFailure(sql);
            }
            return databaseType == DatabaseType.MYSQL && (sql.getErrorCode() == 1205 || sql.getErrorCode() == 1213);
        }
        return false;
    }

    private static boolean isPermanentSqlFailure(SQLException failure, DatabaseType databaseType) {
        String state = failure.getSQLState();
        if (state != null && (state.startsWith("22") || state.startsWith("23"))) {
            return true;
        }
        int code = failure.getErrorCode();
        if (databaseType == DatabaseType.SQLITE) {
            int result = code & 0xff;
            return result == 18 || result == 19 || result == 20;
        }
        if (databaseType == DatabaseType.MYSQL) {
            return code == 1265 || code == 1366;
        }
        if (databaseType == DatabaseType.CLICKHOUSE) {
            return code == 497;
        }
        if (databaseType == DatabaseType.DUCKDB && failure.getMessage() != null) {
            return isDuckDBPermanentMessage(failure.getMessage());
        }
        return false;
    }

    private static boolean isDuckDBTransientOrFatalFailure(SQLException failure) {
        String rawMessage = failure.getMessage();
        if (rawMessage == null) {
            return false;
        }
        String normalized = rawMessage.stripLeading().toLowerCase(Locale.ROOT);
        String payload = extractDuckDBAppenderPayload(normalized);
        if (isDuckDBTransientOrFatalPrefix(normalized)
                || (payload != null && isDuckDBTransientOrFatalPrefix(payload))) {
            return true;
        }
        if (isUnambiguousDuckDBPermanent(normalized, payload)) {
            return false;
        }
        return isDuckDBTransientOrFatalContains(normalized)
                || (payload != null && isDuckDBTransientOrFatalContains(payload));
    }

    private static boolean isDuckDBPermanentMessage(String rawMessage) {
        String normalized = rawMessage.stripLeading().toLowerCase(Locale.ROOT);
        String payload = extractDuckDBAppenderPayload(normalized);
        if (isDuckDBTransientOrFatalPrefix(normalized)
                || (payload != null && isDuckDBTransientOrFatalPrefix(payload))) {
            return false;
        }
        return isUnambiguousDuckDBPermanent(normalized, payload);
    }

    private static boolean isUnambiguousDuckDBPermanent(String normalized, String payload) {
        if (isDuckDBPermanentPrefix(normalized)) {
            return true;
        }
        return payload != null && (isDuckDBPermanentPrefix(payload) || isDuckDBAppenderPermanentPayload(payload));
    }

    private static String extractDuckDBAppenderPayload(String normalizedMessage) {
        if (normalizedMessage.startsWith("failed to append:")) {
            return normalizedMessage.substring("failed to append:".length()).stripLeading();
        }
        if (!normalizedMessage.startsWith("appender error,")) {
            return null;
        }
        int messageIndex = normalizedMessage.indexOf("', message:");
        int prefixLength = "', message:".length();
        if (messageIndex < 0) {
            messageIndex = normalizedMessage.indexOf(", message:");
            prefixLength = ", message:".length();
        }
        if (messageIndex < 0) {
            return null;
        }
        String payload = normalizedMessage.substring(messageIndex + prefixLength).stripLeading();
        if (payload.startsWith("failed to append:")) {
            payload = payload.substring("failed to append:".length()).stripLeading();
        }
        return payload;
    }

    private static boolean isDuckDBTransientOrFatalPrefix(String text) {
        return text.startsWith("fatal error:")
                || text.startsWith("io error:")
                || text.startsWith("connection error:")
                || text.startsWith("serialization error:")
                || text.startsWith("interrupt error:")
                || text.startsWith("internal error:")
                || text.startsWith("binder error:")
                || text.startsWith("catalog error:")
                || text.startsWith("transactioncontext error:")
                || text.startsWith("out of memory error")
                || text.startsWith("failed to rollback transaction")
                || text.startsWith("database has been invalidated")
                || text.startsWith("database must be restarted")
                || text.startsWith("failed to pin block")
                || text.startsWith("connection was closed")
                || text.startsWith("statement was closed")
                || text.startsWith("connection has already been closed")
                || text.startsWith("appender was closed")
                || text.startsWith("appender is closed")
                || text.startsWith("appender: attempting to flush data to a closed connection")
                || text.startsWith("invalid appender")
                || text.startsWith("duckdb_appender_create_ext error")
                || text.startsWith("cannot create data chunk")
                || text.startsWith("could not set lock")
                || text.startsWith("conflicting lock")
                || text.startsWith("database is locked")
                || text.startsWith("write-write conflict")
                || text.startsWith("transaction conflict")
                || text.startsWith("failed to scan dictionary string")
                || text.startsWith("in deserializedeletes");
    }

    private static boolean isDuckDBTransientOrFatalContains(String text) {
        return text.contains("database has been invalidated")
                || text.contains("database must be restarted")
                || text.contains("failed to rollback transaction")
                || text.contains("out of memory error")
                || text.contains("failed to pin block")
                || text.contains("appears to be corrupted")
                || text.contains("corrupted file")
                || text.contains("write-write conflict")
                || text.contains("transaction conflict")
                || text.contains("conflict on update")
                || text.contains("connection has already been closed")
                || text.contains("connection was closed")
                || text.contains("statement was closed")
                || text.contains("closed connection")
                || text.contains("appender was closed")
                || text.contains("appender is closed")
                || text.contains("invalid appender")
                || text.contains("duckdb_appender_create_ext error")
                || text.contains("cannot create data chunk")
                || text.contains("could not set lock")
                || text.contains("conflicting lock")
                || text.contains("database is locked")
                || text.contains("failed to scan dictionary string")
                || text.contains("in deserializedeletes")
                || text.contains("fatal error:")
                || text.contains("io error:")
                || text.contains("connection error:")
                || text.contains("serialization error:")
                || text.contains("interrupt error:")
                || text.contains("internal error:")
                || text.contains("binder error:")
                || text.contains("catalog error:")
                || text.contains("transactioncontext error:");
    }

    private static boolean isDuckDBPermanentPrefix(String text) {
        return text.startsWith("constraint error:")
                || text.startsWith("conversion error:")
                || text.startsWith("out of range error:")
                || text.startsWith("specified biginteger value is out of range");
    }

    private static boolean isDuckDBAppenderPermanentPayload(String payload) {
        return payload.startsWith("check constraint failed")
                || payload.startsWith("not null constraint failed")
                || payload.startsWith("primary key or unique constraint violation")
                || payload.startsWith("violates foreign key constraint")
                || (payload.startsWith("duplicate key ") && payload.contains(" constraint"))
                || payload.startsWith("invalid column type")
                || payload.startsWith("invalid type:")
                || payload.startsWith("invalid object type for ")
                || payload.startsWith("invalid enum value specified:")
                || payload.startsWith("could not convert ")
                || payload.startsWith("unimplemented type for cast")
                || payload.startsWith("invalid decimal ")
                || payload.startsWith("invalid array")
                || payload.startsWith("invalid list")
                || payload.startsWith("invalid map")
                || payload.startsWith("invalid struct")
                || payload.startsWith("invalid union")
                || payload.startsWith("specified union field not found")
                || payload.startsWith("all columns must be appended to before calling 'endrow'")
                || payload.startsWith("specified biginteger value is out of range")
                || (payload.startsWith("casting value ") && payload.contains("out of range"))
                || payload.startsWith("unsupported number of days:");
    }

    private static final class RetryEvidence {
        private boolean permanent;
        private boolean sqlFailure;
    }
}
