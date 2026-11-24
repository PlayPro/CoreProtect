package net.coreprotect.model.rollback;

import java.util.List;

public final class SavedRollbackEntry {
    private final List<Object> compatList;
    private final SavedOrigin origin;
    private final boolean preview;
    private final RollbackRowSnapshot snapshot;

    public SavedRollbackEntry(List<Object> compatList, SavedOrigin origin, boolean preview, RollbackRowSnapshot snapshot) {
        this.compatList = compatList;
        this.origin = origin;
        this.preview = preview;
        this.snapshot = snapshot;
    }

    public List<Object> compatList() {
        return compatList;
    }

    public SavedOrigin origin() {
        return origin;
    }

    public boolean isPreview() {
        return preview;
    }

    public RollbackRowSnapshot snapshot() {
        return snapshot;
    }
}
