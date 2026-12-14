package net.coreprotect.consumer;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;

import org.junit.jupiter.api.Test;

class ConsumerReloadGuardTest {
    @Test
    void initializationDoesNotReplaceAnUnwrittenQueue() {
        ArrayList<Object[]> original = Consumer.consumer.get(0);
        ArrayList<Object[]> pending = new ArrayList<>();
        pending.add(new Object[0]);
        try {
            Consumer.consumer.put(0, pending);
            assertThrows(IllegalStateException.class, Consumer::initialize);
            assertSame(pending, Consumer.consumer.get(0));
        }
        finally {
            if (original == null) {
                Consumer.consumer.remove(0);
            }
            else {
                Consumer.consumer.put(0, original);
            }
        }
    }
}
