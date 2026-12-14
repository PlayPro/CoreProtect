package net.coreprotect.command.ui;

import java.util.ArrayDeque;
import java.util.Deque;

public final class UiContext {

    private static final ThreadLocal<Deque<UiFlag>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

    private UiContext() {
    }

    public static UiFlag current() {
        Deque<UiFlag> deque = STACK.get();
        UiFlag top = deque.peek();
        return top != null ? top : UiFlag.DEFAULT;
    }

    public static Scope push(UiFlag flag) {
        UiFlag resolved = flag == null ? UiFlag.DEFAULT : flag;
        Deque<UiFlag> deque = STACK.get();
        deque.push(resolved);
        return new Scope(deque);
    }

    public static final class Scope implements AutoCloseable {

        private final Deque<UiFlag> deque;
        private boolean closed;

        private Scope(Deque<UiFlag> deque) {
            this.deque = deque;
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                if (!deque.isEmpty()) {
                    deque.pop();
                }
                if (deque.isEmpty()) {
                    STACK.remove();
                }
            }
        }
    }
}
