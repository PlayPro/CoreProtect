package net.coreprotect.listener.block;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Dispenser;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.bukkit.BukkitInterface;
import net.coreprotect.config.Config;
import net.coreprotect.consumer.Queue;
import net.coreprotect.thread.Scheduler;

class BlockDispenseListenerTest {

    @Test
    void logsDirtTurnedIntoMudByDispensedWaterBottle() {
        World world = mock(World.class);
        Location location = new Location(world, 1, 64, 0);
        BlockState dirt = state(Material.DIRT);
        BlockState mud = state(Material.MUD);

        Block target = mock(Block.class);
        BlockData dirtData = data("minecraft:dirt");
        BlockData mudData = data("minecraft:mud");
        when(target.getLocation()).thenReturn(location);
        when(target.getType()).thenReturn(Material.DIRT);
        when(target.getBlockData()).thenReturn(dirtData);
        when(target.getState()).thenReturn(dirt);

        Dispenser dispenser = mock(Dispenser.class);
        when(dispenser.getFacing()).thenReturn(BlockFace.EAST);
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getType()).thenReturn(Material.DISPENSER);
        when(block.getBlockData()).thenReturn(dispenser);
        when(block.getRelative(BlockFace.EAST)).thenReturn(target);

        ItemStack bottle = mock(ItemStack.class);
        when(bottle.getType()).thenReturn(Material.POTION);
        BlockDispenseEvent event = mock(BlockDispenseEvent.class);
        when(event.getBlock()).thenReturn(block);
        when(event.getItem()).thenReturn(bottle);
        when(event.getVelocity()).thenReturn(new Vector(1, 64, 0));

        Config config = mock(Config.class);
        config.DISPENSERS = true;
        config.BLOCK_PLACE = true;
        config.BLOCK_BREAK = true;

        BukkitAdapter.ADAPTER = mock(BukkitInterface.class);
        when(BukkitAdapter.ADAPTER.getBucketContents(Material.POTION)).thenReturn(Material.AIR);

        List<Runnable> nextTick = new ArrayList<>();
        try (MockedStatic<Config> configs = mockStatic(Config.class);
                MockedStatic<Scheduler> scheduler = mockStatic(Scheduler.class);
                MockedStatic<Queue> queue = mockStatic(Queue.class)) {
            configs.when(() -> Config.getConfig(world)).thenReturn(config);
            scheduler.when(() -> Scheduler.scheduleSyncDelayedTask(any(), any(Runnable.class), any(Location.class), anyInt()))
                    .thenAnswer(invocation -> nextTick.add(invocation.getArgument(1)));

            new BlockDispenseListener().onBlockDispense(event);

            when(target.getType()).thenReturn(Material.MUD);
            when(target.getBlockData()).thenReturn(mudData);
            when(target.getState()).thenReturn(mud);
            nextTick.forEach(Runnable::run);

            queue.verify(() -> Queue.queueBlockPlace("#dispenser", mud, Material.MUD, dirt, null, -1, 0, "minecraft:mud"));
        }
    }

    private static BlockState state(Material type) {
        BlockState state = mock(BlockState.class);
        BlockData data = data("minecraft:" + type.name().toLowerCase());
        when(state.getType()).thenReturn(type);
        when(state.getBlockData()).thenReturn(data);
        return state;
    }

    private static BlockData data(String name) {
        BlockData data = mock(BlockData.class);
        when(data.getAsString()).thenReturn(name);
        return data;
    }
}
