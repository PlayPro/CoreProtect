package net.coreprotect.command.ui;

import org.bukkit.entity.Player;

@FunctionalInterface
public interface UiCallback {
    void accept(Player player, UiResponse response);
}
