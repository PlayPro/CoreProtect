package net.coreprotect.model.lookup;

import java.util.Collections;
import java.util.List;

public final class LookupPage {

    private final long totalRows;
    private final List<String[]> rows;
    private final LookupCursor nextCursor;
    private final long oldestRowTime;

    public LookupPage(long totalRows, List<String[]> rows) {
        this(totalRows, rows, null, 0L);
    }

    public LookupPage(long totalRows, List<String[]> rows, LookupCursor nextCursor) {
        this(totalRows, rows, nextCursor, 0L);
    }

    public LookupPage(long totalRows, List<String[]> rows, LookupCursor nextCursor, long oldestRowTime) {
        this.totalRows = totalRows;
        this.rows = Collections.unmodifiableList(rows);
        this.nextCursor = nextCursor;
        this.oldestRowTime = Math.max(0L, oldestRowTime);
    }

    public long getTotalRows() {
        return totalRows;
    }

    public List<String[]> getRows() {
        return rows;
    }

    public LookupCursor getNextCursor() {
        return nextCursor;
    }

    public long getOldestRowTime() {
        return oldestRowTime;
    }
}
