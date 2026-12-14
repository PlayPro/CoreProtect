package net.coreprotect.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

import net.coreprotect.command.lookup.BlockLookupThread;
import net.coreprotect.command.lookup.ChestTransactionLookupThread;
import net.coreprotect.command.lookup.EntityInteractionLookupThread;
import net.coreprotect.command.lookup.LookupWorker;
import net.coreprotect.command.lookup.StandardLookupThread;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.command.parser.MessageFilterParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.parser.WorldParser;
import net.coreprotect.command.ui.LookupBuilderUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFilterDraft;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.model.lookup.LookupSessionStore;
import net.coreprotect.model.lookup.PageRequest;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.ErrorReporter;

public class LookupCommand {
    private static final String PAGE_PREFIX = "page:";
    private static final Map<StandardLookupRequest, String> EXPLICIT_COORDINATES = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<StandardLookupRequest, String> EXPLICIT_TIME = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<StandardLookupRequest, Integer> EXPLICIT_ROWS = Collections.synchronizedMap(new WeakHashMap<>());
    public static final int DEFAULT_TWO_LINE_ROWS = 4;
    public static final int DEFAULT_SINGLE_LINE_ROWS = 7;
    public static final int DEFAULT_INSPECTOR_ROWS = 7;
    public static final int DEFAULT_SUMMARY_ROWS = 8;
    public static final int MIN_UI_ROWS = 1;
    public static final int MAX_UI_ROWS = 15;
    public static final Map<Integer, String> LOOKUP_ACTION_PERMISSIONS = Map.of(
            LookupActions.INTERACTION, "coreprotect.lookup.click",
            LookupActions.ENTITY_KILL, "coreprotect.lookup.kill",
            LookupActions.ENTITY_SPAWN, "coreprotect.lookup.spawn",
            LookupActions.CHAT, "coreprotect.lookup.chat",
            LookupActions.COMMAND, "coreprotect.lookup.command",
            LookupActions.SESSION, "coreprotect.lookup.session",
            LookupActions.USERNAME, "coreprotect.lookup.username",
            LookupActions.SIGN, "coreprotect.lookup.sign");

    protected static void runPage(CommandSender player, Command command, String label, boolean permission, String[] subArgs) {
        String[] safeSubArgs = subArgs == null ? new String[0] : subArgs;
        String[] fullArgs = new String[safeSubArgs.length + 1];
        fullArgs[0] = "page";
        System.arraycopy(safeSubArgs, 0, fullArgs, 1, safeSubArgs.length);
        runCommand(player, command, label, permission, fullArgs);
    }

    public static void runCommand(CommandSender player, Command command, boolean permission, String[] args) {
        runCommand(player, command, resolveLabel(null, command), permission, args);
    }

    public static void runCommand(CommandSender player, Command command, String label, boolean permission, String[] args) {
        if (UiContext.current() == UiFlag.DEFAULT && args != null) {
            CommandArguments.UiFlagResult flagResult = CommandArguments.extractUiFlags(args);
            if (flagResult.flag != UiFlag.DEFAULT) {
                try (UiContext.Scope ignored = UiContext.push(flagResult.flag)) {
                    runCommand(player, command, label, permission, flagResult.args);
                }
                return;
            }
            args = flagResult.args;
        }
        String safeLabel = resolveLabel(label, command);
        if (args == null || args.length == 0) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>"));
            return;
        }
        if (handlePagination(player, command, safeLabel, permission, args)) {
            return;
        }
        if (args.length == 1 && isLookupCommandAlias(args[0])) {
            if (!permission) {
                sendNoPermission(player);
                return;
            }
            if (!checkMaintenance(player)) {
                return;
            }
            if (player instanceof Player && UiDeliveryMode.resolve(player, false) == UiDeliveryMode.DIALOG) {
                if (LookupBuilderUi.open((Player) player, safeLabel, null, null)) {
                    return;
                }
            }
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>"));
            return;
        }
        StandardLookupRequest request = prepareStandardLookup(player, safeLabel, permission, args, null);
        if (request == null) {
            return;
        }
        try {
            startStandardLookup(player, command, request, null, safeLabel, null);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static boolean isLookupCommandAlias(String token) {
        return token != null && ("lookup".equalsIgnoreCase(token) || "l".equalsIgnoreCase(token));
    }

    public static StandardLookupRequest prepareStandardLookup(CommandSender player, String label, boolean permission, String[] args, Consumer<String> errorSink) {
        String safeLabel = resolveLabel(label, null);
        if (player == null) {
            return null;
        }
        if (args == null || args.length == 0) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>"));
            return null;
        }
        int resultc = args.length;
        String slimefunId = null;
        List<String> remainingArgs = new ArrayList<>();
        for (int index = 0; index < args.length; index++) {
            String token = args[index];
            if (index > 0 && token != null && token.regionMatches(true, 0, "sf:", 0, 3)) {
                String candidate = token.substring(3);
                if (slimefunId != null || !net.coreprotect.utility.SlimefunItemId.safeForDisplay(candidate)) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- Invalid Slimefun ID. Use sf:<ID> once.");
                    return null;
                }
                slimefunId = candidate;
            }
            else {
                remainingArgs.add(token);
            }
        }
        args = remainingArgs.toArray(new String[0]);
        MessageFilterParser.ParseResult messageFilterResult = CommandParser.parseMessageFilters(args);
        args = messageFilterResult.getArguments();
        List<String> argFilters = messageFilterResult.getFilters();
        String unknownArgument = CommandParser.findUnknownKeyValueArgument(args, true, true);
        if (unknownArgument != null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, unknownArgument));
            return null;
        }
        boolean coordsValid = errorSink == null
                ? CommandParser.validateCoordinates(player, args)
                : CommandParser.validateCoordinates(player, args, errorSink);
        if (!coordsValid) {
            return null;
        }
        TimeParser.ParsedTime requestedTime = TimeParser.parseDurationArguments(args);
        if (requestedTime.invalidArgument() != null) {
            if (requestedTime.isInvalidTimeRange()) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_TIME_RANGE, "t:1d-1h"));
            }
            else {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, requestedTime.invalidArgument()));
            }
            return null;
        }
        String worldFilterName = WorldParser.parseWorldFilterName(args, true);
        int argWid = 0;
        String pendingWorldName = null;
        if (worldFilterName != null && !worldFilterName.isEmpty()) {
            argWid = ConfigHandler.worlds.getOrDefault(worldFilterName, -1);
            if (argWid <= 0 && (!CoreProtectRuntime.hasBoundActiveRuntime() || CoreProtectRuntime.active().isReadyForCommand())) {
                argWid = WorldUtils.matchWorld("#" + worldFilterName);
                if (argWid <= 0 || (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isClickHouse() && !ConfigHandler.worlds.containsKey(worldFilterName))) {
                    pendingWorldName = worldFilterName;
                }
            }
        }
        Location lo = LocationParser.parseLocation(player, args, argWid);
        List<String> argUsers = CommandParser.parseUsers(args);
        Integer[] argRadius = CommandParser.parseRadius(args, player, lo);
        ActionParser.ParseResult actionResult = CommandParser.parseActions(args, true);
        String incompatibleAction = actionResult.getIncompatibleAction();
        if (incompatibleAction != null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "a:" + incompatibleAction));
            return null;
        }
        List<Integer> argAction = actionResult.getActions();
        EntityActionFilter argEntityActionFilter = actionResult.getEntityActionFilter();
        List<Object> argBlocks = errorSink == null
                ? CommandParser.parseRestricted(player, args, argAction)
                : CommandParser.parseRestricted(player, args, argAction, errorSink);
        Map<Object, Boolean> argExclude = errorSink == null
                ? CommandParser.parseExcluded(player, args, argAction)
                : CommandParser.parseExcluded(player, args, argAction, errorSink);
        List<String> argExcludeUsers = CommandParser.parseExcludedUsers(player, args);
        long[] argTime = requestedTime.sortedSeconds();
        long startTime = argTime[0];
        long endTime = argTime[1];
        PageRequest filteredPage = PageRequest.extractFilteredPage(args.length > 1 ? Arrays.asList(args).subList(1, args.length) : Collections.emptyList());
        if (filteredPage == null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " page <page>"));
            return null;
        }
        int parseRows = filteredPage.rows;
        boolean summary = CommandParser.parseSummary(args);
        LookupOutputMode outputMode = summary ? LookupOutputMode.SUMMARY
                : CommandParser.parseCount(args) ? LookupOutputMode.COUNT : LookupOutputMode.DETAIL;
        RollbackStateParser.ParseResult rollbackStateResult = CommandParser.parseRollbackState(args);
        LookupRollbackState rollbackState = rollbackStateResult.getState();
        boolean worldedit = CommandParser.parseWorldEdit(args);
        boolean forceglobal = worldFilterName != null || CommandParser.parseForceGlobal(args);

        if (slimefunId != null && (startTime <= 0 || outputMode != LookupOutputMode.DETAIL
                || argAction.isEmpty() || argAction.stream().anyMatch(action -> action != LookupActions.CONTAINER && action != LookupActions.ITEM)
                || argUsers.contains("#container"))) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE
                    + "- Slimefun ID lookup requires t:<time> and a:container, a:item or a:inventory; summary/count and #container are unsupported.");
            return null;
        }

        if (argBlocks == null || argExclude == null || argExcludeUsers == null) {
            return null;
        }

        if (rollbackStateResult.isConflicting()) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "#rolledback + #restored"));
            return null;
        }

        boolean validTargets = errorSink == null
                ? CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, true)
                : CommandParser.validateTargetCombination(player, argBlocks, argExclude.keySet(), argAction, argEntityActionFilter, true, errorSink);
        if (!validTargets) {
            return null;
        }

        if ("".equals(worldFilterName)) {
            emitError(player, errorSink, new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, worldFilterName)).build());
            return null;
        }

        boolean pageLookup = isTextOrSessionLookup(argAction);

        if (!permission) {
            if (args[0].equalsIgnoreCase("near") || !pageLookup || !player.hasPermission("coreprotect.inspect")) {
                emitError(player, errorSink, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
                return null;
            }
        }
        if (!checkMaintenance(player, errorSink)) {
            return null;
        }
        if (resultc < 2) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>"));
            return null;
        }
        if (argAction.contains(-1)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_ACTION));
            return null;
        }
        if (rollbackState != LookupRollbackState.ANY && (argAction.contains(LookupActions.CHAT) || argAction.contains(LookupActions.COMMAND) || argAction.contains(LookupActions.SESSION) || argAction.contains(LookupActions.USERNAME) || argAction.contains(LookupActions.SIGN))) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, rollbackState == LookupRollbackState.ROLLED_BACK ? "#rolledback" : "#restored"));
            return null;
        }
        if (messageFilterResult.isSpecified()) {
            if (messageFilterResult.hasInvalidLength()) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MESSAGE_FILTER_TOO_SHORT, Integer.toString(MessageFilterParser.MINIMUM_FILTER_CODE_POINTS)));
                return null;
            }
            boolean messageLookup = !argAction.isEmpty() && argAction.stream().allMatch(action -> action == LookupActions.CHAT || action == LookupActions.COMMAND);
            boolean signLookup = !argAction.isEmpty() && argAction.stream().allMatch(action -> action == LookupActions.SIGN);
            if (!messageLookup && !signLookup) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "f:<filter>"));
                return null;
            }
        }
        if (worldedit && argRadius == null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_SELECTION, "WorldEdit"));
            return null;
        }
        if (argRadius != null && argRadius[0] == -1) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_RADIUS));
            return null;
        }
        if (!checkLookupThrottle(player, errorSink)) {
            return null;
        }
        boolean nearCommand = args[0].equalsIgnoreCase("near");
        if (nearCommand && !player.hasPermission("coreprotect.lookup.near")) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return null;
        }
        boolean hasContainer = argUsers.contains("#container");
        String explicitCoordinateSpec = extractCoordinateSpec(args);
        boolean hasExplicitCoords = explicitCoordinateSpec != null;
        boolean customNearScope = nearCommand && (hasExplicitCoords || hasContainer
                || worldFilterName != null || worldedit || forceglobal
                || argRadius == null || !isExactNearDefaultRadius(lo, argRadius));
        if (customNearScope && !player.hasPermission("coreprotect.lookup")) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return null;
        }
        boolean boundedNear = nearCommand && !customNearScope;
        boolean implicitNearBlocks = false;
        if (!hasContainer && argAction.isEmpty() && !hasDefaultLookupPermissions(player)) {
            if (!player.hasPermission("coreprotect.lookup.block") && (!boundedNear || player.isPermissionSet("coreprotect.lookup.block"))) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return null;
            }
            implicitNearBlocks = boundedNear;
            argAction.add(LookupActions.BLOCK_BREAK);
            argAction.add(LookupActions.BLOCK_PLACE);
        }
        if (hasContainer && argAction.isEmpty()) {
            if (!player.hasPermission("coreprotect.lookup.block")) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return null;
            }
        }
        else if (!hasResolvedActionPermissions(player, argAction, implicitNearBlocks)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return null;
        }
        if (nearCommand && !hasContainer && (lo == null || lo.getWorld() == null)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_PLAYERS));
            return null;
        }
        if (pageLookup) {
            if (argAction.contains(LookupActions.USERNAME) && (argRadius != null || worldFilterName != null || worldedit)) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "r:"));
                return null;
            }
            if (argBlocks.size() > 0) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "i:"));
                return null;
            }
            if (argExclude.size() > 0) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INCOMPATIBLE_ACTION, "e:"));
                return null;
            }
        }

        if (startTime <= 0 && argRadius == null && !pageLookup && (argBlocks.size() > 0 || argUsers.size() > 0)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_TIME, Selector.FIRST));
            return null;
        }

        if (LookupActions.isInventoryLookup(argAction)) {
            if (argUsers.size() == 0) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_ACTION_USER));
                return null;
            }

            argExclude.put(Material.FIRE, false);
            argExclude.put(Material.WATER, false);
            argExclude.put(Material.FARMLAND, false);
            argExcludeUsers.add("#hopper");
        }

        int fallbackRows = defaultStandardLookupRows(outputMode, argAction);
        int defaultRows = outputMode == LookupOutputMode.SUMMARY
                ? DEFAULT_SUMMARY_ROWS
                : configuredOrFallbackRows(player, lo, worldFilterName, argWid, pendingWorldName, fallbackRows);
        int rows = limitRows(player, parseRows > 0 ? parseRows : defaultRows);
        int requestedPage = filteredPage.page;
        if ((long) requestedPage * rows > Integer.MAX_VALUE) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " page <page>"));
            return null;
        }

        int g = 1;
        if (argUsers.contains("#global")) {
            if (argRadius == null) {
                g = 0;
            }
        }

        if (g == 1 && (pageLookup || argBlocks.size() > 0 || argUsers.size() > 0 || (argUsers.size() == 0 && argRadius != null))) {
            Integer MAX_RADIUS = Config.getGlobal().MAX_RADIUS;
            if (argRadius != null) {
                int radiusValue = argRadius[0];
                if (radiusValue > MAX_RADIUS && MAX_RADIUS > 0) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MAXIMUM_RADIUS, MAX_RADIUS.toString(), Selector.FIRST));
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.GLOBAL_LOOKUP));
                    return null;
                }
            }

            if (argUsers.size() == 0) {
                argUsers.add("#global");
            }
            List<String> rollbackusers = argUsers;
            int c = 0;
            for (String ruser : rollbackusers) {
                if (Bukkit.getServer() != null) {
                    List<Player> players = Bukkit.getServer().matchPlayer(ruser);
                    for (Player p : players) {
                        if (p.getName().equalsIgnoreCase(ruser)) {
                            rollbackusers.set(c, p.getName());
                        }
                    }
                }
                c++;

                if (LookupActions.isInventoryLookup(argAction)) {
                    if (ruser.startsWith("#")) {
                        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_USERNAME, ruser));
                        return null;
                    }
                }
            }

            int x = 0;
            int y = 0;
            int z = 0;
            int wid = 0;

            if (lo != null) {
                x = lo.getBlockX();
                z = lo.getBlockZ();
                if (lo.getWorld() != null && pendingWorldName == null) {
                    wid = WorldUtils.getWorldId(lo.getWorld().getName());
                }
            }

            if (rollbackusers.size() == 1 && rollbackusers.contains("#global") && argAction.contains(LookupActions.USERNAME)) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l a:username u:<user>"));
                return null;
            }

            if (rollbackusers.contains("#container")) {
                if (argAction.contains(LookupActions.CHAT) || argAction.contains(LookupActions.COMMAND) || argAction.contains(LookupActions.SESSION) || argAction.contains(LookupActions.USERNAME) || argAction.contains(LookupActions.SIGN) || argAction.contains(LookupActions.ITEM)) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_USERNAME, "#container"));
                    return null;
                }

                StandardLookupRequest.Scope container = containerScope(player.getName());
                if (container != null) {
                    if (!player.hasPermission("coreprotect.lookup.container")) {
                        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                        return null;
                    }
                    x = container.x;
                    y = container.y;
                    z = container.z;
                    wid = container.worldId;
                    lo = container.location();
                    if (lo == null) {
                        lo = new Location(null, x, y, z);
                    }
                    argAction.add(LookupActions.INSPECT_CONTAINER);
                    argRadius = null;
                    argWid = 0;
                    pendingWorldName = null;
                }
                else {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_CONTAINER));
                    return null;
                }
            }

            long now = System.currentTimeMillis() / 1000L;
            long timeStart = startTime > 0 ? now - startTime : 0;
            // Metadata scans use multiple queries and may be paged later. Bound
            // their upper time even when the user did not specify an end, so new
            // activity does not continually shift the candidate window.
            long timeEnd = endTime > 0 ? now - endTime : (slimefunId != null ? now : 0);
            StandardLookupRequest.Filters filters = new StandardLookupRequest.Filters(rollbackusers, argBlocks, argExclude, argExcludeUsers, argAction, argEntityActionFilter, argFilters, implicitNearBlocks, slimefunId);
            StandardLookupRequest.Scope scope = new StandardLookupRequest.Scope(lo, x, y, z, wid, argWid, pendingWorldName, timeStart, timeEnd, argRadius);
            StandardLookupRequest.Origin origin = nearCommand ? StandardLookupRequest.Origin.NEAR
                    : permission ? StandardLookupRequest.Origin.LOOKUP : StandardLookupRequest.Origin.INSPECT;
            boolean requiresLookupPermission = origin == StandardLookupRequest.Origin.LOOKUP || customNearScope;
            StandardLookupRequest request = new StandardLookupRequest(filters, scope, requestedPage, rows, outputMode, rollbackState, origin, requiresLookupPermission);
            if (hasExplicitCoords) {
                EXPLICIT_COORDINATES.put(request, explicitCoordinateSpec);
            }
            String explicitTimeSpec = extractTimeSpec(args);
            if (explicitTimeSpec != null && !explicitTimeSpec.isEmpty()) {
                EXPLICIT_TIME.put(request, explicitTimeSpec);
            }
            if (parseRows > 0 && rows > 0) {
                EXPLICIT_ROWS.put(request, rows);
            }
            return request;
        }
        else {
            if (argUsers.size() == 0 && argBlocks.size() == 0 && (argWid > 0 || forceglobal)) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_USER, Selector.FIRST));
                return null;
            }
            else if (argUsers.size() == 0 && argBlocks.size() == 0 && argRadius == null) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_LOOKUP_USER, Selector.SECOND));
                return null;
            }
            else {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " l <params>"));
                return null;
            }
        }
    }

    private static void emitError(CommandSender player, Consumer<String> errorSink, String message) {
        if (message == null) {
            return;
        }
        if (errorSink != null) {
            errorSink.accept(message);
        }
        else if (player != null) {
            Chat.sendMessage(player, message);
        }
    }

    public static String explicitCoordinatesFor(StandardLookupRequest request) {
        return request == null ? null : EXPLICIT_COORDINATES.get(request);
    }

    public static String explicitTimeFor(StandardLookupRequest request) {
        return request == null ? null : EXPLICIT_TIME.get(request);
    }

    public static int explicitRowsFor(StandardLookupRequest request) {
        if (request == null) {
            return 0;
        }
        Integer explicit = EXPLICIT_ROWS.get(request);
        return explicit != null && explicit > 0 ? explicit : 0;
    }

    public static void rememberExplicitCoordinates(StandardLookupRequest target, StandardLookupRequest source) {
        if (target == null || source == null || target == source) {
            return;
        }
        String coords = EXPLICIT_COORDINATES.get(source);
        if (coords != null) {
            EXPLICIT_COORDINATES.put(target, coords);
        }
        String timeSpec = EXPLICIT_TIME.get(source);
        if (timeSpec != null) {
            EXPLICIT_TIME.put(target, timeSpec);
        }
        Integer explicitRows = EXPLICIT_ROWS.get(source);
        if (explicitRows != null) {
            EXPLICIT_ROWS.put(target, explicitRows);
        }
    }

    public static void rememberExplicitRows(StandardLookupRequest target, int rows) {
        if (target != null && rows > 0) {
            EXPLICIT_ROWS.put(target, rows);
        }
    }

    public static boolean isSingleLineStandardLookup(List<Integer> actions) {
        return actions != null && (actions.contains(LookupActions.CHAT)
                || actions.contains(LookupActions.COMMAND)
                || actions.contains(LookupActions.USERNAME)
                || LookupActions.isInventoryLookup(actions));
    }

    public static int defaultStandardLookupRows(LookupOutputMode outputMode, List<Integer> actions) {
        if (outputMode == LookupOutputMode.SUMMARY) {
            return DEFAULT_SUMMARY_ROWS;
        }
        if (isSingleLineStandardLookup(actions)) {
            return DEFAULT_SINGLE_LINE_ROWS;
        }
        return DEFAULT_TWO_LINE_ROWS;
    }

    public static void rememberExplicitCoordinates(StandardLookupRequest target, String coords) {
        if (target != null && coords != null && !coords.isEmpty()) {
            EXPLICIT_COORDINATES.put(target, coords);
        }
    }

    public static void rememberExplicitTime(StandardLookupRequest target, String timeSpec) {
        if (target != null && timeSpec != null && !timeSpec.isEmpty()) {
            EXPLICIT_TIME.put(target, timeSpec);
        }
    }

    private static boolean isTextOrSessionLookup(List<Integer> actions) {
        return actions.contains(LookupActions.CHAT) || actions.contains(LookupActions.COMMAND)
                || actions.contains(LookupActions.SESSION) || actions.contains(LookupActions.USERNAME) || actions.contains(LookupActions.SIGN);
    }

    private static boolean hasDefaultLookupPermissions(CommandSender player) {
        return player.hasPermission("coreprotect.lookup.block")
                && player.hasPermission("coreprotect.lookup.container")
                && player.hasPermission("coreprotect.lookup.item")
                && player.hasPermission("coreprotect.lookup.click")
                && player.hasPermission("coreprotect.lookup.kill")
                && player.hasPermission("coreprotect.lookup.spawn");
    }

    public static boolean hasResolvedActionPermissions(CommandSender sender, List<Integer> actions, boolean implicitNearBlocks) {
        if (sender == null || actions == null) {
            return false;
        }
        if (actions.isEmpty()) {
            return hasDefaultLookupPermissions(sender);
        }
        if (implicitNearBlocks && !sender.isPermissionSet("coreprotect.lookup.block") && actions.size() == 2
                && actions.contains(LookupActions.BLOCK_BREAK) && actions.contains(LookupActions.BLOCK_PLACE)) {
            return true;
        }
        return hasLookupActionPermissions(sender, actions);
    }

    public static boolean hasLookupActionPermissions(CommandSender player, List<Integer> actions) {
        if (player == null || actions == null) {
            return false;
        }
        if (actions.isEmpty()) {
            return hasDefaultLookupPermissions(player);
        }
        boolean inspectedContainer = actions.contains(LookupActions.INSPECT_CONTAINER);
        boolean blocks = !isTextOrSessionLookup(actions) && ((inspectedContainer && actions.size() == 1)
                || actions.contains(LookupActions.BLOCK_BREAK) || actions.contains(LookupActions.BLOCK_PLACE));
        if (blocks && !player.hasPermission("coreprotect.lookup.block")) {
            return false;
        }

        boolean container = actions.contains(LookupActions.CONTAINER);
        boolean item = actions.contains(LookupActions.ITEM);
        if ((inspectedContainer || (container && !item)) && !player.hasPermission("coreprotect.lookup.container")) {
            return false;
        }
        if (item && !player.hasPermission(container ? "coreprotect.lookup.inventory" : "coreprotect.lookup.item")) {
            return false;
        }

        for (Map.Entry<Integer, String> permission : LOOKUP_ACTION_PERMISSIONS.entrySet()) {
            if (actions.contains(permission.getKey()) && !player.hasPermission(permission.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasCoordinateFlag(String[] args) {
        return extractCoordinateSpec(args) != null;
    }

    private static String extractCoordinateSpec(String[] args) {
        if (args == null) {
            return null;
        }
        String lastSpec = null;
        for (int index = 1; index < args.length; index++) {
            String stripped = LocationParser.stripCoordinatePrefix(ParserUtils.normalize(args[index]));
            if (stripped != null) {
                if (stripped.isEmpty() && index + 1 < args.length) {
                    lastSpec = ParserUtils.normalize(args[++index]);
                }
                else {
                    lastSpec = stripped;
                }
            }
        }
        return lastSpec;
    }

    private static String extractTimeSpec(String[] args) {
        if (args == null) {
            return null;
        }
        List<String> merged = CommandArguments.mergeSeparatedValues(Arrays.asList(args));
        String lastTime = null;
        for (int index = 1; index < merged.size(); index++) {
            String raw = merged.get(index);
            if (raw == null) {
                continue;
            }
            String trimmed = raw.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.startsWith("t:")) {
                lastTime = trimmed.substring(2).trim().replaceAll("\\s+", "");
            }
            else if (lower.startsWith("time:")) {
                lastTime = trimmed.substring(5).trim().replaceAll("\\s+", "");
            }
        }
        return lastTime;
    }

    private static boolean isExactNearDefaultRadius(Location lo, Integer[] radius) {
        return lo != null && lo.getWorld() != null && radius != null && radius.length >= 7 && radius[0] == 5
                && Objects.equals(radius[1], Util.clampCoordinate((long) lo.getBlockX() - 5))
                && Objects.equals(radius[2], Util.clampCoordinate((long) lo.getBlockX() + 5))
                && Objects.equals(radius[3], Util.clampCoordinate((long) lo.getBlockY() - 5))
                && Objects.equals(radius[4], Util.clampCoordinate((long) lo.getBlockY() + 5))
                && Objects.equals(radius[5], Util.clampCoordinate((long) lo.getBlockZ() - 5))
                && Objects.equals(radius[6], Util.clampCoordinate((long) lo.getBlockZ() + 5));
    }

    public static boolean canResumeStandardLookup(Player player, StandardLookupRequest request) {
        return canResumeStandardLookup((CommandSender) player, request);
    }

    public static boolean canResumeStandardLookup(CommandSender player, StandardLookupRequest request) {
        if (player == null || request == null) {
            return false;
        }
        if (request.origin == StandardLookupRequest.Origin.NEAR) {
            if (!player.hasPermission("coreprotect.lookup.near")) {
                return false;
            }
            if (request.requiresLookupPermission) {
                return player.hasPermission("coreprotect.lookup") && hasResolvedActionPermissions(player, request.filters.actions, false);
            }
            return hasResolvedActionPermissions(player, request.filters.actions, request.filters.implicitNearBlocks);
        }
        String permission = request.origin == StandardLookupRequest.Origin.INSPECT ? "coreprotect.inspect" : "coreprotect.lookup";
        return player.hasPermission(permission) && hasResolvedActionPermissions(player, request.filters.actions, false);
    }

    private static boolean requireInspectPermission(CommandSender player, Consumer<String> errorSink) {
        if (player.hasPermission("coreprotect.inspect")) {
            return true;
        }
        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
        return false;
    }

    private static void sendNoPermission(CommandSender player) {
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
    }

    private static boolean handlePagination(CommandSender player, Command command, String label, boolean permission, String[] args) {
        List<String> subArgs = args.length > 1 ? Arrays.asList(args).subList(1, args.length) : Collections.emptyList();
        PageRequest page = PageRequest.fromArgs(subArgs);
        String commandKey = args[0] == null ? "" : args[0];
        String argument = args.length > 1 && args[1] != null ? args[1].trim() : "";
        boolean explicitPage = (args.length == 2 || isPaginationOnlyTokens(subArgs))
                && argument.regionMatches(true, 0, PAGE_PREFIX, 0, PAGE_PREFIX.length());
        if (!commandKey.equalsIgnoreCase("page") && !commandKey.equalsIgnoreCase("pg") && !explicitPage && !page.pageOnly
                && (args.length != 2 || !looksLikePage(argument))) {
            return false;
        }

        if (!permission && !player.hasPermission("coreprotect.inspect") && !player.hasPermission("coreprotect.lookup.near")) {
            Chat.sendMessage(player, new ChatMessage(Phrase.build(Phrase.NO_PERMISSION)).build());
            return true;
        }
        if (!page.pageOnly) {
            sendPageUsage(player, label);
        }
        else if (checkMaintenance(player) && checkLookupThrottle(player)) {
            resumeLookup(player, command, label, page, "near".equalsIgnoreCase(commandKey));
        }
        return true;
    }

    private static boolean isPaginationOnlyTokens(List<String> subArgs) {
        if (subArgs.isEmpty()) {
            return false;
        }
        List<String> merged = CommandArguments.mergeSeparatedValues(subArgs);
        if (merged.isEmpty()) {
            return false;
        }
        for (String raw : merged) {
            String lower = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (lower.isEmpty()) {
                continue;
            }
            if (!lower.startsWith(PAGE_PREFIX) && !lower.startsWith("rows:") && !lower.startsWith("row:") && !lower.startsWith("limit:")) {
                return false;
            }
        }
        return true;
    }

    private static boolean looksLikePage(String argument) {
        if (argument.isEmpty()) {
            return true;
        }
        int separator = argument.indexOf(':');
        if (separator >= 0 && Character.isDigit(argument.charAt(0))) {
            return true;
        }
        int end = separator >= 0 ? separator : argument.length();
        for (int i = 0; i < end; i++) {
            char c = argument.charAt(i);
            if (Character.isLetter(c) || c == '_') {
                return false;
            }
        }
        return true;
    }

    private static void resumeLookup(CommandSender player, Command command, String label, PageRequest page, boolean suppressInspect) {
        String name = ConfigHandler.sessionIdentity(player);
        LookupSessionStore.Session lookupSession = ConfigHandler.resolveLookupSession(name);
        InspectSessionStore.InspectSession inspectSession = suppressInspect ? null : ConfigHandler.resolveInspectSession(name);
        if (lookupSession == null && inspectSession == null) {
            if (page.page <= 0) {
                sendPageUsage(player, label);
            }
            else {
                sendNoSavedLookup(player);
            }
            return;
        }

        if (inspectSession != null && (lookupSession == null || shouldUseInspect(lookupSession, inspectSession, name))) {
            int type = inspectSession.type();
            if (type == 9) {
                resumeEntityInteractionLookup(player, command, page, name, inspectSession, -1L, null);
            }
            else if (type == 1 || type == 2 || type == 3 || type == 7 || type == 8) {
                resumeBlockLookup(player, command, page, inspectSession, name, -1L, null);
            }
            else {
                sendNoSavedLookup(player);
            }
            return;
        }

        LookupSession session = lookupSession.session();
        if (!canResumeStandardLookup(player, session.request)) {
            sendNoPermission(player);
            return;
        }
        int targetPage = page.page > 0 ? page.page : Math.max(1, session.request.page);
        int rows = pageRows(player, page, session.request.pageSize, null);
        if (rows == 0) {
            return;
        }
        if ((long) targetPage * rows > Integer.MAX_VALUE) {
            sendPageUsage(player, label);
            return;
        }
        StandardLookupRequest pagedRequest = session.request.forPage(targetPage, rows);
        rememberExplicitCoordinates(pagedRequest, session.request);
        if (page.rows > 0) {
            rememberExplicitRows(pagedRequest, rows);
        }
        startStandardLookup(player, command, pagedRequest, session, label, null);
    }

    public static boolean resumeStandardLookupFromUi(Player player, String label, LookupSessionStore.Session expectedStoreEntry, long expectedGeneration, int targetPage, int targetRows, LookupOutputMode overrideMode, UiFilterDraft sourceDraft, Consumer<String> errorSink) {
        if (player == null) {
            return false;
        }
        String safeLabel = resolveLabel(label, null);
        String name = ConfigHandler.sessionIdentity(player);
        LookupSessionStore.Session currentStore;
        synchronized (ConfigHandler.lookupThrottle) {
            if (expectedGeneration >= 0L && ConfigHandler.lookupSessionStore().generation() != expectedGeneration) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
            currentStore = ConfigHandler.resolveLookupSession(name);
            if (currentStore == null || (expectedStoreEntry != null && currentStore != expectedStoreEntry && currentStore.session() != expectedStoreEntry.session())) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
        }
        LookupSession session = currentStore.session();
        if (!canResumeStandardLookup(player, session.request)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return false;
        }
        if (session.request.filters.slimefunId != null && overrideMode != null && overrideMode != LookupOutputMode.DETAIL) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- Summary and count are unavailable for Slimefun ID searches.");
            return false;
        }
        if (!checkMaintenance(player, errorSink) || !checkLookupThrottle(player, errorSink)) {
            return false;
        }
        int effectivePage = Math.max(1, targetPage);
        int effectiveRows = limitRows(player, targetRows > 0 ? targetRows : session.request.pageSize);
        if (effectiveRows <= 0) {
            int fallback = defaultStandardLookupRows(session.request.outputMode, session.request.filters.actions);
            effectiveRows = session.request.outputMode == LookupOutputMode.SUMMARY
                    ? DEFAULT_SUMMARY_ROWS
                    : Config.lookupRows(player.getWorld(), fallback);
        }
        if ((long) effectivePage * effectiveRows > Integer.MAX_VALUE) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + safeLabel + " page <page>"));
            return false;
        }
        StandardLookupRequest nextRequest;
        LookupSession previousSession;
        if (overrideMode != null && overrideMode != session.request.outputMode) {
            StandardLookupRequest req = session.request;
            int fallback = defaultStandardLookupRows(overrideMode, req.filters.actions);
            int defaultForMode = overrideMode == LookupOutputMode.SUMMARY
                    ? DEFAULT_SUMMARY_ROWS
                    : configuredOrFallbackRows(player, req.scope.location(), null, req.scope.explicitWorldId, req.scope.pendingWorldName, fallback);
            int resolvedRows = Math.max(1, targetRows > 0 ? targetRows : defaultForMode);
            nextRequest = new StandardLookupRequest(req.filters, req.scope, effectivePage, limitRows(player, resolvedRows), overrideMode, req.rollbackState, req.origin, req.requiresLookupPermission);
            previousSession = null;
        }
        else {
            nextRequest = session.request.forPage(effectivePage, effectiveRows);
            previousSession = session;
        }
        rememberExplicitCoordinates(nextRequest, session.request);
        if (targetRows > 0 && targetRows != session.request.pageSize) {
            rememberExplicitRows(nextRequest, nextRequest.pageSize);
        }
        try (UiContext.Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
            startStandardLookup(player, commandForLabel(safeLabel), nextRequest, previousSession, safeLabel, sourceDraft);
        }
        return true;
    }

    public static boolean resumeInspectSessionFromUi(Player player, String label, int targetPage, int targetRows, long expectedInspectGeneration, Consumer<String> errorSink) {
        if (player == null) {
            return false;
        }
        if (!player.hasPermission("coreprotect.inspect")) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return false;
        }
        String safeLabel = resolveLabel(label, null);
        String name = ConfigHandler.sessionIdentity(player);
        InspectSessionStore.InspectSession inspectSession;
        synchronized (ConfigHandler.lookupThrottle) {
            if (expectedInspectGeneration >= 0L && ConfigHandler.inspectSessionStore().generation() != expectedInspectGeneration) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
            inspectSession = ConfigHandler.resolveInspectSession(name);
            if (inspectSession == null) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
        }
        if (!checkMaintenance(player, errorSink) || !checkLookupThrottle(player, errorSink)) {
            return false;
        }
        int effectivePage = targetPage > 0 ? targetPage : Math.max(1, inspectSession.page());
        List<String> pageTokens = targetRows > 0
                ? Arrays.asList("page:" + effectivePage, "rows:" + targetRows)
                : Collections.singletonList("page:" + effectivePage);
        PageRequest page = PageRequest.fromArgs(pageTokens);
        Command resolvedCommand = commandForLabel(safeLabel);
        try (UiContext.Scope ignored = UiContext.push(UiFlag.FORCE_UI)) {
            int type = inspectSession.type();
            if (type == 9) {
                return resumeEntityInteractionLookup(player, resolvedCommand, page, name, inspectSession, expectedInspectGeneration, errorSink);
            }
            if (type == 1 || type == 2 || type == 3 || type == 7 || type == 8) {
                return resumeBlockLookup(player, resolvedCommand, page, inspectSession, name, expectedInspectGeneration, errorSink);
            }
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }
    }

    private static boolean shouldUseInspect(LookupSessionStore.Session lookupSession, InspectSessionStore.InspectSession inspectSession, String name) {
        if (inspectSession.updatedAt() > lookupSession.updatedAt()) {
            return true;
        }
        if (inspectSession.updatedAt() < lookupSession.updatedAt()) {
            return false;
        }
        return !Integer.valueOf(LookupSession.STANDARD_LOOKUP).equals(ConfigHandler.lookupType.get(name));
    }

    private static boolean resumeEntityInteractionLookup(CommandSender player, Command command, PageRequest page, String name, InspectSessionStore.InspectSession inspectSession, long expectedInspectGeneration, Consumer<String> errorSink) {
        Integer entity = inspectSession.entitySpawnRowId() != null ? inspectSession.entitySpawnRowId() : ConfigHandler.lookupEntityInteraction.get(name);
        if (entity == null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }
        if (!requireInspectPermission(player, errorSink)) {
            return false;
        }

        String history = inspectSession.history() != null ? inspectSession.history() : ConfigHandler.lookupCommand.get(name);
        String[] data = history != null ? history.split("\\.", -1) : null;
        int defaultRows = 0;
        if (data != null && data.length == 6 && "9".equals(data[4])) {
            defaultRows = parsePositiveInt(data[5]);
        }
        if (defaultRows <= 0) {
            defaultRows = fallbackEntityInteractionRows(player, data);
        }

        int rows = pageRows(player, page, defaultRows, errorSink);
        if (rows <= 0) {
            return false;
        }
        int savedPage = inspectSession.page() > 0 ? inspectSession.page() : ConfigHandler.lookupPage.getOrDefault(name, 1);
        int targetPage = page.page > 0 ? page.page : Math.max(1, savedPage);
        long inspectGeneration = expectedInspectGeneration >= 0L ? expectedInspectGeneration : ConfigHandler.inspectSessionStore().generation();
        boolean fromStore = ConfigHandler.inspectSessionStore().get(name) == inspectSession;
        UiFlag capturedFlag = UiContext.current();

        LookupWorker lookup;
        synchronized (ConfigHandler.lookupThrottle) {
            if (inspectGeneration != ConfigHandler.inspectSessionStore().generation()) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
            if (fromStore) {
                if (ConfigHandler.inspectSessionStore().get(name) != inspectSession) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }
            }
            else if (!entity.equals(ConfigHandler.lookupEntityInteraction.get(name))
                    || !Objects.equals(history, ConfigHandler.lookupCommand.get(name))) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
            String updatedHistory;
            if (data != null && data.length == 6 && "9".equals(data[4])) {
                data[5] = Integer.toString(rows);
                updatedHistory = String.join(".", data);
            }
            else {
                updatedHistory = "0.0.0.0.9." + rows;
            }
            InspectSessionStore.InspectSession updatedInspect = inspectSession.withPageAndRows(targetPage, rows, updatedHistory, ConfigHandler.nextSessionTimestamp());
            if (fromStore) {
                if (!ConfigHandler.inspectSessionStore().replaceIfCurrent(inspectGeneration, name, inspectSession, updatedInspect)) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }
            }
            else if (!ConfigHandler.inspectSessionStore().putIfCurrent(inspectGeneration, name, updatedInspect)) {
                emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                return false;
            }
            ConfigHandler.lookupType.put(name, 9);
            ConfigHandler.lookupPage.put(name, targetPage);
            ConfigHandler.lookupCommand.put(name, updatedHistory);
            ConfigHandler.lookupEntityInteraction.put(name, entity);
            if (expectedInspectGeneration < 0L && capturedFlag == UiFlag.DEFAULT) {
                lookup = new EntityInteractionLookupThread(player, command, targetPage, rows);
            }
            else {
                lookup = new EntityInteractionLookupThread(player, command, targetPage, rows, inspectGeneration, capturedFlag);
            }
        }
        lookup.start();
        return true;
    }

    private static int fallbackEntityInteractionRows(CommandSender player, String[] data) {
        int rows = 0;
        if (data != null && data.length >= 4) {
            int wid = parsePositiveInt(data[3]);
            if (wid > 0) {
                String worldName = WorldUtils.getWorldName(wid);
                if (worldName != null && !worldName.isEmpty()) {
                    rows = lookupRowsForWorldName(worldName, DEFAULT_INSPECTOR_ROWS);
                }
            }
        }
        if (rows <= 0) {
            rows = Config.lookupRows(player instanceof Player ? ((Player) player).getWorld() : null, DEFAULT_INSPECTOR_ROWS);
        }
        return rows > 0 ? rows : DEFAULT_INSPECTOR_ROWS;
    }

    public static int configuredOrFallbackRows(CommandSender player, Location lo, String worldFilterName, int argWid, String pendingWorldName, int fallbackRows) {
        int rows;
        if (pendingWorldName == null && lo != null && lo.getWorld() != null && (worldFilterName == null || worldFilterName.isEmpty())) {
            rows = Config.lookupRows(lo.getWorld(), fallbackRows);
        }
        else if (worldFilterName != null && !worldFilterName.isEmpty()) {
            String resolvedWorldName = argWid > 0 ? WorldUtils.getWorldName(argWid) : null;
            if (resolvedWorldName == null || resolvedWorldName.isEmpty()) {
                resolvedWorldName = pendingWorldName != null ? pendingWorldName : worldFilterName;
            }
            rows = lookupRowsForWorldName(resolvedWorldName, fallbackRows);
        }
        else {
            rows = Config.lookupRows(player instanceof Player ? ((Player) player).getWorld() : null, fallbackRows);
        }
        return rows > 0 ? rows : fallbackRows;
    }

    private static int lookupRowsForWorldName(String worldName, int fallbackRows) {
        if (worldName == null || worldName.isEmpty()) {
            return Config.lookupRows((World) null, fallbackRows);
        }
        World targetWorld = Bukkit.getServer() != null ? Bukkit.getServer().getWorld(worldName) : null;
        if (targetWorld != null) {
            return Config.lookupRows(targetWorld, fallbackRows);
        }
        return Config.lookupRows(Config.getConfig(worldName), fallbackRows);
    }

    private static boolean resumeBlockLookup(CommandSender player, Command command, PageRequest page, InspectSessionStore.InspectSession inspectSession, String name, long expectedInspectGeneration, Consumer<String> errorSink) {
        int type = inspectSession.type();
        String history = inspectSession.history() != null ? inspectSession.history() : ConfigHandler.lookupCommand.get(name);
        if (history == null) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }
        if (!requireInspectPermission(player, errorSink)) {
            return false;
        }

        String[] data = history.split("\\.", -1);
        int rowIndex = type == 1 ? 7 : 5;
        if (data.length <= rowIndex) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }

        try {
            int x = Integer.parseInt(data[0]);
            int y = Integer.parseInt(data[1]);
            int z = Integer.parseInt(data[2]);
            String worldName = WorldUtils.getWorldName(Integer.parseInt(data[3]));
            int rows = pageRows(player, page, Integer.parseInt(data[rowIndex]), errorSink);
            if (rows == 0) {
                return false;
            }
            int savedPage = inspectSession.page() > 0 ? inspectSession.page() : ConfigHandler.lookupPage.getOrDefault(name, 1);
            int targetPage = page.page > 0 ? page.page : Math.max(1, savedPage);

            World world = Bukkit.getServer().getWorld(worldName);
            if (world == null) {
                emitError(player, errorSink, new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, worldName)).build());
                return false;
            }

            long inspectGeneration = expectedInspectGeneration >= 0L ? expectedInspectGeneration : ConfigHandler.inspectSessionStore().generation();
            UiFlag capturedFlag = UiContext.current();
            boolean useLegacyConstructor = expectedInspectGeneration < 0L && capturedFlag == UiFlag.DEFAULT;
            Supplier<LookupWorker> worker;
            if (type == 1) {
                Location location = containerHistoryLocation(world, x, y, z, data);
                worker = useLegacyConstructor
                        ? () -> new ChestTransactionLookupThread(player, command, location, targetPage, rows)
                        : () -> new ChestTransactionLookupThread(player, command, location, targetPage, rows, inspectGeneration, capturedFlag);
            }
            else {
                Integer entitySpawnRowId = type == 2 && data.length > 6 ? Integer.valueOf(data[6]) : null;
                Block block = world.getBlockAt(x, y, z);
                BlockState blockState = block.getState();
                worker = useLegacyConstructor
                        ? () -> new BlockLookupThread(player, command, block, blockState, targetPage, rows, type, entitySpawnRowId)
                        : () -> new BlockLookupThread(player, command, block, blockState, targetPage, rows, type, entitySpawnRowId, inspectGeneration, capturedFlag);
            }

            boolean fromStore = ConfigHandler.inspectSessionStore().get(name) == inspectSession;
            LookupWorker lookup;
            synchronized (ConfigHandler.lookupThrottle) {
                if (inspectGeneration != ConfigHandler.inspectSessionStore().generation()) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }
                if (fromStore) {
                    if (ConfigHandler.inspectSessionStore().get(name) != inspectSession) {
                        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                        return false;
                    }
                }
                else if (!history.equals(ConfigHandler.lookupCommand.get(name))) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }
                data[rowIndex] = Integer.toString(rows);
                String updatedHistory = String.join(".", data);
                InspectSessionStore.InspectSession updatedInspect = inspectSession.withPageAndRows(targetPage, rows, updatedHistory, ConfigHandler.nextSessionTimestamp());
                if (fromStore) {
                    if (!ConfigHandler.inspectSessionStore().replaceIfCurrent(inspectGeneration, name, inspectSession, updatedInspect)) {
                        emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                        return false;
                    }
                }
                else if (!ConfigHandler.inspectSessionStore().putIfCurrent(inspectGeneration, name, updatedInspect)) {
                    emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
                    return false;
                }
                ConfigHandler.lookupType.put(name, type);
                ConfigHandler.lookupPage.put(name, targetPage);
                ConfigHandler.lookupCommand.put(name, updatedHistory);
                if (type == 1 && inspectSession.entitySpawnRowId() != null) {
                    ConfigHandler.lookupEntityContainer.put(name, inspectSession.entitySpawnRowId());
                }
                lookup = worker.get();
            }
            lookup.start();
            return true;
        }
        catch (NumberFormatException e) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return false;
        }
    }

    private static boolean checkMaintenance(CommandSender player) {
        return checkMaintenance(player, null);
    }

    public static boolean checkMaintenance(CommandSender player, Consumer<String> errorSink) {
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return false;
        }
        if (ConfigHandler.purgeRunning) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
            return false;
        }
        if (errorSink == null) {
            if (!CoreProtectRuntime.checkCommandReadiness(player, false)) {
                return false;
            }
        }
        else if (!CoreProtectRuntime.checkCommandReadiness(player, false, errorSink)) {
            return false;
        }
        return true;
    }

    private static boolean checkLookupThrottle(CommandSender player) {
        return checkLookupThrottle(player, null);
    }

    public static boolean checkLookupThrottle(CommandSender player, Consumer<String> errorSink) {
        if (CommandThrottle.isThrottled(player, CommandThrottle.LOOKUP_COMMAND_MILLIS)) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
            return false;
        }
        return true;
    }

    private static void sendPageUsage(CommandSender player, String label) {
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, Color.WHITE, "/" + label + " page <page>"));
    }

    public static Command commandForLabel(String label) {
        String safeLabel = resolveLabel(label, null);
        return new Command(safeLabel) {
            @Override
            public boolean execute(CommandSender sender, String commandLabel, String[] commandArgs) {
                return false;
            }
        };
    }

    private static String resolveLabel(String label, Command command) {
        if (label != null && !label.trim().isEmpty()) {
            return label.trim();
        }
        if (command != null && command.getName() != null && !command.getName().trim().isEmpty()) {
            return command.getName().trim();
        }
        return "co";
    }

    private static void sendNoSavedLookup(CommandSender player) {
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
    }

    public static boolean hasContainerHistory(String name) {
        LookupSessionStore.Session lookupSession = ConfigHandler.resolveLookupSession(name);
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
        boolean lookupHasContainer = lookupSession != null && lookupSession.targetsContainer();
        boolean inspectHasContainer = inspectSession != null && inspectSession.type() == 1;
        return lookupHasContainer || inspectHasContainer;
    }

    static StandardLookupRequest.Scope containerScope(String name) {
        LookupSessionStore.Session lookupSession = ConfigHandler.resolveLookupSession(name);
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
        boolean lookupHasContainer = lookupSession != null && lookupSession.targetsContainer();
        boolean inspectHasContainer = inspectSession != null && inspectSession.type() == 1;
        if (!lookupHasContainer && !inspectHasContainer) {
            return null;
        }
        if (lookupHasContainer && (!inspectHasContainer || lookupSession.updatedAt() > inspectSession.updatedAt())) {
            return lookupSession.request().scope;
        }
        String input = inspectSession.history() != null ? inspectSession.history() : ConfigHandler.lookupCommand.get(name);
        if (input == null) {
            return null;
        }
        String[] coordinates = input.split("\\.");
        if (coordinates.length < 4) {
            return null;
        }
        int x = Integer.parseInt(coordinates[0]);
        int y = Integer.parseInt(coordinates[1]);
        int z = Integer.parseInt(coordinates[2]);
        Location location = containerHistoryLocation(null, x, y, z, coordinates);
        return new StandardLookupRequest.Scope(location, x, y, z, Integer.parseInt(coordinates[3]), 0, null, 0, 0, null);
    }

    public static Integer resolveContainerEntityId(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        LookupSessionStore.Session lookupSession = ConfigHandler.resolveLookupSession(name);
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(name);
        boolean lookupHasContainer = lookupSession != null && lookupSession.targetsContainer();
        boolean inspectHasContainer = inspectSession != null && inspectSession.type() == 1;
        if (lookupHasContainer && (!inspectHasContainer || lookupSession.updatedAt() > inspectSession.updatedAt())) {
            return lookupSession.entityContainerId();
        }
        if (inspectHasContainer) {
            return inspectSession.entitySpawnRowId();
        }
        return ConfigHandler.lookupEntityContainer.get(name);
    }

    private static Location containerHistoryLocation(World world, int x, int y, int z, String[] coordinates) {
        if (coordinates.length < 7) {
            return new Location(world, x, y, z);
        }
        double centerX = (x + (long) Integer.parseInt(coordinates[4])) / 2.0;
        double centerY = (y + (long) Integer.parseInt(coordinates[5])) / 2.0;
        double centerZ = (z + (long) Integer.parseInt(coordinates[6])) / 2.0;
        return new Location(world, centerX, centerY, centerZ);
    }

    private static void startStandardLookup(CommandSender player, Command command, StandardLookupRequest request, LookupSession session) {
        startStandardLookup(player, command, request, session, resolveLabel(null, command), null);
    }

    public static void startStandardLookup(CommandSender player, Command command, StandardLookupRequest request, LookupSession session, String label, UiFilterDraft sourceDraft) {
        UiFlag capturedFlag = UiContext.current();
        UiDeliveryMode deliveryMode = UiDeliveryMode.resolve(player, capturedFlag, false);
        if (deliveryMode == UiDeliveryMode.CHAT) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Color.ITALIC + Phrase.build(Phrase.LOOKUP_SEARCHING));
        }
        StandardLookupThread lookup = (deliveryMode == UiDeliveryMode.CHAT && capturedFlag == UiFlag.DEFAULT && sourceDraft == null)
                ? new StandardLookupThread(player, command, request, session)
                : new StandardLookupThread(player, command, request, session, capturedFlag, resolveLabel(label, command), sourceDraft);
        try {
            new Thread(lookup).start();
        }
        catch (RuntimeException | Error e) {
            lookup.cancel();
            throw e;
        }
    }

    private static boolean isAsciiDigits(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    static int parsePositiveInt(String input) {
        if (!isAsciiDigits(input)) {
            return 0;
        }
        try {
            return Integer.parseInt(input);
        }
        catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int limitRows(CommandSender player, int rows) {
        return Math.min(rows, player instanceof ConsoleCommandSender ? 1000 : 100);
    }

    private static int pageRows(CommandSender player, PageRequest page, int defaultRows, Consumer<String> errorSink) {
        int rows = limitRows(player, page.rows > 0 ? page.rows : defaultRows);
        if (rows <= 0) {
            emitError(player, errorSink, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_PREVIOUS_MISSING));
            return 0;
        }
        return rows;
    }
}
