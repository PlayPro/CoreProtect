package net.coreprotect.paper;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.Plugin;

import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.AdapterRegistry;
import net.coreprotect.utility.MinecraftVersion;
import net.coreprotect.utility.SkullProfileUtils;

public class PaperAdapter implements PaperInterface {

    public static PaperInterface ADAPTER;
    public static final int PAPER_UNAVAILABLE = 0;
    public static final int PAPER_V1_13 = BukkitAdapter.BUKKIT_V1_13;
    public static final int PAPER_V1_14 = BukkitAdapter.BUKKIT_V1_14;
    public static final int PAPER_V1_15 = BukkitAdapter.BUKKIT_V1_15;
    public static final int PAPER_V1_16 = BukkitAdapter.BUKKIT_V1_16;
    public static final int PAPER_V1_17 = BukkitAdapter.BUKKIT_V1_17;
    public static final int PAPER_V1_18 = BukkitAdapter.BUKKIT_V1_18;
    public static final int PAPER_V1_19 = BukkitAdapter.BUKKIT_V1_19;
    public static final int PAPER_V1_20 = BukkitAdapter.BUKKIT_V1_20;
    public static final int PAPER_V1_21 = BukkitAdapter.BUKKIT_V1_21;
    public static final int PAPER_V1_21_5 = BukkitAdapter.BUKKIT_V1_21_5;
    public static final int PAPER_V1_21_7 = BukkitAdapter.BUKKIT_V1_21_7;
    public static final int PAPER_V1_21_11 = BukkitAdapter.BUKKIT_V1_21_11;
    public static final int PAPER_V26_0 = BukkitAdapter.BUKKIT_V26_0;
    public static final int PAPER_V26_1 = BukkitAdapter.BUKKIT_V26_1;
    public static final int PAPER_V26_2 = BukkitAdapter.BUKKIT_V26_2;
    public static final int PAPER_V26_3 = BukkitAdapter.BUKKIT_V26_3;
    public static final int PAPER_V26_4 = BukkitAdapter.BUKKIT_V26_4;

    public static void loadAdapter() {
        PaperAdapter.ADAPTER = resolveAdapter(ConfigHandler.isPaper, ConfigHandler.SERVER_VERSION);
    }

    static PaperInterface resolveAdapter(boolean paper, int paperVersion) {
        if (!paper || paperVersion == PAPER_UNAVAILABLE) {
            return new PaperAdapter();
        }

        return Registry.ADAPTERS.resolve(paperVersion);
    }

    private static final class Registry {
        private static final AdapterRegistry<PaperInterface> ADAPTERS = AdapterRegistry.<PaperInterface>builder(() -> (PaperInterface) new PaperHandler())
                .register(MinecraftVersion.of(26, 2), () -> (PaperInterface) new Paper_v26_2())
                .register(MinecraftVersion.of(26, 1), () -> (PaperInterface) new Paper_v26_1())
                .register(MinecraftVersion.of(26, 0), () -> (PaperInterface) new Paper_v26_0())
                .register(MinecraftVersion.of(1, 21, 7), () -> (PaperInterface) new Paper_v1_21_7())
                .register(MinecraftVersion.of(1, 20), () -> (PaperInterface) new Paper_v1_20())
                .register(MinecraftVersion.of(1, 19), () -> (PaperInterface) new Paper_v1_19())
                .register(MinecraftVersion.of(1, 17), () -> (PaperInterface) new Paper_v1_17())
                .build();
    }

    @Override
    public InventoryHolder getHolder(Inventory holder, boolean useSnapshot) {
        return holder.getHolder();
    }

    @Override
    public BlockState getBlockState(Block block, boolean useSnapshot) {
        return block.getState();
    }

    @Override
    public LivingEntity getFireworkRider(Firework firework) {
        return BukkitAdapter.ADAPTER.getFireworkRider(firework);
    }

    @Override
    public boolean isStopping(Server server) {
        return false;
    }

    @Override
    public double getAverageTickTime(Server server) {
        return -1.0D;
    }

    @Override
    public boolean isCopperGolemInteracting(Entity entity) {
        return false;
    }

    @Override
    public String getLine(Sign sign, int line) {
        return BukkitAdapter.ADAPTER.getLine(sign, line);
    }

    @Override
    public Boolean getSignInteractionSide(Sign sign, Player player) {
        return BukkitAdapter.ADAPTER.getSignInteractionSide(sign, player);
    }

    @Override
    public boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin) {
        return true;
    }

    @Override
    public boolean isReplaceable(Block block) {
        return BukkitAdapter.ADAPTER != null ? BukkitAdapter.ADAPTER.isReplaceable(block) : BukkitAdapter.isBasicReplaceable(block);
    }

    @Override
    public CompletableFuture<Boolean> teleportAsync(Entity entity, Location location) {
        return CompletableFuture.completedFuture(entity.teleport(location));
    }

    @Override
    public void prefetchChunk(World world, int chunkX, int chunkZ) {
        // chunk prefetching requires the Paper async chunk API
    }

    @Override
    public boolean isOwnedByCurrentRegion(Entity entity) {
        return true;
    }

    @Override
    public boolean isOwnedByCurrentRegion(World world, int chunkX, int chunkZ) {
        return true;
    }

    @Override
    public boolean executeEntityTask(Plugin plugin, Entity entity, Runnable task, Runnable retiredTask) {
        return false;
    }

    @Override
    public boolean executeEntityTask(Plugin plugin, Entity entity, Runnable task, Runnable retiredTask, long delayTicks) {
        return false;
    }

    @Override
    public void scheduleSyncDelayedTask(Plugin plugin, Runnable task, Runnable retiredTask, Object regionData, long delayTicks) {
    }

    @Override
    public Object scheduleSyncRepeatingTask(Plugin plugin, Runnable task, Object regionData, long delayTicks, long periodTicks) {
        return null;
    }

    @Override
    public void scheduleAsyncDelayedTask(Plugin plugin, Runnable task, long delayTicks) {
    }

    @Override
    public boolean cancelScheduledTask(Object task) {
        return false;
    }

    @Override
    public boolean getEntityMeta(LivingEntity entity, List<Object> info) {
        return false;
    }

    @Override
    public boolean setEntityMeta(Entity entity, Object value, int count) {
        return false;
    }

    @Override
    public String getSkullOwner(Skull skull) {
        String owner = BukkitAdapter.ADAPTER == null ? null : BukkitAdapter.ADAPTER.getSkullProfileOwner(skull);
        if (owner != null) {
            return owner;
        }

        OfflinePlayer player = skull.getOwningPlayer();
        if (player == null || player.getUniqueId() == null) {
            return null;
        }

        return player.getUniqueId().toString();
    }

    @Override
    public void setSkullOwner(Skull skull, String owner) {
        UUID uuid = SkullProfileUtils.parseOwnerUuid(owner);
        if (uuid != null) {
            skull.setOwningPlayer(Bukkit.getOfflinePlayer(uuid));
        }
        else if (BukkitAdapter.ADAPTER != null && SkullProfileUtils.isOwnerName(owner)) {
            BukkitAdapter.ADAPTER.setSkullProfileOwner(skull, owner);
        }
    }

    @Override
    public String getSkullSkin(Skull skull) {
        return BukkitAdapter.ADAPTER == null ? null : BukkitAdapter.ADAPTER.getSkullSkin(skull);
    }

    @Override
    public void setSkullSkin(Skull skull, String skin) {
        if (BukkitAdapter.ADAPTER != null) {
            BukkitAdapter.ADAPTER.setSkullSkin(skull, skin);
        }
    }

    @Override
    public List<Object> getVillagerReputations(Villager villager) {
        return List.of();
    }

    @Override
    public boolean setVillagerReputations(Villager villager, List<?> reputations) {
        return false;
    }

    @Override
    public Object getVillagerRestocksToday(Villager villager) {
        return null;
    }

    @Override
    public void setVillagerRestocksToday(Villager villager, Object value) {
    }

    @Override
    public void addMerchantRecipeMeta(MerchantRecipe recipe, List<Object> recipeData) {
    }

    @Override
    public void setMerchantRecipeMeta(MerchantRecipe recipe, List<?> recipeData) {
    }

}
