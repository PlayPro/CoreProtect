package net.coreprotect.utility;

import java.util.UUID;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Central utility class that provides access to various utility functions.
 * Most methods delegate to specialized utility classes.
 */
public class Util {

    public static final Pattern tagParser = Pattern.compile(Chat.COMPONENT_TAG_OPEN + "(.+?)" + Chat.COMPONENT_TAG_CLOSE + "|(.+?)", Pattern.DOTALL);

    private Util() {
        throw new IllegalStateException("Utility class");
    }

    public static int clampCoordinate(long coordinate) {
        if (coordinate >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (coordinate <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) coordinate;
    }

    public static SenderConnection captureSenderConnection(CommandSender sender) {
        return SenderConnection.capture(sender);
    }

    public static void sendBlockChange(Player player, Location location, BlockData blockData) {
        if (blockData == null) {
            return;
        }

        player.sendBlockChange(location, blockData);
    }

    public static final class SenderConnection {

        private final CommandSender sender;
        private final boolean playerSender;
        private final boolean wasOnline;
        private final Server server;
        private final UUID playerUuid;
        private final boolean registeredInServer;

        private SenderConnection(CommandSender sender, boolean playerSender, boolean wasOnline, Server server, UUID playerUuid, boolean registeredInServer) {
            this.sender = sender;
            this.playerSender = playerSender;
            this.wasOnline = wasOnline;
            this.server = server;
            this.playerUuid = playerUuid;
            this.registeredInServer = registeredInServer;
        }

        private static SenderConnection capture(CommandSender sender) {
            if (sender == null) {
                return new SenderConnection(null, false, false, null, null, false);
            }
            if (!(sender instanceof Player)) {
                return new SenderConnection(sender, false, true, null, null, false);
            }
            Player player = (Player) sender;
            boolean online = player.isOnline();
            Server capturedServer = Bukkit.getServer();
            UUID uuid = player.getUniqueId();
            boolean registered = online && capturedServer != null && uuid != null && capturedServer.getPlayer(uuid) == player;
            return new SenderConnection(sender, true, online, capturedServer, uuid, registered);
        }

        public boolean isConnected() {
            if (sender == null) {
                return false;
            }
            if (!playerSender || !wasOnline) {
                return true;
            }
            Player player = (Player) sender;
            if (!player.isOnline()) {
                return false;
            }
            if (server != null) {
                if (Bukkit.getServer() != server) {
                    return false;
                }
                if (playerUuid != null) {
                    Player current = server.getPlayer(playerUuid);
                    if (registeredInServer || current != null) {
                        return current == player;
                    }
                }
            }
            return true;
        }

        public boolean runIfConnected(Runnable action) {
            if (action == null || !isConnected()) {
                return false;
            }
            action.run();
            return true;
        }
    }
}
