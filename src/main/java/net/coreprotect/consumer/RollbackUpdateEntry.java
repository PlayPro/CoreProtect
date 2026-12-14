package net.coreprotect.consumer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class RollbackUpdateEntry implements BatchEntry {

    private final UUID storageToken;
    private final int table;
    private final int action;
    private final List<Long> rowIds;
    private final int rolledBack;
    private final CompletableFuture<Void> completionFuture;
    private volatile boolean terminal;

    public RollbackUpdateEntry(int table, int action, List<Long> rowIds, int rolledBack) {
        this(UUID.randomUUID(), table, action, rowIds, rolledBack, new CompletableFuture<Void>());
    }

    public RollbackUpdateEntry(UUID storageToken, int table, int action, List<Long> rowIds, int rolledBack,
            CompletableFuture<Void> completionFuture) {
        this.storageToken = Objects.requireNonNull(storageToken, "storageToken");
        this.table = table;
        this.action = action;
        this.rowIds = copyDistinctIds(Objects.requireNonNull(rowIds, "rowIds"));
        this.rolledBack = rolledBack;
        this.completionFuture = Objects.requireNonNull(completionFuture, "completionFuture");
    }

    private static List<Long> copyDistinctIds(List<Long> rowIds) {
        Set<Long> unique = new LinkedHashSet<>(rowIds.size());
        for (Long rowId : rowIds) {
            unique.add(Objects.requireNonNull(rowId, "rowId"));
        }
        return List.copyOf(new ArrayList<>(unique));
    }

    @Override
    public UUID storageToken() {
        return storageToken;
    }

    public int table() {
        return table;
    }

    public int action() {
        return action;
    }

    public List<Long> rowIds() {
        return rowIds;
    }

    public int rolledBack() {
        return rolledBack;
    }

    public CompletableFuture<Void> completionFuture() {
        return completionFuture;
    }

    public CompletableFuture<Void> completion() {
        return completionFuture;
    }

    boolean isTerminal() {
        return terminal || completionFuture.isDone();
    }

    void markTerminal() {
        terminal = true;
    }

    void complete() {
        terminal = true;
        completionFuture.complete(null);
    }

    void completeExceptionally(Throwable failure) {
        Objects.requireNonNull(failure, "failure");
        terminal = true;
        completionFuture.completeExceptionally(failure);
    }
}
