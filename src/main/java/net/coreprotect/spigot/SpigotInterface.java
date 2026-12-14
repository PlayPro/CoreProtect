package net.coreprotect.spigot;

import java.util.List;

import org.bukkit.DyeColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;

public interface SpigotInterface {

    public DyeColor getCushionColor(Entity entity);

    public void setCushionColor(Entity entity, DyeColor color);

    public void addHoverComponent(Object message, String[] data);

    public void setHoverEvent(Object message, String text);

    public void sendComponent(CommandSender sender, String string, String bypass);

    public void sendMessage(CommandSender sender, String message);

    public void sendLink(CommandSender sender, String label, String display, String url);

    public void sendLink(CommandSender sender, String label, String display, String suffix, String url);

    public boolean setVillagerReputations(Villager villager, List<?> reputations);

    public Object getVillagerGossipDecayTime(Villager villager);

    public void setVillagerGossipDecayTime(Villager villager, Object value);

}
