package net.coreprotect.model.lookup;

import java.util.concurrent.ConcurrentHashMap;

public final class LookupSessionStore {
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private long generation;

    public synchronized long generation() {
        return generation;
    }

    public synchronized void clear() {
        generation++;
        sessions.clear();
    }

    public Session get(String identity) {
        if (identity == null || identity.isEmpty()) {
            return null;
        }
        return sessions.get(identity);
    }

    public synchronized boolean putIfCurrent(long expectedGeneration, String identity, LookupSession session, Integer entityContainerId, long updatedAt) {
        if (generation != expectedGeneration || identity == null || identity.isEmpty() || session == null) {
            return false;
        }
        sessions.put(identity, new Session(session, updatedAt, entityContainerId));
        return true;
    }

    public synchronized boolean replaceIfCurrent(long expectedGeneration, String identity, Session expected, LookupSession updated, Integer entityContainerId, long updatedAt) {
        if (generation != expectedGeneration || identity == null || identity.isEmpty() || updated == null) {
            return false;
        }
        if (expected == null) {
            sessions.put(identity, new Session(updated, updatedAt, entityContainerId));
            return true;
        }
        Session current = sessions.get(identity);
        if (current == expected || (current != null && current.session() == expected.session())) {
            sessions.put(identity, new Session(updated, updatedAt, entityContainerId));
            return true;
        }
        return false;
    }

    public void remove(String identity) {
        if (identity == null || identity.isEmpty()) {
            return;
        }
        sessions.remove(identity);
    }

    public static final class Session {
        private final LookupSession session;
        private final long updatedAt;
        private final Integer entityContainerId;

        public Session(LookupSession session, long updatedAt, Integer entityContainerId) {
            this.session = session;
            this.updatedAt = updatedAt;
            this.entityContainerId = entityContainerId;
        }

        public LookupSession session() {
            return session;
        }

        public StandardLookupRequest request() {
            return session.request;
        }

        public Long[] rowCounts() {
            return session.rowCounts();
        }

        public LookupCursor cursor() {
            return session.cursor;
        }

        public StandardLookupRequest.Origin origin() {
            return session.request.origin;
        }

        public long updatedAt() {
            return updatedAt;
        }

        public Integer entityContainerId() {
            return entityContainerId != null ? entityContainerId : session.entityContainerId();
        }

        public boolean targetsContainer() {
            return session.targetsContainer();
        }
    }
}
