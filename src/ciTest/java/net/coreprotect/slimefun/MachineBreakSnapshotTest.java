package net.coreprotect.slimefun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bukkit.block.Block;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import me.mrCookieSlime.Slimefun.api.BlockStorage;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.statement.BlockStatement;
import net.coreprotect.utility.serialize.BlockMetaCodec;

class MachineBreakSnapshotTest {
    @AfterEach
    void reset() {
        BlockStorage.loaded = false;
        BlockStorage.reads = 0;
        BlockStorage.menu = null;
        BlockStorage.id = null;
        BlockStorage.json = null;
    }

    @Test
    void capturesMachineIdentityAndEmptyStoredSlotsAndSurvivesMetadataCodec() throws Exception {
        Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        Block block = mock(Block.class);
        Inventory inventory = mock(Inventory.class);
        when(inventory.getSize()).thenReturn(9);
        BlockStorage.id = "ELECTRIC_FURNACE";
        BlockStorage.json = "{\"id\":\"ELECTRIC_FURNACE\",\"energy-charge\":\"25\"}";
        BlockStorage.loaded = true;
        BlockStorage.menu = new BlockMenu(new BlockMenuPreset(Set.of(1, 3)), inventory);

        MachineBreakSnapshot snapshot = MachineBreakSnapshot.capture(plugin, block);
        assertNotNull(snapshot);
        List<Object> decoded = BlockMetaCodec.decode(BlockMetaCodec.encode(List.of(snapshot.metadataEntry())));
        assertTrue(MachineBreakSnapshot.isMetadataEntry(decoded.get(0)));
        Map<?, ?> envelope = (Map<?, ?>) decoded.get(0);
        Map<?, ?> data = (Map<?, ?>) envelope.get(MachineBreakSnapshot.METADATA_KEY);
        assertEquals(BlockStorage.id, data.get("id"));
        assertEquals(BlockStorage.json, data.get("block-info"));
        assertEquals(List.of(Map.of("slot", 1), Map.of("slot", 3)), data.get("slots"));
        for (DatabaseType type : DatabaseType.values()) {
            byte[] stored = BlockStatement.serializeMetadata(List.of(snapshot.metadataEntry()), type);
            assertNotNull(stored, type.name());
            List<Object> roundTrip = BlockStatement.deserializeMetadata(stored);
            assertNotNull(roundTrip, type.name());
            assertEquals(decoded, roundTrip, type.name());
        }
    }

    @Test
    void recognizesOnlyBlockBreakRowsAndKeepsWorldsDistinct() {
        Map<String, Object> entry = Map.of(MachineBreakSnapshot.METADATA_KEY, Map.of("id", "MACHINE"));
        byte[] meta = BlockStatement.serializeMetadata(List.of(entry), DatabaseType.SQLITE);
        Object[] row = new Object[] { 1L, 1, 1, 10, 20, 30, 1, 0, 0, 0, 2, -1, meta, null, 0, 0 };
        assertTrue(MachineBreakSnapshot.isMachineRow(row));
        assertEquals("2:10,20,30", MachineBreakSnapshot.rowLocation(row));
        row[14] = 1;
        assertFalse(MachineBreakSnapshot.isMachineRow(row));
        row[14] = 0;
        row[8] = 1;
        assertFalse(MachineBreakSnapshot.isMachineRow(row));
        assertFalse(MachineBreakSnapshot.isMachineRow(null));
    }

    @Test
    void doesNotLoadAbsentMenuOrClaimOtherBlockTypes() throws Exception {
        Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        Block block = mock(Block.class);
        assertNull(MachineBreakSnapshot.capture(plugin, block));
        BlockStorage.id = "MACHINE";
        assertNull(MachineBreakSnapshot.capture(plugin, block));
        assertEquals(0, BlockStorage.reads);
        assertFalse(MachineBreakSnapshot.isMetadataEntry(Map.of("other", "value")));
    }
}
