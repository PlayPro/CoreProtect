package net.coreprotect.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.command.parser.MaterialParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.parser.WorldParser;
import net.coreprotect.command.ui.PurgeUi;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.Database;
import net.coreprotect.database.DuckDBSpatialIndex;
import net.coreprotect.database.PurgeFilter;
import net.coreprotect.database.PurgePolicy;
import net.coreprotect.database.RelationalDatabaseLock;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.rollback.SavedOrigin;
import net.coreprotect.patch.Patch;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntityUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.VersionUtils;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.ErrorReporter;

public class PurgeCommand {

    private static final long CONNECTION_DRAIN_TIMEOUT_MILLIS = 60000L;
    private static volatile Thread activePurgeThread;
    private static volatile Statement activePurgeStatement;
    private static volatile boolean shutdownCancellationRequested;

    public static void resetShutdownCancellation() {
        shutdownCancellationRequested = false;
    }

    public static void cancelForShutdown() {
        shutdownCancellationRequested = true;
        Database.cancelClickHousePurge();
        Statement statement = activePurgeStatement;
        if (statement != null) {
            try {
                statement.cancel();
            }
            catch (Exception ignored) {
            }
        }

        Thread thread = activePurgeThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    public static boolean isPurgeWorkerRunning() {
        Thread thread = activePurgeThread;
        return thread != null && thread.isAlive();
    }

    private static void requirePurgeNotCancelled() throws InterruptedException {
        if (shutdownCancellationRequested || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Purge interrupted during shutdown");
        }
    }

    private static PreparedStatement preparePurgeStatement(Connection connection, String query) throws SQLException, InterruptedException {
        requirePurgeNotCancelled();
        return registerPurgeStatement(connection.prepareStatement(query));
    }

    private static Statement createPurgeStatement(Connection connection) throws SQLException, InterruptedException {
        requirePurgeNotCancelled();
        return registerPurgeStatement(connection.createStatement());
    }

    private static <T extends Statement> T registerPurgeStatement(T statement) throws InterruptedException {
        activePurgeStatement = statement;
        try {
            requirePurgeNotCancelled();
            return statement;
        }
        catch (InterruptedException interrupted) {
            try {
                statement.close();
            }
            catch (SQLException closeFailure) {
                interrupted.addSuppressed(closeFailure);
            }
            finally {
                activePurgeStatement = null;
            }
            throw interrupted;
        }
    }

    private static void executePurgeStatement(Connection connection, String query) throws SQLException, InterruptedException {
        try (PreparedStatement statement = preparePurgeStatement(connection, query)) {
            statement.execute();
        }
    }

    private static long executePurgeUpdate(Connection connection, String query) throws SQLException, InterruptedException {
        try (PreparedStatement statement = preparePurgeStatement(connection, query)) {
            return statement.executeUpdate();
        }
        finally {
            activePurgeStatement = null;
        }
    }

    static long countPurgeRows(Connection connection, String table) throws SQLException, InterruptedException {
        try (PreparedStatement statement = preparePurgeStatement(connection, "SELECT COUNT(*) AS count FROM " + table);
                ResultSet results = statement.executeQuery()) {
            return results.next() ? results.getLong("count") : 0;
        }
    }

    private static void reportPurgeFailure(Exception exception) throws Exception {
        if (shutdownCancellationRequested || Thread.currentThread().isInterrupted()) {
            throw exception;
        }
        ErrorReporter.report(exception);
    }

    static String findUnsupportedPurgeArgument(String[] args) {
        if (args == null || args.length <= 1) {
            return null;
        }
        boolean listContinuation = false;
        String emptyList = null; // an include or exclude argument that has no value yet
        boolean hasRadius = false;
        boolean hasWorld = false;
        String coordinateArgument = null;
        String timeRangeArgument = null;
        for (int i = 1; i < args.length; i++) {
            String token = args[i] == null ? "" : args[i].trim();
            if (token.length() == 0) {
                continue;
            }
            String argument = token.toLowerCase(Locale.ROOT);

            if (argument.equals("#optimize")) {
                continue;
            }

            String materialArgument = ParserUtils.normalize(token);
            String listValues = MaterialParser.stripIncludePrefix(materialArgument);
            if (listValues == null) {
                listValues = MaterialParser.stripExcludePrefix(materialArgument);
            }

            if (listValues != null) {
                if (emptyList != null) {
                    return emptyList;
                }
                listContinuation = listValues.isBlank() || listValues.endsWith(",");
                emptyList = hasListValue(listValues) ? null : token;
                continue;
            }

            if (listContinuation && isListValue(materialArgument)) {
                if (materialArgument.isBlank()) {
                    return emptyList == null ? token : emptyList;
                }
                listContinuation = materialArgument.endsWith(",");
                if (hasListValue(materialArgument)) {
                    emptyList = null;
                }
                continue;
            }
            // The radius, world and action parsers read a key such as r: or a: even inside a list
            listContinuation = false;
            if (hasEscapedCharacters(token)) {
                return token;
            }

            int valueStart = argument.indexOf(':') + 1;
            if (valueStart == 0) {
                return token;
            }

            String prefix = argument.substring(0, valueStart);
            String value = argument.substring(valueStart);
            if (value.isEmpty() && i + 1 < args.length) {
                String nextArg = args[++i];
                value = (nextArg == null ? "" : nextArg.trim()).toLowerCase(Locale.ROOT);
                if (hasEscapedCharacters(value) || !value.startsWith("#") && value.indexOf(':') >= 0) {
                    return token;
                }
            }
            if (value.isEmpty()) {
                return token;
            }

            switch (prefix) {
                case "a:":
                case "action:":
                    if (!CommandParser.parseAction(new String[] { "purge", prefix + value }).equals(Collections.singletonList(LookupActions.ENTITY_KILL))) {
                        return token;
                    }
                    break;
                case "t:":
                case "time:":
                    if (!TimeParser.isValidDuration(value)) {
                        return token;
                    }
                    if (value.indexOf('-') >= 0) {
                        timeRangeArgument = token;
                    }
                    break;
                case "r:":
                case "radius:":
                    boolean global = WorldParser.isGlobalKeyword(value);
                    boolean world = global || value.startsWith("#");
                    boolean numeric = global || !world;
                    if (value.equals("#") || world && hasWorld || numeric && hasRadius) {
                        return token;
                    }
                    hasWorld |= world;
                    hasRadius |= numeric;
                    break;
                default:
                    if (LocationParser.stripCoordinatePrefix(prefix) == null || !LocationParser.isValidBlockCoordinates(value)) {
                        return token;
                    }
                    coordinateArgument = token;
                    break;
            }
        }

        if (coordinateArgument != null && (!hasRadius || LocationParser.parseRadius(args, null, new Location(null, 0, 0, 0)) == null)) {
            return coordinateArgument;
        }
        if (timeRangeArgument != null) {
            long[] time = TimeParser.parsePurgeTime(args);
            if (time[0] == time[1] || time[1] >= System.currentTimeMillis() / 1000L) {
                return timeRangeArgument;
            }
        }

        // An empty list would silently purge without that include or exclude restriction
        return emptyList;
    }

    private static boolean hasListValue(String values) {
        return !values.replace(",", "").isBlank();
    }

    private static boolean hasEscapedCharacters(String value) {
        return value.indexOf('\\') >= 0 || value.indexOf('\'') >= 0;
    }

    private static boolean isListValue(String argument) {
        int separator = argument.indexOf(':');
        return separator < 0 || argument.substring(0, separator).equals("minecraft");
    }

    protected static void runCommand(final CommandSender player, boolean permission, String[] args) {
        runCommand(player, "co", permission, args);
    }

    protected static void runCommand(final CommandSender player, String label, boolean permission, String[] args) {
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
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
            if (!permission) {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
                return;
            }
            if (args.length <= 1 && player instanceof Player && UiDeliveryMode.resolve(player, activeFlag, false) == UiDeliveryMode.DIALOG) {
                if (PurgeUi.open((Player) player, safeLabel, null)) {
                    return;
                }
            }

            PreparedPurge prepared = validateAndPrepare(player, safeLabel, permission, args, null);
            if (prepared == null) {
                return;
            }

            if (player instanceof Player && UiDeliveryMode.resolve(player, activeFlag, false) == UiDeliveryMode.DIALOG) {
                if (!PurgeUi.openConfirmation((Player) player, safeLabel, prepared, null)) {
                    if (((Player) player).isOnline()) {
                        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_FAILED));
                    }
                }
                return;
            }

            executePreparedPurge(player, prepared, activeFlag);
        }
    }

    public static PreparedPurge validateAndPrepare(CommandSender player, String label, boolean permission, String[] args, java.util.function.Consumer<String> errorSink) {
        return validateAndPrepare(player, label, permission, args, errorSink, null);
    }

    private static PreparedPurge validateAndPrepare(CommandSender player, String label, boolean permission, String[] args, java.util.function.Consumer<String> errorSink, PreparedPurge reviewed) {
        boolean useDefaultChat = errorSink == null;
        java.util.function.Consumer<String> sink = useDefaultChat ? (msg -> Chat.sendMessage(player, msg)) : errorSink;
        String safeLabel = (label == null || label.trim().isEmpty()) ? "co" : label.trim();
        if (args == null) {
            args = new String[0];
        }
        if (ConfigHandler.converterRunning || ConfigHandler.migrationRunning) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return null;
        }
        if (ConfigHandler.purgeRunning || isPurgeWorkerRunning()) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_IN_PROGRESS));
            return null;
        }
        if (!permission) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            return null;
        }
        boolean ready = useDefaultChat
                ? CoreProtectRuntime.checkCommandReadiness(player, false)
                : CoreProtectRuntime.checkCommandReadiness(player, false, sink);
        if (!ready) {
            return null;
        }
        if (args.length <= 1) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " purge t:<time>"));
            return null;
        }
        String unsupportedArgument = findUnsupportedPurgeArgument(args);
        if (unsupportedArgument != null) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, unsupportedArgument));
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " help purge"));
            return null;
        }

        Location location = reviewed == null ? CommandParser.parseLocation(player, args) : reviewed.location;
        final Integer[] argRadius = LocationParser.parseRadius(args, player, location != null ? location : new Location(null, 0, 0, 0));
        final List<Integer> argAction = CommandParser.parseAction(args);
        final List<Object> argBlocks = useDefaultChat
                ? CommandParser.parseRestricted(player, args, argAction)
                : CommandParser.parseRestricted(player, args, argAction, sink);
        final Map<Object, Boolean> argExclude = useDefaultChat
                ? CommandParser.parseExcluded(player, args, argAction)
                : CommandParser.parseExcluded(player, args, argAction, sink);
        final List<String> argExcludeUsers = CommandParser.parseExcludedUsers(player, args);
        final long[] argTime = TimeParser.parsePurgeTime(args);
        final int argWid = CommandParser.parseWorld(args, false, false);
        final List<Integer> supportedActions = List.of(LookupActions.ENTITY_KILL);
        long startTime = argTime[0];
        long endTime = argTime[1];

        if (argBlocks == null || argExclude == null || argExcludeUsers == null) {
            return null;
        }
        for (String raw : args) {
            String argument = ParserUtils.normalize(raw);
            if ((argBlocks.isEmpty() && MaterialParser.stripIncludePrefix(argument) != null)
                    || (argExclude.isEmpty() && argExcludeUsers.isEmpty() && MaterialParser.stripExcludePrefix(argument) != null)) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, raw));
                return null;
            }
        }
        if (startTime == 0L && endTime == 0L) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " purge t:<time>"));
            return null;
        }
        if (CommandParser.parseWorldEdit(args)) {
            sink.accept(new ChatMessage(Phrase.build(Phrase.INVALID_WORLD)).build());
            return null;
        }
        if (argRadius != null && argRadius[0] == -1) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_RADIUS));
            return null;
        }
        int maxRadius = Config.getGlobal().MAX_RADIUS;
        if (argRadius != null && maxRadius > 0 && argRadius[0] > maxRadius) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MAXIMUM_PURGE_RADIUS, Integer.toString(maxRadius)));
            return null;
        }
        if (argRadius != null && (location == null || location.getWorld() == null)) {
            sink.accept(new ChatMessage(Phrase.build(Phrase.INVALID_WORLD)).build());
            return null;
        }
        if (argWid == -1) {
            String worldName = CommandParser.parseWorldName(args, false);
            sink.accept(new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, worldName)).build());
            return null;
        }
        if (player instanceof Player && endTime < 2592000) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_MINIMUM_TIME, "30", Selector.FIRST)); // 30 days
            return null;
        }
        else if (endTime < 86400) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_MINIMUM_TIME, "24", Selector.SECOND)); // 24 hours
            return null;
        }
        for (int action : argAction) {
            if (!supportedActions.contains(action)) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
                return null;
            }
        }

        StringBuilder restrict = new StringBuilder();
        List<Integer> includeBlockIds = new ArrayList<>();
        List<Integer> includeEntityIds = new ArrayList<>();
        boolean hasBlock = false;
        boolean entity = false;
        int restrictCount = 0;

        if (argBlocks.size() > 0) {
            for (Object restrictTarget : argBlocks) {
                String targetName = "";

                if (restrictTarget instanceof Material) {
                    targetName = ((Material) restrictTarget).name();
                    int blockId = MaterialUtils.getBlockId(targetName, false);
                    if (blockId >= 0) {
                        includeBlockIds.add(blockId);
                    }

                    /* Include legacy IDs */
                    int legacyId = BukkitAdapter.ADAPTER.getLegacyBlockId((Material) restrictTarget);
                    if (legacyId > 0) {
                        includeBlockIds.add(legacyId);
                    }

                    targetName = ((Material) restrictTarget).name().toLowerCase(Locale.ROOT);
                    hasBlock = true;
                }
                else if (restrictTarget instanceof EntityType) {
                    EntityType type = (EntityType) restrictTarget;
                    targetName = type.name().toLowerCase(Locale.ROOT);
                    includeEntityIds.addAll(EntityUtils.getEntityIds(type));
                    entity = true;
                }
                else if (restrictTarget instanceof String) {
                    int blockId = MaterialUtils.getBlockId((String) restrictTarget, false);
                    if (blockId >= 0) {
                        includeBlockIds.add(blockId);
                    }

                    targetName = ((String) restrictTarget).toLowerCase(Locale.ROOT);
                    hasBlock = true;
                }

                if (restrictCount == 0) {
                    restrict.append(targetName);
                }
                else {
                    restrict.append(", ").append(targetName);
                }

                restrictCount++;
            }
            if (includeBlockIds.isEmpty() && includeEntityIds.isEmpty()) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "i:" + restrict));
                return null;
            }
        }

        List<Integer> excludeEntityIds = new ArrayList<>();
        StringBuilder exclude = new StringBuilder();
        for (Object excludeTarget : argExclude.keySet()) {
            if (!(excludeTarget instanceof EntityType)) {
                // Purge exclusions only support entity types (kills to keep).
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + excludeTarget.toString().toLowerCase(Locale.ROOT)));
                return null;
            }
            EntityType type = (EntityType) excludeTarget;
            String targetName = type.name().toLowerCase(Locale.ROOT);
            List<Integer> ids = EntityUtils.getEntityIds(type);
            if (ids.isEmpty() && ConfigHandler.databaseType.isMySQL() && !Config.getGlobal().DATABASE_LOCK) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + targetName));
                return null;
            }
            excludeEntityIds.addAll(ids);
            exclude.append(exclude.length() == 0 ? "" : ", ").append(targetName);
        }
        if (!argExclude.isEmpty() && excludeEntityIds.isEmpty()) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + exclude));
            return null;
        }
        if (!argExcludeUsers.isEmpty()) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, "e:" + argExcludeUsers.get(0)));
            return null;
        }

        boolean killsOnly = argAction.contains(LookupActions.ENTITY_KILL);
        boolean entityFilter = entity || killsOnly || !excludeEntityIds.isEmpty();
        boolean excludeWithoutKills = !excludeEntityIds.isEmpty() && hasBlock && !entity; // a block restriction keeps every kill
        if ((killsOnly && hasBlock) || excludeWithoutKills || ((entityFilter || argRadius != null) && ConfigHandler.databaseType.isClickHouse())
                || (hasBlock && !PurgePolicy.supportsBlockRestriction("block"))) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.ACTION_NOT_SUPPORTED));
            return null;
        }
        if (argRadius != null && !hasBlock && !entity && !killsOnly) {
            // A radius only limits co_block rows, so the purge must be restricted to them
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.MISSING_PARAMETERS, "/" + safeLabel + " purge t:<time> r:<radius> i:<include>"));
            return null;
        }

        boolean optimizeCheck = false;
        for (String arg : args) {
            if (arg != null && arg.trim().equalsIgnoreCase("#optimize")) {
                optimizeCheck = true;
                break;
            }
        }

        final int purgeWorldId = argWid > 0 || argRadius == null ? argWid : WorldUtils.getWorldId(location.getWorld().getName());
        if (argRadius != null && purgeWorldId <= 0) {
            sink.accept(new ChatMessage(Phrase.build(Phrase.INVALID_WORLD)).build());
            return null;
        }
        if (Consumer.isDatabaseReloadRunning()) {
            sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
            return null;
        }
        String restrictSelector = Selector.FIRST; // block
        if (hasBlock && entity) {
            restrictSelector = Selector.THIRD; // target
        }
        else if (entity) {
            restrictSelector = Selector.SECOND; // entity
        }

        String worldName = argWid > 0 ? CommandParser.parseWorldName(args, false)
                : argRadius != null ? location.getWorld().getName() : "#global";

        if (reviewed != null) {
            if (reviewed.purgeWorldId != purgeWorldId || !java.util.Arrays.equals(reviewed.radius, argRadius)
                    || !reviewed.includeBlockIds.equals(includeBlockIds) || !reviewed.includeEntityIds.equals(includeEntityIds)
                    || !reviewed.excludeEntityIds.equals(excludeEntityIds) || reviewed.killsOnly != killsOnly
                    || !reviewed.origin.isCurrent(player, ConfigHandler.savedRollbackStore())) {
                sink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PURGE_FAILED));
                return null;
            }
            return reviewed;
        }

        long now = System.currentTimeMillis() / 1000L;
        return new PreparedPurge(
                args.clone(),
                SavedOrigin.capture(player, ConfigHandler.savedRollbackStore().generation()),
                location,
                startTime > 0 ? now - startTime : 0,
                now - endTime,
                purgeWorldId,
                argRadius,
                List.copyOf(includeBlockIds),
                List.copyOf(includeEntityIds),
                List.copyOf(excludeEntityIds),
                killsOnly,
                optimizeCheck,
                worldName,
                restrictCount,
                restrict.toString(),
                restrictSelector,
                exclude.toString());
    }

    public static void executePreparedPurge(CommandSender player, PreparedPurge prepared, UiFlag flag) {
        if (prepared == null) {
            return;
        }
        PurgeFilter filter = new PurgeFilter(
                prepared.startTime,
                prepared.endTime,
                prepared.purgeWorldId,
                prepared.radius,
                prepared.includeBlockIds,
                prepared.includeEntityIds,
                prepared.excludeEntityIds,
                prepared.killsOnly);
        Runnable announce = () -> announcePurge(player, prepared.worldName, prepared.radius, prepared.restrictCount,
                prepared.restrictTargets, prepared.restrictKind, prepared.excludeEntityIds, prepared.excludeTargets);
        UiFlag capturedFlag = flag != null ? flag : UiContext.current();
        boolean deliverUiCompletion = player instanceof Player && UiDeliveryMode.resolve(player, capturedFlag, false) == UiDeliveryMode.DIALOG;
        Util.SenderConnection senderConnection = deliverUiCompletion ? Util.captureSenderConnection((Player) player) : null;
        long requestSeq = deliverUiCompletion ? UiTokenStore.nextRequestSeq((Player) player) : 0;
        new Thread(() -> {
            try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                PurgeOutcome outcome = runPurgeWithOutcome(player, filter, prepared.optimize, announce);
                if (deliverUiCompletion && outcome != null && senderConnection != null) {
                    CoreProtect plugin = CoreProtect.getInstance();
                    if (plugin != null && plugin.isEnabled()) {
                        Player targetPlayer = (Player) player;
                        Scheduler.executeEntityTask(plugin, targetPlayer, () -> {
                            if (!senderConnection.isConnected() || !UiTokenStore.isLatestRequest(targetPlayer, requestSeq)) {
                                return;
                            }
                            try (UiContext.Scope uiScope = UiContext.push(capturedFlag)) {
                                PurgeUi.showStatusCard(targetPlayer, "co", Phrase.build(Phrase.UI_TITLE_PURGE_COMPLETE), outcome.success, outcome.lines);
                            }
                        }, null);
                    }
                }
            }
        }).start();
    }

    public static final class PreparedPurge {
        private final String[] args;
        private final SavedOrigin origin;
        private final Location location;
        private final long startTime;
        private final long endTime;
        private final int purgeWorldId;
        private final Integer[] radius;
        private final List<Integer> includeBlockIds;
        private final List<Integer> includeEntityIds;
        private final List<Integer> excludeEntityIds;
        private final boolean killsOnly;
        private final boolean optimize;
        private final String worldName;
        private final int restrictCount;
        private final String restrictTargets;
        private final String restrictKind;
        private final String excludeTargets;

        private PreparedPurge(String[] args, SavedOrigin origin, Location location, long startTime, long endTime, int purgeWorldId, Integer[] radius,
                List<Integer> includeBlockIds, List<Integer> includeEntityIds, List<Integer> excludeEntityIds,
                boolean killsOnly, boolean optimize, String worldName, int restrictCount, String restrictTargets,
                String restrictKind, String excludeTargets) {
            this.args = args;
            this.origin = origin;
            this.location = location == null ? null : location.clone();
            this.startTime = startTime;
            this.endTime = endTime;
            this.purgeWorldId = purgeWorldId;
            this.radius = radius == null ? null : radius.clone();
            this.includeBlockIds = includeBlockIds;
            this.includeEntityIds = includeEntityIds;
            this.excludeEntityIds = excludeEntityIds;
            this.killsOnly = killsOnly;
            this.optimize = optimize;
            this.worldName = worldName == null ? "#global" : worldName;
            this.restrictCount = restrictCount;
            this.restrictTargets = restrictTargets == null ? "" : restrictTargets;
            this.restrictKind = restrictKind;
            this.excludeTargets = excludeTargets == null ? "" : excludeTargets;
        }

        public String[] args() {
            return args.clone();
        }

        public boolean revalidate(Player player, String label, java.util.function.Consumer<String> errors) {
            return validateAndPrepare(player, label, player.hasPermission("coreprotect.purge"), args, errors, this) != null;
        }

        public long startTime() {
            return startTime;
        }

        public long endTime() {
            return endTime;
        }

        public Integer[] radius() {
            return radius == null ? null : radius.clone();
        }

        public boolean killsOnly() {
            return killsOnly;
        }

        public boolean optimize() {
            return optimize;
        }

        public String worldName() {
            return worldName;
        }

        public int restrictCount() {
            return restrictCount;
        }

        public String restrictTargets() {
            return restrictTargets;
        }

        public String excludeTargets() {
            return excludeTargets;
        }
    }

    private static final class PurgeOutcome {
        final boolean success;
        final List<String> lines;

        PurgeOutcome(boolean success, List<String> lines) {
            this.success = success;
            this.lines = lines;
        }
    }

    static void runPurge(CommandSender player, PurgeFilter filter, boolean optimize, Runnable announce) {
        runPurgeWithOutcome(player, filter, optimize, announce);
    }

    private static PurgeOutcome runPurgeWithOutcome(CommandSender player, PurgeFilter filter, boolean optimize, Runnable announce) {
        boolean purgeClaimed = false;
        boolean consumerPaused = false;
        boolean duckTransaction = false;
        boolean duckPurgeStarted = false;
        AtomicBoolean duckCommitAttempted = new AtomicBoolean();
        boolean duckRollbackSucceeded = false;
        boolean maintenanceLocked = false;
        boolean resumePersistence = true;
        boolean handoffStarted = false;
        boolean mysqlPurgeStarted = false;
        boolean mysqlDeletesCompleted = false;
        long removed = 0;
        Connection connection = null;
        Statement transactionStatement = null;
        Path sqliteTemporary = null;
        try {
            requirePurgeNotCancelled();
            if (Consumer.isPersistenceHalted()) {
                String msg = Phrase.build(Phrase.DATABASE_BUSY);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeOutcome(false, List.of(msg));
            }
            for (int i = 0; i <= 5; i++) {
                requirePurgeNotCancelled();
                connection = Database.getConnection(false, 500);
                if (connection != null) {
                    break;
                }
                Thread.sleep(1000);
            }

            if (connection == null) {
                String msg = Phrase.build(Phrase.DATABASE_BUSY);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeOutcome(false, List.of(msg));
            }

            requirePurgeNotCancelled();
            Consumer.OperationStartResult startResult = Consumer.claimPurge();
            if (startResult != Consumer.OperationStartResult.STARTED) {
                Phrase phrase = startResult == Consumer.OperationStartResult.PURGE_RUNNING ? Phrase.PURGE_IN_PROGRESS
                        : startResult == Consumer.OperationStartResult.RELOAD_RUNNING ? Phrase.DATABASE_BUSY
                                : startResult == Consumer.OperationStartResult.PERSISTENCE_HALTED ? Phrase.DATABASE_PERSISTENCE_HALTED : Phrase.ROLLBACK_IN_PROGRESS;
                String msg = Phrase.build(phrase);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeOutcome(false, List.of(msg));
            }
            purgeClaimed = true;
            activePurgeThread = Thread.currentThread();
            requirePurgeNotCancelled();

            announce.run();

            while (!Consumer.isPauseAcknowledged() && !Consumer.isPersistenceHalted()) {
                Thread.sleep(1);
            }
            if (Consumer.isPersistenceHalted()) {
                String msg = Phrase.build(Phrase.DATABASE_BUSY);
                Chat.sendGlobalMessage(player, msg);
                return new PurgeOutcome(false, List.of(msg));
            }
            Consumer.setMaintenancePaused(true);
            consumerPaused = true;
            requirePurgeNotCancelled();

            if (ConfigHandler.databaseType.isClickHouse()) {
                connection.close();
                connection = null;
                removed = purgeClickHouse(player, filter, optimize);
                EntitySpawnTracking.invalidateDatabaseVerification();
                String successMsg = Phrase.build(Phrase.PURGE_SUCCESS);
                String rowsMsg = Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1 ? Selector.FIRST : Selector.SECOND);
                Chat.sendGlobalMessage(player, successMsg);
                sendPurgeRows(player, removed);
                return new PurgeOutcome(true, List.of(successMsg, rowsMsg));
            }

            boolean abort = false;
            String retainedPrefix = ConfigHandler.prefix;

            try (AutoCloseable boundLock = Database.bindLockConnection(connection);
                    RelationalDatabaseLock.LeaseScope leaseScope = Database.beginInProcessLeaseWork()) {
                if (ConfigHandler.databaseType.isSQLite()) {
                    sqliteTemporary = sqliteTempDatabase();
                    attachSQLitePurgeDatabase(connection, sqliteTemporary);
                    retainedPrefix = "tmp_db." + ConfigHandler.prefix;
                }

                Integer[] lastVersion = Patch.getDatabaseVersion(connection, true);
                boolean newVersion = VersionUtils.newVersion(lastVersion, VersionUtils.getInternalPluginVersion());
                if (newVersion && !ConfigHandler.EDITION_BRANCH.contains("-dev")) {
                    String msg = Phrase.build(Phrase.PURGE_FAILED);
                    Chat.sendGlobalMessage(player, msg);
                    return new PurgeOutcome(false, List.of(msg));
                }

                if (ConfigHandler.databaseType.isDuckDB()) {
                    transactionStatement = createPurgeStatement(connection);
                    Database.beginTransaction(transactionStatement, ConfigHandler.databaseType);
                    duckPurgeStarted = true;
                    duckTransaction = true;
                }

                if (ConfigHandler.databaseType.isSQLite()) {
                    SQLiteRebuild rebuild = rebuildSQLiteTables(connection, player, filter, retainedPrefix);
                    removed = rebuild.removed;
                    abort = rebuild.aborted;
                }
                else {
                    mysqlPurgeStarted = ConfigHandler.databaseType.isMySQL();
                    removed = deleteRelationalRows(connection, player, filter);
                }

                if (ConfigHandler.databaseType.isMySQL() && optimize) {
                    removed += sweepMySqlOrphans(connection, filter);
                }
                if (!abort) {
                    removed += deleteOrphanedEntityRows(connection, retainedPrefix, filter);
                }
                mysqlDeletesCompleted = mysqlPurgeStarted;
                if (mysqlDeletesCompleted && optimize) {
                    optimizeMySqlTables(connection, player);
                }

                if (duckTransaction) {
                    activePurgeStatement = transactionStatement;
                    requirePurgeNotCancelled();
                    if (!Database.commitTransactionChecked(transactionStatement, ConfigHandler.databaseType, () -> duckCommitAttempted.set(true))) {
                        throw new SQLException("Unable to commit DuckDB purge transaction");
                    }
                    duckTransaction = false;
                    duckCommitAttempted.set(true);
                    DuckDBSpatialIndex.invalidate(connection, ConfigHandler.prefix);
                    duckPurgeStarted = false;
                    duckCommitAttempted.set(false);
                    requirePurgeNotCancelled();
                    try {
                        transactionStatement.execute("CHECKPOINT");
                    }
                    catch (SQLException e) {
                        if (!shutdownCancellationRequested) {
                            ErrorReporter.report(e);
                        }
                    }
                    transactionStatement.close();
                    transactionStatement = null;
                }

                if (leaseScope != null) {
                    leaseScope.close(connection);
                }
            }

            connection.close();
            connection = null;
            requirePurgeNotCancelled();

            try {
                Consumer.lockDatabaseMaintenanceInterruptibly();
                maintenanceLocked = true;
                if (!Database.awaitConnectionDrain(CONNECTION_DRAIN_TIMEOUT_MILLIS)) {
                    throw new SQLException("Timed out waiting for active database connections before purge handoff");
                }
                requirePurgeNotCancelled();
            }
            catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw exception;
            }

            if (abort) {
                resumePersistence = false;
                handoffStarted = true;
                ConfigHandler.loadDatabase();
                handoffStarted = false;
                resumePersistence = true;
                String abortedMsg = Phrase.build(Phrase.PURGE_ABORTED);
                Chat.sendGlobalMessage(player, Color.RED + abortedMsg);
                return new PurgeOutcome(false, List.of(abortedMsg));
            }

            resumePersistence = false;
            handoffStarted = true;
            if (ConfigHandler.databaseType.isSQLite()) {
                Database.closeConnection();
                replaceSQLiteDatabase(sqliteTemporary);
                sqliteTemporary = null;
            }

            ConfigHandler.loadDatabase();
            handoffStarted = false;
            resumePersistence = true;
            EntitySpawnTracking.invalidateDatabaseVerification();

            String successMsg = Phrase.build(Phrase.PURGE_SUCCESS);
            String rowsMsg = Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1 ? Selector.FIRST : Selector.SECOND);
            Chat.sendGlobalMessage(player, successMsg);
            sendPurgeRows(player, removed);
            return new PurgeOutcome(true, List.of(successMsg, rowsMsg));
        }
        catch (Exception e) {
            boolean shutdownCancelled = shutdownCancellationRequested || e instanceof InterruptedException;
            boolean reloadRequired = false;
            if (duckTransaction && transactionStatement != null) {
                duckRollbackSucceeded = Database.rollbackTransaction(transactionStatement, ConfigHandler.databaseType);
            }
            if (ConfigHandler.databaseType.isDuckDB() && requiresDuckDatabaseReload(duckPurgeStarted, duckCommitAttempted.get(), duckRollbackSucceeded)) {
                DuckDBSpatialIndex.reset();
                Consumer.requireDatabaseReload();
                ConfigHandler.databaseReachable = false;
                resumePersistence = false;
                reloadRequired = true;
            }
            if (handoffStarted) {
                Consumer.requireDatabaseReload();
                ConfigHandler.databaseReachable = false;
                reloadRequired = true;
            }
            if (shutdownCancelled) {
                Thread.currentThread().interrupt();
                return null;
            }
            else {
                List<String> failureLines = new ArrayList<>();
                if (mysqlPurgeStarted) {
                    EntitySpawnTracking.invalidateDatabaseVerification();
                }
                if (mysqlDeletesCompleted) {
                    String msg = Phrase.build(Phrase.PURGE_MAINTENANCE_FAILED);
                    Chat.sendGlobalMessage(player, msg);
                    sendPurgeRows(player, removed);
                    failureLines.add(msg);
                    failureLines.add(Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1 ? Selector.FIRST : Selector.SECOND));
                }
                else {
                    String msg = Phrase.build(mysqlPurgeStarted ? Phrase.PURGE_INCOMPLETE : Phrase.PURGE_FAILED);
                    Chat.sendGlobalMessage(player, msg);
                    failureLines.add(msg);
                }
                if (reloadRequired) {
                    String reloadMsg = Phrase.build(Phrase.RELOAD_FAILED);
                    Chat.sendGlobalMessage(player, reloadMsg);
                    failureLines.add(reloadMsg);
                }
                ErrorReporter.report(e);
                return new PurgeOutcome(false, failureLines);
            }
        }
        finally {
            if (transactionStatement != null) {
                try {
                    transactionStatement.close();
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
            boolean connectionClosed = connection == null;
            if (!connectionClosed) {
                try {
                    connection.close();
                    connectionClosed = true;
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }
            if (sqliteTemporary != null && connectionClosed) {
                try {
                    Files.deleteIfExists(sqliteTemporary);
                }
                catch (IOException e) {
                    ErrorReporter.report(e);
                }
            }
            if (maintenanceLocked) {
                Consumer.unlockDatabaseMaintenance();
            }
            if (consumerPaused && resumePersistence && !Consumer.isPersistenceHalted()) {
                Consumer.setMaintenancePaused(false);
            }
            if (purgeClaimed) {
                Consumer.releasePurge();
            }
            if (activePurgeThread == Thread.currentThread()) {
                activePurgeStatement = null;
                activePurgeThread = null;
            }
        }
    }

    private static void sendPurgeRows(CommandSender player, long removed) {
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_ROWS, NumberFormat.getInstance().format(removed), removed == 1 ? Selector.FIRST : Selector.SECOND));
    }

    private static void announcePurge(CommandSender player, String worldName, Integer[] radius, int restrictCount,
            String restrictTargets, String restrictKind, List<Integer> excludeEntityIds, String excludeTargets) {
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_STARTED, worldName));
        if (radius != null) {
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.ROLLBACK_RADIUS, radius[0].toString(), radius[0] == 1 ? Selector.FIRST : Selector.SECOND));
        }
        if (restrictCount > 0) {
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.ROLLBACK_INCLUDE, restrictTargets, Selector.FIRST, restrictKind,
                    restrictCount == 1 ? Selector.FIRST : Selector.SECOND));
        }
        if (!excludeEntityIds.isEmpty()) {
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.ROLLBACK_INCLUDE, excludeTargets, Selector.SECOND, Selector.SECOND,
                    excludeEntityIds.size() == 1 ? Selector.FIRST : Selector.SECOND));
        }
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_NOTICE_1));
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_NOTICE_2));
    }

    private static long purgeClickHouse(CommandSender player, PurgeFilter filter, boolean optimize) throws Exception {
        if (optimize) {
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_OPTIMIZING));
        }
        requirePurgeNotCancelled();
        return Database.purgeClickHouse(filter.startTime(), filter.endTime(), filter.worldId(), filter.blockTypes(), optimize);
    }

    private static SQLiteRebuild rebuildSQLiteTables(Connection connection, CommandSender player, PurgeFilter purgeFilter, String purgePrefix) throws Exception {
        String query;
        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();
            try {
                query = "DROP TABLE IF EXISTS " + purgePrefix + table;
                executePurgeStatement(connection, query);
            }
            catch (Exception e) {
                reportPurgeFailure(e);
            }
        }

        Database.createDatabaseTables(purgePrefix, false, null, ConfigHandler.databaseType, true);

        long removed = 0;
        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();
            String tableName = table.replace('_', ' ');
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_PROCESSING, tableName));
            String columns = "";
            try (Statement columnStatement = createPurgeStatement(connection);
                    ResultSet results = columnStatement.executeQuery("SELECT * FROM " + purgePrefix + table)) {
                ResultSetMetaData metadata = results.getMetaData();
                for (int i = 1; i <= metadata.getColumnCount(); i++) {
                    if (!columns.isEmpty()) {
                        columns += ",";
                    }
                    columns += metadata.getColumnName(i);
                }
            }
            String insertColumns = "";
            String selectColumns = columns;
            if (table.equals("block")) {
                insertColumns = "(rowid," + columns + ")";
                selectColumns = "rowid," + columns;
            }

            boolean error = false;
            if (!table.equals("database_lock")) {
                try {
                    String timeLimit = "";
                    if (table.equals("entity")) {
                        timeLimit = " WHERE " + purgeFilter.entityRetainCondition(purgePrefix + "block", ConfigHandler.prefix);
                    }
                    else {
                        String retainCondition = purgeFilter.retainCondition(table, ConfigHandler.prefix);
                        if (retainCondition != null) {
                            timeLimit = " WHERE " + retainCondition;
                        }
                    }
                    query = "INSERT INTO " + purgePrefix + table + insertColumns + " SELECT " + selectColumns + " FROM " + ConfigHandler.prefix + table + timeLimit;
                    executePurgeStatement(connection, query);
                }
                catch (Exception e) {
                    error = true;
                    reportPurgeFailure(e);
                }
            }

            if (error) {
                requirePurgeNotCancelled();
                Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_ERROR, tableName));
                Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_REPAIRING));

                try {
                    query = "DELETE FROM " + purgePrefix + table;
                    executePurgeStatement(connection, query);
                }
                catch (Exception e) {
                    reportPurgeFailure(e);
                }

                try {
                    query = "REINDEX " + ConfigHandler.prefix + table;
                    executePurgeStatement(connection, query);
                }
                catch (Exception e) {
                    reportPurgeFailure(e);
                }

                try {
                    String index = " NOT INDEXED";
                    query = "INSERT INTO " + purgePrefix + table + insertColumns + " SELECT " + selectColumns + " FROM " + ConfigHandler.prefix + table + index;
                    executePurgeStatement(connection, query);
                }
                catch (Exception e) {
                    reportPurgeFailure(e);
                    return new SQLiteRebuild(removed, true);
                }

                try {
                    if (table.equals("entity")) {
                        query = purgeFilter.deleteUnreferencedEntities(purgePrefix + "entity", purgePrefix + "block", ConfigHandler.prefix);
                        executePurgeStatement(connection, query);
                    }
                    else {
                        String purgeCondition = purgeFilter.deleteCondition(table, ConfigHandler.prefix);
                        if (purgeCondition != null) {
                            query = "DELETE FROM " + purgePrefix + table + " WHERE " + purgeCondition;
                            executePurgeStatement(connection, query);
                        }
                    }
                }
                catch (Exception e) {
                    reportPurgeFailure(e);
                    return new SQLiteRebuild(removed, true);
                }
            }

            if (PurgePolicy.isPurgeable(table) || table.equals("entity_spawn")) {
                try {
                    removed += countPurgeRows(connection, ConfigHandler.prefix + table) - countPurgeRows(connection, purgePrefix + table);
                }
                catch (Exception e) {
                    reportPurgeFailure(e);
                }
            }
            Database.renewRelationalLockOnConnection(connection);
        }
        return new SQLiteRebuild(removed, false);
    }

    static long deleteRelationalRows(Connection connection, CommandSender player, PurgeFilter purgeFilter) throws SQLException, InterruptedException {
        long removed = 0;
        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();
            Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_PROCESSING, table.replace('_', ' ')));
            String purgeCondition = purgeFilter.deleteCondition(table, ConfigHandler.prefix);
            if (purgeCondition == null) {
                continue;
            }
            String query = "DELETE FROM " + ConfigHandler.prefix + table + " WHERE " + purgeCondition;
            if (table.equals("block") && purgeFilter.removesKills() && !purgeFilter.purgesEntitiesByTime()) {
                String entityQuery = purgeFilter.deleteEntitiesOfPurgedKills(ConfigHandler.databaseType, ConfigHandler.prefix);
                if (ConfigHandler.databaseType.isMySQL()) {
                    removed += deleteMySqlKillRows(connection, entityQuery, query);
                    Database.renewRelationalLockOnConnection(connection);
                    continue;
                }
                removed += executePurgeUpdate(connection, entityQuery);
            }
            removed += executePurgeUpdate(connection, query);
            Database.renewRelationalLockOnConnection(connection);
        }
        return removed;
    }

    private static long deleteMySqlKillRows(Connection connection, String entityQuery, String blockQuery) throws SQLException, InterruptedException {
        boolean restoredAfterRollback = false;
        try {
            connection.setAutoCommit(false);
            long removed;
            try {
                removed = executePurgeUpdate(connection, entityQuery) + executePurgeUpdate(connection, blockQuery);
                requirePurgeNotCancelled();
                connection.commit();
            }
            catch (SQLException | InterruptedException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                    connection.setAutoCommit(true);
                    restoredAfterRollback = true;
                }
                catch (SQLException | RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
                throw failure;
            }
            connection.setAutoCommit(true);
            return removed;
        }
        catch (SQLException | InterruptedException | RuntimeException | Error failure) {
            if (!restoredAfterRollback) {
                evictMySqlPurgeConnection(connection, failure);
            }
            throw failure;
        }
    }

    private static void evictMySqlPurgeConnection(Connection connection, Throwable failure) {
        var pool = ConfigHandler.hikariDataSource;
        if (pool != null) {
            try {
                pool.evictConnection(connection);
            }
            catch (RuntimeException evictionFailure) {
                failure.addSuppressed(evictionFailure);
            }
        }
    }

    private static long sweepMySqlOrphans(Connection connection, PurgeFilter purgeFilter) throws SQLException, InterruptedException {
        try {
            for (String sweepQuery : PurgeFilter.mysqlOrphanSweepSetup(ConfigHandler.prefix)) {
                executePurgeStatement(connection, sweepQuery);
            }
            long removed = executePurgeUpdate(connection, purgeFilter.mysqlOrphanSweepDelete(ConfigHandler.prefix));
            executePurgeStatement(connection, PurgeFilter.mysqlOrphanSweepTeardown(ConfigHandler.prefix));
            return removed;
        }
        catch (SQLException | InterruptedException | RuntimeException | Error failure) {
            evictMySqlPurgeConnection(connection, failure);
            throw failure;
        }
    }

    static long deleteOrphanedEntityRows(Connection connection, String retainedPrefix, PurgeFilter filter) throws Exception {
        String query;
        requirePurgeNotCancelled();
        query = "UPDATE " + retainedPrefix + "entity_spawn SET kill_rowid=NULL WHERE kill_rowid IS NOT NULL AND NOT EXISTS (SELECT 1 FROM " + retainedPrefix + "entity WHERE " + retainedPrefix + "entity.rowid=" + retainedPrefix + "entity_spawn.kill_rowid)";
        executePurgeUpdate(connection, query);

        requirePurgeNotCancelled();
        query = "UPDATE " + retainedPrefix + "entity_spawn SET block_rowid=NULL WHERE block_rowid IS NOT NULL AND NOT EXISTS (SELECT 1 FROM " + retainedPrefix + "block WHERE " + retainedPrefix + "block.rowid=" + retainedPrefix + "entity_spawn.block_rowid)";
        executePurgeUpdate(connection, query);

        requirePurgeNotCancelled();
        query = "DELETE FROM " + retainedPrefix + "entity_spawn WHERE " + filter.unreferencedSpawnCondition(retainedPrefix);
        return executePurgeUpdate(connection, query);
    }

    private static void optimizeMySqlTables(Connection connection, CommandSender player) throws Exception {
        Chat.sendGlobalMessage(player, Phrase.build(Phrase.PURGE_OPTIMIZING));
        for (String table : ConfigHandler.databaseTables) {
            requirePurgeNotCancelled();
            String query = "OPTIMIZE LOCAL TABLE " + ConfigHandler.prefix + table;
            executePurgeStatement(connection, query);
            Database.renewRelationalLockOnConnection(connection);
        }
    }

    private static final class SQLiteRebuild {
        private final long removed;
        private final boolean aborted;

        private SQLiteRebuild(long removed, boolean aborted) {
            this.removed = removed;
            this.aborted = aborted;
        }
    }

    private static Path sqliteTempDatabase() {
        return Path.of(ConfigHandler.path + ConfigHandler.sqlite + ".tmp");
    }

    static void attachSQLitePurgeDatabase(Connection connection, Path temporary) throws IOException, SQLException, InterruptedException {
        Files.deleteIfExists(temporary);
        try (PreparedStatement statement = preparePurgeStatement(connection, "ATTACH DATABASE ? AS tmp_db")) {
            statement.setString(1, temporary.toString());
            statement.execute();
        }
    }

    static boolean requiresDuckDatabaseReload(boolean purgeStarted, boolean commitAttempted, boolean rollbackSucceeded) {
        return purgeStarted && (commitAttempted || !rollbackSucceeded);
    }

    private static void replaceSQLiteDatabase(Path temporary) throws IOException {
        Path database = Path.of(ConfigHandler.path + ConfigHandler.sqlite);
        Files.move(temporary, database, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
