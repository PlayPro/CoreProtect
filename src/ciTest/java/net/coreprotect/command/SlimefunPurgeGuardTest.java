package net.coreprotect.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SlimefunPurgeGuardTest {
    @Test
    void rejectsLookupOnlyFilterEvenAfterMaterialList() {
        assertEquals("sf:ELECTRIC_MOTOR", PurgeCommand.findUnsupportedPurgeArgument(
                new String[] { "purge", "t:30d", "i:stone,", "sf:ELECTRIC_MOTOR" }));
        assertEquals("SF:ELECTRIC_MOTOR", PurgeCommand.findUnsupportedPurgeArgument(
                new String[] { "purge", "t:30d", "SF:ELECTRIC_MOTOR" }));
        assertEquals("i:stone,sf:ELECTRIC_MOTOR", PurgeCommand.findUnsupportedPurgeArgument(
                new String[] { "purge", "t:30d", "i:stone,sf:ELECTRIC_MOTOR" }));
    }
}
