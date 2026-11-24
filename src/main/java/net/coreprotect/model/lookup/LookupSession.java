package net.coreprotect.model.lookup;

import java.util.concurrent.atomic.AtomicLong;

public final class LookupSession {
    public static final int STANDARD_LOOKUP = 5;
    private static final AtomicLong LAST_TIMESTAMP = new AtomicLong();

    public final StandardLookupRequest request;
    private final Long[] rowCounts;
    public final LookupCursor cursor;
    public final long updatedAt;
    public final Integer entityContainerId;

    public static long nextTimestamp() {
        return LAST_TIMESTAMP.updateAndGet(previous -> Math.max(System.currentTimeMillis(), previous + 1L));
    }

    public LookupSession(StandardLookupRequest request, Long[] rowCounts, LookupCursor cursor) {
        this(request, rowCounts, cursor, nextTimestamp(), null);
    }

    public LookupSession(StandardLookupRequest request, Long[] rowCounts, LookupCursor cursor, long updatedAt, Integer entityContainerId) {
        this.request = request;
        this.rowCounts = rowCounts != null ? rowCounts.clone() : new Long[] { 0L, 0L, 0L, 0L, 0L };
        this.cursor = cursor;
        this.updatedAt = updatedAt;
        this.entityContainerId = entityContainerId;
    }

    public Long[] rowCounts() {
        return rowCounts.clone();
    }

    public long updatedAt() {
        return updatedAt;
    }

    public Integer entityContainerId() {
        return entityContainerId;
    }

    public boolean targetsContainer() {
        return request != null && request.filters != null && request.filters.users.contains("#container");
    }
}
