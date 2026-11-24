package net.coreprotect.model.lookup;

public final class LookupSession {
    public static final int STANDARD_LOOKUP = 5;

    public final StandardLookupRequest request;
    private final Long[] rowCounts;
    public final LookupCursor cursor;
    public final long updatedAt;
    public final Integer entityContainerId;

    public LookupSession(StandardLookupRequest request, Long[] rowCounts, LookupCursor cursor) {
        this(request, rowCounts, cursor, System.currentTimeMillis(), null);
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
