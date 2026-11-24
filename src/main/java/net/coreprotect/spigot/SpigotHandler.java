package net.coreprotect.spigot;

import java.lang.reflect.Method;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.DyeColor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;

import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.model.entity.VillagerReputationData;
import net.coreprotect.utility.AdapterMethods;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.ErrorReporter;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Text;

public class SpigotHandler extends SpigotAdapter implements SpigotInterface {

    private static final Class<?> REPUTATION_TYPE = AdapterMethods.findType("org.bukkit.entity.Villager$ReputationType");
    private static final Pattern URL_PATTERN = Pattern.compile("(?i)\\b((?:https?://[a-z0-9.-]+|www\\.[a-z0-9-]+(?:\\.[a-z0-9-]+)+)(?::\\d+)?(?:[/?#][^\\s§]*)?)");
    public static ChatColor DARK_AQUA = ChatColor.of("#31b0e8");

    public SpigotHandler() {
        Color.DARK_AQUA = SpigotHandler.DARK_AQUA.toString();
    }

    @Override
    public DyeColor getCushionColor(Entity entity) {
        try {
            Object handle = AdapterMethods.invokeNoArguments(entity, "getHandle");
            Object color = AdapterMethods.invokeNoArguments(handle, "getColor");
            Object id = AdapterMethods.invokeNoArguments(color, "getId");
            if (!(id instanceof Number)) {
                return null;
            }
            return DyeColor.getByWoolData(((Number) id).byteValue());
        }
        catch (ReflectiveOperationException | LinkageError e) {
            ErrorReporter.report(e);
            return null;
        }
    }

    @Override
    public void setCushionColor(Entity entity, DyeColor color) {
        if (color == null) {
            return;
        }
        try {
            Object handle = AdapterMethods.invokeNoArguments(entity, "getHandle");
            if (handle == null) {
                return;
            }
            Method getter = AdapterMethods.find(handle.getClass(), "getColor");
            if (getter == null) {
                return;
            }
            Class<?> colorClass = getter.getReturnType();
            Method resolveColor = AdapterMethods.find(colorClass, "byId", int.class);
            Method setColor = AdapterMethods.find(handle.getClass(), "setColor", colorClass);
            if (resolveColor != null && setColor != null) {
                Object value = resolveColor.invoke(null, (int) color.getWoolData());
                if (value != null) {
                    setColor.invoke(handle, value);
                }
            }
        }
        catch (ReflectiveOperationException | LinkageError e) {
            ErrorReporter.report(e);
        }
    }

    @Override
    public void addHoverComponent(Object message, String[] data) {
        if (data == null || data.length < 3) {
            return;
        }
        try {
            TextComponent component = new TextComponent();
            appendLegacyText(component, processComponent(data[2]), false, null, true);
            if (Config.getGlobal().HOVER_EVENTS) {
                component.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text(buildHoverComponents(processComponent(data[1])))));
            }
            ((TextComponent) message).addExtra(component);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    @Override
    public void setHoverEvent(Object component, String text) {
        if (Config.getGlobal().HOVER_EVENTS) {
            ((TextComponent) component).setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text(buildHoverComponents(text))));
        }
    }

    @Override
    public void sendComponent(CommandSender sender, String string, String bypass) {
        CommandSender.Spigot spigot = sender.spigot();
        if (spigot == null) {
            super.sendComponent(sender, string, bypass);
            return;
        }

        TextComponent message = new TextComponent();
        StringBuilder builder = new StringBuilder();

        boolean isConsole = sender instanceof ConsoleCommandSender;
        if (isConsole) {
            string = downsampleDarkAqua(string);
        }

        Matcher matcher = Util.tagParser.matcher(string);
        while (matcher.find()) {
            String value = matcher.group(1);
            if (value != null) {
                if (builder.length() > 0) {
                    addBuilder(message, builder, !isConsole);
                }

                String[] data = value.split("\\|", 3);
                if (data.length < 3) {
                    builder.append(Chat.COMPONENT_TAG_OPEN).append(value).append(Chat.COMPONENT_TAG_CLOSE);
                }
                else if (data[0].equals(Chat.COMPONENT_COMMAND)) {
                    String command = processComponent(data[1]);
                    TextComponent component = new TextComponent();
                    appendLegacyText(component, processComponent(data[2]), false, null, true);
                    component.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
                    SpigotAdapter.ADAPTER.setHoverEvent(component, StringUtils.hoverCommandFilter(command));
                    message.addExtra(component);
                }
                else if (data[0].equals(Chat.COMPONENT_POPUP)) {
                    SpigotAdapter.ADAPTER.addHoverComponent(message, data);
                }
                else {
                    builder.append(Chat.COMPONENT_TAG_OPEN).append(value).append(Chat.COMPONENT_TAG_CLOSE);
                }
            }
            else {
                builder.append(matcher.group(2));
            }
        }

        if (builder.length() > 0) {
            addBuilder(message, builder, !isConsole);
        }

        if (bypass != null) {
            if (isConsole) {
                bypass = downsampleDarkAqua(bypass);
            }
            message.addExtra(bypass);
        }

        spigot.sendMessage(message);
    }

    @Override
    public void sendMessage(CommandSender sender, String message) {
        if (sender == null || message == null) {
            return;
        }
        if (!(sender instanceof ConsoleCommandSender) && sender instanceof Player) {
            Player.Spigot spigot = ((Player) sender).spigot();
            if (spigot != null) {
                TextComponent root = new TextComponent();
                appendLegacyText(root, message, true, null, true);
                spigot.sendMessage(root);
                return;
            }
        }
        sendPlainFallback(sender, message);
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
        URI uri = parseHttpUri(url);
        if (sender instanceof ConsoleCommandSender || !(sender instanceof Player) || uri == null) {
            sendPlainFallback(sender, safeLabel + safeDisplay + safeSuffix);
            return;
        }
        Player.Spigot spigot = ((Player) sender).spigot();
        if (spigot == null) {
            sendPlainFallback(sender, safeLabel + safeDisplay + safeSuffix);
            return;
        }
        TextComponent root = new TextComponent();
        LegacyStyle style = appendLegacyText(root, safeLabel, false, null, true);
        if (!safeDisplay.isEmpty()) {
            TextComponent displayContainer = new TextComponent();
            style = appendLegacyText(displayContainer, safeDisplay, false, style, true);
            ClickEvent clickEvent = new ClickEvent(ClickEvent.Action.OPEN_URL, uri.toString());
            if (displayContainer.getExtra() != null) {
                for (BaseComponent part : displayContainer.getExtra()) {
                    part.setClickEvent(clickEvent);
                    root.addExtra(part);
                }
            }
        }
        if (!safeSuffix.isEmpty()) {
            appendLegacyText(root, safeSuffix, false, style, true);
        }
        spigot.sendMessage(root);
    }

    private static void sendPlainFallback(CommandSender sender, String message) {
        if (sender instanceof ConsoleCommandSender) {
            message = downsampleDarkAqua(message);
        }
        sender.sendMessage(message);
    }

    private static String downsampleDarkAqua(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return text.replace(Color.DARK_AQUA, ChatColor.DARK_AQUA.toString())
                .replace(SpigotHandler.DARK_AQUA.toString(), ChatColor.DARK_AQUA.toString());
    }

    private static BaseComponent[] buildHoverComponents(String text) {
        TextComponent hoverRoot = new TextComponent();
        appendLegacyText(hoverRoot, text, false, null, false);
        List<BaseComponent> extras = hoverRoot.getExtra();
        return extras == null ? new BaseComponent[0] : extras.toArray(new BaseComponent[0]);
    }

    @Override
    public boolean setVillagerReputations(Villager villager, List<?> reputations) {
        if (REPUTATION_TYPE == null) {
            return false;
        }
        try {
            Method setReputation = AdapterMethods.find(villager.getClass(), "setReputation", UUID.class, REPUTATION_TYPE, int.class);
            if (setReputation == null) {
                return false;
            }

            for (Object reputationObject : reputations) {
                VillagerReputationData data = VillagerReputationData.parse(reputationObject);
                if (data == null) {
                    continue;
                }

                for (VillagerReputationData.Value value : data.values()) {
                    Object type = BukkitAdapter.getLegacyEnumValue(REPUTATION_TYPE, value.type());
                    if (type != null) {
                        setReputation.invoke(villager, data.uuid(), type, value.amount());
                    }
                }
            }

            return true;
        }
        catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    @Override
    public Object getVillagerGossipDecayTime(Villager villager) {
        try {
            return AdapterMethods.invokeNoArguments(villager, "getGossipDecayTime");
        }
        catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    @Override
    public void setVillagerGossipDecayTime(Villager villager, Object value) {
        if (value instanceof Number) {
            try {
                Method method = AdapterMethods.find(villager.getClass(), "setGossipDecayTime", long.class);
                if (method != null) {
                    method.invoke(villager, ((Number) value).longValue());
                }
            }
            catch (ReflectiveOperationException | LinkageError e) {
            }
        }
    }

    private static void addBuilder(TextComponent message, StringBuilder builder, boolean linkUrls) {
        String text = Chat.unescapeComponentTags(builder.toString());
        appendLegacyText(message, text, linkUrls, null, true);
        builder.setLength(0);
    }

    private static LegacyStyle appendLegacyText(TextComponent root, String text, boolean linkUrls, LegacyStyle initialStyle, boolean allowObfuscated) {
        LegacyStyle style = initialStyle == null ? new LegacyStyle() : (allowObfuscated ? initialStyle : initialStyle.withoutObfuscated());
        if (text == null || text.isEmpty()) {
            return style;
        }

        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == ChatColor.COLOR_CHAR && i + 1 < text.length()) {
                if (isHexColor(text, i)) {
                    appendSegment(root, current, style, linkUrls);
                    style = LegacyStyle.withColor(ChatColor.of("#" + extractHexDigits(text, i)));
                    i += 13;
                    continue;
                }
                char code = Character.toLowerCase(text.charAt(i + 1));
                if (code == 'r') {
                    appendSegment(root, current, style, linkUrls);
                    style = new LegacyStyle();
                    i++;
                    continue;
                }
                if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) {
                    appendSegment(root, current, style, linkUrls);
                    ChatColor color = ChatColor.getByChar(code);
                    style = color == null ? new LegacyStyle() : LegacyStyle.withColor(color);
                    i++;
                    continue;
                }
                if (code == 'k' || code == 'l' || code == 'm' || code == 'n' || code == 'o') {
                    if (code == 'k' && !allowObfuscated) {
                        i++;
                        continue;
                    }
                    appendSegment(root, current, style, linkUrls);
                    style = style.withFormat(code);
                    i++;
                    continue;
                }
            }
            if (!allowObfuscated && Character.toLowerCase(ch) == 'k'
                    && current.length() > 0 && current.charAt(current.length() - 1) == ChatColor.COLOR_CHAR) {
                current.setLength(current.length() - 1);
                continue;
            }
            current.append(ch);
        }

        appendSegment(root, current, style, linkUrls);
        return style;
    }

    private static void appendSegment(TextComponent root, StringBuilder current, LegacyStyle style, boolean linkUrls) {
        if (current.length() == 0) {
            return;
        }
        String segment = current.toString();
        current.setLength(0);

        if (!linkUrls) {
            root.addExtra(style.apply(new TextComponent(segment)));
            return;
        }

        Matcher matcher = URL_PATTERN.matcher(segment);
        int index = 0;
        while (matcher.find()) {
            int start = matcher.start(1);
            int end = trimUrlEnd(segment, start, matcher.end(1));
            if (end <= start) {
                continue;
            }

            String display = segment.substring(start, end);
            URI uri = parseHttpUri(display);
            if (uri == null) {
                continue;
            }

            if (start > index) {
                root.addExtra(style.apply(new TextComponent(segment.substring(index, start))));
            }
            TextComponent linkComponent = style.apply(new TextComponent(display));
            linkComponent.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, uri.toString()));
            root.addExtra(linkComponent);
            index = end;
        }

        if (index < segment.length()) {
            root.addExtra(style.apply(new TextComponent(segment.substring(index))));
        }
    }

    private static boolean isHexColor(String text, int start) {
        if (start + 13 >= text.length() || Character.toLowerCase(text.charAt(start + 1)) != 'x') {
            return false;
        }
        for (int i = 0; i < 6; i++) {
            if (text.charAt(start + 2 + (i * 2)) != ChatColor.COLOR_CHAR || Character.digit(text.charAt(start + 3 + (i * 2)), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    private static String extractHexDigits(String text, int start) {
        StringBuilder hex = new StringBuilder(6);
        for (int i = 0; i < 6; i++) {
            hex.append(text.charAt(start + 3 + (i * 2)));
        }
        return hex.toString();
    }

    private static int trimUrlEnd(String text, int start, int end) {
        while (end > start) {
            char ch = text.charAt(end - 1);
            if (ch == '.' || ch == ',' || ch == ';' || ch == ':' || ch == '!' || ch == '?'
                    || ch == ']' || ch == '"' || ch == '\'' || ch == '>') {
                end--;
            }
            else if (ch == ')' && hasUnmatchedClosingParen(text, start, end)) {
                end--;
            }
            else {
                break;
            }
        }
        return end;
    }

    private static boolean hasUnmatchedClosingParen(String text, int start, int end) {
        int balance = 0;
        for (int i = start; i < end; i++) {
            char ch = text.charAt(i);
            if (ch == '(') {
                balance++;
            }
            else if (ch == ')') {
                balance--;
            }
        }
        return balance < 0;
    }

    static URI parseHttpUri(String display) {
        if (display == null) {
            return null;
        }
        String value = display.trim();
        if (value.isEmpty()) {
            return null;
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
                    || host == null || host.isEmpty() || !hasAlphanumeric(host)) {
                return null;
            }
            if (wasWww) {
                int dotAfterWww = host.indexOf('.', 4);
                if (dotAfterWww <= 4 || dotAfterWww >= host.length() - 1) {
                    return null;
                }
            }
            return uri;
        }
        catch (URISyntaxException e) {
            return null;
        }
    }

    private static boolean hasAlphanumeric(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) {
                return true;
            }
        }
        return false;
    }

    private static final class LegacyStyle {
        private final ChatColor color;
        private final boolean bold;
        private final boolean italic;
        private final boolean underlined;
        private final boolean strikethrough;
        private final boolean obfuscated;

        private LegacyStyle() {
            this(null, false, false, false, false, false);
        }

        private LegacyStyle(ChatColor color, boolean bold, boolean italic, boolean underlined, boolean strikethrough, boolean obfuscated) {
            this.color = color;
            this.bold = bold;
            this.italic = italic;
            this.underlined = underlined;
            this.strikethrough = strikethrough;
            this.obfuscated = obfuscated;
        }

        private static LegacyStyle withColor(ChatColor color) {
            return new LegacyStyle(color, false, false, false, false, false);
        }

        private LegacyStyle withoutObfuscated() {
            return obfuscated ? new LegacyStyle(color, bold, italic, underlined, strikethrough, false) : this;
        }

        private LegacyStyle withFormat(char code) {
            switch (code) {
                case 'k':
                    return new LegacyStyle(color, bold, italic, underlined, strikethrough, true);
                case 'l':
                    return new LegacyStyle(color, true, italic, underlined, strikethrough, obfuscated);
                case 'm':
                    return new LegacyStyle(color, bold, italic, underlined, true, obfuscated);
                case 'n':
                    return new LegacyStyle(color, bold, italic, true, strikethrough, obfuscated);
                case 'o':
                    return new LegacyStyle(color, bold, true, underlined, strikethrough, obfuscated);
                default:
                    return this;
            }
        }

        private TextComponent apply(TextComponent component) {
            if (color != null) {
                component.setColor(color);
            }
            if (bold) {
                component.setBold(Boolean.TRUE);
            }
            if (italic) {
                component.setItalic(Boolean.TRUE);
            }
            if (underlined) {
                component.setUnderlined(Boolean.TRUE);
            }
            if (strikethrough) {
                component.setStrikethrough(Boolean.TRUE);
            }
            if (obfuscated) {
                component.setObfuscated(Boolean.TRUE);
            }
            return component;
        }
    }

}
