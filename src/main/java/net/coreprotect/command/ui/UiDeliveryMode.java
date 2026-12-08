package net.coreprotect.command.ui;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.config.Config;
import net.coreprotect.paper.PaperAdapter;

public enum UiDeliveryMode {
    DIALOG,
    CHAT;

    public static UiDeliveryMode resolve(CommandSender sender, UiFlag flag, boolean inspectorLookup) {
        UiFlag effectiveFlag = flag == null ? UiFlag.DEFAULT : flag;
        if (effectiveFlag == UiFlag.FORCE_CHAT) {
            return CHAT;
        }
        if (!(sender instanceof Player)) {
            return CHAT;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(sender)) {
            return CHAT;
        }
        if (effectiveFlag == UiFlag.FORCE_UI) {
            return DIALOG;
        }
        Player player = (Player) sender;
        Config config = player.getWorld() != null ? Config.getConfig(player.getWorld()) : Config.getGlobal();
        if (config == null) {
            config = Config.getGlobal();
        }
        if (config == null) {
            return CHAT;
        }
        return inspectorLookup ? (config.INSPECTOR_UI ? DIALOG : CHAT) : (config.COMMAND_UI ? DIALOG : CHAT);
    }

    public static UiDeliveryMode resolve(CommandSender sender, boolean inspectorLookup) {
        return resolve(sender, UiContext.current(), inspectorLookup);
    }
}
