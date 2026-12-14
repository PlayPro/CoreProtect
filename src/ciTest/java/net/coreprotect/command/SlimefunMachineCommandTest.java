package net.coreprotect.command;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import me.mrCookieSlime.Slimefun.api.BlockStorage;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;

class SlimefunMachineCommandTest {
    @AfterEach
    void resetStorage() {
        BlockStorage.loaded = false;
        BlockStorage.reads = 0;
        BlockStorage.menu = null;
    }

    @Test
    void neverLoadsAnUnloadedMachine() {
        Player player = player();
        SlimefunMachineCommand.run(player, "co", new String[] { "sfmachine" });
        assertEquals(0, BlockStorage.reads);
        verify(player).sendMessage(contains("No loaded Slimefun BlockMenu"));
    }

    @Test
    void showsOnlyMatchingStoredSlotsWithoutMutatingInventory() {
        Player player = player();
        Inventory inventory = mock(Inventory.class);
        ItemStack item = mock(ItemStack.class);
        ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer pdc = mock(PersistentDataContainer.class);
        when(inventory.getSize()).thenReturn(9);
        when(inventory.getItem(1)).thenReturn(item);
        when(item.clone()).thenReturn(item);
        when(item.getAmount()).thenReturn(4);
        when(item.getType()).thenReturn(Material.IRON_INGOT);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        when(meta.getPersistentDataContainer()).thenReturn(pdc);
        when(pdc.get(new NamespacedKey("slimefun", "slimefun_item"), PersistentDataType.STRING)).thenReturn("ELECTRIC_MOTOR");
        BlockStorage.loaded = true;
        BlockStorage.menu = new BlockMenu(new BlockMenuPreset(Set.of(1)), inventory);

        SlimefunMachineCommand.run(player, "co", new String[] { "sfmachine", "electric_motor" });

        assertEquals(1, BlockStorage.reads);
        verify(player).sendMessage(contains("ELECTRIC_MOTOR"));
        verify(inventory, never()).setItem(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any());
        verify(inventory, never()).clear();
    }

    private static Player player() {
        Player player = mock(Player.class);
        Server server = mock(Server.class);
        PluginManager manager = mock(PluginManager.class);
        Plugin slimefun = mock(Plugin.class);
        Block block = mock(Block.class);
        when(player.hasPermission(anyString())).thenReturn(true);
        when(player.getTargetBlockExact(6)).thenReturn(block);
        when(player.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(manager);
        when(manager.getPlugin("Slimefun")).thenReturn(slimefun);
        when(slimefun.isEnabled()).thenReturn(true);
        return player;
    }
}
