package net.coreprotect.paper;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;

import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiCallback;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiInlineAction;
import net.coreprotect.command.ui.UiResponse;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.config.Config;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatComponentParser;
import net.coreprotect.utility.ChatComponentParser.LegacyStyle;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.Util;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

final class PaperComponentChat {

    private static final ChatComponentParser.SegmentSink NOOP_SEGMENT_SINK = new ChatComponentParser.SegmentSink() {
        @Override
        public void appendText(String text, LegacyStyle style) {
        }

        @Override
        public void appendUrl(String displayText, String url, LegacyStyle style) {
        }
    };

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

        ((Audience) sender).sendMessage(toComponent(resolvedMessage, resolvedBypass, linkUrls));
        return true;
    }

    static Component toComponent(String message, String bypass, boolean linkUrls) {
        if ((message == null || message.isEmpty()) && bypass == null) {
            return Component.empty();
        }
        String safeMessage = message == null ? "" : message;
        LegacyStyle bypassStyle = bypass != null ? trailingLegacyStyle(safeMessage) : LegacyStyle.EMPTY;
        TextComponent.Builder root = Component.text();
        ChatComponentParser.parseComponentMessage(safeMessage, bypass, linkUrls, new ChatComponentParser.ComponentSink() {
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
                root.append(applyStyle(Component.text(bypassText), bypassStyle));
            }
        });
        return root.asComponent();
    }

    private static LegacyStyle trailingLegacyStyle(String message) {
        if (message == null || message.isEmpty()) {
            return LegacyStyle.EMPTY;
        }
        StringBuilder trailing = new StringBuilder();
        Matcher matcher = Util.tagParser.matcher(message);
        while (matcher.find()) {
            String value = matcher.group(1);
            if (value != null) {
                String[] data = value.split("\\|", 3);
                if (data.length >= 3 && (data[0].equals(Chat.COMPONENT_COMMAND) || data[0].equals(Chat.COMPONENT_POPUP))) {
                    trailing.setLength(0);
                }
                else {
                    trailing.append(Chat.COMPONENT_TAG_OPEN).append(value).append(Chat.COMPONENT_TAG_CLOSE);
                }
            }
            else {
                trailing.append(matcher.group(2));
            }
        }
        if (trailing.length() == 0) {
            return LegacyStyle.EMPTY;
        }
        return ChatComponentParser.appendLegacyText(Chat.unescapeComponentTags(trailing.toString()), false, null, true, NOOP_SEGMENT_SINK);
    }

    static Component toLegacyComponent(String text) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        return buildLegacyComponent(text, null, true);
    }

    static Component appendInlineActions(Component base, List<UiInlineAction> actions, Player expectedPlayer, Util.SenderConnection connection) {
        return appendInlineActions(base, actions, expectedPlayer, connection, UiContext.current());
    }

    static Component appendInlineActions(Component base, List<UiInlineAction> actions, Player expectedPlayer, Util.SenderConnection connection, UiFlag capturedFlag) {
        Component safeBase = base == null ? Component.empty() : base;
        if (actions == null || actions.isEmpty()) {
            return safeBase;
        }

        TextComponent.Builder builder = Component.text().append(safeBase);
        UiFlag flagToBind = capturedFlag == null ? UiFlag.DEFAULT : capturedFlag;
        long screenSeq = UiTokenStore.currentRequestSeq(expectedPlayer);
        for (UiInlineAction inlineAction : actions) {
            if (inlineAction == null) {
                continue;
            }
            UiAction action = inlineAction.action();
            Component actionComponent = toLegacyComponent(inlineAction.displayMarkup());
            if (inlineAction.tooltip() != null && !inlineAction.tooltip().isEmpty()) {
                actionComponent = actionComponent.hoverEvent(HoverEvent.showText(buildLegacyComponent(inlineAction.tooltip(), null, false)));
            }
            if (action != null) {
                switch (action.type()) {
                    case RUN_COMMAND:
                        if (action.value() != null) {
                            actionComponent = actionComponent.clickEvent(ClickEvent.runCommand(action.value()));
                        }
                        break;
                    case SUGGEST_OR_COPY:
                        if (action.value() != null) {
                            actionComponent = actionComponent.clickEvent(ClickEvent.copyToClipboard(action.value()));
                        }
                        break;
                    case OPEN_URL: {
                        URI uri = ChatComponentParser.parseHttpUri(action.value());
                        if (uri != null) {
                            actionComponent = actionComponent.clickEvent(ClickEvent.openUrl(uri.toString()));
                        }
                        break;
                    }
                    case BOUND_CALLBACK: {
                        UiCallback callback = action.callback();
                        if (callback != null && expectedPlayer != null && connection != null) {
                            ClickCallback.Options options = ClickCallback.Options.builder()
                                    .uses(1)
                                    .lifetime(Duration.ofMinutes(5))
                                    .build();
                            actionComponent = actionComponent.clickEvent(ClickEvent.callback(audience -> {
                                if (audience != expectedPlayer || !connection.isConnected()) {
                                    return;
                                }
                                Scheduler.executeEntityTask(CoreProtect.getInstance(), expectedPlayer, () -> {
                                    if (!connection.isConnected() || UiTokenStore.currentRequestSeq(expectedPlayer) != screenSeq) {
                                        return;
                                    }
                                    try (UiContext.Scope ignored = UiContext.push(flagToBind)) {
                                        callback.accept(expectedPlayer, UiResponse.EMPTY);
                                    }
                                }, null);
                            }, options));
                        }
                        break;
                    }
                    default:
                        break;
                }
            }
            builder.append(actionComponent);
        }
        return builder.asComponent();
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

        ((Audience) sender).sendMessage(root.asComponent());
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

        ((Audience) sender).sendMessage(root.asComponent());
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
        return builder.asComponent();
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
