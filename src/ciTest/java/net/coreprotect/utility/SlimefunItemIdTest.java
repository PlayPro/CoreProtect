package net.coreprotect.utility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class SlimefunItemIdTest {
    @Test
    void readsStoredIdWithoutChangingMetadata() {
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer container = mock(PersistentDataContainer.class);
        NamespacedKey key = new NamespacedKey("slimefun", "slimefun_item");
        when(meta.getPersistentDataContainer()).thenReturn(container);
        when(container.get(key, PersistentDataType.STRING)).thenReturn("ELECTRIC_MOTOR");

        assertEquals("ELECTRIC_MOTOR", SlimefunItemId.fromMeta(meta));
        verify(container).get(key, PersistentDataType.STRING);
        verifyNoMoreInteractions(container);
    }

    @Test
    void matchesOnlyTheExactIdIgnoringCase() {
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer container = mock(PersistentDataContainer.class);
        when(meta.getPersistentDataContainer()).thenReturn(container);
        when(container.get(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING))
                .thenReturn("ELECTRIC_MOTOR");
        assertTrue(SlimefunItemId.matches(meta, "electric_motor"));
        assertFalse(SlimefunItemId.matches(meta, "ELECTRIC"));
        assertFalse(SlimefunItemId.matches(meta, null));
        assertFalse(SlimefunItemId.matches(null, "ELECTRIC_MOTOR"));
    }

    @Test
    void ignoresKeyWithUnexpectedType() {
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer container = mock(PersistentDataContainer.class);
        when(meta.getPersistentDataContainer()).thenReturn(container);
        when(container.get(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING))
                .thenThrow(new IllegalArgumentException("wrong type"));
        assertNull(SlimefunItemId.fromMeta(meta));
    }

    @Test
    void handlesMissingAndUnsafeIds() {
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer container = mock(PersistentDataContainer.class);
        when(meta.getPersistentDataContainer()).thenReturn(container);
        assertNull(SlimefunItemId.fromMeta(null));
        assertNull(SlimefunItemId.fromMeta(meta));
        assertTrue(SlimefunItemId.safeForDisplay("ADDON_ITEM-1.2"));
        assertFalse(SlimefunItemId.safeForDisplay(""));
        assertFalse(SlimefunItemId.safeForDisplay("x\nadmin"));
        assertFalse(SlimefunItemId.safeForDisplay("x|/op"));
        assertFalse(SlimefunItemId.safeForDisplay("x".repeat(129)));
    }
}
