package net.coreprotect.slimefun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import me.mrCookieSlime.Slimefun.api.BlockStorage;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import net.coreprotect.utility.ItemUtils;

class LegacyMachineRollbackTest {
    @AfterEach
    void reset() {
        BlockStorage.id = null;
        BlockStorage.json = null;
        BlockStorage.loaded = false;
        BlockStorage.menu = null;
        BlockStorage.reads = 0;
        BlockStorage.tickerUpdates = 0;
        BlockMenuPreset.registered = null;
        BlockMenuPreset.universal = false;
        SlimefunItem.available = true;
        SlimefunItem.disabled = false;
        Slimefun.TICKER.deletedSoon = false;
    }

    @Test
    void restoresStoredSlotsBeforeEnablingTicker() throws Exception {
        Fixture f = new Fixture();
        ItemStack item = new ItemStack(Material.DIAMOND, 3);
        Map<String, Object> encoded = Map.of("fixture", "item");
        Map<String, Object> metadata = snapshot(List.of(Map.of("slot", 1, "item", encoded), Map.of("slot", 2)));
        try (MockedStatic<ItemUtils> items = mockStatic(ItemUtils.class)) {
            items.when(() -> ItemUtils.unserializeItemStack(encoded)).thenReturn(item);
            LegacyMachineRollback.restore(f.plugin, f.block, f.blockData, metadata, mock(MachineDropReceipt.class));
        }
        verify(f.block).setBlockData(f.blockData, false);
        assertEquals(item, f.slot.get());
        assertEquals("MACHINE", BlockStorage.id);
        assertEquals(1, BlockStorage.tickerUpdates);
        assertTrue(BlockStorage.loaded);
    }

    @Test
    void clearsCopiedSlotsWhenOriginalDropsCannotBeReclaimed() {
        Fixture f = new Fixture();
        ItemStack item = new ItemStack(Material.DIAMOND, 3);
        Map<String, Object> encoded = Map.of("fixture", "item");
        Map<String, Object> metadata = snapshot(List.of(Map.of("slot", 1, "item", encoded), Map.of("slot", 2)));
        MachineDropReceipt receipt = mock(MachineDropReceipt.class);
        doThrow(new IllegalStateException("drop missing")).when(receipt).reclaim();
        try (MockedStatic<ItemUtils> items = mockStatic(ItemUtils.class)) {
            items.when(() -> ItemUtils.unserializeItemStack(encoded)).thenReturn(item);
            assertThrows(IllegalStateException.class, () -> LegacyMachineRollback.restore(f.plugin, f.block, f.blockData, metadata, receipt));
        }
        assertEquals(null, f.slot.get());
        assertEquals(0, BlockStorage.tickerUpdates);
    }

    @Test
    void refusesOccupiedDestinationBeforeMutation() {
        Fixture f = new Fixture();
        when(f.block.getType()).thenReturn(Material.CHEST);
        assertThrows(IllegalStateException.class, () -> LegacyMachineRollback.restore(f.plugin, f.block, f.blockData, snapshot(List.of(Map.of("slot", 1), Map.of("slot", 2))), mock(MachineDropReceipt.class)));
        verify(f.block, never()).setBlockData(any(BlockData.class), anyBoolean());
    }

    @Test
    void refusesPendingDeletionAndChangedSlotLayoutBeforeMutation() {
        Fixture f = new Fixture();
        Slimefun.TICKER.deletedSoon = true;
        assertThrows(IllegalStateException.class, () -> LegacyMachineRollback.restore(f.plugin, f.block, f.blockData, snapshot(List.of(Map.of("slot", 1), Map.of("slot", 2))), mock(MachineDropReceipt.class)));
        Slimefun.TICKER.deletedSoon = false;
        assertThrows(IllegalStateException.class, () -> LegacyMachineRollback.restore(f.plugin, f.block, f.blockData, snapshot(List.of(Map.of("slot", 1))), mock(MachineDropReceipt.class)));
        verify(f.block, never()).setBlockData(any(BlockData.class), anyBoolean());
    }

    @Test
    void refusesInvalidItemAndMismatchingIdBeforeMutation() {
        Fixture f = new Fixture();
        Map<String, Object> invalidId = Map.of(MachineBreakSnapshot.METADATA_KEY, Map.of("id", "MACHINE", "block-info", "{\"id\":\"OTHER\"}", "slots", List.of()));
        assertThrows(IllegalArgumentException.class, () -> LegacyMachineRollback.restore(f.plugin, f.block, f.blockData, invalidId, mock(MachineDropReceipt.class)));
        assertThrows(IllegalArgumentException.class, () -> LegacyMachineRollback.restore(f.plugin, f.block, f.blockData, snapshot(List.of(Map.of("slot", 1, "item", Map.of()))), mock(MachineDropReceipt.class)));
        verify(f.block, never()).setBlockData(any(BlockData.class), anyBoolean());
    }

    private static Map<String, Object> snapshot(List<?> slots) {
        return Map.of(MachineBreakSnapshot.METADATA_KEY, Map.of("id", "MACHINE", "block-info", "{\"id\":\"MACHINE\"}", "slots", slots));
    }

    private static final class Fixture {
        final Plugin plugin = mock(Plugin.class);
        final Block block = mock(Block.class);
        final BlockData blockData = mock(BlockData.class);
        final Inventory inventory = mock(Inventory.class);
        final AtomicReference<ItemStack> slot = new AtomicReference<>();

        Fixture() {
            World world = mock(World.class);
            when(world.getName()).thenReturn("coreprotect-machine-test-world");
            when(plugin.isEnabled()).thenReturn(true);
            when(block.getWorld()).thenReturn(world);
            when(block.getLocation()).thenReturn(new Location(world, 400000, 70, 400000));
            when(block.getX()).thenReturn(400000);
            when(block.getY()).thenReturn(70);
            when(block.getZ()).thenReturn(400000);
            when(block.getType()).thenReturn(Material.AIR);
            when(blockData.getMaterial()).thenReturn(Material.FURNACE);
            when(inventory.getSize()).thenReturn(9);
            when(inventory.getItem(1)).thenAnswer(ignored -> slot.get());
            doAnswer(invocation -> { slot.set(invocation.getArgument(1)); return null; }).when(inventory).setItem(org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.nullable(ItemStack.class));
            BlockMenuPreset.registered = new BlockMenuPreset(Set.of(1, 2));
            BlockStorage.menu = new BlockMenu(BlockMenuPreset.registered, inventory);
        }
    }
}
