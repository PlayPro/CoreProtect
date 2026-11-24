package net.coreprotect.model.lookup;

public final class LookupCursor {

    private final int page;
    private final int pageSize;
    private final long time;
    private final int source;
    private final long rowId;
    private final boolean orderByTime;
    private final long totalRows;
    private final int lookupBranch;

    public LookupCursor(int nextPage, int pageSize, long time, int source, long rowId, boolean orderByTime) {
        this.page = Math.max(1, nextPage - 1);
        this.pageSize = Math.max(1, pageSize);
        this.time = time;
        this.source = source;
        this.rowId = rowId;
        this.orderByTime = orderByTime;
        this.totalRows = -1L;
        this.lookupBranch = -1;
    }

    public LookupCursor(int page, int pageSize, long time, int source, long rowId, boolean orderByTime, long totalRows, int lookupBranch) {
        this.page = Math.max(1, page);
        this.pageSize = Math.max(1, pageSize);
        this.time = time;
        this.source = source;
        this.rowId = rowId;
        this.orderByTime = orderByTime;
        this.totalRows = Math.max(0L, totalRows);
        this.lookupBranch = lookupBranch;
    }

    public int getPage() {
        return page;
    }

    public int getNextPage() {
        return page == Integer.MAX_VALUE ? Integer.MAX_VALUE : page + 1;
    }

    public int getPageSize() {
        return pageSize;
    }

    public int getRowsPerPage() {
        return pageSize;
    }

    public long getTime() {
        return time;
    }

    public int getSource() {
        return source;
    }

    public long getRowId() {
        return rowId;
    }

    public boolean isOrderByTime() {
        return orderByTime;
    }

    public long getTotalRows() {
        return totalRows;
    }

    public int getLookupBranch() {
        return lookupBranch;
    }
}
