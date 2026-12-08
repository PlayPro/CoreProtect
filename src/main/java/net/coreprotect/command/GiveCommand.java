package net.coreprotect.command;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.parser.GivableItemIdParser;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.Util;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public class GiveCommand {

  public enum GiveResult {
    GIVEN,
    INVENTORY_FULL,
    INVALID_ITEM,
    NO_PERMISSION,
    UNAVAILABLE
  }

  public static void runCommand(CommandSender sender, Command command, boolean permission, String[] args) {
    String fallback = (command != null && command.getName() != null && !command.getName().trim().isEmpty()) ? command.getName().trim() : "co";
    runCommand(sender, command, fallback, permission, args);
  }

  public static void runCommand(CommandSender sender, Command command, String label, boolean permission, String[] args) {
    if (UiContext.current() == UiFlag.DEFAULT && args != null) {
      CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
      if (flagResult.flag != UiFlag.DEFAULT) {
        try (UiContext.Scope ignored = UiContext.push(flagResult.flag)) {
          runCommand(sender, command, label, permission, flagResult.args);
        }
        return;
      }
      args = flagResult.args;
    }
    String safeLabel = (label != null && !label.trim().isEmpty())
            ? label.trim()
            : ((command != null && command.getName() != null && !command.getName().trim().isEmpty()) ? command.getName().trim() : "co");
    if (!permission) {
      Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
      return;
    }

    Long itemId = GivableItemIdParser.parseStrictGivableItemId(args);
    if (itemId == null) {
      Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " give <itemId>")).build());
      return;
    }

    if (!(sender instanceof Player)) {
      Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.ACTION_NOT_SUPPORTED)).build());
      return;
    }

    Player player = (Player) sender;
    if (!isLivePlayer(player)) {
      return;
    }
    Util.SenderConnection connection = Util.captureSenderConnection(player);
    giveItem(player, itemId.longValue(), false, true, true).whenComplete((result, error) -> {
      if (error != null || result == null || !connection.isConnected()) {
        return;
      }
      switch (result) {
        case GIVEN:
          break;
        case INVENTORY_FULL:
          Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.INVENTORY_FULL)).build());
          break;
        case INVALID_ITEM:
          Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.INVALID_ITEM_ID)).build());
          break;
        case NO_PERMISSION:
          Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
          break;
        case UNAVAILABLE:
          Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.ACTION_NOT_SUPPORTED)).build());
          break;
      }
    });
  }

  public static CompletableFuture<GiveResult> giveItem(Player player, long itemId) {
    return giveItem(player, itemId, true, true, true);
  }

  private static CompletableFuture<GiveResult> giveItem(Player player, long itemId, boolean checkPermissionInline, boolean checkPermissionDeferred, boolean enforceLivePlayer) {
    if (player == null) {
      return CompletableFuture.completedFuture(GiveResult.UNAVAILABLE);
    }

    if (isOwningThread(player)) {
      return CompletableFuture.completedFuture(giveItemOnOwningThread(player, itemId, checkPermissionInline, enforceLivePlayer));
    }

    if (enforceLivePlayer && !isLivePlayer(player)) {
      return CompletableFuture.completedFuture(GiveResult.UNAVAILABLE);
    }

    Util.SenderConnection connection = Util.captureSenderConnection(player);
    CoreProtect plugin = CoreProtect.getInstance();
    if (plugin == null || !plugin.isEnabled()) {
      return CompletableFuture.completedFuture(GiveResult.UNAVAILABLE);
    }

    CompletableFuture<GiveResult> future = new CompletableFuture<GiveResult>();
    Scheduler.executeEntityTask(
        plugin,
        player,
        () -> {
          try {
            if (!connection.isConnected()) {
              future.complete(GiveResult.UNAVAILABLE);
              return;
            }
            future.complete(giveItemOnOwningThread(player, itemId, checkPermissionDeferred, enforceLivePlayer));
          }
          catch (Throwable failure) {
            future.completeExceptionally(failure);
            if (failure instanceof Error) {
              throw (Error) failure;
            }
          }
        },
        () -> future.complete(GiveResult.UNAVAILABLE));
    return future;
  }

  private static boolean isLivePlayer(Player player) {
    if (player == null) {
      return false;
    }
    Server server = Bukkit.getServer();
    if (server == null) {
      return true;
    }
    if (!player.isOnline()) {
      return false;
    }
    UUID uuid = player.getUniqueId();
    return uuid == null || server.getPlayer(uuid) == player;
  }

  private static boolean isOwningThread(Player player) {
    if (ConfigHandler.isFolia) {
      return PaperAdapter.ADAPTER == null || PaperAdapter.ADAPTER.isOwnedByCurrentRegion(player);
    }
    return Bukkit.getServer() == null || Bukkit.isPrimaryThread();
  }

  private static GiveResult giveItemOnOwningThread(Player player, long itemId, boolean checkPermission, boolean enforceLivePlayer) {
    if (enforceLivePlayer && !isLivePlayer(player)) {
      return GiveResult.UNAVAILABLE;
    }
    if (checkPermission && !player.hasPermission("coreprotect.give")) {
      return GiveResult.NO_PERMISSION;
    }

    ItemStack item = itemId >= 0 && itemId <= Integer.MAX_VALUE ? ItemUtils.getGivableItem((int) itemId) : null;
    if (item == null) {
      return GiveResult.INVALID_ITEM;
    }

    PlayerInventory inventory = player.getInventory();
    if (inventory == null) {
      return GiveResult.UNAVAILABLE;
    }

    ItemStack[] storageContents = inventory.getStorageContents();
    if (storageContents != null && storageContents.length > 0) {
      ItemStack[] snapshot = ItemUtils.getContainerState(storageContents);
      long remaining = ItemUtils.insertIntoContainerSnapshot(snapshot, item, item.getAmount(), inventory.getMaxStackSize());
      if (remaining > 0) {
        return GiveResult.INVENTORY_FULL;
      }
    }

    Map<Integer, ItemStack> leftover = inventory.addItem(item);
    if (leftover != null && !leftover.isEmpty()) {
      return GiveResult.INVENTORY_FULL;
    }
    return GiveResult.GIVEN;
  }
}
