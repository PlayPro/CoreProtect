package net.coreprotect.listener;

import org.bukkit.event.HandlerList;
import org.bukkit.plugin.PluginManager;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.listener.block.BlockBreakListener;
import net.coreprotect.listener.block.BlockBurnListener;
import net.coreprotect.listener.block.BlockDispenseListener;
import net.coreprotect.listener.block.BlockExplodeListener;
import net.coreprotect.listener.block.BlockFadeListener;
import net.coreprotect.listener.block.BlockFertilizeListener;
import net.coreprotect.listener.block.BlockFormListener;
import net.coreprotect.listener.block.BlockFromToListener;
import net.coreprotect.listener.block.BlockIgniteListener;
import net.coreprotect.listener.block.BlockPistonListener;
import net.coreprotect.listener.block.BlockPlaceListener;
import net.coreprotect.listener.block.BlockSpreadListener;
import net.coreprotect.listener.block.CampfireStartListener;
import net.coreprotect.listener.block.CauldronLevelChangeListener;
import net.coreprotect.listener.block.CrafterCraftListener;
import net.coreprotect.listener.block.FurnaceListener;
import net.coreprotect.listener.block.SpongeAbsorbListener;
import net.coreprotect.listener.block.TNTPrimeListener;
import net.coreprotect.listener.block.TNTPrimeUtil;
import net.coreprotect.listener.channel.PluginChannelHandshakeListener;
import net.coreprotect.listener.channel.PluginChannelListener;
import net.coreprotect.listener.entity.CreatureSpawnListener;
import net.coreprotect.listener.entity.EntityBlockFormListener;
import net.coreprotect.listener.entity.EntityChangeBlockListener;
import net.coreprotect.listener.entity.EntityDamageByBlockListener;
import net.coreprotect.listener.entity.EntityDamageByEntityListener;
import net.coreprotect.listener.entity.EntityDeathListener;
import net.coreprotect.listener.entity.EntityEnterBlockListener;
import net.coreprotect.listener.entity.EntityExplodeListener;
import net.coreprotect.listener.entity.EntityInteractListener;
import net.coreprotect.listener.entity.EntityPlaceListener;
import net.coreprotect.listener.entity.EntityChunkListener;
import net.coreprotect.listener.entity.LegacyEntityChunkListener;
import net.coreprotect.listener.entity.EntityPickupItemListener;
import net.coreprotect.listener.entity.CushionBreakListener;
import net.coreprotect.listener.entity.EntitySpawnListener;
import net.coreprotect.listener.entity.EntityTransformListener;
import net.coreprotect.listener.entity.HangingBreakByEntityListener;
import net.coreprotect.listener.entity.HangingBreakListener;
import net.coreprotect.listener.entity.HangingPlaceListener;
import net.coreprotect.listener.entity.VehicleDamageListener;
import net.coreprotect.listener.entity.VehicleDestroyListener;
import net.coreprotect.listener.entity.VehicleMoveListener;
import net.coreprotect.listener.entity.TrackedEntityRemoveListener;
import net.coreprotect.listener.entity.TrackedEntityTeleportListener;
import net.coreprotect.listener.player.ArmorStandManipulateListener;
import net.coreprotect.listener.player.EntityInteractionListener;
import net.coreprotect.listener.player.FoodLevelChangeListener;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.listener.player.InventoryClickListener;
import net.coreprotect.listener.player.PlayerBucketEmptyListener;
import net.coreprotect.listener.player.PlayerBucketEntityListener;
import net.coreprotect.listener.player.PlayerBucketFillListener;
import net.coreprotect.listener.player.PlayerChatListener;
import net.coreprotect.listener.player.PlayerCommandListener;
import net.coreprotect.listener.player.PlayerDeathListener;
import net.coreprotect.listener.player.PlayerDropItemListener;
import net.coreprotect.listener.player.PlayerHarvestBlockListener;
import net.coreprotect.listener.player.PlayerInteractEntityListener;
import net.coreprotect.listener.player.PlayerInteractListener;
import net.coreprotect.listener.player.PlayerItemBreakListener;
import net.coreprotect.listener.player.PlayerJoinListener;
import net.coreprotect.listener.player.PlayerPickupArrowListener;
import net.coreprotect.listener.player.PlayerQuitListener;
import net.coreprotect.listener.player.PlayerTakeLecternBookListener;
import net.coreprotect.listener.player.ProjectileLaunchListener;
import net.coreprotect.listener.player.SignChangeListener;
import net.coreprotect.listener.player.SpawnEggUseListener;
import net.coreprotect.listener.world.ChunkPopulateListener;
import net.coreprotect.listener.world.LeavesDecayListener;
import net.coreprotect.listener.world.PortalCreateListener;
import net.coreprotect.listener.world.StructureGrowListener;
import net.coreprotect.paper.listener.BlockPreDispenseListener;
import net.coreprotect.paper.listener.CopperGolemChestListener;
import net.coreprotect.paper.listener.CopperGolemSortListener;
import net.coreprotect.paper.listener.CushionListener;
import net.coreprotect.paper.listener.EntityMoveListener;
import net.coreprotect.paper.listener.FlowerPotManipulateListener;
import net.coreprotect.listener.player.FlowerPotListener;
import net.coreprotect.paper.listener.LegacyTNTPrimeListener;
import net.coreprotect.paper.listener.PaperChatListener;
import net.coreprotect.paper.listener.LegacyVehicleRemoveListener;
import net.coreprotect.paper.listener.PlayerShearBlockListener;
import net.coreprotect.spigot.listener.CushionPlaceListener;

public final class ListenerHandler {

    public ListenerHandler(CoreProtect plugin) {

        PluginManager pluginManager = plugin.getServer().getPluginManager();

        // Paper Listeners / Fallbacks (Block Listeners)
        try {
            Class.forName("io.papermc.paper.event.block.BlockPreDispenseEvent"); // Paper 1.16+
            pluginManager.registerEvents(new BlockPreDispenseListener(), plugin);
        }
        catch (Exception | LinkageError e) {
            BlockPreDispenseListener.useBlockPreDispenseEvent = false;
        }

        try {
            Class.forName("io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent"); // Paper 1.21.10+
            CopperGolemChestListener copperGolemChestListener = new CopperGolemChestListener(plugin);
            pluginManager.registerEvents(copperGolemChestListener, plugin);
            try {
                Class.forName("io.papermc.paper.event.entity.ItemTransportingEntitySortEvent"); // Paper 26.3+
                pluginManager.registerEvents(new CopperGolemSortListener(copperGolemChestListener), plugin);
            }
            catch (Exception | LinkageError ignored) {
                // ItemTransportingEntitySortEvent is unavailable before Paper 26.3.
            }
        }
        catch (Exception | LinkageError e) {
            // Ignore registration failures to remain compatible with older servers.
        }

        try {
            Class.forName("io.papermc.paper.event.entity.EntityBreakEvent");
            pluginManager.registerEvents(new CushionListener(), plugin);
        }
        catch (ClassNotFoundException | LinkageError e) {
            try {
                Class.forName("org.bukkit.entity.Cushion");
                pluginManager.registerEvents(new CushionPlaceListener(), plugin);
            }
            catch (ClassNotFoundException | LinkageError ignored) {
            }
        }

        // Block Listeners
        pluginManager.registerEvents(new BlockBreakListener(), plugin);
        pluginManager.registerEvents(new BlockBurnListener(), plugin);
        pluginManager.registerEvents(new BlockDispenseListener(), plugin);
        pluginManager.registerEvents(new BlockExplodeListener(), plugin);
        pluginManager.registerEvents(new BlockFadeListener(), plugin);
        pluginManager.registerEvents(new BlockFertilizeListener(), plugin);
        pluginManager.registerEvents(new BlockFormListener(), plugin);
        pluginManager.registerEvents(new BlockFromToListener(), plugin);
        pluginManager.registerEvents(new BlockIgniteListener(), plugin);
        pluginManager.registerEvents(new BlockPistonListener(), plugin);
        pluginManager.registerEvents(new BlockPlaceListener(), plugin);
        pluginManager.registerEvents(new BlockSpreadListener(), plugin);
        pluginManager.registerEvents(new FurnaceListener(), plugin);
        pluginManager.registerEvents(new SpongeAbsorbListener(), plugin);
        try {
            Class.forName("org.bukkit.event.block.CauldronLevelChangeEvent").getMethod("getNewState"); // Bukkit 1.17+
            pluginManager.registerEvents(new CauldronLevelChangeListener(), plugin);
        }
        catch (Exception | LinkageError ignored) {
            // CauldronLevelChangeEvent#getNewState is unavailable before Bukkit 1.17.
        }
        try {
            Class.forName("io.papermc.paper.event.block.PlayerShearBlockEvent"); // Paper 1.21.4+
            pluginManager.registerEvents(new PlayerShearBlockListener(), plugin);
        }
        catch (Exception | LinkageError ignored) {
            // PlayerShearBlockEvent is unavailable on non-Paper or older Paper servers.
        }
        try {
            Class.forName("org.bukkit.event.block.CrafterCraftEvent"); // Bukkit 1.21+
            pluginManager.registerEvents(new CrafterCraftListener(), plugin);
        }
        catch (Exception | LinkageError ignored) {
            // CrafterCraftEvent is unavailable on older Bukkit versions.
        }
        try {
            Class.forName("org.bukkit.event.block.CampfireStartEvent"); // Bukkit 1.20+
            pluginManager.registerEvents(new CampfireStartListener(), plugin);
        }
        catch (Exception | LinkageError e) {
            CampfireStartListener.useCampfireStartEvent = false;
        }
        try {
            Class.forName("org.bukkit.event.block.TNTPrimeEvent"); // Bukkit 1.20+
            pluginManager.registerEvents(new TNTPrimeListener(), plugin);
            TNTPrimeUtil.useTNTPrimeEvent = true;
        }
        catch (Exception | LinkageError e) {
            try {
                Class.forName("com.destroystokyo.paper.event.block.TNTPrimeEvent"); // Paper 1.16+
                pluginManager.registerEvents(new LegacyTNTPrimeListener(), plugin);
                TNTPrimeUtil.useTNTPrimeEvent = true;
            }
            catch (Exception | LinkageError ignored) {
                // Ignore registration failures to remain compatible with older servers.
            }
        }

        // Entity Listeners
        pluginManager.registerEvents(new CreatureSpawnListener(), plugin);
        pluginManager.registerEvents(new EntityBlockFormListener(), plugin);
        pluginManager.registerEvents(new EntityChangeBlockListener(), plugin);
        pluginManager.registerEvents(new EntityDamageByBlockListener(), plugin);
        pluginManager.registerEvents(new EntityDamageByEntityListener(), plugin);
        pluginManager.registerEvents(new EntityDeathListener(), plugin);
        pluginManager.registerEvents(new EntityEnterBlockListener(), plugin);
        pluginManager.registerEvents(new EntityExplodeListener(), plugin);
        pluginManager.registerEvents(new EntityInteractListener(), plugin);
        pluginManager.registerEvents(new EntityPlaceListener(), plugin);
        pluginManager.registerEvents(new EntityPickupItemListener(), plugin);
        pluginManager.registerEvents(new EntitySpawnListener(), plugin);
        pluginManager.registerEvents(new CushionBreakListener(), plugin);
        pluginManager.registerEvents(new EntityTransformListener(), plugin);
        pluginManager.registerEvents(new HangingPlaceListener(), plugin);
        pluginManager.registerEvents(new HangingBreakListener(), plugin);
        pluginManager.registerEvents(new HangingBreakByEntityListener(), plugin);
        pluginManager.registerEvents(new VehicleDamageListener(), plugin);
        pluginManager.registerEvents(new VehicleDestroyListener(), plugin);
        pluginManager.registerEvents(new VehicleMoveListener(), plugin);
        pluginManager.registerEvents(new TrackedEntityTeleportListener(), plugin);
        try {
            Class.forName("io.papermc.paper.event.entity.EntityMoveEvent");
            pluginManager.registerEvents(new EntityMoveListener(), plugin);
        }
        catch (Exception | LinkageError ignored) {
            // EntityMoveEvent is unavailable on non-Paper servers.
        }
        try {
            Class.forName("org.bukkit.event.world.EntitiesUnloadEvent");
            pluginManager.registerEvents(new EntityChunkListener(), plugin);
        }
        catch (Exception | LinkageError e) {
            pluginManager.registerEvents(new LegacyEntityChunkListener(), plugin);
        }
        try {
            Class.forName("org.bukkit.event.entity.EntityRemoveEvent");
            pluginManager.registerEvents(new TrackedEntityRemoveListener(), plugin);
        }
        catch (Exception | LinkageError e) {
            try {
                Class.forName("com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent");
                pluginManager.registerEvents(new LegacyVehicleRemoveListener(), plugin);
            }
            catch (Exception | LinkageError ignored) {
                // Entity removal events are unavailable on older Bukkit versions.
            }
        }
        // Paper Listeners / Fallbacks (Player Listeners)
        registerChatListener(pluginManager, plugin, ConfigHandler.isPaper);
        try {
            Class.forName("io.papermc.paper.event.player.PlayerFlowerPotManipulateEvent");
            pluginManager.registerEvents(new FlowerPotManipulateListener(), plugin);
        }
        catch (Exception | LinkageError e) {
            pluginManager.registerEvents(new FlowerPotListener(), plugin);
        }

        // Player Listeners
        pluginManager.registerEvents(new ArmorStandManipulateListener(), plugin);
        pluginManager.registerEvents(new EntityInteractionListener(), plugin);
        pluginManager.registerEvents(new FoodLevelChangeListener(), plugin);
        pluginManager.registerEvents(new InventoryChangeListener(), plugin);
        pluginManager.registerEvents(new InventoryClickListener(), plugin);
        pluginManager.registerEvents(new PlayerBucketEmptyListener(), plugin);
        pluginManager.registerEvents(new PlayerBucketFillListener(), plugin);
        try {
            Class.forName("org.bukkit.event.player.PlayerBucketEntityEvent"); // Bukkit 1.17.1+
            pluginManager.registerEvents(new PlayerBucketEntityListener(), plugin);
        }
        catch (Exception | LinkageError ignored) {
            // PlayerBucketEntityEvent is unavailable before Bukkit 1.17.1.
        }
        pluginManager.registerEvents(new PlayerCommandListener(), plugin);
        pluginManager.registerEvents(new PlayerDeathListener(), plugin);
        pluginManager.registerEvents(new PlayerDropItemListener(), plugin);
        pluginManager.registerEvents(new PlayerHarvestBlockListener(), plugin);
        pluginManager.registerEvents(new PlayerPickupArrowListener(), plugin);
        pluginManager.registerEvents(new PlayerInteractEntityListener(), plugin);
        pluginManager.registerEvents(new PlayerInteractListener(), plugin);
        pluginManager.registerEvents(new PlayerItemBreakListener(), plugin);
        pluginManager.registerEvents(new PlayerJoinListener(), plugin);
        pluginManager.registerEvents(new PlayerQuitListener(), plugin);
        pluginManager.registerEvents(new SignChangeListener(), plugin);
        pluginManager.registerEvents(new SpawnEggUseListener(), plugin);
        pluginManager.registerEvents(new PlayerTakeLecternBookListener(), plugin);
        pluginManager.registerEvents(new ProjectileLaunchListener(), plugin);

        // World Listeners
        pluginManager.registerEvents(new ChunkPopulateListener(), plugin);
        pluginManager.registerEvents(new LeavesDecayListener(), plugin);
        pluginManager.registerEvents(new PortalCreateListener(), plugin);
        pluginManager.registerEvents(new StructureGrowListener(), plugin);
    }

    static void registerChatListener(PluginManager pluginManager, CoreProtect plugin, boolean isPaper) {
        if (isPaper
                && classExists("io.papermc.paper.event.player.AsyncChatEvent")
                && classExists("net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer")) {
            try {
                pluginManager.registerEvents(new PaperChatListener(), plugin);
                return;
            }
            catch (Exception | LinkageError e) {
                // Fall back to Bukkit's PlayerChatListener if Paper's chat event fails to link.
            }
        }
        pluginManager.registerEvents(new PlayerChatListener(), plugin);
    }

    private static boolean classExists(String className) {
        try {
            Class.forName(className);
            return true;
        }
        catch (Exception | LinkageError e) {
            return false;
        }
    }

    public static void registerNetworking() {
        PluginChannelHandshakeListener handshakeListener = new PluginChannelHandshakeListener();
        new PluginChannelListener();
        CoreProtect plugin = CoreProtect.getInstance();
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, PluginChannelHandshakeListener.pluginChannel, handshakeListener);
        plugin.getServer().getPluginManager().registerEvents(handshakeListener, plugin);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, PluginChannelHandshakeListener.pluginChannel);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, PluginChannelListener.pluginChannel);
    }

    public static void unregisterNetworking() {
        PluginChannelHandshakeListener handshakeListener = PluginChannelHandshakeListener.getInstance();
        if (handshakeListener != null) {
            handshakeListener.clearPlayers();
            HandlerList.unregisterAll(handshakeListener);
        }
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null || plugin.getServer() == null) {
            return;
        }
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, PluginChannelHandshakeListener.pluginChannel);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, PluginChannelHandshakeListener.pluginChannel);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, PluginChannelListener.pluginChannel);
    }

}
