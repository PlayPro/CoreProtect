package net.coreprotect.slimefun;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class MachineDropReceiptTest {
    private ItemStack item(int amount) {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(Material.DIAMOND);
        when(item.getAmount()).thenReturn(amount);
        return item;
    }

    @Test
    void refusesOldSnapshotsWithoutOriginalDropIdentities() {
        Object metadata = Map.of(MachineBreakSnapshot.METADATA_KEY,
                Map.of("id", "MACHINE", "slots", List.of()));
        assertThrows(IllegalStateException.class, () -> MachineDropReceipt.prepare(metadata, mock(World.class)));
    }

    @Test
    void matchesOnlyAllEquivalentItemsIncludingSplitStacks() {
        ItemStack expected = item(5);
        ItemStack first = item(2);
        ItemStack second = item(3);
        when(expected.isSimilar(first)).thenReturn(true);
        when(expected.isSimilar(second)).thenReturn(true);
        assertTrue(MachineDropReceipt.sameItems(List.of(expected), List.of(first, second)));
        assertFalse(MachineDropReceipt.sameItems(List.of(expected), List.of(first)));
        assertFalse(MachineDropReceipt.sameItems(List.of(first), List.of(expected)));
        assertFalse(MachineDropReceipt.sameItems(List.of(), List.of(first)));
        assertTrue(MachineDropReceipt.sameItems(List.of(), List.of()));
    }
}
