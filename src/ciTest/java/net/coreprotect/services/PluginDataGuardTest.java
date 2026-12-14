package net.coreprotect.services;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginDataGuardTest {
    @TempDir
    Path directory;

    @Test
    void blocksConcurrentLoadAndAllowsCleanReload() throws Exception {
        PluginDataGuard first = PluginDataGuard.acquire(directory);
        try {
            assertThrows(IOException.class, () -> PluginDataGuard.acquire(directory));
            assertTrue(Files.exists(directory.resolve("unclean-shutdown.lock")));
        }
        finally {
            first.close(true);
        }
        assertFalse(Files.exists(directory.resolve("unclean-shutdown.lock")));
        PluginDataGuard.acquire(directory).close(true);
    }

    @Test
    void blocksReloadAfterFailedDrain() throws Exception {
        PluginDataGuard.acquire(directory).close(false);
        assertTrue(Files.exists(directory.resolve("unclean-shutdown.lock")));
        assertThrows(IOException.class, () -> PluginDataGuard.acquire(directory));
    }
}
