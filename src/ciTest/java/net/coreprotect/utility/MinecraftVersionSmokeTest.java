package net.coreprotect.utility;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.coreprotect.config.ConfigHandler;

class MinecraftVersionSmokeTest {

    @Test
    void communityEditionIncludesTestedPatchRelease() {
        assertFalse(VersionUtils.newVersion(ConfigHandler.LATEST_VERSION, "26.4"));
        assertFalse(VersionUtils.newVersion(ConfigHandler.LATEST_VERSION, "26.4.1"));
    }

    @Test
    void versionComparisonDistinguishesLaterPatches() {
        assertTrue(VersionUtils.newVersion("26.4", "26.4.1"));
        assertTrue(VersionUtils.newVersion("26.4.1", "26.4.2"));
    }
}
