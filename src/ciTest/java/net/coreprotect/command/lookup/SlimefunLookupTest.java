package net.coreprotect.command.lookup;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class SlimefunLookupTest {
    @Test
    void absentOrIncompleteRowsDoNotMatch() {
        assertFalse(StandardLookupThread.matchesSlimefunId(null, "ID"));
        assertFalse(StandardLookupThread.matchesSlimefunId(new String[12], "ID"));
        assertFalse(StandardLookupThread.matchesSlimefunId(new String[12], null));
    }
}
