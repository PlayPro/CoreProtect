package net.coreprotect.slimefun;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.bukkit.event.block.BlockBreakEvent;
import org.junit.jupiter.api.Test;

class MachineDropTrackerTest {
    @Test
    void cancelledBreakDoesNotPublishSnapshot() {
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        MachineDropTracker.begin(event, MachineBreakSnapshot.unavailable("MACHINE"));
        when(event.isCancelled()).thenReturn(true);
        assertNull(MachineDropTracker.finish(event));
    }

    @Test
    void nestedBreakKeepsOuterFrameSeparate() {
        BlockBreakEvent outer = mock(BlockBreakEvent.class);
        BlockBreakEvent inner = mock(BlockBreakEvent.class);
        MachineBreakSnapshot marker = MachineBreakSnapshot.unavailable("MACHINE");
        MachineDropTracker.begin(outer, marker);
        MachineDropTracker.begin(inner, null);
        assertNull(MachineDropTracker.finish(inner));
        assertSame(marker, MachineDropTracker.finish(outer));
    }

    @Test
    void unmatchedEventGetsFailClosedMarker() {
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        assertNotNull(MachineDropTracker.finish(event));
    }
}
