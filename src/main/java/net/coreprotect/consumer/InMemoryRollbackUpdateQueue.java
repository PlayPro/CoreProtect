package net.coreprotect.consumer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryRollbackUpdateQueue extends InMemoryBatchQueue<RollbackUpdateEntry>
        implements RollbackUpdateQueue {

    private final Object lock = new Object();
    private final Set<RollbackUpdateEntry> outstanding = ConcurrentHashMap.newKeySet();

    @Override
    public void enqueue(RollbackUpdateEntry entry) {
        enqueueIfAbsent(entry);
    }

    boolean enqueueIfAbsent(RollbackUpdateEntry entry) {
        RollbackUpdateEntry valid = Objects.requireNonNull(entry, "entry");
        synchronized (lock) {
            if (valid.isTerminal() || !outstanding.add(valid)) {
                return false;
            }
            super.enqueue(valid);
            return true;
        }
    }

    boolean isOutstanding(RollbackUpdateEntry entry) {
        if (entry == null) {
            return false;
        }
        synchronized (lock) {
            return outstanding.contains(entry);
        }
    }

    @Override
    public void prepend(List<RollbackUpdateEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        List<RollbackUpdateEntry> valid = new ArrayList<>(entries.size());
        synchronized (lock) {
            for (RollbackUpdateEntry entry : entries) {
                RollbackUpdateEntry nonNull = Objects.requireNonNull(entry, "entry");
                if (!nonNull.isTerminal()) {
                    outstanding.add(nonNull);
                    valid.add(nonNull);
                }
            }
            if (!valid.isEmpty()) {
                super.prepend(valid);
            }
        }
    }

    @Override
    public int size() {
        synchronized (lock) {
            return super.size();
        }
    }

    @Override
    public int drainUpTo(List<RollbackUpdateEntry> target, int maxEntries) {
        synchronized (lock) {
            return super.drainUpTo(target, maxEntries);
        }
    }

    public boolean hasOutstandingUpdates() {
        return outstandingCount() > 0;
    }

    int outstandingCount() {
        synchronized (lock) {
            return outstanding.size();
        }
    }

    @Override
    public void complete(List<RollbackUpdateEntry> entries) {
        List<RollbackUpdateEntry> toComplete = markCompleted(entries);
        for (RollbackUpdateEntry entry : toComplete) {
            entry.complete();
        }
    }

    List<RollbackUpdateEntry> markCompleted(List<RollbackUpdateEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        List<RollbackUpdateEntry> toComplete = new ArrayList<>(entries.size());
        synchronized (lock) {
            for (RollbackUpdateEntry entry : entries) {
                if (entry != null) {
                    outstanding.remove(entry);
                    if (!entry.isTerminal()) {
                        entry.markTerminal();
                        toComplete.add(entry);
                    }
                }
            }
        }
        return toComplete;
    }

    @Override
    public void reject(RollbackUpdateEntry entry, Throwable reason) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(reason, "reason");
        if (markRejected(entry)) {
            entry.completeExceptionally(reason);
        }
    }

    boolean markRejected(RollbackUpdateEntry entry) {
        Objects.requireNonNull(entry, "entry");
        boolean shouldFail = false;
        synchronized (lock) {
            outstanding.remove(entry);
            if (!entry.isTerminal()) {
                entry.markTerminal();
                shouldFail = true;
            }
        }
        return shouldFail;
    }

    @Override
    public void reportPendingPersistence(Throwable reason) {
        Throwable failure = reason instanceof PersistencePendingException
                ? reason
                : new PersistencePendingException(reason);
        failAndDrain(failure);
    }

    @Override
    public void failPendingPublications(Throwable reason) {
        failAndDrain(failureOrDefault(reason));
    }

    static Throwable failureOrDefault(Throwable reason) {
        return reason != null
                ? reason
                : new PersistencePendingException(new IllegalStateException("CoreProtect persistence is unavailable"));
    }

    private void failAndDrain(Throwable failure) {
        List<RollbackUpdateEntry> toFail = drainPendingForFailure();
        for (RollbackUpdateEntry entry : toFail) {
            entry.completeExceptionally(failure);
        }
    }

    List<RollbackUpdateEntry> drainPendingForFailure() {
        List<RollbackUpdateEntry> drained = new ArrayList<>();
        List<RollbackUpdateEntry> toFail = new ArrayList<>();
        synchronized (lock) {
            super.drainUpTo(drained, Integer.MAX_VALUE);
            for (RollbackUpdateEntry entry : drained) {
                outstanding.remove(entry);
                if (!entry.isTerminal()) {
                    entry.markTerminal();
                    toFail.add(entry);
                }
            }
            for (RollbackUpdateEntry entry : outstanding) {
                if (!entry.isTerminal()) {
                    entry.markTerminal();
                    toFail.add(entry);
                }
            }
            outstanding.clear();
        }
        return toFail;
    }

    @Override
    public void clear() {
        synchronized (lock) {
            super.clear();
            outstanding.clear();
        }
    }
}
