package net.coreprotect.slimefun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;

import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class MachineInventorySnapshotTest {
    @Test
    void capturesOnlyStoredSlotsIncludingEmptyOnesAndDefensivelyCopiesItems() {
        Inventory inventory = mock(Inventory.class);
        ItemStack original = new ItemStack(Material.DIAMOND, 4);
        when(inventory.getSize()).thenReturn(9);
        when(inventory.getItem(1)).thenReturn(original);
        MachineInventorySnapshot snapshot = MachineInventorySnapshot.capture(inventory, Set.of(1, 2));

        original.setAmount(7);
        assertEquals(4, snapshot.itemAt(1).getAmount());
        ItemStack returned = snapshot.itemAt(1);
        returned.setAmount(2);
        assertEquals(4, snapshot.itemAt(1).getAmount());
        assertNull(snapshot.itemAt(2));
        assertThrows(IllegalArgumentException.class, () -> snapshot.itemAt(0));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.slots().clear());
        verify(inventory, never()).getItem(0);
    }

    @Test
    void refusesInvalidSlotListsBeforeReadingAnySlot() {
        Inventory inventory = mock(Inventory.class);
        when(inventory.getSize()).thenReturn(9);
        assertThrows(IllegalArgumentException.class, () -> MachineInventorySnapshot.capture(inventory, Set.of(1, 9)));
        assertThrows(IllegalArgumentException.class, () -> MachineInventorySnapshot.capture(inventory, Set.of("1")));
        assertThrows(IllegalArgumentException.class, () -> MachineInventorySnapshot.capture(inventory, Set.of(-1)));
        verify(inventory, never()).getItem(anyInt());
    }
}
