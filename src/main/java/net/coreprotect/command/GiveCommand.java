package net.coreprotect.command;

import java.util.Map;

import net.coreprotect.command.parser.GivableItemIdParser;
import net.coreprotect.language.Phrase;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ItemUtils;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public class GiveCommand {
  public static void runCommand(CommandSender sender, Command command, boolean permission, String[] args) {
    String fallback = (command != null && command.getName() != null && !command.getName().trim().isEmpty()) ? command.getName().trim() : "co";
    runCommand(sender, command, fallback, permission, args);
  }

  public static void runCommand(CommandSender sender, Command command, String label, boolean permission, String[] args) {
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

    ItemStack item = itemId <= Integer.MAX_VALUE ? ItemUtils.getGivableItem(itemId.intValue()) : null;
    if (item == null) {
      Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.INVALID_ITEM_ID)).build());
      return;
    }

    Player player = (Player) sender;
    PlayerInventory inventory = player.getInventory();
    ItemStack[] storageContents = inventory.getStorageContents();
    if (storageContents != null && storageContents.length > 0) {
      ItemStack[] snapshot = ItemUtils.getContainerState(storageContents);
      long remaining = ItemUtils.insertIntoContainerSnapshot(snapshot, item, item.getAmount(), inventory.getMaxStackSize());
      if (remaining > 0) {
        Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.INVENTORY_FULL)).build());
        return;
      }
    }

    Map<Integer, ItemStack> leftover = inventory.addItem(item);
    if (leftover != null && !leftover.isEmpty()) {
      Chat.sendMessage(sender, new ChatMessage(Phrase.build(Phrase.INVENTORY_FULL)).build());
    }
  }
}
