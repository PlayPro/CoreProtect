package net.coreprotect.paper;

import java.net.URI;

import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.config.Config;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatComponentParser;
import net.coreprotect.utility.ChatComponentParser.LegacyStyle;
import net.coreprotect.utility.StringUtils;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

final class PaperComponentChat {

    private PaperComponentChat() {
    }

    static boolean sendComponent(CommandSender sender, String string, String bypass) {
        if (!(sender instanceof Audience)) {
            return false;
        }

        boolean isConsole = sender instanceof ConsoleCommandSender;
        boolean linkUrls = sender instanceof Player;
        String resolvedMessage = isConsole ? Chat.downsampleDarkAqua(string) : string;
        String resolvedBypass = isConsole ? Chat.downsampleDarkAqua(bypass) : bypass;

        TextComponent.Builder root = Component.text();
        ChatComponentParser.parseComponentMessage(resolvedMessage, resolvedBypass, linkUrls, new ChatComponentParser.ComponentSink() {
            @Override
            public void appendText(String text, LegacyStyle style) {
                root.append(applyStyle(Component.text(text), style));
            }

            @Override
            public void appendUrl(String displayText, String url, LegacyStyle style) {
                root.append(applyStyle(Component.text(displayText), style).clickEvent(ClickEvent.openUrl(url)));
            }

            @Override
            public void appendCommand(String rawCommand, String rawDisplay) {
                String command = Chat.unescapeComponent(rawCommand);
                String displayText = Chat.unescapeComponent(rawDisplay);
                Component component = buildLegacyComponent(displayText, null, true)
                        .clickEvent(ClickEvent.runCommand(command));
                if (Config.getGlobal().HOVER_EVENTS) {
                    component = component.hoverEvent(HoverEvent.showText(buildLegacyComponent(StringUtils.hoverCommandFilter(command), null, false)));
                }
                root.append(component);
            }

            @Override
            public void appendPopup(String rawHover, String rawDisplay) {
                String hoverText = Chat.unescapeComponent(rawHover);
                String displayText = Chat.unescapeComponent(rawDisplay);
                Component component = buildLegacyComponent(displayText, null, true);
                if (Config.getGlobal().HOVER_EVENTS) {
                    component = component.hoverEvent(HoverEvent.showText(buildLegacyComponent(hoverText, null, false)));
                }
                root.append(component);
            }

            @Override
            public void appendBypass(String bypassText) {
                root.append(Component.text(bypassText));
            }
        });

        ((Audience) sender).sendMessage(root.build());
        return true;
    }

    static boolean sendMessage(CommandSender sender, String message) {
        if (!(sender instanceof Audience) || sender instanceof ConsoleCommandSender || !(sender instanceof Player)) {
            return false;
        }

        TextComponent.Builder root = Component.text();
        ChatComponentParser.appendLegacyText(message, true, null, true, new ChatComponentParser.SegmentSink() {
            @Override
            public void appendText(String text, LegacyStyle style) {
                root.append(applyStyle(Component.text(text), style));
            }

            @Override
            public void appendUrl(String displayText, String url, LegacyStyle style) {
                root.append(applyStyle(Component.text(displayText), style).clickEvent(ClickEvent.openUrl(url)));
            }
        });

        ((Audience) sender).sendMessage(root.build());
        return true;
    }

    static boolean sendLink(CommandSender sender, String label, String display, String suffix, String url) {
        URI uri = ChatComponentParser.parseHttpUri(url);
        if (!(sender instanceof Audience) || sender instanceof ConsoleCommandSender || !(sender instanceof Player) || uri == null) {
            return false;
        }

        String safeLabel = label == null ? "" : label;
        String safeDisplay = display == null ? "" : display;
        String safeSuffix = suffix == null ? "" : suffix;
        TextComponent.Builder root = Component.text();
        LegacyStyle style = ChatComponentParser.appendLegacyText(safeLabel, false, null, true, new ChatComponentParser.SegmentSink() {
            @Override
            public void appendText(String text, LegacyStyle partStyle) {
                root.append(applyStyle(Component.text(text), partStyle));
            }

            @Override
            public void appendUrl(String displayText, String linkUrl, LegacyStyle partStyle) {
                root.append(applyStyle(Component.text(displayText), partStyle));
            }
        });

        if (!safeDisplay.isEmpty()) {
            ClickEvent clickEvent = ClickEvent.openUrl(uri.toString());
            style = ChatComponentParser.appendLegacyText(safeDisplay, false, style, true, new ChatComponentParser.SegmentSink() {
                @Override
                public void appendText(String text, LegacyStyle partStyle) {
                    root.append(applyStyle(Component.text(text), partStyle).clickEvent(clickEvent));
                }

                @Override
                public void appendUrl(String displayText, String linkUrl, LegacyStyle partStyle) {
                    root.append(applyStyle(Component.text(displayText), partStyle).clickEvent(clickEvent));
                }
            });
        }

        if (!safeSuffix.isEmpty()) {
            ChatComponentParser.appendLegacyText(safeSuffix, false, style, true, new ChatComponentParser.SegmentSink() {
                @Override
                public void appendText(String text, LegacyStyle partStyle) {
                    root.append(applyStyle(Component.text(text), partStyle));
                }

                @Override
                public void appendUrl(String displayText, String linkUrl, LegacyStyle partStyle) {
                    root.append(applyStyle(Component.text(displayText), partStyle));
                }
            });
        }

        ((Audience) sender).sendMessage(root.build());
        return true;
    }

    private static Component buildLegacyComponent(String text, LegacyStyle initialStyle, boolean allowObfuscated) {
        TextComponent.Builder builder = Component.text();
        ChatComponentParser.appendLegacyText(text, false, initialStyle, allowObfuscated, new ChatComponentParser.SegmentSink() {
            @Override
            public void appendText(String segment, LegacyStyle style) {
                builder.append(applyStyle(Component.text(segment), style));
            }

            @Override
            public void appendUrl(String displayText, String url, LegacyStyle style) {
                builder.append(applyStyle(Component.text(displayText), style));
            }
        });
        return builder.build();
    }

    private static Component applyStyle(Component component, LegacyStyle style) {
        if (style == null || style == LegacyStyle.EMPTY) {
            return component;
        }
        Component styled = component;
        if (style.hexColor() != null) {
            styled = styled.color(TextColor.color(Integer.parseInt(style.hexColor(), 16)));
        }
        else if (style.legacyColorChar() != '\0') {
            NamedTextColor namedColor = namedColor(style.legacyColorChar());
            if (namedColor != null) {
                styled = styled.color(namedColor);
            }
        }
        if (style.bold()) {
            styled = styled.decoration(TextDecoration.BOLD, true);
        }
        if (style.italic()) {
            styled = styled.decoration(TextDecoration.ITALIC, true);
        }
        if (style.underlined()) {
            styled = styled.decoration(TextDecoration.UNDERLINED, true);
        }
        if (style.strikethrough()) {
            styled = styled.decoration(TextDecoration.STRIKETHROUGH, true);
        }
        if (style.obfuscated()) {
            styled = styled.decoration(TextDecoration.OBFUSCATED, true);
        }
        return styled;
    }

    private static NamedTextColor namedColor(char code) {
        switch (code) {
            case '0':
                return NamedTextColor.BLACK;
            case '1':
                return NamedTextColor.DARK_BLUE;
            case '2':
                return NamedTextColor.DARK_GREEN;
            case '3':
                return NamedTextColor.DARK_AQUA;
            case '4':
                return NamedTextColor.DARK_RED;
            case '5':
                return NamedTextColor.DARK_PURPLE;
            case '6':
                return NamedTextColor.GOLD;
            case '7':
                return NamedTextColor.GRAY;
            case '8':
                return NamedTextColor.DARK_GRAY;
            case '9':
                return NamedTextColor.BLUE;
            case 'a':
                return NamedTextColor.GREEN;
            case 'b':
                return NamedTextColor.AQUA;
            case 'c':
                return NamedTextColor.RED;
            case 'd':
                return NamedTextColor.LIGHT_PURPLE;
            case 'e':
                return NamedTextColor.YELLOW;
            case 'f':
                return NamedTextColor.WHITE;
            default:
                return null;
        }
    }
}
