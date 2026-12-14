package net.coreprotect.database;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public final class DatabaseMappingCache {

    public static final int BLOCK_DATA_LIMIT = 16_384;

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private final CommittedMappings committed = new CommittedMappings();

    public Integer id(String prefix, String table, String key) {
        if (key == null) {
            return null;
        }
        return committed.ids.get(new MappingKey(prefix, table, key));
    }

    public String name(String prefix, String table, int id) {
        if (id <= 0) {
            return null;
        }
        return committed.names.get(new IdKey(prefix, table, id));
    }

    public Integer dataId(String prefix, String table, String sha256Hex) {
        return committed.dataId(prefix, table, sha256Hex);
    }

    public String dataValue(String prefix, String table, int id) {
        return committed.dataValue(prefix, table, id);
    }

    public Integer dataValueId(String prefix, String table, String value) {
        return committed.dataValueId(prefix, table, value);
    }

    public void put(String prefix, String table, String key, int id) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(key, "key");
        if (id <= 0) {
            return;
        }
        committed.putMapping(new MappingKey(prefix, table, key), id);
    }

    public void putData(String prefix, String table, String sha256Hex, int id) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(sha256Hex, "sha256Hex");
        if (id <= 0) {
            return;
        }
        committed.putData(prefix, table, sha256Hex, id, null);
    }

    public void putData(String prefix, String table, String sha256Hex, int id, String value) {
        Objects.requireNonNull(table, "table");
        if (id <= 0 || (sha256Hex == null && value == null)) {
            return;
        }
        committed.putData(prefix, table, sha256Hex, id, value);
    }

    public void putData(String prefix, String table, int id, String value) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(value, "value");
        if (id <= 0) {
            return;
        }
        committed.putData(prefix, table, sha256Hex(value), id, value);
    }

    public void putDataValue(String prefix, String table, int id, String value) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(value, "value");
        if (id <= 0) {
            return;
        }
        committed.putData(prefix, table, null, id, value);
    }

    public void invalidate(String prefix) {
        committed.invalidate(normalizePrefix(prefix));
    }

    public void invalidate(String prefix, String table) {
        Objects.requireNonNull(table, "table");
        committed.invalidate(normalizePrefix(prefix), table);
    }

    public void clear() {
        committed.clear();
    }

    public TransactionStaging beginTransaction() {
        return new TransactionStaging(committed);
    }

    public static String sha256Hex(String value) {
        Objects.requireNonNull(value, "value");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[hash.length * 2];
            for (int index = 0; index < hash.length; index++) {
                int unsigned = hash[index] & 0xFF;
                hex[index * 2] = HEX_DIGITS[unsigned >>> 4];
                hex[index * 2 + 1] = HEX_DIGITS[unsigned & 0x0F];
            }
            return new String(hex);
        }
        catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 MessageDigest is unavailable", exception);
        }
    }

    private static String normalizePrefix(String prefix) {
        return prefix == null ? "" : prefix;
    }

    public static final class TransactionStaging {

        private final CommittedMappings committed;
        private final Map<MappingKey, Integer> pendingIds = new HashMap<>();
        private final Map<IdKey, String> pendingNames = new HashMap<>();
        private final Map<DataKey, Integer> pendingDataIds = new HashMap<>();
        private final Map<IdKey, String> pendingDataValues = new HashMap<>();
        private final List<StagedEntry> stagedLog = new ArrayList<>();

        private TransactionStaging(CommittedMappings committed) {
            this.committed = committed;
        }

        public synchronized Integer id(String prefix, String table, String key) {
            if (key == null) {
                return null;
            }
            MappingKey mappingKey = new MappingKey(prefix, table, key);
            Integer pending = pendingIds.get(mappingKey);
            Integer existing = committed.ids.get(mappingKey);
            if (pending == null) {
                return existing;
            }
            return existing == null ? pending : Math.min(pending.intValue(), existing.intValue());
        }

        public synchronized String name(String prefix, String table, int id) {
            if (id <= 0) {
                return null;
            }
            IdKey idKey = new IdKey(prefix, table, id);
            String pending = pendingNames.get(idKey);
            return pending != null ? pending : committed.names.get(idKey);
        }

        public synchronized Integer dataId(String prefix, String table, String sha256Hex) {
            if (sha256Hex == null) {
                return null;
            }
            DataKey dataKey = new DataKey(prefix, table, sha256Hex);
            Integer pending = pendingDataIds.get(dataKey);
            return pending != null ? pending : committed.dataId(prefix, table, sha256Hex);
        }

        public synchronized String dataValue(String prefix, String table, int id) {
            if (id <= 0) {
                return null;
            }
            IdKey idKey = new IdKey(prefix, table, id);
            String pending = pendingDataValues.get(idKey);
            return pending != null ? pending : committed.dataValue(prefix, table, id);
        }

        public synchronized void put(String prefix, String table, String key, int id) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(key, "key");
            if (id <= 0) {
                return;
            }
            StagedEntry entry = StagedEntry.mapping(normalizePrefix(prefix), table, key, id);
            stagedLog.add(entry);
            applyPending(entry);
        }

        public synchronized void putData(String prefix, String table, String sha256Hex, int id) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(sha256Hex, "sha256Hex");
            if (id <= 0) {
                return;
            }
            StagedEntry entry = StagedEntry.data(normalizePrefix(prefix), table, sha256Hex, id, null);
            stagedLog.add(entry);
            applyPending(entry);
        }

        public synchronized void putData(String prefix, String table, String sha256Hex, int id, String value) {
            Objects.requireNonNull(table, "table");
            if (id <= 0 || (sha256Hex == null && value == null)) {
                return;
            }
            StagedEntry entry = StagedEntry.data(normalizePrefix(prefix), table, sha256Hex, id, value);
            stagedLog.add(entry);
            applyPending(entry);
        }

        public synchronized void putData(String prefix, String table, int id, String value) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(value, "value");
            if (id <= 0) {
                return;
            }
            StagedEntry entry = StagedEntry.data(normalizePrefix(prefix), table, sha256Hex(value), id, value);
            stagedLog.add(entry);
            applyPending(entry);
        }

        public synchronized void putDataValue(String prefix, String table, int id, String value) {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(value, "value");
            if (id <= 0) {
                return;
            }
            StagedEntry entry = StagedEntry.data(normalizePrefix(prefix), table, null, id, value);
            stagedLog.add(entry);
            applyPending(entry);
        }

        public synchronized int mark() {
            return stagedLog.size();
        }

        public synchronized void rollbackTo(int mark) {
            if (mark < 0 || mark > stagedLog.size()) {
                throw new IllegalArgumentException("Invalid savepoint mark: " + mark);
            }
            if (mark == stagedLog.size()) {
                return;
            }
            stagedLog.subList(mark, stagedLog.size()).clear();
            clearPendingMaps();
            for (int index = 0; index < stagedLog.size(); index++) {
                applyPending(stagedLog.get(index));
            }
        }

        public synchronized void commit() {
            for (int index = 0; index < stagedLog.size(); index++) {
                StagedEntry entry = stagedLog.get(index);
                if (entry.kind == StagedKind.MAPPING) {
                    committed.putMapping(new MappingKey(entry.prefix, entry.table, entry.keyOrHash), entry.id);
                }
                else {
                    committed.putData(entry.prefix, entry.table, entry.keyOrHash, entry.id, entry.value);
                }
            }
            stagedLog.clear();
            clearPendingMaps();
        }

        public synchronized void rollback() {
            stagedLog.clear();
            clearPendingMaps();
        }

        public synchronized boolean isEmpty() {
            return stagedLog.isEmpty();
        }

        public synchronized int size() {
            return stagedLog.size();
        }

        private void applyPending(StagedEntry entry) {
            if (entry.kind == StagedKind.MAPPING) {
                MappingKey mappingKey = new MappingKey(entry.prefix, entry.table, entry.keyOrHash);
                pendingIds.merge(mappingKey, entry.id, Math::min);
                pendingNames.put(new IdKey(entry.prefix, entry.table, entry.id), entry.keyOrHash);
            }
            else {
                if (entry.keyOrHash != null) {
                    pendingDataIds.put(new DataKey(entry.prefix, entry.table, entry.keyOrHash), entry.id);
                }
                if (entry.value != null) {
                    pendingDataValues.put(new IdKey(entry.prefix, entry.table, entry.id), entry.value);
                }
            }
        }

        private void clearPendingMaps() {
            pendingIds.clear();
            pendingNames.clear();
            pendingDataIds.clear();
            pendingDataValues.clear();
        }
    }

    private enum StagedKind {
        MAPPING,
        DATA
    }

    private static final class StagedEntry {

        private final StagedKind kind;
        private final String prefix;
        private final String table;
        private final String keyOrHash;
        private final int id;
        private final String value;

        private StagedEntry(StagedKind kind, String prefix, String table, String keyOrHash, int id, String value) {
            this.kind = kind;
            this.prefix = prefix;
            this.table = table;
            this.keyOrHash = keyOrHash;
            this.id = id;
            this.value = value;
        }

        private static StagedEntry mapping(String prefix, String table, String key, int id) {
            return new StagedEntry(StagedKind.MAPPING, prefix, table, key, id, null);
        }

        private static StagedEntry data(String prefix, String table, String sha256Hex, int id, String value) {
            return new StagedEntry(StagedKind.DATA, prefix, table, sha256Hex, id, value);
        }
    }

    private static final class CommittedMappings {

        private final Map<MappingKey, Integer> ids = new ConcurrentHashMap<>();
        private final Map<IdKey, String> names = new ConcurrentHashMap<>();
        private final Object dataLock = new Object();
        private final Map<IdKey, DataKey> dataKeysById = new HashMap<>();
        private final Map<ValueKey, Integer> dataValueIds = new HashMap<>();
        private final Map<DataKey, Integer> dataIds = new LinkedHashMap<DataKey, Integer>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<DataKey, Integer> eldest) {
                if (size() > BLOCK_DATA_LIMIT) {
                    Integer evictedId = eldest.getValue();
                    if (evictedId != null) {
                        DataKey key = eldest.getKey();
                        dataKeysById.remove(new IdKey(key.prefix, key.table, evictedId.intValue()), key);
                    }
                    return true;
                }
                return false;
            }
        };
        private final Map<IdKey, String> dataValues = new LinkedHashMap<IdKey, String>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<IdKey, String> eldest) {
                if (size() > BLOCK_DATA_LIMIT) {
                    String evictedValue = eldest.getValue();
                    if (evictedValue != null) {
                        IdKey key = eldest.getKey();
                        dataValueIds.remove(new ValueKey(key.prefix, key.table, evictedValue), Integer.valueOf(key.id));
                    }
                    return true;
                }
                return false;
            }
        };

        private Integer dataId(String prefix, String table, String sha256Hex) {
            if (sha256Hex == null) {
                return null;
            }
            DataKey key = new DataKey(prefix, table, sha256Hex);
            synchronized (dataLock) {
                return dataIds.get(key);
            }
        }

        private String dataValue(String prefix, String table, int id) {
            if (id <= 0) {
                return null;
            }
            IdKey key = new IdKey(prefix, table, id);
            synchronized (dataLock) {
                return dataValues.get(key);
            }
        }

        private Integer dataValueId(String prefix, String table, String value) {
            if (value == null) {
                return null;
            }
            ValueKey key = new ValueKey(prefix, table, value);
            synchronized (dataLock) {
                return dataValueIds.get(key);
            }
        }

        private void putMapping(MappingKey key, int id) {
            if (id <= 0) {
                return;
            }
            names.put(new IdKey(key.prefix, key.table, id), key.key);
            ids.merge(key, id, Math::min);
        }

        private void putData(String prefix, String table, String sha256Hex, int id, String value) {
            if (id <= 0) {
                return;
            }
            String normalizedPrefix = normalizePrefix(prefix);
            IdKey idKey = new IdKey(normalizedPrefix, table, id);
            DataKey dataKey = sha256Hex != null ? new DataKey(normalizedPrefix, table, sha256Hex) : null;
            synchronized (dataLock) {
                if (dataKey != null) {
                    Integer previousId = dataIds.put(dataKey, id);
                    if (previousId != null && previousId.intValue() != id) {
                        IdKey prevIdKey = new IdKey(normalizedPrefix, table, previousId.intValue());
                        dataKeysById.remove(prevIdKey, dataKey);
                        String prevIdValue = dataValues.get(prevIdKey);
                        if (prevIdValue != null && (value == null || value.equals(prevIdValue))) {
                            dataValues.remove(prevIdKey);
                            dataValueIds.remove(new ValueKey(normalizedPrefix, table, prevIdValue), previousId);
                        }
                    }
                    if (value == null) {
                        DataKey currentKeyForId = dataKeysById.get(idKey);
                        if (currentKeyForId == null || !currentKeyForId.equals(dataKey)) {
                            String existingAtId = dataValues.get(idKey);
                            if (existingAtId != null && !sha256Hex.equals(sha256Hex(existingAtId))) {
                                dataValues.remove(idKey);
                                dataValueIds.remove(new ValueKey(normalizedPrefix, table, existingAtId), Integer.valueOf(id));
                            }
                        }
                    }
                }
                if (value != null) {
                    ValueKey valueKey = new ValueKey(normalizedPrefix, table, value);
                    Integer prevIdForValue = dataValueIds.put(valueKey, id);
                    if (prevIdForValue != null && prevIdForValue.intValue() != id) {
                        IdKey prevValIdKey = new IdKey(normalizedPrefix, table, prevIdForValue.intValue());
                        if (value.equals(dataValues.get(prevValIdKey))) {
                            dataValues.remove(prevValIdKey);
                        }
                        DataKey staleDataKey = dataKeysById.remove(prevValIdKey);
                        if (staleDataKey != null && !staleDataKey.equals(dataKey)) {
                            dataIds.remove(staleDataKey, prevIdForValue);
                        }
                    }
                    String previousValue = dataValues.put(idKey, value);
                    if (previousValue != null && !previousValue.equals(value)) {
                        dataValueIds.remove(new ValueKey(normalizedPrefix, table, previousValue), Integer.valueOf(id));
                    }
                }
                if (dataKey != null) {
                    DataKey prevKeyForId = dataKeysById.put(idKey, dataKey);
                    if (prevKeyForId != null && !prevKeyForId.equals(dataKey)) {
                        dataIds.remove(prevKeyForId, Integer.valueOf(id));
                    }
                }
                else if (value != null) {
                    DataKey prevKeyForId = dataKeysById.get(idKey);
                    if (prevKeyForId != null && !prevKeyForId.sha256Hex.equals(sha256Hex(value))) {
                        dataIds.remove(prevKeyForId, Integer.valueOf(id));
                        dataKeysById.remove(idKey, prevKeyForId);
                    }
                }
            }
        }

        private void invalidate(String normalizedPrefix) {
            ids.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
            names.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
            synchronized (dataLock) {
                dataIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
                dataValues.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
                dataKeysById.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
                dataValueIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix));
            }
        }

        private void invalidate(String normalizedPrefix, String table) {
            ids.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
            names.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
            synchronized (dataLock) {
                dataIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
                dataValues.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
                dataKeysById.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
                dataValueIds.keySet().removeIf(key -> key.prefix.equals(normalizedPrefix) && key.table.equals(table));
            }
        }

        private void clear() {
            ids.clear();
            names.clear();
            synchronized (dataLock) {
                dataIds.clear();
                dataValues.clear();
                dataKeysById.clear();
                dataValueIds.clear();
            }
        }
    }

    private static final class MappingKey {

        private final String prefix;
        private final String table;
        private final String key;
        private final int hashCode;

        private MappingKey(String prefix, String table, String key) {
            this.prefix = normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.key = Objects.requireNonNull(key, "key");
            this.hashCode = Objects.hash(this.prefix, this.table, this.key);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof MappingKey)) {
                return false;
            }
            MappingKey that = (MappingKey) other;
            return this.hashCode == that.hashCode
                    && this.prefix.equals(that.prefix)
                    && this.table.equals(that.table)
                    && this.key.equals(that.key);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class IdKey {

        private final String prefix;
        private final String table;
        private final int id;
        private final int hashCode;

        private IdKey(String prefix, String table, int id) {
            this.prefix = normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.id = id;
            this.hashCode = Objects.hash(this.prefix, this.table, Integer.valueOf(this.id));
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof IdKey)) {
                return false;
            }
            IdKey that = (IdKey) other;
            return this.hashCode == that.hashCode
                    && this.id == that.id
                    && this.prefix.equals(that.prefix)
                    && this.table.equals(that.table);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class DataKey {

        private final String prefix;
        private final String table;
        private final String sha256Hex;
        private final int hashCode;

        private DataKey(String prefix, String table, String sha256Hex) {
            this.prefix = normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.sha256Hex = Objects.requireNonNull(sha256Hex, "sha256Hex");
            this.hashCode = Objects.hash(this.prefix, this.table, this.sha256Hex);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof DataKey)) {
                return false;
            }
            DataKey that = (DataKey) other;
            return this.hashCode == that.hashCode
                    && this.prefix.equals(that.prefix)
                    && this.table.equals(that.table)
                    && this.sha256Hex.equals(that.sha256Hex);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }

    private static final class ValueKey {

        private final String prefix;
        private final String table;
        private final String value;
        private final int hashCode;

        private ValueKey(String prefix, String table, String value) {
            this.prefix = normalizePrefix(prefix);
            this.table = Objects.requireNonNull(table, "table");
            this.value = Objects.requireNonNull(value, "value");
            this.hashCode = Objects.hash(this.prefix, this.table, this.value);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ValueKey)) {
                return false;
            }
            ValueKey that = (ValueKey) other;
            return this.hashCode == that.hashCode
                    && this.prefix.equals(that.prefix)
                    && this.table.equals(that.table)
                    && this.value.equals(that.value);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }
}
