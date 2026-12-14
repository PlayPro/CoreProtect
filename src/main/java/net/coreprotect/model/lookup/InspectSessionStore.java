package net.coreprotect.model.lookup;

import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Location;

public final class InspectSessionStore {
    private final ConcurrentHashMap<String, InspectSession> sessions = new ConcurrentHashMap<>();
    private long generation;

    public synchronized long generation() {
        return generation;
    }

    public synchronized void clear() {
        generation++;
        sessions.clear();
    }

    public InspectSession get(String identity) {
        if (identity == null || identity.isEmpty()) {
            return null;
        }
        return sessions.get(identity);
    }

    public synchronized boolean putIfCurrent(long expectedGeneration, String identity, InspectSession session) {
        if (generation != expectedGeneration || identity == null || identity.isEmpty() || session == null) {
            return false;
        }
        sessions.put(identity, session);
        return true;
    }

    public synchronized boolean replaceIfCurrent(long expectedGeneration, String identity, InspectSession expected, InspectSession updated) {
        if (generation != expectedGeneration || identity == null || identity.isEmpty() || updated == null) {
            return false;
        }
        if (expected == null) {
            sessions.put(identity, updated);
            return true;
        }
        InspectSession current = sessions.get(identity);
        if (current == expected) {
            sessions.put(identity, updated);
            return true;
        }
        return false;
    }

    public synchronized boolean isCurrentGeneration(long expectedGeneration) {
        return generation == expectedGeneration;
    }

    public synchronized boolean removeIfCurrent(long expectedGeneration, String identity) {
        if (generation != expectedGeneration || identity == null || identity.isEmpty()) {
            return false;
        }
        sessions.remove(identity);
        return true;
    }

    public void remove(String identity) {
        if (identity == null || identity.isEmpty()) {
            return;
        }
        sessions.remove(identity);
    }

    public static final class InspectSession {
        private final int type;
        private final int x;
        private final int y;
        private final int z;
        private final int worldId;
        private final int x2;
        private final int y2;
        private final int z2;
        private final int page;
        private final int rowsPerPage;
        private final Integer entitySpawnRowId;
        private final String history;
        private final long updatedAt;
        private final long totalRows;

        public InspectSession(int type, int x, int y, int z, int worldId, int x2, int y2, int z2, int page, int rowsPerPage, Integer entitySpawnRowId, String history, long updatedAt) {
            this(type, x, y, z, worldId, x2, y2, z2, page, rowsPerPage, entitySpawnRowId, history, updatedAt, -1L);
        }

        public InspectSession(int type, int x, int y, int z, int worldId, int x2, int y2, int z2, int page, int rowsPerPage, Integer entitySpawnRowId, String history, long updatedAt, long totalRows) {
            this.type = type;
            this.x = x;
            this.y = y;
            this.z = z;
            this.worldId = worldId;
            this.x2 = x2;
            this.y2 = y2;
            this.z2 = z2;
            this.page = page;
            this.rowsPerPage = rowsPerPage;
            this.entitySpawnRowId = entitySpawnRowId;
            this.history = history;
            this.updatedAt = updatedAt;
            this.totalRows = totalRows;
        }

        public int type() {
            return type;
        }

        public int x() {
            return x;
        }

        public int y() {
            return y;
        }

        public int z() {
            return z;
        }

        public int worldId() {
            return worldId;
        }

        public int x2() {
            return x2;
        }

        public int y2() {
            return y2;
        }

        public int z2() {
            return z2;
        }

        public int page() {
            return page;
        }

        public int rowsPerPage() {
            return rowsPerPage;
        }

        public Integer entitySpawnRowId() {
            return entitySpawnRowId;
        }

        public String history() {
            return history;
        }

        public long updatedAt() {
            return updatedAt;
        }

        public long totalRows() {
            return totalRows;
        }

        public InspectSession withPageAndRows(int page, int rowsPerPage, String history, long updatedAt) {
            return new InspectSession(type, x, y, z, worldId, x2, y2, z2, page, rowsPerPage, entitySpawnRowId, history, updatedAt, totalRows);
        }

        public StandardLookupRequest.Scope containerScope() {
            double centerX = (x + (long) x2) / 2.0;
            double centerY = (y + (long) y2) / 2.0;
            double centerZ = (z + (long) z2) / 2.0;
            Location location = new Location(null, centerX, centerY, centerZ);
            return new StandardLookupRequest.Scope(location, x, y, z, worldId, 0, null, 0, 0, null);
        }
    }
}
