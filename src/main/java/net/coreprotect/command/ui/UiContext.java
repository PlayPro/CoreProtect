package net.coreprotect.command.ui;

import java.util.ArrayDeque;
import java.util.Deque;

public final class UiContext {

    private static final ThreadLocal<Deque<Scope>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

    private UiContext() {
    }

    public static UiFlag current() {
        Deque<Scope> deque = STACK.get();
        Scope top = deque.peek();
        return top != null ? top.flag : UiFlag.DEFAULT;
    }

    public static long requestSeq() {
        Scope top = STACK.get().peek();
        return top != null ? top.requestSeq : 0;
    }

    public static Scope push(UiFlag flag) {
        return push(flag, requestSeq());
    }

    public static Scope push(UiFlag flag, long requestSeq) {
        Deque<Scope> deque = STACK.get();
        Scope scope = new Scope(deque, flag == null ? UiFlag.DEFAULT : flag, requestSeq);
        deque.push(scope);
        return scope;
    }

    public static final class Scope implements AutoCloseable {

        private final Deque<Scope> deque;
        private final UiFlag flag;
        private final long requestSeq;
        private boolean closed;

        private Scope(Deque<Scope> deque, UiFlag flag, long requestSeq) {
            this.deque = deque;
            this.flag = flag;
            this.requestSeq = requestSeq;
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
