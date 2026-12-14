package net.coreprotect.command;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.ui.TeleportUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.language.Phrase;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Teleport;
import net.coreprotect.utility.WorldUtils;

public class TeleportCommand {

    protected static void runCommand(CommandSender player, boolean permission, String[] args) {
        runCommand(player, "co", permission, args);
    }

    protected static void runCommand(CommandSender player, String label, boolean permission, String[] args) {
        if (UiContext.current() == UiFlag.DEFAULT && args != null) {
            CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
            if (flagResult.flag != UiFlag.DEFAULT) {
                try (UiContext.Scope ignored = UiContext.push(flagResult.flag)) {
                    runCommand(player, label, permission, flagResult.args);
                }
                return;
            }
            args = flagResult.args;
        }

        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        int resultc = args == null ? 0 : args.length;

        if (!permission) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return;
        }

        if (!(player instanceof Player)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.TELEPORT_PLAYERS));
            return;
        }

        Player executor = (Player) player;
        if (resultc == 1 && UiDeliveryMode.resolve(executor, false) == UiDeliveryMode.DIALOG) {
            if (openForm(executor, safeLabel)) {
                return;
            }
        }

        if (CommandThrottle.isTeleportThrottled(player, CommandThrottle.TELEPORT_MILLIS)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
            return;
        }

        PreparedTeleport prepared = prepareTeleport(executor, safeLabel, args, message -> Chat.sendMessage(player, message));
        if (prepared == null) {
            return;
        }

        if (!executePreparedTeleport(prepared)) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
        }
    }

    public static boolean openForm(Player player, String label) {
        return TeleportUi.open(player, label);
    }

    public static String executeUiTeleportArgs(Player player, String label, String[] args) {
        if (player == null) {
            return Phrase.build(Phrase.TELEPORT_PLAYERS);
        }
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        if (CommandThrottle.isTeleportThrottled(player, CommandThrottle.TELEPORT_MILLIS)) {
            return Phrase.build(Phrase.COMMAND_THROTTLED);
        }
        List<String> errors = new ArrayList<>();
        PreparedTeleport prepared = prepareTeleport(player, safeLabel, args, errors::add);
        if (prepared == null) {
            return errors.isEmpty()
                    ? Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " teleport <world> <x> <y> <z>")
                    : String.join("\n", errors);
        }
        if (!executePreparedTeleport(prepared)) {
            return Phrase.build(Phrase.COMMAND_THROTTLED);
        }
        return null;
    }

    public static String executeUiTeleportLocation(Player player, Location targetLocation) {
        if (player == null) {
            return Phrase.build(Phrase.TELEPORT_PLAYERS);
        }
        if (targetLocation == null || targetLocation.getWorld() == null) {
            return Phrase.build(Phrase.WORLD_NOT_FOUND, "");
        }
        if (CommandThrottle.isTeleportThrottled(player, CommandThrottle.TELEPORT_MILLIS)) {
            return Phrase.build(Phrase.COMMAND_THROTTLED);
        }
        PreparedTeleport prepared = new PreparedTeleport(player, Bukkit.getServer(), targetLocation.clone());
        if (!executePreparedTeleport(prepared)) {
            return Phrase.build(Phrase.COMMAND_THROTTLED);
        }
        return null;
    }

    public static void teleportFromUi(Player player, String label, int wid, double x, double y, double z) {
        if (player == null) {
            return;
        }
        if (PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        String[] args = new String[] {
                "teleport",
                "wid:" + wid,
                Double.toString(x),
                Double.toString(y),
                Double.toString(z)
        };
        runCommand(player, safeLabel, player.hasPermission("coreprotect.teleport"), args);
    }

    static PreparedTeleport prepareTeleport(Player executor, String label, String[] args, Consumer<String> errorSink) {
        if (executor == null) {
            return null;
        }
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        int resultc = args == null ? 0 : args.length;
        if (resultc < 3 || resultc > 5) {
            emitError(errorSink, usageMessage(safeLabel));
            return null;
        }

        Server server = Bukkit.getServer();
        String firstArgument = args[1] == null ? "" : args[1].trim();
        boolean coordinateFirst = resultc == 4 && isCoordinateCharactersOnly(firstArgument);
        World exactWorld = coordinateFirst && server != null ? server.getWorld(firstArgument) : null;
        boolean hasWorldArg = resultc == 5 || (resultc == 4 && (!coordinateFirst || exactWorld != null));
        int coordStart = hasWorldArg ? 2 : 1;
        boolean hasY = resultc - coordStart == 3;
        double x = parseCoordinate(args[coordStart]);
        double y = hasY ? parseCoordinate(args[coordStart + 1]) : 0.0;
        double z = parseCoordinate(args[resultc - 1]);
        if (Double.isNaN(x) || Double.isNaN(y) || Double.isNaN(z)) {
            emitError(errorSink, usageMessage(safeLabel));
            return null;
        }

        Location baseLocation = executor.getLocation();
        if (baseLocation == null) {
            emitError(errorSink, usageMessage(safeLabel));
            return null;
        }
        Location location = baseLocation.clone();
        World world = location.getWorld();
        if (exactWorld != null) {
            world = exactWorld;
        }
        else if (hasWorldArg) {
            int wid = WorldUtils.matchWorld(firstArgument);
            world = (wid == -1 || server == null) ? null : server.getWorld(WorldUtils.getWorldName(wid));
        }
        if (world == null) {
            emitError(errorSink, new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, firstArgument)).build());
            return null;
        }

        location.setWorld(world);
        location.setX(x);
        if (hasY) {
            location.setY(y);
        }
        location.setZ(z);
        return new PreparedTeleport(executor, server, location);
    }

    private static boolean executePreparedTeleport(PreparedTeleport prepared) {
        Player executor = prepared.executor;
        Server server = prepared.server;
        Location location = prepared.location;

        CommandThrottle.Claim claim = CommandThrottle.tryAcquireTeleport(executor, CommandThrottle.TELEPORT_MILLIS);
        if (claim == null) {
            return false;
        }

        Teleport.PlayerTeleportState playerState = Teleport.capturePlayerState(executor);
        int chunkX = location.getBlockX() >> 4;
        int chunkZ = location.getBlockZ() >> 4;
        try {
            Scheduler.runTask(CoreProtect.getInstance(), () -> {
                if (Bukkit.getServer() != server || !executor.isOnline() || server.getPlayer(executor.getUniqueId()) != executor) {
                    return;
                }
                if (!location.getWorld().isChunkLoaded(chunkX, chunkZ)) {
                    location.getWorld().getChunkAt(location);
                }

                Teleport.performSafeTeleport(executor, location, true, playerState);
            }, location);
        }
        catch (RuntimeException | Error e) {
            claim.cancel();
            throw e;
        }
        finally {
            claim.close();
        }
        return true;
    }

    private static String usageMessage(String label) {
        return Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + label + " teleport <world> <x> <y> <z>");
    }

    private static void emitError(Consumer<String> errorSink, String message) {
        if (errorSink != null && message != null) {
            errorSink.accept(message);
        }
    }

    private static double parseCoordinate(String value) {
        if (value == null) {
            return Double.NaN;
        }
        String trimmed = value.trim();
        if (!ParserUtils.isSignedDecimal(trimmed)) {
            return Double.NaN;
        }
        double coordinate = Double.parseDouble(trimmed);
        return coordinate >= Integer.MIN_VALUE && coordinate < (double) Integer.MAX_VALUE + 1.0 ? coordinate : Double.NaN;
    }

    private static boolean isCoordinateCharactersOnly(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < '0' || c > '9') && c != '.' && c != '-') {
                return false;
            }
        }
        return true;
    }

    static final class PreparedTeleport {
        private final Player executor;
        private final Server server;
        private final Location location;

        private PreparedTeleport(Player executor, Server server, Location location) {
            this.executor = executor;
            this.server = server;
            this.location = location;
        }
    }
}
