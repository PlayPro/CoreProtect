package net.coreprotect.slimefun;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.SlimefunItemId;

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
    void refusesWithoutRemovingAnythingIfOriginalDropDisappears() {
        World world = mock(World.class);
        ItemStack machine = item(1);
        ItemStack contents = item(3);
        ItemMeta meta = mock(ItemMeta.class);
        when(machine.hasItemMeta()).thenReturn(true);
        when(machine.getItemMeta()).thenReturn(meta);
        when(contents.isSimilar(contents)).thenReturn(true);
        Item machineEntity = mock(Item.class);
        Item contentsEntity = mock(Item.class);
        when(machineEntity.isValid()).thenReturn(true);
        when(machineEntity.getWorld()).thenReturn(world);
        when(machineEntity.getItemStack()).thenReturn(machine);
        when(contentsEntity.isValid()).thenReturn(true);
        when(contentsEntity.getWorld()).thenReturn(world);
        when(contentsEntity.getItemStack()).thenReturn(contents);
        UUID machineId = UUID.randomUUID();
        UUID contentsId = UUID.randomUUID();
        Object metadata = Map.of(MachineBreakSnapshot.METADATA_KEY, Map.of(
                "id", "MACHINE", "slots", List.of(Map.of("item", "contents")),
                "drop-receipt-v1", List.of(
                        Map.of("uuid", machineId.toString(), "machine", true, "item", "machine"),
                        Map.of("uuid", contentsId.toString(), "machine", false, "item", "contents"))));
        try (MockedStatic<ItemUtils> items = mockStatic(ItemUtils.class);
                MockedStatic<SlimefunItemId> ids = mockStatic(SlimefunItemId.class);
                MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            items.when(() -> ItemUtils.unserializeItemStack("machine")).thenReturn(machine);
            items.when(() -> ItemUtils.unserializeItemStack("contents")).thenReturn(contents);
            ids.when(() -> SlimefunItemId.matches(meta, "MACHINE")).thenReturn(true);
            bukkit.when(() -> Bukkit.getEntity(machineId)).thenReturn(machineEntity);
            bukkit.when(() -> Bukkit.getEntity(contentsId)).thenReturn(contentsEntity, null);
            MachineDropReceipt receipt = MachineDropReceipt.prepare(metadata, world);
            assertThrows(IllegalStateException.class, receipt::reclaim);
            verify(machineEntity, never()).remove();
            verify(contentsEntity, never()).remove();
        }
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
