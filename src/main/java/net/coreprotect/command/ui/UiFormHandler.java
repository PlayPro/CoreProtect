package net.coreprotect.command.ui;

import org.bukkit.entity.Player;

@FunctionalInterface
public interface UiFormHandler {
    void onSubmit(Player player, UiResponse response);
}
