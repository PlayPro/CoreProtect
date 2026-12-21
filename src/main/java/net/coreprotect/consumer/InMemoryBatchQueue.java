package net.coreprotect.consumer;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

public class InMemoryBatchQueue<T> implements BatchQueue<T> {

    private final ConcurrentLinkedDeque<T> queue = new ConcurrentLinkedDeque<>();
    private final AtomicInteger size = new AtomicInteger(0);

    @Override
    public void enqueue(T entry) {
        T value = Objects.requireNonNull(entry, "entry");
        size.incrementAndGet();
        queue.addLast(value);
    }

    @Override
    public void prepend(List<T> entries) {
        Objects.requireNonNull(entries, "entries");
        for (int index = entries.size() - 1; index >= 0; index--) {
            Objects.requireNonNull(entries.get(index), "entry");
        }
        for (int index = entries.size() - 1; index >= 0; index--) {
            T value = entries.get(index);
            size.incrementAndGet();
            queue.addFirst(value);
        }
    }

    @Override
    public int size() {
        return size.get();
    }

    void remove(T entry) {
        if (queue.removeFirstOccurrence(entry)) {
            size.decrementAndGet();
        }
    }

    void discardPrefix(Predicate<T> discard) {
        T entry;
        while ((entry = queue.peekFirst()) != null && discard.test(entry)) {
            remove(entry);
        }
    }

    @Override
    public int drainUpTo(List<T> target, int maxEntries) {
        Objects.requireNonNull(target, "target");
        if (maxEntries <= 0) {
            return 0;
        }
        int drained = 0;
        while (drained < maxEntries) {
            T entry = queue.pollFirst();
            if (entry == null) {
                break;
            }
            target.add(entry);
            drained++;
        }
        if (drained > 0) {
            size.addAndGet(-drained);
        }
        return drained;
    }

    public void clear() {
        int removed = 0;
        while (queue.pollFirst() != null) {
            removed++;
        }
        if (removed > 0) {
            size.addAndGet(-removed);
        }
    }
}
