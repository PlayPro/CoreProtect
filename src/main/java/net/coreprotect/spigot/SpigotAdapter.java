package net.coreprotect.spigot;

import java.util.List;
import java.util.regex.Matcher;

import org.bukkit.ChatColor;
import org.bukkit.DyeColor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;

import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.MinecraftVersion;
import net.coreprotect.utility.Util;

public class SpigotAdapter implements SpigotInterface {

    public static SpigotInterface ADAPTER;
    public static final int SPIGOT_UNAVAILABLE = 0;
    public static final int SPIGOT_V1_13 = BukkitAdapter.BUKKIT_V1_13;
    public static final int SPIGOT_V1_14 = BukkitAdapter.BUKKIT_V1_14;
    public static final int SPIGOT_V1_15 = BukkitAdapter.BUKKIT_V1_15;
    public static final int SPIGOT_V1_16 = BukkitAdapter.BUKKIT_V1_16;
    public static final int SPIGOT_V1_17 = BukkitAdapter.BUKKIT_V1_17;
    public static final int SPIGOT_V1_18 = BukkitAdapter.BUKKIT_V1_18;
    public static final int SPIGOT_V1_19 = BukkitAdapter.BUKKIT_V1_19;
    public static final int SPIGOT_V1_20 = BukkitAdapter.BUKKIT_V1_20;
    public static final int SPIGOT_V1_21 = BukkitAdapter.BUKKIT_V1_21;
    public static final int SPIGOT_V1_21_5 = BukkitAdapter.BUKKIT_V1_21_5;
    public static final int SPIGOT_V1_21_11 = BukkitAdapter.BUKKIT_V1_21_11;
    public static final int SPIGOT_V26_0 = BukkitAdapter.BUKKIT_V26_0;
    public static final int SPIGOT_V26_1 = BukkitAdapter.BUKKIT_V26_1;
    public static final int SPIGOT_V26_2 = BukkitAdapter.BUKKIT_V26_2;
    public static final int SPIGOT_V26_3 = BukkitAdapter.BUKKIT_V26_3;
    public static final int SPIGOT_V26_4 = BukkitAdapter.BUKKIT_V26_4;

    public static void loadAdapter() {
        if (!ConfigHandler.isSpigot || MinecraftVersion.fromAdapterVersion(ConfigHandler.SERVER_VERSION).isUnknown()) {
            Color.DARK_AQUA = ChatColor.DARK_AQUA.toString();
            SpigotAdapter.ADAPTER = new SpigotAdapter();
            return;
        }

        SpigotAdapter.ADAPTER = new SpigotHandler();
    }

    @Override
    public DyeColor getCushionColor(Entity entity) {
        return null;
    }

    @Override
    public void setCushionColor(Entity entity, DyeColor color) {
    }

    @Override
    public void addHoverComponent(Object message, String[] data) {
        return;
    }

    @Override
    public void setHoverEvent(Object message, String text) {
        return;
    }

    @Override
    public void sendComponent(CommandSender sender, String string, String bypass) {
        if (sender == null || string == null) {
            return;
        }
        StringBuilder message = new StringBuilder();
        StringBuilder plainBuilder = new StringBuilder();

        Matcher matcher = Util.tagParser.matcher(string);
        while (matcher.find()) {
            String value = matcher.group(1);
            if (value != null) {
                if (plainBuilder.length() > 0) {
                    message.append(Chat.unescapeComponentTags(plainBuilder.toString()));
                    plainBuilder.setLength(0);
                }
                String[] data = value.split("\\|", 3);
                if (data.length < 3) {
                    message.append(Chat.COMPONENT_TAG_OPEN).append(value).append(Chat.COMPONENT_TAG_CLOSE);
                }
                else if (data[0].equals(Chat.COMPONENT_COMMAND) || data[0].equals(Chat.COMPONENT_POPUP)) {
                    message.append(processComponent(data[2]));
                }
                else {
                    message.append(Chat.COMPONENT_TAG_OPEN).append(value).append(Chat.COMPONENT_TAG_CLOSE);
                }
            }
            else {
                plainBuilder.append(matcher.group(2));
            }
        }

        if (plainBuilder.length() > 0) {
            message.append(Chat.unescapeComponentTags(plainBuilder.toString()));
        }

        if (bypass != null) {
            message.append(bypass);
        }

        Chat.sendMessage(sender, message.toString());
    }

    @Override
    public void sendMessage(CommandSender sender, String message) {
        sender.sendMessage(message);
    }

    @Override
    public void sendLink(CommandSender sender, String label, String display, String url) {
        sendLink(sender, label, display, null, url);
    }

    @Override
    public void sendLink(CommandSender sender, String label, String display, String suffix, String url) {
        if (sender == null) {
            return;
        }
        String safeLabel = label == null ? "" : label;
        String safeDisplay = display == null ? "" : display;
        String safeSuffix = suffix == null ? "" : suffix;
        String plain = safeLabel + safeDisplay + safeSuffix;
        if (sender instanceof ConsoleCommandSender) {
            plain = Chat.downsampleDarkAqua(plain);
        }
        sender.sendMessage(plain);
    }

    @Override
    public boolean setVillagerReputations(Villager villager, List<?> reputations) {
        return false;
    }

    @Override
    public Object getVillagerGossipDecayTime(Villager villager) {
        return null;
    }

    @Override
    public void setVillagerGossipDecayTime(Villager villager, Object value) {
    }

    public String processComponent(String component) {
        return Chat.unescapeComponent(component);
    }
}
