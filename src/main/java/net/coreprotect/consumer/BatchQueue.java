package net.coreprotect.consumer;

import java.util.List;

public interface BatchQueue<T> {

    void enqueue(T entry);

    void prepend(List<T> entries);

    int size();

    int drainUpTo(List<T> target, int maxEntries);
}
