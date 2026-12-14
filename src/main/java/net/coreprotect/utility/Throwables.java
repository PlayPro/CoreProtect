package net.coreprotect.utility;

import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

public final class Throwables {

    private Throwables() {
    }

    public static boolean anyMatch(Throwable failure, Predicate<Throwable> predicate) {
        return find(failure, predicate) != null;
    }

    public static boolean anyMatch(Throwable failure, Class<? extends Throwable> type) {
        Objects.requireNonNull(type, "type");
        return anyMatch(failure, type::isInstance);
    }

    public static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        Objects.requireNonNull(type, "type");
        return type.cast(find(failure, type::isInstance));
    }

    public static Throwable find(Throwable failure, Predicate<Throwable> predicate) {
        Objects.requireNonNull(predicate, "predicate");
        if (failure == null) {
            return null;
        }
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        ArrayDeque<Throwable> pending = new ArrayDeque<Throwable>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            if (predicate.test(current)) {
                return current;
            }
            Throwable cause = current.getCause();
            if (cause != null) {
                pending.addLast(cause);
            }
            if (current instanceof SQLException) {
                SQLException next = ((SQLException) current).getNextException();
                if (next != null) {
                    pending.addLast(next);
                }
            }
            Throwable[] suppressed = current.getSuppressed();
            if (suppressed != null) {
                for (Throwable item : suppressed) {
                    if (item != null) {
                        pending.addLast(item);
                    }
                }
            }
        }
        return null;
    }
}
