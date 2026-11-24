package net.coreprotect.utility;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.language.Phrase;
import net.coreprotect.spigot.SpigotAdapter;

public final class Chat {

    public static final String COMPONENT_TAG_OPEN = "<COMPONENT>";
    public static final String COMPONENT_TAG_CLOSE = "</COMPONENT>";
    public static final String COMPONENT_COMMAND = "COMMAND";
    public static final String COMPONENT_POPUP = "POPUP";
    public static final String COMPONENT_PIPE = "<PIPE/>";
    public static final String COMPONENT_NEWLINE = "<NEWLINE/>";
    public static final String COMPONENT_TAG_OPEN_ESCAPED = "<COMPONENT_OPEN/>";
    public static final String COMPONENT_TAG_CLOSE_ESCAPED = "<COMPONENT_CLOSE/>";

    private Chat() {
        throw new IllegalStateException("Utility class");
    }

    public static String escapeComponentTags(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        return text.replace(COMPONENT_TAG_OPEN, COMPONENT_TAG_OPEN_ESCAPED)
                .replace(COMPONENT_TAG_CLOSE, COMPONENT_TAG_CLOSE_ESCAPED);
    }

    public static String unescapeComponentTags(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        return text.replace(COMPONENT_TAG_OPEN_ESCAPED, COMPONENT_TAG_OPEN)
                .replace(COMPONENT_TAG_CLOSE_ESCAPED, COMPONENT_TAG_CLOSE);
    }

    public static String escapeComponent(String text) {
        return escapeComponentTags(text).replace("|", COMPONENT_PIPE).replace("\n", COMPONENT_NEWLINE);
    }

    public static String unescapeComponent(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        return unescapeComponentTags(text.replace(COMPONENT_PIPE, "|").replace(COMPONENT_NEWLINE, "\n"));
    }

    public static String translateColorCodes(String text) {
        if (text == null) {
            return null;
        }
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    public static void sendComponent(CommandSender sender, String string, String bypass) {
        SpigotAdapter.ADAPTER.sendComponent(sender, string, bypass);
    }

    public static void sendComponent(CommandSender sender, String string) {
        sendComponent(sender, string, null);
    }

    public static void sendLookupComponents(CommandSender sender, String result) {
        if (result.indexOf('\n') >= 0) {
            for (String line : result.split("\n")) {
                sendComponent(sender, line);
            }
        }
        else if (!result.isEmpty()) {
            sendComponent(sender, result);
        }
    }

    public static void sendLookupComponents(CommandSender sender, Iterable<String> results) {
        for (String line : results) {
            sendComponent(sender, line);
        }
    }

    public static void sendSignLookupComponents(CommandSender sender, Iterable<String> results) {
        for (String row : results) {
            String[] parts = row.split("\n", 2);
            if (!parts[0].isEmpty()) {
                sendComponent(sender, parts[0], parts.length == 2 ? parts[1] : null);
            }
        }
    }

    public static void sendMessage(CommandSender sender, String message) {
        if (sender instanceof ConsoleCommandSender) {
            message = message.replace(Color.DARK_AQUA, ChatColor.DARK_AQUA.toString());
        }
        else if (sender instanceof Player && SpigotAdapter.ADAPTER != null && containsUrlCandidate(message)) {
            SpigotAdapter.ADAPTER.sendMessage(sender, message);
            return;
        }

        sender.sendMessage(message);
    }

    public static void sendLink(CommandSender sender, String label, String display, String url) {
        if (sender == null) {
            return;
        }
        String safeLabel = label == null ? "" : label;
        String safeDisplay = display == null ? "" : display;
        if (sender instanceof ConsoleCommandSender || !(sender instanceof Player) || SpigotAdapter.ADAPTER == null || !isValidHttpUrl(url)) {
            String plain = safeLabel + safeDisplay;
            if (sender instanceof ConsoleCommandSender) {
                plain = plain.replace(Color.DARK_AQUA, ChatColor.DARK_AQUA.toString());
            }
            sender.sendMessage(plain);
            return;
        }

        SpigotAdapter.ADAPTER.sendLink(sender, safeLabel, safeDisplay, url);
    }

    public static void sendLink(CommandSender sender, String prefix, Phrase phrase, String valueColor, String display, String url) {
        String safePrefix = prefix == null ? "" : prefix;
        String safeDisplay = display == null ? "" : display;
        String built = (valueColor != null && !valueColor.isEmpty())
                ? Phrase.build(phrase, valueColor, safeDisplay)
                : Phrase.build(phrase, safeDisplay);
        String rendered = safePrefix + built;
        if (!safeDisplay.isEmpty()) {
            int index = rendered.lastIndexOf(safeDisplay);
            if (index >= 0 && index + safeDisplay.length() == rendered.length()) {
                sendLink(sender, rendered.substring(0, index), safeDisplay, url);
                return;
            }
        }
        sendMessage(sender, rendered);
    }

    public static void sendConsoleMessage(String string) {
        if (string != null) {
            string = string.replace(Color.DARK_AQUA, ChatColor.DARK_AQUA.toString());
        }
        Bukkit.getServer().getConsoleSender().sendMessage(string);
    }

    private static boolean containsUrlCandidate(String message) {
        if (message == null || message.length() < 4) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("http://") || lower.contains("https://") || lower.contains("www.");
    }

    private static boolean isValidHttpUrl(String url) {
        if (url == null) {
            return false;
        }
        String value = url.trim();
        if (value.isEmpty()) {
            return false;
        }
        boolean wasWww = value.regionMatches(true, 0, "www.", 0, 4);
        if (wasWww) {
            value = "https://" + value;
        }
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                    || host == null || host.isEmpty()) {
                return false;
            }
            boolean hasAlnum = false;
            for (int i = 0; i < host.length(); i++) {
                char ch = host.charAt(i);
                if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) {
                    hasAlnum = true;
                    break;
                }
            }
            if (!hasAlnum) {
                return false;
            }
            if (wasWww) {
                int dotAfterWww = host.indexOf('.', 4);
                return dotAfterWww > 4 && dotAfterWww < host.length() - 1;
            }
            return true;
        }
        catch (URISyntaxException e) {
            return false;
        }
    }

    public static void console(String string) {
        if (string.startsWith("-") || string.startsWith("[")) {
            Bukkit.getLogger().log(Level.INFO, string);
        }
        else {
            Bukkit.getLogger().log(Level.INFO, "[CoreProtect] " + string);
        }
    }

    public static void sendGlobalMessage(CommandSender user, String string) {
        if (user instanceof ConsoleCommandSender) {
            sendMessage(user, Color.DARK_AQUA + "[CoreProtect] " + Color.WHITE + string);
            return;
        }

        Server server = Bukkit.getServer();
        server.getConsoleSender().sendMessage("[CoreProtect] " + string);
        for (Player player : server.getOnlinePlayers()) {
            if (player.isOp() && !player.getName().equals(user.getName())) {
                sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + string);
            }
        }
        if (user instanceof Player) {
            if (((Player) user).isOnline()) {
                sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + string);
            }
        }
    }

}
