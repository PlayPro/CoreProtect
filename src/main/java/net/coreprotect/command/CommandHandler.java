package net.coreprotect.command;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

import net.coreprotect.command.ui.UiBootstrap;
import net.coreprotect.listener.channel.PluginChannelHandshakeListener;
import net.coreprotect.services.UpdateCheckService;
import net.coreprotect.thread.NetworkHandler;
import net.coreprotect.utility.VersionUtils;

public class CommandHandler implements CommandExecutor {
    private static CommandHandler instance;
    private static ConcurrentHashMap<String, Boolean> versionAlert = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Object> versionAlertTokens = new ConcurrentHashMap<>();
    private final CommandRouter router;

    public CommandHandler() {
        UiBootstrap.registerAll();
        this.router = CommandRouter.createDefault();
    }

    public static CommandHandler getInstance() {
        if (instance == null) {
            instance = new CommandHandler();
        }
        return instance;
    }

    public static void clearVersionAlert(String playerName) {
        if (playerName != null) {
            synchronized (versionAlertTokens) {
                versionAlertTokens.remove(playerName);
                versionAlert.remove(playerName);
            }
        }
    }

    public static void clearVersionAlerts() {
        synchronized (versionAlertTokens) {
            versionAlertTokens.clear();
            versionAlert.clear();
        }
        UpdateCheckService.clearAlerts();
    }

    @Override
    public boolean onCommand(CommandSender user, Command command, String commandLabel, String[] argumentArray) {
        String commandName = command.getName().toLowerCase(Locale.ROOT);

        if (commandName.equals("core") || commandName.equals("coreprotect") || commandName.equals("co")) {
            PluginChannelHandshakeListener handshakeListener = PluginChannelHandshakeListener.getInstance();
            if (handshakeListener != null) {
                handshakeListener.verifyNetworkingPermission(user);
            }

            router.execute(user, command, commandLabel, argumentArray);

            if (user.isOp() && versionAlert.get(user.getName()) == null) {
                String latestVersion = NetworkHandler.latestVersion();
                String latestEdgeVersion = NetworkHandler.latestEdgeVersion();
                boolean communityEdition = VersionUtils.isCommunityEdition();
                String userName = user.getName();
                final Object alertToken = new Object();
                UpdateCheckService.notifyOnCommand(
                        user,
                        latestVersion,
                        latestEdgeVersion,
                        communityEdition,
                        () -> {
                            synchronized (versionAlertTokens) {
                                versionAlertTokens.put(userName, alertToken);
                                versionAlert.put(userName, Boolean.TRUE);
                            }
                        },
                        () -> {
                            synchronized (versionAlertTokens) {
                                if (versionAlertTokens.remove(userName, alertToken)) {
                                    versionAlert.remove(userName);
                                }
                            }
                        });
            }

            return true;
        }

        return false;
    }
}
