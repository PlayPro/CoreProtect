package net.coreprotect.paper;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.Plugin;

import net.coreprotect.command.ui.UiForm;
import net.coreprotect.command.ui.UiScreen;

public interface PaperInterface {

    public InventoryHolder getHolder(Inventory holder, boolean useSnapshot);

    public BlockState getBlockState(Block block, boolean useSnapshot);

    public boolean isStopping(Server server);

    LivingEntity getFireworkRider(Firework firework);

    public double getAverageTickTime(Server server);

    public boolean isCopperGolemInteracting(Entity entity);

    public String getLine(Sign sign, int line);

    public Boolean getSignInteractionSide(Sign sign, Player player);

    public boolean isAttached(Block block, Block scanBlock, BlockData blockData, int scanMin);

    public boolean isReplaceable(Block block);

    public CompletableFuture<Boolean> teleportAsync(Entity entity, Location location);

    public void prefetchChunk(World world, int chunkX, int chunkZ);

    public boolean isOwnedByCurrentRegion(Entity entity);

    public boolean isOwnedByCurrentRegion(World world, int chunkX, int chunkZ);

    public boolean executeEntityTask(Plugin plugin, Entity entity, Runnable task, Runnable retiredTask);

    public boolean executeEntityTask(Plugin plugin, Entity entity, Runnable task, Runnable retiredTask, long delayTicks);

    public void scheduleSyncDelayedTask(Plugin plugin, Runnable task, Runnable retiredTask, Object regionData, long delayTicks);

    public Object scheduleSyncRepeatingTask(Plugin plugin, Runnable task, Object regionData, long delayTicks, long periodTicks);

    public void scheduleAsyncDelayedTask(Plugin plugin, Runnable task, long delayTicks);

    public boolean cancelScheduledTask(Object task);

    public boolean getEntityMeta(LivingEntity entity, List<Object> info);

    public boolean setEntityMeta(Entity entity, Object value, int count);

    public String getSkullOwner(Skull skull);

    public String getSkullSkin(Skull skull);

    public void setSkullOwner(Skull skull, String owner);

    public void setSkullSkin(Skull skull, String skin);

    public List<Object> getVillagerReputations(Villager villager);

    public boolean setVillagerReputations(Villager villager, List<?> reputations);

    public Object getVillagerRestocksToday(Villager villager);

    public void setVillagerRestocksToday(Villager villager, Object value);

    public void addMerchantRecipeMeta(MerchantRecipe recipe, List<Object> recipeData);

    public void setMerchantRecipeMeta(MerchantRecipe recipe, List<?> recipeData);

    default boolean sendComponent(CommandSender sender, String string, String bypass) {
        return false;
    }

    default boolean sendMessage(CommandSender sender, String message) {
        return false;
    }

    default boolean sendLink(CommandSender sender, String label, String display, String suffix, String url) {
        return false;
    }

    default boolean supportsCommandUi(CommandSender sender) {
        return false;
    }

    default boolean showUiScreen(Player player, UiScreen screen) {
        return false;
    }

    default boolean showUiForm(Player player, UiForm form) {
        return false;
    }

    default void closeUi(Player player) {
    }

}
