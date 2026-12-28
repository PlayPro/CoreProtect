package net.coreprotect.model.rollback;

import java.util.List;

public final class SavedRollbackEntry {
    private final List<Object> compatList;
    private final SavedOrigin origin;
    private final boolean preview;
    private final RollbackRowSnapshot snapshot;
    private final Integer containerEntityId;
    private final RollbackTarget target;

    public SavedRollbackEntry(List<Object> compatList, SavedOrigin origin, boolean preview, RollbackRowSnapshot snapshot) {
        this(compatList, origin, preview, snapshot, null);
    }

    public SavedRollbackEntry(List<Object> compatList, SavedOrigin origin, boolean preview, RollbackRowSnapshot snapshot, Integer containerEntityId) {
        this(compatList, origin, preview, snapshot, containerEntityId, null);
    }

    public SavedRollbackEntry(List<Object> compatList, SavedOrigin origin, boolean preview, RollbackRowSnapshot snapshot, Integer containerEntityId, RollbackTarget target) {
        this.compatList = compatList;
        this.origin = origin;
        this.preview = preview;
        this.snapshot = snapshot;
        this.containerEntityId = containerEntityId;
        this.target = target;
    }

    public RollbackTarget target() {
        return target;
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

    public Integer containerEntityId() {
        return containerEntityId;
    }
}
