package net.coreprotect.command;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.ui.RollbackBuilderUi;
import net.coreprotect.command.ui.RollbackReviewUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFilterDraft;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.ContainerRollback;
import net.coreprotect.database.Database;
import net.coreprotect.database.lookup.PlayerLookup;
import net.coreprotect.database.rollback.Rollback;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.rollback.RollbackRowSnapshot;
import net.coreprotect.model.rollback.RollbackTarget;
import net.coreprotect.model.rollback.SavedOrigin;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;

public class RollbackRestoreCommand {
    public static void runCommand(CommandSender player, Command command, boolean permission, String[] args, Location argLocation, long forceStart, long forceEnd) {
        runCommand(player, command, permission, args, argLocation, forceStart, forceEnd, null);
    }

    public static void runCommand(CommandSender player, Command command, boolean permission, String[] args, Location argLocation, long forceStart, long forceEnd, List<Object> savedRollback) {
        if (args == null) {
            args = new String[0];
        }
        CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
        args = flagResult.args;
        UiFlag activeFlag = UiContext.current();
        if (activeFlag == UiFlag.DEFAULT && flagResult.flag != UiFlag.DEFAULT) {
            activeFlag = flagResult.flag;
        }

        try (UiContext.Scope ignored = UiContext.push(activeFlag)) {
            if (args.length == 1 && savedRollback == null && forceStart == 0 && forceEnd == 0) {
                if (!permission) {
                    Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                    return;
                }
                if (player instanceof Player && UiDeliveryMode.resolve(player, activeFlag, false) == UiDeliveryMode.DIALOG) {
                    boolean restore = isRestoreCommand(args[0]);
                    String label = resolveLabel(command, (Player) player);
                    if (RollbackBuilderUi.open((Player) player, label, restore, null, null)) {
                        return;
                    }
                }
            }

            PreparedRollback prepared = validateAndPrepare(player, permission, args, argLocation, forceStart, forceEnd, savedRollback, null);
            if (prepared == null) {
                return;
            }

            executePreparedRollback(player, command, prepared, activeFlag);
        }
    }

    public static boolean supportsVisualPreview(List<Integer> actions, List<String> users) {
        return !actions.contains(LookupActions.SIGN) && !actions.contains(LookupActions.CONTAINER)
                && !actions.contains(LookupActions.INSPECT_CONTAINER) && !users.contains("#container");
    }

    public static boolean validateForUi(CommandSender player, boolean permission, String[] args, Consumer<String> errorSink) {
        return validateAndPrepare(player, permission, args, null, 0, 0, null, errorSink) != null;
    }

    public static PreparedRollback validateAndPrepare(CommandSender player, boolean permission, String[] args, Location argLocation, long forceStart, long forceEnd, List<Object> savedRollback, Consumer<String> errorSink) {
        SavedRollbackEntry savedEntry = savedRollback == null ? null : ConfigHandler.savedRollbackStore().entryFor(player, savedRollback);
        RollbackTarget savedTarget = savedEntry == null ? null : savedEntry.target();
        if (savedTarget == null && savedRollback != null && args != null && CommandParser.parseWorldEdit(args)) {
            String message = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UI_NOTE_SCOPE_CHANGED);
            if (errorSink == null) {
                Chat.sendMessage(player, message);
            }
            else {
                errorSink.accept(message);
            }
            return null;
        }
        if (savedTarget != null) {
            if (savedEntry.isPreview() && args != null && args.length > 0 && CommandParser.parsePreview(args) == 0) {
                permission &= player.hasPermission(isRestoreCommand(args[0]) ? "coreprotect.restore" : "coreprotect.rollback");
            }
            forceStart = savedTarget.scope.startTime;
            forceEnd = savedTarget.scope.endTime;
        }
        return prepare(player, permission, args, argLocation, forceStart, forceEnd, savedRollback, savedEntry,
                savedTarget == null ? null : savedTarget.scope, false, errorSink);
    }

    public static PreparedRollback prepareForUi(Player player, String[] args, UiFilterDraft draft, Consumer<String> errors) {
        if (draft.inspection() != null && !LookupCommand.matchesInspection(player, draft, CommandParser.parseUsers(args))) {
            errors.accept(Phrase.build(Phrase.UI_NOTE_SCOPE_CHANGED));
            return null;
        }
        boolean restore = isRestoreCommand(args[0]);
        return prepare(player, player.hasPermission(restore ? "coreprotect.restore" : "coreprotect.rollback"),
                args, null, draft.startTime(), draft.endTime(), null, null, draft.area(), true, errors);
    }

    private static PreparedRollback prepare(CommandSender player, boolean permission, String[] args, Location argLocation, long forceStart,
            long forceEnd, List<Object> savedRollback, SavedRollbackEntry savedEntry, StandardLookupRequest.Scope area, boolean ui, Consumer<String> errorSink) {
        boolean useDefaultChat = errorSink == null;
        Consumer<String> sink = useDefaultChat ? (msg -> Chat.sendMessage(player, msg)) : errorSink;
        if (args == null) {
            args = new String[0];
        }
        String lookupOnlyFlag = findLookupOnlyFlag(args);
        if (lookupOnlyFlag != null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, lookupOnlyFlag));
            return null;
        }
        String unknownArgument = CommandParser.findUnknownKeyValueArgument(args, false, false);
        if (unknownArgument != null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, unknownArgument));
            return null;
        }
        boolean validCoords = useDefaultChat
                ? CommandParser.validateCoordinates(player, args)
                : CommandParser.validateCoordinates(player, args, sink);
        if (!validCoords) {
            return null;
        }
        TimeParser.ParsedTime requestedTime = TimeParser.parseDurationArguments(args);
        if (requestedTime.invalidArgument() != null) {
            if (requestedTime.isInvalidTimeRange()) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_TIME_RANGE, "t:1d-1h"));
            }
            else {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, requestedTime.invalidArgument()));
            }
            return null;
        }

        Location lo = area != null ? area.location() : argLocation != null ? argLocation.clone() : CommandParser.parseLocation(player, args);
        List<String> argUsers = CommandParser.parseUsers(args);
        Integer[] argRadius = area == null ? CommandParser.parseRadius(args, player, lo) : area.radius();
        int argNoisy = CommandParser.parseNoisy(args);
        ActionParser.ParseResult actionResult = CommandParser.parseActions(args, false);
        List<Integer> argAction = actionResult.getActions();
        EntityActionFilter argEntityActionFilter = actionResult.getEntityActionFilter();
        List<Object> argBlocks = useDefaultChat
                ? CommandParser.parseRestricted(player, args, argAction)
                : CommandParser.parseRestricted(player, args, argAction, sink);
        Map<Object, Boolean> argExclude = useDefaultChat
                ? CommandParser.parseExcluded(player, args, argAction)
                : CommandParser.parseExcluded(player, args, argAction, sink);
        List<String> argExcludeUsers = CommandParser.parseExcludedUsers(player, args);
        String ts = requestedTime.description();
        long[] argTime = requestedTime.sortedSeconds();
        long startTime = argTime[0];
        long endTime = argTime[1];
        int argWid = CommandParser.parseWorld(args, true, true);
        boolean worldedit = CommandParser.parseWorldEdit(args);
        boolean forceglobal = CommandParser.parseForceGlobal(args);
        int preview = CommandParser.parsePreview(args);
        String corecommand = args.length > 0 && args[0] != null ? args[0].toLowerCase(Locale.ROOT) : "";

        if (argBlocks == null || argExclude == null || argExcludeUsers == null) {
            return null;
        }

        boolean validCombo = useDefaultChat
                ? CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, false)
                : CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, false, sink);
        if (!validCombo) {
            return null;
        }

        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return null;
        }
        if (ConfigHandler.purgeRunning) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
            return null;
        }
        boolean ready = useDefaultChat
                ? CoreProtectRuntime.checkCommandReadiness(player, true)
                : CoreProtectRuntime.checkCommandReadiness(player, true, sink);
        if (!ready) {
            return null;
        }
        if (argWid == -1) {
            String worldName = CommandParser.parseWorldName(args, true);
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.WORLD_NOT_FOUND, worldName));
            return null;
        }
        if (preview > 0 && (!(player instanceof Player))) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_IN_GAME));
            return null;
        }
        if (preview > 0 && !supportsVisualPreview(argAction, argUsers)) {
            String message = argAction.contains(LookupActions.SIGN) ? Phrase.build(Phrase.ACTION_NOT_SUPPORTED)
                    : Phrase.build(Phrase.PREVIEW_TRANSACTION, argAction.contains(LookupActions.ITEM) ? Selector.SECOND : Selector.FIRST);
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + message);
            return null;
        }
        if (argAction.contains(-1)) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_ACTION));
            return null;
        }
        if (area != null && (area.explicitWorldId != argWid || (argRadius != null && (lo == null || lo.getWorld() == null)))) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_WORLD));
            return null;
        }
        if (worldedit && argRadius == null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_SELECTION, "WorldEdit"));
            return null;
        }
        if (argRadius != null && argRadius[0] == -1) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_RADIUS));
            return null;
        }
        if (ConfigHandler.activeRollbacks.get(player.getName()) != null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_IN_PROGRESS));
            return null;
        }
        if (CommandThrottle.isThrottled(player, CommandThrottle.LOOKUP_MILLIS)) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
            return null;
        }

        if (!permission) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return null;
        }

        int finalAction = isRestoreCommand(corecommand) ? 1 : 0;

        int DEFAULT_RADIUS = Config.getGlobal().DEFAULT_RADIUS;
        boolean exactEntityContainer = argUsers.contains("#container")
                && (savedRollback != null || LookupCommand.resolveContainerEntityId(player.getName()) != null);
        if (area == null && (player instanceof Player || player instanceof BlockCommandSender) && argRadius == null && DEFAULT_RADIUS > 0 && !forceglobal && !argAction.contains(LookupActions.ITEM) && !argAction.contains(LookupActions.INSPECT_CONTAINER) && !exactEntityContainer) {
            Location location = lo;
            int xmin = Util.clampCoordinate((long) location.getBlockX() - DEFAULT_RADIUS);
            int xmax = Util.clampCoordinate((long) location.getBlockX() + DEFAULT_RADIUS);
            int zmin = Util.clampCoordinate((long) location.getBlockZ() - DEFAULT_RADIUS);
            int zmax = Util.clampCoordinate((long) location.getBlockZ() + DEFAULT_RADIUS);
            argRadius = new Integer[] { DEFAULT_RADIUS, xmin, xmax, null, null, zmin, zmax, 0 };
        }

        int g = 1;
        if (argUsers.contains("#global")) {
            if (argRadius == null) {
                g = 0;
            }
        }

        if (argUsers.size() == 0 && (argWid > 0 || forceglobal) && argRadius == null) {
            if (finalAction == 0) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_USER, Selector.FIRST));
            }
            else {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_USER, Selector.SECOND));
            }
            return null;
        }

        if (LookupActions.isInventoryLookup(argAction)) {
            if (argUsers.size() == 0 || argUsers.stream().anyMatch(user -> user != null && user.startsWith("#"))) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ACTION_USER));
                return null;
            }

            argExclude.put(Material.FIRE, false);
            argExclude.put(Material.WATER, false);
            argExclude.put(Material.FARMLAND, false);
            argExcludeUsers.add("#hopper");
        }
        else if (!argAction.contains(LookupActions.CONTAINER) && !argAction.contains(LookupActions.SIGN) && Config.getGlobal().EXCLUDE_TNT && !argExclude.containsKey(Material.TNT) && !argBlocks.contains(Material.TNT)) {
            argExclude.put(Material.TNT, true);
        }

        if (!(g == 1 && (argUsers.size() > 0 || (argUsers.size() == 0 && argRadius != null)))) {
            if (finalAction == 0) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_RADIUS, Selector.FIRST)); // rollback
            }
            else {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ROLLBACK_RADIUS, Selector.SECOND)); // restore
            }
            return null;
        }

        Integer MAX_RADIUS = Config.getGlobal().MAX_RADIUS;
        if (argRadius != null) {
            int radiusValue = argRadius[0];
            if (radiusValue > MAX_RADIUS && MAX_RADIUS > 0) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MAXIMUM_RADIUS, MAX_RADIUS.toString(), (finalAction == 0 ? Selector.SECOND : Selector.THIRD)));
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.GLOBAL_ROLLBACK, "r:#global", (finalAction == 0 ? Selector.FIRST : Selector.SECOND)));
                return null;
            }
        }
        if (argAction.size() > 0) {
            if (argAction.contains(LookupActions.CONTAINER)) {
                if (argUsers.contains("#global") || (argUsers.size() == 0 && argRadius == null)) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ACTION_USER));
                    return null;
                }
            }
            if (argAction.contains(LookupActions.SESSION) || (argAction.contains(LookupActions.ITEM) && !argAction.contains(LookupActions.CONTAINER)) || (!argAction.contains(LookupActions.BLOCK_BREAK) && !argAction.contains(LookupActions.BLOCK_PLACE) && !argAction.contains(LookupActions.ENTITY_KILL) && !argAction.contains(LookupActions.ENTITY_SPAWN) && !argAction.contains(LookupActions.CONTAINER) && !argAction.contains(LookupActions.SIGN))) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
                return null;
            }
        }

        if (argUsers.size() == 0) {
            argUsers.add("#global");
        }

        List<String> rollbackusers = argUsers;
        int c = 0;
        for (String ruser : rollbackusers) {
            List<Player> players = Bukkit.getServer().matchPlayer(ruser); // here
            for (Player p : players) {
                if (p.getName().equalsIgnoreCase(ruser)) {
                    ruser = p.getName();
                    rollbackusers.set(c, ruser);
                }
            }
            c++;

            if (LookupActions.isInventoryLookup(argAction)) {
                Player onlineUser = Bukkit.getServer().getPlayer(ruser);
                if (onlineUser == null || !onlineUser.isOnline()) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.USER_OFFLINE, ruser));
                    return null;
                }
            }
        }

        RollbackRowSnapshot preResolvedSnapshot = savedEntry != null ? savedEntry.snapshot() : null;
        Integer resolvedContainerEntityId = savedEntry != null ? savedEntry.containerEntityId() : null;
        if (rollbackusers.contains("#container")) {
            if (argAction.contains(LookupActions.ITEM)) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_USERNAME, "#container"));
                return null;
            }

            if (savedRollback != null) {
                if (preResolvedSnapshot != null) {
                    if (preResolvedSnapshot.entityContainerRowIds().length > 0 && preResolvedSnapshot.containerRowIds().length == 0) {
                        if (resolvedContainerEntityId == null) {
                            resolvedContainerEntityId = 0;
                        }
                    }
                    else if (preResolvedSnapshot.containerRowIds().length > 0) {
                        resolvedContainerEntityId = null;
                    }
                }
                boolean requiresSavedLocation = preResolvedSnapshot == null
                        ? resolvedContainerEntityId == null
                        : (!preResolvedSnapshot.isEmpty() && preResolvedSnapshot.containerRowIds().length > 0);
                if (requiresSavedLocation && lo == null) {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_CONTAINER));
                    return null;
                }
                argAction.add(LookupActions.INSPECT_CONTAINER);
                argRadius = null;
                argWid = 0;
            }
            else {
                StandardLookupRequest.Scope container = LookupCommand.containerScope(player.getName());
                if (container != null) {
                    String containerWorldName = WorldUtils.getWorldName(container.worldId);
                    World containerWorld = Bukkit.getServer().getWorld(containerWorldName);
                    if (containerWorld == null) {
                        sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.WORLD_NOT_FOUND, containerWorldName));
                        return null;
                    }
                    argAction.add(LookupActions.INSPECT_CONTAINER);
                    argRadius = null;
                    argWid = 0;
                    lo = container.location();
                    if (lo == null) {
                        lo = new Location(containerWorld, container.x, container.y, container.z);
                    }
                    else {
                        lo.setWorld(containerWorld);
                    }
                    resolvedContainerEntityId = LookupCommand.resolveContainerEntityId(player.getName());
                }
                else {
                    sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_CONTAINER));
                    return null;
                }
            }
        }

        if (startTime <= 0) {
            if (finalAction == 0) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_TIME, Selector.SECOND));
            }
            else {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_TIME, Selector.THIRD));
            }
            return null;
        }

        long unixtimestamp = (System.currentTimeMillis() / 1000L);
        long timeStart = unixtimestamp - startTime;
        long timeEnd = endTime > 0 ? (unixtimestamp - endTime) : (ui || preview == 1 ? unixtimestamp : 0);
        if (forceStart > 0 || forceEnd > 0 || (savedEntry != null && savedEntry.target() != null)) {
            timeStart = forceStart;
            timeEnd = forceEnd;
        }

        StandardLookupRequest.Filters filters = new StandardLookupRequest.Filters(rollbackusers, argBlocks, argExclude, argExcludeUsers,
                argAction, argEntityActionFilter, List.of());
        RollbackTarget target = new RollbackTarget(lo, argWid, argRadius, timeStart, timeEnd, filters, resolvedContainerEntityId);
        if (savedEntry != null && savedEntry.target() != null && preview != 2 && !savedEntry.target().matches(target)) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_ABORTED));
            return null;
        }
        return new PreparedRollback(args, savedRollback, finalAction, argNoisy, ts, preview, target,
                SavedOrigin.capture(player, ConfigHandler.savedRollbackStore().generation()));
    }

    public static void executePreparedRollback(CommandSender player, Command command, PreparedRollback prepared, UiFlag capturedFlag) {
        try {
            final CommandSender player2 = player;
            final int finalAction = prepared.finalAction;
            final int noisy = prepared.noisy;
            final String rtime = prepared.timeString;
            RollbackTarget target = prepared.target;
            final List<String> uuidList = new ArrayList<>();
            final List<String> rollbackusers2 = new ArrayList<>(target.filters.users);
            final List<Object> blist = new ArrayList<>(target.filters.includedBlocks);
            final Map<Object, Boolean> elist = new java.util.LinkedHashMap<>(target.filters.excludedBlocks);
            final List<String> euserlist = new ArrayList<>(target.filters.excludedUsers);
            final Location locationFinal = target.scope.location();
            final int finalArgWid = target.scope.explicitWorldId;
            final Integer[] radius = target.scope.radius();
            final List<Integer> finalArgAction = new ArrayList<>(target.filters.actions);
            final EntityActionFilter finalEntityActionFilter = target.filters.entityActions;
            final String[] finalArgs = prepared.args.clone();
            final int finalPreview = prepared.preview;
            final Integer finalContainerEntityId = target.containerEntityId;
            final long finalTimeStart = target.scope.startTime;
            final long finalTimeEnd = target.scope.endTime;
            final List<Object> savedRollback = prepared.savedRollback;
            final SavedOrigin operationOrigin = prepared.origin;
            final Util.SenderConnection senderConnection = Util.captureSenderConnection(player2);

            net.coreprotect.consumer.Consumer.OperationStartResult startResult = net.coreprotect.consumer.Consumer.claimRollback(player.getName(), finalPreview == 0);
            if (startResult != net.coreprotect.consumer.Consumer.OperationStartResult.STARTED) {
                Phrase phrase = startResult == net.coreprotect.consumer.Consumer.OperationStartResult.PURGE_RUNNING ? Phrase.PURGE_IN_PROGRESS
                        : startResult == net.coreprotect.consumer.Consumer.OperationStartResult.PERSISTENCE_HALTED ? Phrase.DATABASE_PERSISTENCE_HALTED
                                : startResult == net.coreprotect.consumer.Consumer.OperationStartResult.RELOAD_RUNNING ? Phrase.DATABASE_BUSY : Phrase.ROLLBACK_IN_PROGRESS;
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(phrase));
                return;
            }
            final net.coreprotect.consumer.Consumer.RollbackClaim rollbackClaim = net.coreprotect.consumer.Consumer.consumeRollbackClaim(player.getName());
            final AtomicBoolean rollbackReleased = new AtomicBoolean(false);
            final Runnable releaseRollback = () -> {
                if (!rollbackReleased.compareAndSet(false, true)) {
                    return;
                }
                if (rollbackClaim != null) {
                    rollbackClaim.release();
                }
                else {
                    net.coreprotect.consumer.Consumer.releaseRollback(player2.getName());
                }
            };

            long requestSeq = UiDeliveryMode.resolve(player, capturedFlag, false) == UiDeliveryMode.DIALOG
                    ? UiTokenStore.nextRequestSeq((Player) player) : 0;
            class BasicThread2 implements Runnable {
                @Override
                public void run() {
                    try (UiContext.Scope ignored = UiContext.push(capturedFlag, requestSeq)) {
                        LookupThrottle.Claim claim = LookupThrottle.acquire(player, 100);
                        if (claim == null) {
                            releaseRollback.run();
                            reportAsyncError(player2, command, capturedFlag, senderConnection, finalArgs, finalAction, savedRollback, Phrase.build(Phrase.COMMAND_THROTTLED));
                            return;
                        }
                        RollbackRowSnapshot replaySnapshot = savedRollback != null
                                ? ConfigHandler.savedRollbackStore().snapshotFor(player2, savedRollback)
                                : null;
                        if (savedRollback != null && (!operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore())
                                || !ConfigHandler.savedRollbackStore().isOriginCurrent(player2, savedRollback))) {
                            releaseRollback.run();
                            claim.close();
                            return;
                        }
                        if (replaySnapshot != null && !replaySnapshot.isEmpty()) {
                            net.coreprotect.consumer.Consumer.awaitPendingRollbackPublications(5_000L, () ->
                                    !ConfigHandler.savedRollbackStore().isOriginCurrent(player2, savedRollback)
                                            || !operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore()));
                            if (!operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore())) {
                                releaseRollback.run();
                                claim.close();
                                return;
                            }
                        }
                        try (Connection connection = Database.getConnection(false, 1000);
                                Statement statement = connection == null ? null : connection.createStatement()) {
                            int action = finalAction;
                            Location location = locationFinal;
                            if (connection != null) {
                                String baduser = "";
                                boolean exists = false;
                                for (String check : rollbackusers2) {
                                    if (!check.equals("#global") && !check.equals("#container")) {
                                        exists = PlayerLookup.playerExists(connection, check);
                                        if (!exists) {
                                            baduser = check;
                                            break;
                                        }
                                    }
                                    else {
                                        exists = true;
                                    }
                                }
                                if (exists) {
                                    for (String check : euserlist) {
                                        if (!check.equals("#global") && !check.equals("#hopper")) {
                                            exists = PlayerLookup.playerExists(connection, check);
                                            if (!exists) {
                                                baduser = check;
                                                break;
                                            }
                                        }
                                        else if (check.equals("#global")) {
                                            baduser = "#global";
                                            exists = false;
                                        }
                                    }
                                }
                                if (exists) {
                                    boolean restrictWorld = false;
                                    if (radius != null) {
                                        restrictWorld = true;
                                    }
                                    if (location == null) {
                                        restrictWorld = false;
                                    }
                                    if (finalArgWid > 0) {
                                        restrictWorld = true;
                                        String worldName = WorldUtils.getWorldName(finalArgWid);
                                        World world = Bukkit.getServer().getWorld(worldName);
                                        if (world == null) {
                                            reportAsyncError(player2, command, capturedFlag, senderConnection, finalArgs, finalAction, savedRollback, Phrase.build(Phrase.WORLD_NOT_FOUND, worldName));
                                            return;
                                        }
                                        location = new Location(world, 0, 0, 0);
                                    }
                                    boolean verbose = false;
                                    if (noisy == 1) {
                                        verbose = true;
                                    }

                                    String users = "";
                                    for (String value : rollbackusers2) {
                                        if (users.length() == 0) {
                                            users = "" + value + "";
                                        }
                                        else {
                                            users = users + ", " + value;
                                        }
                                    }
                                    if (users.equals("#global") && restrictWorld) {
                                        // chat output only, don't pass into any functions
                                        String worldLabel = (location != null && location.getWorld() != null) ? location.getWorld().getName() : WorldUtils.getWorldName(finalArgWid);
                                        users = "#" + worldLabel;
                                    }
                                    String userLabel = users;
                                    BooleanSupplier admission = null;
                                    if (savedRollback != null) {
                                        admission = () -> {
                                            if (!operationOrigin.isCurrent(player2, ConfigHandler.savedRollbackStore())
                                                    || !consumeSavedRollback(player2, savedRollback)) {
                                                Chat.sendMessage(player2, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ROLLBACK_ABORTED));
                                                return false;
                                            }
                                            sendStarted(player2, userLabel, finalPreview, action);
                                            return true;
                                        };
                                    }
                                    else {
                                        sendStarted(player2, userLabel, finalPreview, action);
                                    }

                                    RollbackRowSnapshot.Builder snapshotBuilder = finalPreview == 0 ? RollbackRowSnapshot.builder() : null;
                                    Supplier<SavedRollbackEntry> releaseBeforeCompletion = () -> {
                                        try {
                                            if (finalPreview < 2) {
                                                List<Object> list = new ArrayList<>();
                                                list.add(finalTimeStart);
                                                list.add(finalTimeEnd);
                                                list.add(finalArgs);
                                                list.add(locationFinal);
                                                RollbackRowSnapshot capturedSnapshot = snapshotBuilder != null ? snapshotBuilder.build() : null;
                                                SavedRollbackEntry entry = new SavedRollbackEntry(list, operationOrigin, finalPreview == 1, capturedSnapshot, finalContainerEntityId, target);
                                                return ConfigHandler.savedRollbackStore().rememberIfCurrent(player2, entry, ConfigHandler.lastRollback) ? entry : null;
                                            }
                                            return null;
                                        }
                                        finally {
                                            releaseRollback.run();
                                            claim.close();
                                        }
                                    };
                                    if (shouldUseContainerRollback(finalArgAction, replaySnapshot, finalContainerEntityId, location)) {
                                        if (replaySnapshot != null || snapshotBuilder != null) {
                                            ContainerRollback.performContainerRollbackRestore(statement, player2, uuidList, rollbackusers2, rtime, blist, elist, euserlist, finalArgAction, location, radius, finalTimeStart, finalTimeEnd, restrictWorld, false, verbose, action, admission, replaySnapshot, snapshotBuilder, releaseBeforeCompletion);
                                        }
                                        else {
                                            ContainerRollback.performContainerRollbackRestore(statement, player2, uuidList, rollbackusers2, rtime, blist, elist, euserlist, finalArgAction, location, radius, finalTimeStart, finalTimeEnd, restrictWorld, false, verbose, action, admission, null, null, releaseBeforeCompletion);
                                        }
                                    }
                                    else {
                                        Rollback.performRollbackRestore(statement, player2, uuidList, rollbackusers2, rtime, blist, elist, euserlist, finalArgAction, finalEntityActionFilter, location, radius, finalTimeStart, finalTimeEnd, restrictWorld, false, verbose, action, finalPreview, admission, replaySnapshot, snapshotBuilder, releaseBeforeCompletion, finalContainerEntityId);
                                    }
                                }
                                else {
                                    reportAsyncError(player2, command, capturedFlag, senderConnection, finalArgs, finalAction, savedRollback, Phrase.build(Phrase.USER_NOT_FOUND, baduser));
                                }
                            }
                            else {
                                reportAsyncError(player2, command, capturedFlag, senderConnection, finalArgs, finalAction, savedRollback, Phrase.build(Phrase.DATABASE_BUSY));
                            }
                        }
                        catch (Exception e) {
                            ErrorReporter.report(e);
                        }
                        finally {
                            releaseRollback.run();
                            claim.close();
                        }
                    }
                }
            }
            try {
                new Thread(new BasicThread2()).start();
            }
            catch (RuntimeException | Error e) {
                releaseRollback.run();
                throw e;
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static void reportAsyncError(CommandSender sender, Command command, UiFlag capturedFlag, Util.SenderConnection senderConnection, String[] finalArgs, int finalAction, List<Object> savedRollback, String plainMessage) {
        String fullMessage = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + plainMessage;
        if (sender instanceof Player && UiDeliveryMode.resolve(sender, capturedFlag, false) == UiDeliveryMode.DIALOG) {
            Player player = (Player) sender;
            String label = resolveLabel(command, player);
            long requestSeq = UiContext.requestSeq();
            Scheduler.executeEntityTask(CoreProtect.getInstance(), player, () -> {
                if (!senderConnection.isConnected() || !CoreProtectRuntime.active().isReadyForCommand()) {
                    return;
                }
                if (requestSeq > 0 && !UiTokenStore.isLatestRequest(player, requestSeq)) {
                    Chat.sendMessage(player, fullMessage);
                    return;
                }
                try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                    boolean shown;
                    if (savedRollback == null) {
                        UiFilterDraft draft = RollbackBuilderUi.draftFromArgs(finalArgs);
                        shown = RollbackBuilderUi.open(player, label, finalAction == 1, draft, plainMessage);
                    }
                    else {
                        String title = Phrase.build(finalAction == 1 ? Phrase.UI_TITLE_PERFORM_RESTORE : Phrase.UI_TITLE_PERFORM_ROLLBACK);
                        shown = RollbackReviewUi.showError(player, title, plainMessage, label);
                    }
                    if (!shown) {
                        Chat.sendMessage(player, fullMessage);
                    }
                }
            }, null);
            return;
        }
        Chat.sendMessage(sender, fullMessage);
    }

    private static boolean isRestoreCommand(String commandName) {
        if (commandName == null) {
            return false;
        }
        String lower = commandName.toLowerCase(Locale.ROOT);
        return lower.equals("restore") || lower.equals("rs") || lower.equals("re");
    }

    private static String resolveLabel(Command command, Player player) {
        if (player != null) {
            if (player.hasPermission("coreprotect.co")) {
                return "co";
            }
            if (player.hasPermission("coreprotect.core")) {
                return "core";
            }
            if (player.hasPermission("coreprotect.coreprotect")) {
                return "coreprotect";
            }
        }
        if (command != null && command.getName() != null && !command.getName().trim().isEmpty()) {
            return command.getName().trim();
        }
        return "co";
    }

    public static final class PreparedRollback {
        private final String[] args;
        private final List<Object> savedRollback;
        private final int finalAction;
        private final int noisy;
        private final String timeString;
        private final int preview;
        private final RollbackTarget target;
        private final SavedOrigin origin;

        private PreparedRollback(String[] args, List<Object> savedRollback, int finalAction, int noisy, String timeString,
                int preview, RollbackTarget target, SavedOrigin origin) {
            this.args = args.clone();
            this.savedRollback = savedRollback;
            this.finalAction = finalAction;
            this.noisy = noisy;
            this.timeString = timeString;
            this.preview = preview;
            this.target = target;
            this.origin = origin;
        }

        public RollbackTarget target() {
            return target;
        }

        public boolean revalidate(Player player, Consumer<String> errors) {
            boolean permission = player.hasPermission(finalAction == 1 ? "coreprotect.restore" : "coreprotect.rollback");
            PreparedRollback current = prepare(player, permission, args, null, target.scope.startTime, target.scope.endTime,
                    null, null, target.scope, true, errors);
            if (current == null) {
                return false;
            }
            if (!origin.isCurrent(player, ConfigHandler.savedRollbackStore()) || !target.matches(current.target)) {
                errors.accept(Phrase.build(Phrase.UI_NOTE_SCOPE_CHANGED));
                return false;
            }
            return true;
        }
    }

    private static void sendStarted(CommandSender sender, String users, int preview, int action) {
        String prefix = Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- ";
        if (preview == 2) {
            Chat.sendMessage(sender, prefix + Phrase.build(Phrase.PREVIEW_CANCELLING));
        }
        else {
            String selector = preview == 1 ? Selector.THIRD : action == 0 ? Selector.FIRST : Selector.SECOND;
            Chat.sendMessage(sender, prefix + Phrase.build(Phrase.ROLLBACK_STARTED, users, selector));
        }
    }

    private static boolean shouldUseContainerRollback(List<Integer> actionList, RollbackRowSnapshot replaySnapshot, Integer savedContainerEntityId, Location location) {
        if (!actionList.contains(LookupActions.INSPECT_CONTAINER)) {
            return false;
        }
        if (replaySnapshot != null) {
            if (replaySnapshot.isEmpty()) {
                return location != null && location.getWorld() != null && savedContainerEntityId == null;
            }
            if (replaySnapshot.entityContainerRowIds().length > 0 && replaySnapshot.containerRowIds().length == 0) {
                return false;
            }
            if (replaySnapshot.containerRowIds().length > 0) {
                return true;
            }
        }
        return savedContainerEntityId == null;
    }

    private static boolean consumeSavedRollback(CommandSender sender, List<Object> savedRollback) {
        return ConfigHandler.savedRollbackStore().consumeIfCurrent(sender, savedRollback, ConfigHandler.lastRollback);
    }

    private static String findLookupOnlyFlag(String[] args) {
        if (args == null) {
            return null;
        }
        for (int index = 1; index < args.length; index++) {
            String raw = args[index];
            String argument = ParserUtils.normalize(raw);
            if (argument.equals("#count") || argument.equals("#sum") || argument.equals("#summary") || argument.equals("count") || argument.equals("sum")
                    || RollbackStateParser.isModifier(argument)) {
                return raw.trim();
            }
        }
        return null;
    }
}
