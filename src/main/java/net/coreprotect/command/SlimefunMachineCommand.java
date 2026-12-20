package net.coreprotect.command;

import java.lang.reflect.Method;
import java.util.Set;

import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.slimefun.MachineInventorySnapshot;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.SlimefunItemId;

/** Read-only inspection of an already loaded Slimefun BlockMenu. */
public final class SlimefunMachineCommand {
    private static final String PREFIX = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- ";

    private SlimefunMachineCommand() {
    }

    public static void run(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("coreprotect.lookup") || !sender.hasPermission("coreprotect.lookup.container")
                || !sender.hasPermission("coreprotect.inspect")) {
            Chat.sendMessage(sender, PREFIX + Phrase.build(Phrase.NO_PERMISSION));
            return;
        }
        if (!(sender instanceof Player)) {
            Chat.sendMessage(sender, PREFIX + Phrase.build(Phrase.COMMAND_PLAYERS));
            return;
        }
        if (!CoreProtectRuntime.checkCommandReadiness(sender, false)) {
            return;
        }
        if (args.length > 2 || (args.length == 2 && !SlimefunItemId.safeForDisplay(args[1]))) {
            Chat.sendMessage(sender, PREFIX + "Usage: /" + label + " sfmachine [Slimefun ID]");
            return;
        }
        String filter = args.length == 2 ? args[1] : null;
        Player player = (Player) sender;
        Block block = player.getTargetBlockExact(6);
        if (block == null) {
            Chat.sendMessage(sender, PREFIX + "Look at a loaded Slimefun machine within six blocks.");
            return;
        }
        if (ConfigHandler.isFolia && (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(block.getWorld(), block.getX() >> 4, block.getZ() >> 4))) {
            Chat.sendMessage(sender, PREFIX + "Machine is outside your current region; move closer and try again.");
            return;
        }
        Plugin slimefun = player.getServer().getPluginManager().getPlugin("Slimefun");
        if (slimefun == null || !slimefun.isEnabled()) {
            Chat.sendMessage(sender, PREFIX + "Slimefun is not enabled.");
            return;
        }
        try {
            // Resolve against the currently enabled plugin for every call. Keeping
            // these classes or menu references across unloads pins a classloader.
            ClassLoader loader = slimefun.getClass().getClassLoader();
            Class<?> storage = Class.forName("me.mrCookieSlime.Slimefun.api.BlockStorage", false, loader);
            Class<?> menuType = Class.forName("me.mrCookieSlime.Slimefun.api.inventory.BlockMenu", false, loader);
            Class<?> presetType = Class.forName("me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset", false, loader);
            Method hasInventory = storage.getMethod("hasInventory", Block.class);
            // getInventory can lazily create/load a menu. Only call it for an
            // already loaded inventory to avoid changing Slimefun storage.
            if (!Boolean.TRUE.equals(hasInventory.invoke(null, block))) {
                Chat.sendMessage(sender, PREFIX + "No loaded Slimefun BlockMenu at that block (universal menus are not supported).");
                return;
            }
            Object menu = storage.getMethod("getInventory", Block.class).invoke(null, block);
            if (menu == null || !menuType.isInstance(menu)) {
                Chat.sendMessage(sender, PREFIX + "The machine menu is no longer available.");
                return;
            }
            Object preset = menuType.getMethod("getPreset").invoke(menu);
            Object rawSlots = presetType.getMethod("getInventorySlots").invoke(preset);
            Object rawInventory = menuType.getMethod("toInventory").invoke(menu);
            if (!(rawSlots instanceof Set) || !(rawInventory instanceof Inventory)) {
                Chat.sendMessage(sender, PREFIX + "This Slimefun menu version is not supported.");
                return;
            }
            MachineInventorySnapshot snapshot = MachineInventorySnapshot.capture((Inventory) rawInventory, (Set<?>) rawSlots);
            Object rawMachineId = storage.getMethod("checkID", Block.class).invoke(null, block);
            String machineId = rawMachineId instanceof String && SlimefunItemId.safeForDisplay((String) rawMachineId)
                    ? (String) rawMachineId : "unknown";
            Chat.sendMessage(sender, PREFIX + "Live machine " + machineId + " at " + block.getX() + ", " + block.getY() + ", " + block.getZ() + " (read-only; not history):");
            int matches = 0;
            for (int slot : snapshot.slots()) {
                ItemStack item = snapshot.itemAt(slot);
                if (item == null || item.getAmount() <= 0 || BlockUtils.isAir(item.getType())) {
                    continue;
                }
                String id = item.hasItemMeta() ? SlimefunItemId.fromMeta(item.getItemMeta()) : null;
                if (filter != null && (id == null || !id.equalsIgnoreCase(filter))) {
                    continue;
                }
                matches++;
                Chat.sendMessage(sender, Color.GREY + "  Slot " + slot + ": " + Color.WHITE + item.getAmount() + "x "
                        + item.getType().name() + (id == null ? "" : Color.AQUA + " [" + id + "]"));
            }
            if (matches == 0) {
                Chat.sendMessage(sender, PREFIX + "No matching items in the machine's stored slots.");
            }
        }
        catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            sender.getServer().getLogger().warning("CoreProtect could not inspect a Slimefun machine: " + e.getClass().getSimpleName());
            Chat.sendMessage(sender, PREFIX + "Unable to read this machine with the installed Slimefun version.");
        }
    }
}
