package net.coreprotect.command.lookup;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.TeleportCommand;
import net.coreprotect.command.ui.LookupBuilderUi;
import net.coreprotect.command.ui.LookupResultUi;
import net.coreprotect.command.ui.UiAction;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFilterDraft;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiInlineAction;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.Lookup;
import net.coreprotect.database.LookupRaw;
import net.coreprotect.database.lookup.EntityInteractionLookup;
import net.coreprotect.database.rollback.RollbackUtil;
import net.coreprotect.database.statement.EntitySpawnStatement;
import net.coreprotect.database.lookup.SignMessageLookup;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.listener.channel.PluginChannelHandshakeListener;
import net.coreprotect.listener.channel.PluginChannelListener;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.action.SessionActions;
import net.coreprotect.model.entity.EntitySpawnRecord;
import net.coreprotect.model.item.InventorySources;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.model.lookup.EntityLookupContext;
import net.coreprotect.model.lookup.LookupCursor;
import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.model.lookup.LookupSessionStore;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupPage;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.lookup.LookupSummaryPage;
import net.coreprotect.model.lookup.LookupSummaryRow;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ChatMessage;
import net.coreprotect.utility.ChatUtils;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntityUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.LookupThrottle;

public class StandardLookupThread implements Runnable {
    private static final int SUMMARY_QUERY_TIMEOUT_SECONDS = 30;
    // IDs live inside serialized metadata, so there is no portable SQL predicate.
    // Fail closed on broad searches rather than silently returning incomplete results.
    private static final int SLIMEFUN_SCAN_LIMIT = 2000;
    private static final int SLIMEFUN_SCAN_BATCH = 100;
    private static final AtomicBoolean SUMMARY_LOOKUP_ACTIVE = new AtomicBoolean(false);
    private static final DecimalFormatSymbols ROOT_DECIMAL_SYMBOLS = DecimalFormatSymbols.getInstance(Locale.ROOT);
    private static final ThreadLocal<DecimalFormat> COORDINATE_DECIMAL_FORMAT = ThreadLocal.withInitial(() -> new DecimalFormat("#.##", ROOT_DECIMAL_SYMBOLS));

    private final CommandSender player;
    private final Command command;
    private final StandardLookupRequest request;
    private final LookupSession previousSession;
    private final LookupThrottle.Claim claim;
    private final Util.SenderConnection senderConnection;
    private final long sessionGeneration;
    private final LookupSessionStore.Session expectedStoreEntry;
    private final Integer capturedEntityContainerId;
    private final UiFlag uiFlag;
    private final String commandLabel;
    private final UiFilterDraft sourceDraft;
    private final boolean dialogMode;
    private final long requestSeq;

    public StandardLookupThread(CommandSender player, Command command, StandardLookupRequest request, LookupSession previousSession) {
        this(player, command, request, previousSession, UiContext.current(), command != null ? command.getName() : "co", null);
    }

    public StandardLookupThread(CommandSender player, Command command, StandardLookupRequest request, LookupSession previousSession, UiFlag uiFlag, String commandLabel, UiFilterDraft sourceDraft) {
        this.player = player;
        this.command = command != null ? command : LookupCommand.commandForLabel(commandLabel);
        this.request = request;
        this.previousSession = previousSession;
        this.claim = LookupThrottle.acquire(player, 50);
        this.senderConnection = Util.captureSenderConnection(player);
        this.uiFlag = uiFlag == null ? UiFlag.DEFAULT : uiFlag;
        this.commandLabel = (commandLabel != null && !commandLabel.trim().isEmpty())
                ? commandLabel.trim()
                : (this.command != null && this.command.getName() != null && !this.command.getName().trim().isEmpty() ? this.command.getName().trim() : "co");
        this.sourceDraft = sourceDraft;
        this.dialogMode = player instanceof Player && UiDeliveryMode.resolve(player, this.uiFlag, false) == UiDeliveryMode.DIALOG;
        this.requestSeq = this.dialogMode ? UiTokenStore.nextRequestSeq((Player) player) : 0L;
        String identity = ConfigHandler.sessionIdentity(player);
        synchronized (ConfigHandler.lookupThrottle) {
            this.sessionGeneration = ConfigHandler.lookupSessionStore().generation();
            LookupSessionStore.Session storeEntry = ConfigHandler.lookupSessionStore().get(identity);
            this.expectedStoreEntry = (previousSession != null && storeEntry != null && storeEntry.session() == previousSession) ? storeEntry : null;
            if (request != null && request.filters != null && request.filters.actions.contains(LookupActions.INSPECT_CONTAINER)) {
                Integer resolved = previousSession != null ? previousSession.entityContainerId() : LookupCommand.resolveContainerEntityId(identity);
                if (resolved == null && identity != null) {
                    resolved = ConfigHandler.lookupEntityContainer.get(identity);
                }
                this.capturedEntityContainerId = resolved;
            }
            else {
                this.capturedEntityContainerId = null;
            }
        }
    }

    @Override
    public void run() {
        try (UiContext.Scope ignored = UiContext.push(uiFlag)) {
            if (claim == null) {
                sendLookupThrottled();
                return;
            }
            claim.runLookup(this::execute);
        }
    }

    public void cancel() {
        if (claim != null) {
            claim.close();
        }
    }

    private void execute() {
        if (!senderConnection.isConnected()) {
            return;
        }
        List<String> rollbackUsers = request.filters.users;
        List<Object> blockList = request.filters.includedBlocks;
        Map<Object, Boolean> excludedBlocks = request.filters.excludedBlocks;
        List<String> excludedUsers = request.filters.excludedUsers;
        List<Integer> actions = request.filters.actions;
        EntityActionFilter entityActionFilter = request.filters.entityActions;
        List<String> messageFilters = request.filters.messages;
        Integer[] radius = request.scope.radius();
        long timeStart = request.scope.startTime;
        long timeEnd = request.scope.endTime;
        int page = request.page;
        int displayResults = request.pageSize;
        LookupOutputMode outputMode = request.outputMode;
        LookupRollbackState rollbackState = request.rollbackState;
        boolean summaryLookup = outputMode == LookupOutputMode.SUMMARY;
        if (summaryLookup && !SUMMARY_LOOKUP_ACTIVE.compareAndSet(false, true)) {
            sendLookupBusy();
            return;
        }

        if (!CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
            if (summaryLookup) {
                SUMMARY_LOOKUP_ACTIVE.set(false);
            }
            sendLookupBusy();
            return;
        }
        try (Connection connection = CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(true))) {
            String identity = ConfigHandler.sessionIdentity(player);
            boolean staleSession;
            synchronized (ConfigHandler.lookupThrottle) {
                LookupSessionStore.Session currentStore = ConfigHandler.resolveLookupSession(identity);
                staleSession = previousSession != null && (currentStore == null || currentStore.session() != previousSession
                        || ConfigHandler.lookupSessionStore().generation() != sessionGeneration);
            }
            if (staleSession) {
                sendLookupBusy();
                return;
            }
            int scopedWorldId = request.scope.explicitWorldId;
            String pendingWorldName = request.scope.pendingWorldName;
            String scopedWorldName = null;
            if (pendingWorldName != null) {
                if (connection == null) {
                    sendLookupBusy();
                    return;
                }
                try {
                    int historicalWorldId = WorldUtils.findHistoricalWorldId(pendingWorldName);
                    if (historicalWorldId > 0) {
                        scopedWorldId = historicalWorldId;
                        scopedWorldName = pendingWorldName;
                    }
                }
                catch (SQLException e) {
                    Database.reportDatabaseFailure(e);
                    sendLookupBusy();
                    return;
                }
                if (scopedWorldId <= 0) {
                    if (senderConnection.isConnected()) {
                        deliverError(new ChatMessage(Phrase.build(Phrase.WORLD_NOT_FOUND, pendingWorldName)).build());
                    }
                    return;
                }
            }

            List<String> uuidList = new ArrayList<>();
            Integer entityContainerId = capturedEntityContainerId;
            Location finalLocation = request.scope.location();
            boolean exists = false;
            if (connection == null) {
                sendLookupBusy();
                return;
            }
            try (Statement statement = connection.createStatement()) {
                if (summaryLookup) {
                    statement.setQueryTimeout(SUMMARY_QUERY_TIMEOUT_SECONDS);
                }
                String baduser = "";
                for (String check : rollbackUsers) {
                    if ((!check.equals("#global") && !check.equals("#container")) || actions.contains(LookupActions.USERNAME)) {
                        exists = UserStatement.findId(connection, check) >= 0;
                        if (!exists) {
                            baduser = check;
                            break;
                        }
                        else if (actions.contains(LookupActions.USERNAME)) {
                            String uuid = UserStatement.getUuid(connection, check);
                            if (uuid != null) {
                                uuidList.add(uuid);
                            }
                        }
                    }
                    else {
                        exists = true;
                    }
                }
                if (exists) {
                    for (String check : excludedUsers) {
                        if (!check.equals("#global") && !check.equals("#hopper")) {
                            exists = UserStatement.findId(connection, check) >= 0;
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
                    List<String> userList = new ArrayList<>();
                    if (!actions.contains(LookupActions.USERNAME)) {
                        userList = rollbackUsers;
                    }

                    int unixtimestamp = (int) (System.currentTimeMillis() / 1000L);
                    boolean restrict_world = false;
                    if (radius != null) {
                        restrict_world = true;
                    }
                    if (finalLocation == null) {
                        restrict_world = false;
                    }
                    if (scopedWorldId > 0) {
                        restrict_world = true;
                        String worldName = scopedWorldName != null ? scopedWorldName : WorldUtils.getWorldName(scopedWorldId);
                        finalLocation = new Location(Bukkit.getServer().getWorld(worldName), request.scope.x, request.scope.y, request.scope.z);
                    }
                    else if (finalLocation != null) {
                        World world = Bukkit.getServer().getWorld(WorldUtils.getWorldName(request.scope.worldId));
                        if (actions.contains(LookupActions.INSPECT_CONTAINER)) {
                            finalLocation.setWorld(world);
                        }
                        else {
                            finalLocation = new Location(world, request.scope.x, request.scope.y, request.scope.z);
                        }
                    }

                    EntityLookupContext entityContext = EntityLookupContext.legacy(Collections.emptySet(), Collections.emptySet());
                    boolean includeEntitySpawns = entityActionFilter.includesAnySpawn(actions, true);
                    boolean includeEntityContainers = entityContainerId != null || actions.contains(LookupActions.CONTAINER) || LookupActions.isInventoryLookup(actions) || actions.isEmpty();
                    boolean includeEntityInteractions = actions.isEmpty() || actions.contains(LookupActions.INTERACTION);
                    if (!ConfigHandler.databaseType.isDuckDB() && (includeEntitySpawns || includeEntityContainers || includeEntityInteractions) && radius != null && finalLocation != null && finalLocation.getWorld() != null) {
                        Set<UUID> databaseCandidates = includeEntityContainers || includeEntityInteractions ? EntitySpawnStatement.loadActiveUuids(connection, finalLocation, radius) : EntitySpawnStatement.loadActiveUuids(connection, finalLocation, radius, timeStart, timeEnd);
                        EntitySpawnTracking.LoadedEntityRadius loadedEntities = EntitySpawnTracking.findLoadedEntities(finalLocation, radius, databaseCandidates);
                        entityContext = EntityLookupContext.legacy(loadedEntities.getInside(), loadedEntities.getLoadedCandidates());
                    }

                    Long[] rowData = new Long[] { 0L, 0L, 0L, 0L, 0L };
                    long rowMax = (long) page * displayResults;
                    long pageStart = rowMax - displayResults;
                    long rows = 0L;
                    long recordRows = 0L;
                    long oldestResultTime = 0L;
                    boolean checkRows = true;
                    LookupPage lookupPage = null;
                    List<LookupSummaryRow> summaryRows = null;
                    int branch = LookupRaw.resolveLookupBranch(actions, entityContainerId, true);
                    LookupCursor previousCursor = previousSession != null ? previousSession.cursor : null;
                    boolean consecutiveDetailCursor = outputMode == LookupOutputMode.DETAIL
                            && ConfigHandler.databaseType.isColumnar()
                            && page > 1
                            && previousSession != null
                            && previousSession.request.outputMode == LookupOutputMode.DETAIL
                            && previousCursor != null
                            && previousCursor.getPage() == page - 1
                            && previousCursor.getPageSize() == displayResults
                            && (previousCursor.getLookupBranch() < 0 || previousCursor.getLookupBranch() == branch);
                    LookupCursor cursor = consecutiveDetailCursor ? previousCursor : null;

                    if (request.filters.slimefunId != null) {
                        long candidates = Lookup.countLookupRows(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true);
                        if (candidates > SLIMEFUN_SCAN_LIMIT) {
                            deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE
                                    + "- Slimefun search exceeds " + SLIMEFUN_SCAN_LIMIT + " candidate records; narrow the time, user, radius or material.");
                            return;
                        }
                        List<String[]> matches = new ArrayList<>();
                        rows = 0L;
                        for (int offset = 0; offset < candidates; offset += SLIMEFUN_SCAN_BATCH) {
                            if (!senderConnection.isConnected() || !CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
                                return;
                            }
                            List<String[]> candidatesList = ConfigHandler.databaseType.isColumnar()
                                    ? Lookup.performLookupPage(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, offset, SLIMEFUN_SCAN_BATCH, candidates, null, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true).getRows()
                                    : Lookup.performPartialLookup(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, offset, SLIMEFUN_SCAN_BATCH, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true);
                            if (candidatesList == null || candidatesList.size() != Math.min(SLIMEFUN_SCAN_BATCH, candidates - offset)) {
                                deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- Search changed while reading; please retry.");
                                return;
                            }
                            for (String[] candidate : candidatesList) {
                                if (!senderConnection.isConnected() || !CoreProtectRuntime.canAcquireActiveUnscopedRead()) {
                                    return;
                                }
                                if (matchesSlimefunId(candidate, request.filters.slimefunId)) {
                                    if (rows >= pageStart && rows < pageStart + displayResults) {
                                        matches.add(candidate);
                                    }
                                    rows++;
                                }
                            }
                        }
                        rowData[4] = rows;
                        lookupPage = new LookupPage(rows, matches);
                        cursor = null;
                        checkRows = false;
                    }
                    else if (cursor != null && cursor.getTotalRows() >= 0L) {
                        rowData = previousSession.rowCounts();
                        oldestResultTime = previousSession.oldestResultTime();
                        rows = cursor.getTotalRows();
                        rowData[4] = rows;
                        if (pageStart < rows) {
                            checkRows = false;
                        }
                    }
                    else if (previousSession != null && page > 1 && previousSession.request.outputMode == outputMode) {
                        rowData = previousSession.rowCounts();
                        oldestResultTime = previousSession.oldestResultTime();
                        rows = rowData[4];
                        if (outputMode == LookupOutputMode.SUMMARY) {
                            recordRows = rowData[0];
                        }

                        if (pageStart < rows) {
                            checkRows = false;
                        }
                    }

                    if (checkRows) {
                        if (outputMode == LookupOutputMode.SUMMARY) {
                            rows = 0L;
                            long[] oldestTimeOut = new long[1];
                            try (LookupRaw.CountTimeCapture ignored = LookupRaw.captureCountOldestTime(oldestTimeOut)) {
                                recordRows = Lookup.countLookupRows(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true);
                            }
                            oldestResultTime = oldestTimeOut[0];
                            if (recordRows > 0 && pageStart == 0 && Lookup.supportsSummaryWindowFunctions(statement)) {
                                LookupSummaryPage summaryPage = Lookup.performSummaryLookupPage(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, entityContext, finalLocation, radius, timeStart, timeEnd, (int) pageStart, displayResults, restrict_world, entityContainerId, rollbackState, scopedWorldId, true);
                                rows = summaryPage.getTotalRows();
                                summaryRows = summaryPage.getRows();
                            }
                            else if (recordRows > 0) {
                                rows = Lookup.countSummaryRows(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, entityContext, finalLocation, radius, timeStart, timeEnd, restrict_world, entityContainerId, rollbackState, scopedWorldId, true);
                            }
                            rowData[0] = recordRows;
                            rowData[1] = 0L;
                            rowData[2] = 0L;
                            rowData[3] = 0L;
                        }
                        else {
                            if (pageStart == 0 && outputMode == LookupOutputMode.DETAIL && ConfigHandler.databaseType.isDuckDB()) {
                                lookupPage = Lookup.performDuckDBLookupPage(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, displayResults, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true);
                                rows = lookupPage.getTotalRows();
                                oldestResultTime = lookupPage.getOldestRowTime();
                            }
                            else {
                                long[] oldestTimeOut = new long[1];
                                try (LookupRaw.CountTimeCapture ignored = LookupRaw.captureCountOldestTime(oldestTimeOut)) {
                                    rows = Lookup.countLookupRows(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true);
                                }
                                oldestResultTime = oldestTimeOut[0];
                            }
                        }
                        rowData[4] = rows;
                    }
                    if (lookupPage == null && outputMode == LookupOutputMode.DETAIL && ConfigHandler.databaseType.isColumnar() && pageStart < rows) {
                        lookupPage = Lookup.performLookupPage(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, (int) pageStart, displayResults, rows, cursor, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true);
                    }
                    cursor = lookupPage != null ? lookupPage.getNextCursor() : null;
                    if (!senderConnection.isConnected()) {
                        return;
                    }
                    if (outputMode == LookupOutputMode.COUNT) {
                        LookupSessionStore.Session savedEntry = saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                        claim.close();
                        outputRowCount(rows, savedEntry);
                    }
                    else if (outputMode == LookupOutputMode.SUMMARY && (pageStart < rows || (pageStart == 0 && recordRows > 0))) {
                        if (summaryRows == null) {
                            summaryRows = rows > 0
                                    ? Lookup.performSummaryLookup(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, entityContext, finalLocation, radius, timeStart, timeEnd, (int) pageStart, displayResults, restrict_world, entityContainerId, rollbackState, scopedWorldId, true)
                                    : Collections.emptyList();
                        }
                        if (!senderConnection.isConnected()) {
                            return;
                        }
                        LookupSessionStore.Session savedEntry = saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                        SUMMARY_LOOKUP_ACTIVE.set(false);
                        claim.close();
                        outputSummary(connection, summaryRows, rows, recordRows, savedEntry);
                    }
                    else if (pageStart < rows) {
                        List<String[]> lookupList = lookupPage == null
                                ? Lookup.performPartialLookup(statement, player, uuidList, userList, blockList, excludedBlocks, excludedUsers, actions, entityActionFilter, messageFilters, entityContext, finalLocation, radius, rowData, timeStart, timeEnd, (int) pageStart, displayResults, restrict_world, true, entityContainerId, rollbackState, scopedWorldId, true)
                                : lookupPage.getRows();
                        if (oldestResultTime <= 0L && lookupList != null) {
                            for (String[] data : lookupList) {
                                if (data != null && data.length > 0 && data[0] != null) {
                                    try {
                                        long rowTime = Long.parseLong(data[0]);
                                        if (rowTime > 0L && (oldestResultTime == 0L || rowTime < oldestResultTime)) {
                                            oldestResultTime = rowTime;
                                        }
                                    }
                                    catch (NumberFormatException ignored) {
                                    }
                                }
                            }
                        }
                        Map<Integer, EntitySpawnRecord> entitySpawnRecords = Collections.emptyMap();
                        Map<UUID, Location> loadedEntityLocations = Collections.emptyMap();
                        Set<Integer> entitySpawnRowIds = new HashSet<>();
                        for (String[] data : lookupList) {
                            int trackingRowId = trackingRowId(data);
                            if (trackingRowId != 0) {
                                entitySpawnRowIds.add(trackingRowId);
                            }
                        }
                        if (!entitySpawnRowIds.isEmpty()) {
                            entitySpawnRecords = EntitySpawnStatement.loadLocationRecords(connection, entitySpawnRowIds);
                            Set<UUID> entitySpawnUuids = new HashSet<>();
                            for (EntitySpawnRecord record : entitySpawnRecords.values()) {
                                entitySpawnUuids.add(record.getUuid());
                            }
                            try {
                                loadedEntityLocations = EntitySpawnTracking.findLoadedLocations(entitySpawnUuids);
                            }
                            catch (Exception e) {
                                ErrorReporter.report(e);
                            }
                        }
                        Map<String[], EntityDisplayLocation> entityDisplayLocations = new IdentityHashMap<>();
                        for (String[] data : lookupList) {
                            EntityDisplayLocation displayLocation = resolveEntityDisplayLocation(data, entitySpawnRecords, loadedEntityLocations);
                            if (displayLocation != null) {
                                entityDisplayLocations.put(data, displayLocation);
                            }
                        }

                        if (!senderConnection.isConnected()) {
                            return;
                        }
                        LookupSessionStore.Session savedEntry = saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                        claim.close();
                        String headerChatLine = Color.WHITE + "----- " + Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_HEADER, "CoreProtect" + Color.WHITE + " | " + Color.DARK_AQUA) + Color.WHITE + " -----";
                        List<LookupResultUi.ChatLine> chatLines = dialogMode ? new ArrayList<>() : null;
                        List<LookupResultUi.DetailRowSpec> rowSpecs = dialogMode ? new ArrayList<>() : null;
                        boolean canGive = player.hasPermission("coreprotect.give");
                        boolean canTeleport = player.hasPermission("coreprotect.teleport");
                        if (dialogMode) {
                            chatLines.add(LookupResultUi.ChatLine.plain(headerChatLine));
                        }
                        else {
                            Chat.sendMessage(player, headerChatLine);
                        }
                        if (actions.contains(LookupActions.CHAT) || actions.contains(LookupActions.COMMAND)) {
                            for (String[] data : lookupList) {
                                if (!senderConnection.isConnected()) {
                                    return;
                                }
                                int time = Integer.parseInt(data[0]);
                                String dplayer = data[1];
                                String message = data[2];
                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                String chatPrefix = timeago + " " + Color.WHITE + "- " + Color.DARK_AQUA + dplayer + ": " + Color.WHITE;
                                if (dialogMode) {
                                    chatLines.add(LookupResultUi.ChatLine.component(chatPrefix, message));
                                    String uiPrefix = timeago + " " + Color.WHITE + "- " + Color.DARK_AQUA + Chat.escapeComponentTags(dplayer) + ": " + Color.WHITE;
                                    rowSpecs.add(new LookupResultUi.DetailRowSpec(uiPrefix, message, Collections.emptyList(), null));
                                }
                                else {
                                    Chat.sendComponent(player, chatPrefix, message);
                                }
                                if (PluginChannelHandshakeListener.getInstance().isPluginChannelPlayer(player)) {
                                    int wid = Integer.parseInt(data[3]);
                                    int dataX = Integer.parseInt(data[4]);
                                    int dataY = Integer.parseInt(data[5]);
                                    int dataZ = Integer.parseInt(data[6]);
                                    PluginChannelListener.getInstance().sendMessageData(player, time, dplayer, message, false, dataX, dataY, dataZ, wid);
                                }
                            }
                        }
                        else if (actions.contains(LookupActions.SESSION)) {
                            for (String[] data : lookupList) {
                                if (!senderConnection.isConnected()) {
                                    return;
                                }
                                int time = Integer.parseInt(data[0]);
                                String dplayer = data[1];
                                int wid = Integer.parseInt(data[2]);
                                int dataX = Integer.parseInt(data[3]);
                                int dataY = Integer.parseInt(data[4]);
                                int dataZ = Integer.parseInt(data[5]);
                                int action = Integer.parseInt(data[6]);
                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                String leftPadding = computeLeftPadding(time, unixtimestamp);

                                String tag = (action != SessionActions.LOGOUT ? Color.GREEN + "+" : Color.RED + "-");
                                String sessionSelector = action != SessionActions.LOGOUT ? Selector.FIRST : Selector.SECOND;
                                String chatRow = timeago + " " + tag + " " + Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_LOGIN, Color.DARK_AQUA + dplayer + Color.WHITE, sessionSelector);
                                String chatCoord = Color.WHITE + leftPadding + Color.GREY + "^ " + ChatUtils.getCoordinates(command.getName(), wid, dataX, dataY, dataZ, true, true) + "";
                                if (dialogMode) {
                                    chatLines.add(LookupResultUi.ChatLine.component(chatRow));
                                    chatLines.add(LookupResultUi.ChatLine.component(chatCoord));
                                    String uiRow = timeago + " " + tag + " " + Color.DARK_AQUA + Phrase.build(Phrase.LOOKUP_LOGIN, Color.DARK_AQUA + Chat.escapeComponentTags(dplayer) + Color.WHITE, sessionSelector);
                                    UiBodyLine coordSubline = buildCoordinateSubline(leftPadding, wid, dataX, dataY, dataZ, "", "", canTeleport);
                                    rowSpecs.add(new LookupResultUi.DetailRowSpec(uiRow, null, Collections.emptyList(), null, coordSubline));
                                }
                                else {
                                    Chat.sendComponent(player, chatRow);
                                    Chat.sendComponent(player, chatCoord);
                                }
                                PluginChannelListener.getInstance().sendInfoData(player, time, Phrase.LOOKUP_LOGIN, sessionSelector, dplayer, -1, dataX, dataY, dataZ, wid);
                            }
                        }
                        else if (actions.contains(LookupActions.USERNAME)) {
                            Map<String, String> namesByUuid = new HashMap<>();
                            for (String[] data : lookupList) {
                                if (!senderConnection.isConnected()) {
                                    return;
                                }
                                int time = Integer.parseInt(data[0]);
                                String uuid = data[1];
                                if (!namesByUuid.containsKey(uuid)) {
                                    namesByUuid.put(uuid, UserStatement.getNameByUuid(connection, uuid));
                                }
                                String user = namesByUuid.get(uuid);
                                String username = data[2];
                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                String chatRow = timeago + " " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_USERNAME, Color.DARK_AQUA + user + Color.WHITE, Color.DARK_AQUA + username + Color.WHITE);
                                if (dialogMode) {
                                    chatLines.add(LookupResultUi.ChatLine.component(chatRow));
                                    String uiRow = timeago + " " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_USERNAME, Color.DARK_AQUA + Chat.escapeComponentTags(user) + Color.WHITE, Color.DARK_AQUA + Chat.escapeComponentTags(username) + Color.WHITE);
                                    rowSpecs.add(new LookupResultUi.DetailRowSpec(uiRow, null, Collections.emptyList(), null));
                                }
                                else {
                                    Chat.sendComponent(player, chatRow);
                                }
                                PluginChannelListener.getInstance().sendUsernameData(player, time, user, username);
                            }
                        }
                        else if (actions.contains(LookupActions.SIGN)) {
                            for (String[] data : lookupList) {
                                if (!senderConnection.isConnected()) {
                                    return;
                                }
                                int time = Integer.parseInt(data[0]);
                                String dplayer = data[1];
                                int wid = Integer.parseInt(data[2]);
                                int dataX = Integer.parseInt(data[3]);
                                int dataY = Integer.parseInt(data[4]);
                                int dataZ = Integer.parseInt(data[5]);
                                String message = data[6];
                                String parsedMessage = SignMessageLookup.stripHexFormatting(message);
                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                String leftPadding = computeLeftPadding(time, unixtimestamp);

                                String chatPrefix = timeago + " " + Color.WHITE + "- " + Color.DARK_AQUA + dplayer + ": " + Color.WHITE;
                                String chatCoord = Color.WHITE + leftPadding + Color.GREY + "^ " + ChatUtils.getCoordinates(command.getName(), wid, dataX, dataY, dataZ, true, true) + "";
                                if (dialogMode) {
                                    chatLines.add(LookupResultUi.ChatLine.component(chatPrefix, parsedMessage));
                                    chatLines.add(LookupResultUi.ChatLine.component(chatCoord));
                                    String uiPrefix = timeago + " " + Color.WHITE + "- " + Color.DARK_AQUA + Chat.escapeComponentTags(dplayer) + ": " + Color.WHITE;
                                    UiBodyLine coordSubline = buildCoordinateSubline(leftPadding, wid, dataX, dataY, dataZ, "", "", canTeleport);
                                    rowSpecs.add(new LookupResultUi.DetailRowSpec(uiPrefix, parsedMessage, Collections.emptyList(), null, coordSubline));
                                }
                                else {
                                    Chat.sendComponent(player, chatPrefix, parsedMessage);
                                    Chat.sendComponent(player, chatCoord);
                                }
                                PluginChannelListener.getInstance().sendMessageData(player, time, dplayer, message, true, dataX, dataY, dataZ, wid);
                            }
                        }
                        else if (LookupActions.isInventoryLookup(actions)) {
                            for (String[] data : lookupList) {
                                if (!senderConnection.isConnected()) {
                                    return;
                                }
                                int time = Integer.parseInt(data[0]);
                                String dplayer = data[1];
                                int dtype = Integer.parseInt(data[5]);
                                int ddata = Integer.parseInt(data[6]);
                                int daction = Integer.parseInt(data[7]);
                                int amount = Integer.parseInt(data[10]);
                                int wid = Integer.parseInt(data[9]);
                                int dataX = Integer.parseInt(data[2]);
                                int dataY = Integer.parseInt(data[3]);
                                int dataZ = Integer.parseInt(data[4]);
                                EntityDisplayLocation entityLocation = entityDisplayLocations.get(data);
                                if (entityLocation != null) {
                                    wid = entityLocation.worldId;
                                    dataX = entityLocation.x;
                                    dataY = entityLocation.y;
                                    dataZ = entityLocation.z;
                                }
                                String rbd = MaterialUtils.rolledBack(Integer.parseInt(data[8]), true) == 1 ? Color.STRIKETHROUGH : "";
                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                Material blockType = ItemUtils.itemFilter(MaterialUtils.getType(dtype), (Integer.parseInt(data[13]) == 0));
                                String dname = StringUtils.nameFilter(blockType.name().toLowerCase(Locale.ROOT), ddata);
                                byte[] metadata = data[11] == null ? null : data[11].getBytes(StandardCharsets.ISO_8859_1);
                                String itemTooltip = ItemUtils.getEnchantments(metadata, dtype, amount);
                                RollbackUtil.ContainerItem containerItem = ItemUtils.decodeContainerItem(metadata, dtype, amount);
                                Integer slot = (containerItem != null && containerItem.armorStand() && containerItem.slot() >= 0) ? Integer.valueOf(containerItem.slot()) : null;
                                String faceData = containerItem != null ? containerItem.faceData() : null;
                                String dataText = (faceData != null && !faceData.isEmpty()) ? faceData : (ddata != 0 ? Integer.toString(ddata) : null);
                                String storedBlockName = MaterialUtils.getBlockName(dtype);
                                String tooltipType = ChatUtils.normalizeTooltipType(storedBlockName != null && !storedBlockName.isEmpty() ? storedBlockName : dname);
                                String tooltip = ChatUtils.buildDetailsTooltip(itemTooltip, tooltipType, slot, dataText, !rbd.isEmpty());
                                Integer itemId = makeGivableLookupItem(metadata, dtype, amount, blockType);

                                String selector = Selector.FIRST;
                                String tag = Color.WHITE + "-";
                                boolean added = ItemTransactionActions.getInventoryActionId(daction) == ItemTransactionActions.ADD;
                                selector = added ? Selector.FIRST : Selector.SECOND;
                                tag = added ? Color.GREEN + "+" : Color.RED + "-";

                                String coordinateInfo = entityLocation == null ? "" : entityLocation.getOriginTooltip();
                                String chatRow = timeago + " " + tag + " " + Phrase.build(Phrase.LOOKUP_CONTAINER, Color.DARK_AQUA + rbd + dplayer + Color.WHITE + rbd, "x" + amount, ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + coordinateInfo + ChatUtils.filterComponent(canGive, ChatUtils.createGiveItemComponent(Color.GREY + "(↓)", command.getName(), itemId)) + Color.WHITE, selector);
                                if (dialogMode) {
                                    chatLines.add(LookupResultUi.ChatLine.component(chatRow));
                                    String uiRow = timeago + " " + tag + " " + Phrase.build(Phrase.LOOKUP_CONTAINER, Color.DARK_AQUA + rbd + Chat.escapeComponentTags(dplayer) + Color.WHITE + rbd, "x" + amount, ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + coordinateInfo + Color.WHITE, selector);
                                    LookupResultUi.GiveItemSpec giveSpec = (canGive && itemId != null) ? new LookupResultUi.GiveItemSpec(itemId.intValue(), dname) : null;
                                    rowSpecs.add(new LookupResultUi.DetailRowSpec(uiRow, null, Collections.emptyList(), giveSpec));
                                }
                                else {
                                    Chat.sendComponent(player, chatRow);
                                }
                                PluginChannelListener.getInstance().sendData(player, time, Phrase.LOOKUP_CONTAINER, selector, dplayer, dname, amount, dataX, dataY, dataZ, wid, rbd, true, tag.contains("+"));
                            }
                        }
                        else {
                            for (String[] data : lookupList) {
                                if (!senderConnection.isConnected()) {
                                    return;
                                }
                                int drb = Integer.parseInt(data[8]);
                                String rbd = "";
                                if (MaterialUtils.rolledBack(drb, actions.contains(LookupActions.ITEM)) == 1) {
                                    rbd = Color.STRIKETHROUGH;
                                }

                                int time = Integer.parseInt(data[0]);
                                String dplayer = data[1];
                                int dataX = Integer.parseInt(data[2]);
                                int dataY = Integer.parseInt(data[3]);
                                int dataZ = Integer.parseInt(data[4]);
                                int dtype = Integer.parseInt(data[5]);
                                int ddata = Integer.parseInt(data[6]);
                                int daction = Integer.parseInt(data[7]);
                                boolean entityInteraction = data[13] != null && Integer.parseInt(data[13]) == InventorySources.ENTITY_INTERACTION;
                                boolean placedEntitySpawn = daction == LookupActions.ENTITY_SPAWN && EntitySpawnTracking.isPlacedEntityType(EntityUtils.getEntityType(dtype));
                                boolean placedEntityKill = daction == LookupActions.ENTITY_KILL && EntitySpawnTracking.isPlacedEntityType(EntityUtils.getEntityType(dtype));
                                int wid = Integer.parseInt(data[9]);
                                int amount = Integer.parseInt(data[10]);
                                EntityDisplayLocation entityLocation = entityDisplayLocations.get(data);
                                if (entityLocation != null) {
                                    wid = entityLocation.worldId;
                                    dataX = entityLocation.x;
                                    dataY = entityLocation.y;
                                    dataZ = entityLocation.z;
                                }
                                String tag = Color.WHITE + "-";

                                String timeago = ChatUtils.getTimeSince(time, unixtimestamp, true);
                                String leftPadding = computeLeftPadding(time, unixtimestamp);

                                String dname = "";
                                boolean isPlayer = false;
                                if (entityInteraction) {
                                    dname = EntityInteractionLookup.entityName(dtype);
                                }
                                else if ((daction == LookupActions.ENTITY_KILL || daction == LookupActions.ENTITY_SPAWN) && !actions.contains(LookupActions.ITEM) && amount == -1) {
                                    if (daction == LookupActions.ENTITY_KILL && dtype == 0) {
                                        dname = UserStatement.getName(connection, ddata);
                                        isPlayer = true;
                                    }
                                    else {
                                        dname = EntityUtils.getEntityType(dtype).name();
                                    }
                                }
                                else {
                                    dname = MaterialUtils.getBlockDisplayName(dtype, ddata);
                                }
                                if (!isPlayer && dname.indexOf(':') < 0) {
                                    dname = dname.toLowerCase(Locale.ROOT);
                                }
                                dname = stripMinecraftNamespace(dname);

                                Phrase phrase = Phrase.LOOKUP_BLOCK;
                                String selector = Selector.FIRST;
                                String action = "a:block";
                                if (actions.contains(LookupActions.CONTAINER) || actions.contains(LookupActions.INSPECT_CONTAINER) || actions.contains(LookupActions.ITEM) || amount > -1) {
                                    byte[] metadata = data[11] == null ? null : data[11].getBytes(StandardCharsets.ISO_8859_1);
                                    String itemTooltip = ItemUtils.getEnchantments(metadata, dtype, amount);
                                    RollbackUtil.ContainerItem containerItem = ItemUtils.decodeContainerItem(metadata, dtype, amount);
                                    Integer slot = (containerItem != null && containerItem.armorStand() && containerItem.slot() >= 0) ? Integer.valueOf(containerItem.slot()) : null;
                                    String faceData = containerItem != null ? containerItem.faceData() : null;
                                    String dataText = (faceData != null && !faceData.isEmpty()) ? faceData : (ddata != 0 ? Integer.toString(ddata) : null);
                                    String storedBlockName = MaterialUtils.getBlockName(dtype);
                                    String tooltipType = ChatUtils.normalizeTooltipType(storedBlockName != null && !storedBlockName.isEmpty() ? storedBlockName : dname);
                                    String tooltip = ChatUtils.buildDetailsTooltip(itemTooltip, tooltipType, slot, dataText, !rbd.isEmpty());
                                    Integer itemId = makeGivableLookupItem(metadata, dtype, amount, ItemUtils.itemFilter(MaterialUtils.getType(dtype), true));

                                    if (daction == ItemTransactionActions.DROP || daction == ItemTransactionActions.PICKUP) {
                                        phrase = Phrase.LOOKUP_ITEM; // {picked up|dropped}
                                        selector = (daction != ItemTransactionActions.DROP ? Selector.FIRST : Selector.SECOND);
                                        tag = (daction != ItemTransactionActions.DROP ? Color.GREEN + "+" : Color.RED + "-");
                                        action = "a:item";
                                    }
                                    else if (daction == ItemTransactionActions.REMOVE_ENDER || daction == ItemTransactionActions.ADD_ENDER) {
                                        phrase = Phrase.LOOKUP_STORAGE; // {deposited|withdrew}
                                        selector = (daction != ItemTransactionActions.REMOVE_ENDER ? Selector.FIRST : Selector.SECOND);
                                        tag = (daction != ItemTransactionActions.REMOVE_ENDER ? Color.RED + "-" : Color.GREEN + "+");
                                        action = "a:item";
                                    }
                                    else if (daction == ItemTransactionActions.THROW || daction == ItemTransactionActions.SHOOT) {
                                        phrase = Phrase.LOOKUP_PROJECTILE; // {threw|shot}
                                        selector = (daction != ItemTransactionActions.SHOOT ? Selector.FIRST : Selector.SECOND);
                                        tag = Color.RED + "-";
                                        action = "a:item";
                                    }
                                    else {
                                        phrase = Phrase.LOOKUP_CONTAINER; // {added|removed}
                                        boolean added = daction == ItemTransactionActions.ADD || (daction != ItemTransactionActions.REMOVE
                                                && ItemTransactionActions.getInventoryActionId(daction) == ItemTransactionActions.ADD);
                                        selector = added ? Selector.FIRST : Selector.SECOND;
                                        tag = added ? Color.GREEN + "+" : Color.RED + "-";
                                        action = "a:container";
                                    }

                                    String chatRow = timeago + " " + tag + " " + Phrase.build(phrase, Color.DARK_AQUA + rbd + dplayer + Color.WHITE + rbd, "x" + amount, ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + ChatUtils.filterComponent(canGive, ChatUtils.createGiveItemComponent(Color.GREY + "(↓)", command.getName(), itemId)) + Color.WHITE, selector);
                                    if (dialogMode) {
                                        chatLines.add(LookupResultUi.ChatLine.component(chatRow));
                                        String uiRow = timeago + " " + tag + " " + Phrase.build(phrase, Color.DARK_AQUA + rbd + Chat.escapeComponentTags(dplayer) + Color.WHITE + rbd, "x" + amount, ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + Color.WHITE, selector);
                                        LookupResultUi.GiveItemSpec giveSpec = (canGive && itemId != null) ? new LookupResultUi.GiveItemSpec(itemId.intValue(), dname) : null;
                                        rowSpecs.add(new LookupResultUi.DetailRowSpec(uiRow, null, Collections.emptyList(), giveSpec));
                                    }
                                    else {
                                        Chat.sendComponent(player, chatRow);
                                    }
                                }
                                else {
                                    if (entityInteraction) {
                                        phrase = Phrase.LOOKUP_ENTITY_INTERACTION;
                                        selector = EntityInteractionLookup.actionSelector(ddata);
                                        action = "a:click";
                                    }
                                    else if (daction == LookupActions.ENTITY_SPAWN) {
                                        phrase = placedEntitySpawn ? Phrase.LOOKUP_BLOCK : Phrase.LOOKUP_ENTITY_SPAWN;
                                        selector = Selector.FIRST;
                                        tag = Color.GREEN + "+";
                                        action = placedEntitySpawn ? "a:block" : "a:spawn";
                                    }
                                    else if (daction == LookupActions.INTERACTION || daction == LookupActions.ENTITY_KILL) {
                                        if (placedEntityKill) {
                                            phrase = Phrase.LOOKUP_BLOCK;
                                            selector = Selector.SECOND;
                                            tag = Color.RED + "-";
                                            action = "a:block";
                                        }
                                        else {
                                            phrase = Phrase.LOOKUP_INTERACTION; // {clicked|killed}
                                            selector = (daction != LookupActions.ENTITY_KILL ? Selector.FIRST : Selector.SECOND);
                                            tag = (daction != LookupActions.ENTITY_KILL ? Color.WHITE + "-" : Color.RED + "-");
                                            action = (daction == LookupActions.INTERACTION ? "a:click" : "a:kill");
                                        }
                                    }
                                    else {
                                        phrase = Phrase.LOOKUP_BLOCK; // {placed|broke}
                                        selector = (daction != LookupActions.BLOCK_BREAK ? Selector.FIRST : Selector.SECOND);
                                        tag = (daction != LookupActions.BLOCK_BREAK ? Color.GREEN + "+" : Color.RED + "-");
                                    }

                                    String tooltipType;
                                    if (isPlayer) {
                                        tooltipType = "minecraft:player";
                                    }
                                    else if (entityInteraction || ((daction == LookupActions.ENTITY_KILL || daction == LookupActions.ENTITY_SPAWN) && !actions.contains(LookupActions.ITEM) && amount == -1)) {
                                        tooltipType = EntityInteractionLookup.entityTooltipType(dtype);
                                    }
                                    else {
                                        String storedBlockName = MaterialUtils.getBlockName(dtype);
                                        tooltipType = ChatUtils.normalizeTooltipType(storedBlockName != null && !storedBlockName.isEmpty() ? storedBlockName : dname);
                                    }
                                    String blockData = (data.length > 12 && data[12] != null && !data[12].isEmpty()) ? data[12] : null;
                                    boolean nonEntityBlock = !entityInteraction && daction != LookupActions.ENTITY_KILL && daction != LookupActions.ENTITY_SPAWN;
                                    String dataText = blockData != null ? blockData : (nonEntityBlock && ddata > 0 ? Integer.toString(ddata) : null);
                                    String tooltip = ChatUtils.buildDetailsTooltip(null, tooltipType, null, dataText, !rbd.isEmpty());
                                    String chatRow = timeago + " " + tag + " " + Phrase.build(phrase, Color.DARK_AQUA + rbd + dplayer + Color.WHITE + rbd, ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + Color.WHITE, selector);
                                    if (dialogMode) {
                                        chatLines.add(LookupResultUi.ChatLine.component(chatRow));
                                        String uiRow = timeago + " " + tag + " " + Phrase.build(phrase, Color.DARK_AQUA + rbd + Chat.escapeComponentTags(dplayer) + Color.WHITE + rbd, ChatUtils.createTooltip(Color.DARK_AQUA + rbd + dname, tooltip) + Color.WHITE, selector);
                                        rowSpecs.add(new LookupResultUi.DetailRowSpec(uiRow, null, Collections.emptyList(), null));
                                    }
                                    else {
                                        Chat.sendComponent(player, chatRow);
                                    }
                                }

                                boolean added = tag.contains("+");
                                int packetAmount = amount >= 0 ? amount : (added ? 1 : -1);
                                PluginChannelListener.getInstance().sendData(player, time, phrase, selector, dplayer, dname, packetAmount, dataX, dataY, dataZ, wid, rbd, action.equals("a:container"), added);
                                action = (actions.size() == 0 ? " (" + action + ")" : "");
                                String coordinates = ChatUtils.getCoordinates(command.getName(), wid, dataX, dataY, dataZ, true, true);
                                String coordinateInfo = entityLocation == null ? "" : entityLocation.getOriginTooltip();
                                String chatCoord = Color.WHITE + leftPadding + Color.GREY + "^ " + coordinates + Color.GREY + Color.ITALIC + action + coordinateInfo;
                                if (dialogMode) {
                                    chatLines.add(LookupResultUi.ChatLine.component(chatCoord));
                                    int lastIndex = rowSpecs.size() - 1;
                                    if (lastIndex >= 0) {
                                        UiBodyLine coordSubline = buildCoordinateSubline(leftPadding, wid, dataX, dataY, dataZ, action, coordinateInfo, canTeleport);
                                        rowSpecs.set(lastIndex, rowSpecs.get(lastIndex).withSubline(coordSubline));
                                    }
                                }
                                else {
                                    Chat.sendComponent(player, chatCoord);
                                }
                            }
                        }
                        int total_pages = (int) Math.ceil(rows / (displayResults + 0.0));
                        if (rows > displayResults && senderConnection.isConnected()) {
                            if (actions.contains(LookupActions.CHAT) || actions.contains(LookupActions.COMMAND) || actions.contains(LookupActions.USERNAME) || LookupActions.isInventoryLookup(actions)) {
                                if (dialogMode) {
                                    chatLines.add(LookupResultUi.ChatLine.plain("-----"));
                                }
                                else {
                                    Chat.sendMessage(player, "-----");
                                }
                            }
                            String pageNav = ChatUtils.getPageNavigation(command.getName(), page, total_pages);
                            if (dialogMode) {
                                chatLines.add(LookupResultUi.ChatLine.component(pageNav));
                            }
                            else {
                                Chat.sendComponent(player, pageNav);
                            }
                        }
                        if (dialogMode && senderConnection.isConnected()) {
                            Player targetPlayer = (Player) player;
                            StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : request;
                            LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () ->
                                    LookupResultUi.showStandardResults(targetPlayer, commandLabel, sessionReq, savedEntry, sessionGeneration, requestSeq, null, page, displayResults, Math.max(1, total_pages), rowSpecs, chatLines, sourceDraft),
                                    null);
                        }
                    }
                    else if (rows > 0 || (outputMode == LookupOutputMode.SUMMARY && recordRows > 0)) {
                        if (!senderConnection.isConnected()) {
                            return;
                        }
                        LookupSessionStore.Session savedEntry = saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                        claim.close();
                        if (dialogMode) {
                            Player targetPlayer = (Player) player;
                            StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : request;
                            LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () ->
                                    LookupResultUi.showNoResults(targetPlayer, commandLabel, sessionReq, savedEntry, sessionGeneration, true, sourceDraft),
                                    null);
                        }
                        else {
                            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS_PAGE, Selector.FIRST));
                        }
                    }
                    else {
                        if (!senderConnection.isConnected()) {
                            return;
                        }
                        LookupSessionStore.Session savedEntry = saveSession(scopedWorldId, rowData, cursor, entityContainerId, oldestResultTime);
                        claim.close();
                        if (dialogMode) {
                            Player targetPlayer = (Player) player;
                            StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : request;
                            LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () ->
                                    LookupResultUi.showNoResults(targetPlayer, commandLabel, sessionReq, savedEntry, sessionGeneration, false, sourceDraft),
                                    null);
                        }
                        else {
                            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS));
                        }
                    }
                }
                else {
                    if (senderConnection.isConnected()) {
                        claim.close();
                        deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.USER_NOT_FOUND, baduser));
                    }
                }
            }
        }
        catch (Lookup.QueryFailure failure) {
            if (failure.getCause() != null) {
                Database.reportDatabaseFailure(failure.getCause());
            }
            sendLookupBusy();
        }
        catch (Exception failure) {
            if (failure instanceof SQLException) {
                Database.reportDatabaseFailure(failure);
            }
            else {
                ErrorReporter.report(failure);
            }
            sendLookupBusy();
        }
        finally {
            if (summaryLookup) {
                SUMMARY_LOOKUP_ACTIVE.set(false);
            }
        }
    }

    private void sendLookupBusy() {
        if (senderConnection.isConnected()) {
            deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.DATABASE_BUSY));
        }
    }

    private void sendLookupThrottled() {
        if (senderConnection.isConnected()) {
            deliverError(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.COMMAND_THROTTLED));
        }
    }

    private void deliverError(String message) {
        if (dialogMode) {
            Player targetPlayer = (Player) player;
            UiFilterDraft fallbackDraft = request.filters.slimefunId != null ? null
                    : sourceDraft != null ? sourceDraft : LookupBuilderUi.draftFromRequest(request);
            LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () -> {
                if (sourceDraft != null && request.filters.slimefunId == null) {
                    LookupBuilderUi.open(targetPlayer, commandLabel, sourceDraft, message);
                }
                else {
                    LookupResultUi.showErrorCard(targetPlayer, commandLabel, message, fallbackDraft);
                }
            }, null);
        }
        else {
            Chat.sendMessage(player, message);
        }
    }

    private UiBodyLine buildCoordinateSubline(String leftPadding, int wid, int dataX, int dataY, int dataZ, String actionSuffix, String coordinateInfo, boolean canTeleport) {
        String safePad = leftPadding == null ? "  " : leftPadding;
        String worldName = WorldUtils.getWorldName(wid);
        String coordsDisplay = "(x" + dataX + "/y" + dataY + "/z" + dataZ + "/" + worldName + ")";
        String safeAction = actionSuffix == null ? "" : actionSuffix;
        String safeCoordInfo = coordinateInfo == null ? "" : coordinateInfo;
        String trailing = safeAction + safeCoordInfo;
        if (!canTeleport) {
            return UiBodyLine.of(Color.WHITE + safePad + Color.GREY + "^ " + Color.ITALIC + coordsDisplay + trailing);
        }
        DecimalFormat decimalFormat = COORDINATE_DECIMAL_FORMAT.get();
        double tx = dataX + 0.50;
        double tz = dataZ + 0.50;
        String teleportCmd = "/" + commandLabel + " teleport wid:" + wid + " " + decimalFormat.format(tx) + " " + dataY + " " + decimalFormat.format(tz);
        UiInlineAction coordAction = UiInlineAction.of(
                Color.GREY + Color.ITALIC + coordsDisplay,
                Color.GREY + StringUtils.hoverCommandFilter(teleportCmd),
                UiAction.callback((clicker, ignored) -> TeleportCommand.teleportFromUi(clicker, commandLabel, wid, tx, dataY, tz)));
        String suffixMarkup = trailing.isEmpty() ? null : Color.GREY + Color.ITALIC + trailing;
        return UiBodyLine.of(Color.WHITE + safePad + Color.GREY + "^ ", null, Collections.singletonList(coordAction), suffixMarkup);
    }

    static boolean matchesSlimefunId(String[] row, String expectedId) {
        if (row == null || row.length <= 11 || row[11] == null || expectedId == null) {
            return false;
        }
        try {
            int type = Integer.parseInt(row[5]);
            int amount = Integer.parseInt(row[10]);
            ItemStack item = ItemUtils.getItemStack(row[11].getBytes(StandardCharsets.ISO_8859_1), type, amount);
            return item != null && item.hasItemMeta()
                    && net.coreprotect.utility.SlimefunItemId.matches(item.getItemMeta(), expectedId);
        }
        catch (NumberFormatException e) {
            throw new IllegalStateException("Invalid item lookup row", e);
        }
    }

    static Integer makeGivableLookupItem(byte[] metadata, int dtype, int amount, Material fallbackMaterial) {
        ItemStack item = ItemUtils.getItemStack(metadata, dtype, amount);
        if (item == null && fallbackMaterial != null && !BlockUtils.isAir(fallbackMaterial) && fallbackMaterial.isItem() && amount > 0) {
            item = new ItemStack(fallbackMaterial, amount);
        }
        return ItemUtils.makeGivableItem(item);
    }

    private LookupSessionStore.Session saveSession(int scopedWorldId, Long[] rowData, LookupCursor cursor, Integer entityContainerId, long oldestResultTime) {
        if (!senderConnection.isConnected()) {
            return null;
        }
        String name = ConfigHandler.sessionIdentity(player);
        long updatedAt = ConfigHandler.nextSessionTimestamp();
        StandardLookupRequest sessionRequest = request.forSession(scopedWorldId);
        LookupCommand.rememberExplicitCoordinates(sessionRequest, request);
        LookupSession session = new LookupSession(sessionRequest, rowData, cursor, updatedAt, entityContainerId, oldestResultTime);
        LookupThrottle.publish(name, () -> {
            if (previousSession == null) {
                if (!ConfigHandler.lookupSessionStore().putIfCurrent(sessionGeneration, name, session, entityContainerId, updatedAt)) {
                    return;
                }
            }
            else if (expectedStoreEntry != null) {
                if (!ConfigHandler.lookupSessionStore().replaceIfCurrent(sessionGeneration, name, expectedStoreEntry, session, entityContainerId, updatedAt)) {
                    return;
                }
            }
            else if (ConfigHandler.lookupSessions.get(name) != previousSession
                    || !ConfigHandler.lookupSessionStore().putIfCurrent(sessionGeneration, name, session, entityContainerId, updatedAt)) {
                return;
            }
            ConfigHandler.lookupSessions.put(name, session);
            ConfigHandler.lookupType.put(name, LookupSession.STANDARD_LOOKUP);
            if (request.filters.actions.contains(LookupActions.INSPECT_CONTAINER)) {
                if (entityContainerId != null) {
                    ConfigHandler.lookupEntityContainer.put(name, entityContainerId);
                }
                else {
                    ConfigHandler.lookupEntityContainer.remove(name);
                }
            }
        });
        return ConfigHandler.lookupSessionStore().get(name);
    }

    private void outputRowCount(long rows, LookupSessionStore.Session savedEntry) {
        if (dialogMode) {
            Player targetPlayer = (Player) player;
            StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : request;
            LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () ->
                    LookupResultUi.showCount(targetPlayer, commandLabel, sessionReq, savedEntry, sessionGeneration, requestSeq, rows, sourceDraft),
                    null);
            return;
        }
        String formattedRows = NumberFormat.getInstance().format(rows);
        Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.LOOKUP_ROWS_FOUND, formattedRows, rows == 1 ? Selector.FIRST : Selector.SECOND));
    }

    private void outputSummary(Connection connection, List<LookupSummaryRow> summaryRows, long totalRows, long recordRows, LookupSessionStore.Session savedEntry) {
        if (summaryRows.isEmpty()) {
            if (request.page == 1 && recordRows > 0) {
                outputRowCount(recordRows, savedEntry);
            }
            else if (dialogMode) {
                Player targetPlayer = (Player) player;
                StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : request;
                LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () ->
                        LookupResultUi.showNoResults(targetPlayer, commandLabel, sessionReq, savedEntry, sessionGeneration, true, sourceDraft),
                        null);
            }
            else {
                Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_RESULTS_PAGE, Selector.FIRST));
            }
            return;
        }

        NumberFormat numberFormat = NumberFormat.getInstance();
        String rowsFound = Phrase.build(Phrase.LOOKUP_ROWS_FOUND, numberFormat.format(recordRows), recordRows == 1 ? Selector.FIRST : Selector.SECOND);
        String headerChat = Color.WHITE + "----- " + Color.DARK_AQUA + "CoreProtect" + Color.WHITE + " | " + Color.DARK_AQUA + rowsFound + Color.WHITE + " -----";
        List<LookupResultUi.ChatLine> chatLines = dialogMode ? new ArrayList<>() : null;
        List<LookupResultUi.DetailRowSpec> rowSpecs = dialogMode ? new ArrayList<>() : null;
        if (dialogMode) {
            chatLines.add(LookupResultUi.ChatLine.plain(headerChat));
        }
        else {
            Chat.sendMessage(player, headerChat);
        }
        for (LookupSummaryRow row : summaryRows) {
            if (!senderConnection.isConnected()) {
                return;
            }
            String userName = UserStatement.getName(connection, row.getUserId());
            if (userName == null || userName.isEmpty()) {
                userName = "unknown";
            }

            String materialName = MaterialUtils.getBlockDisplayName(row.getMaterialId(), 0);
            if (materialName == null || materialName.isEmpty()) {
                materialName = MaterialUtils.getBlockNameShort(row.getMaterialId());
            }
            if (materialName == null || materialName.isEmpty()) {
                materialName = "#" + row.getMaterialId();
            }
            materialName = stripMinecraftNamespace(materialName);

            long removedAmount = row.getRemovedAmount();
            long placedAmount = row.getPlacedAmount();
            long netAmount = row.getAmount();
            String formattedNetAmount = (netAmount >= 0 ? "+" : "") + numberFormat.format(netAmount);
            String chatRow = Color.DARK_AQUA + userName + Color.WHITE + ": " + Color.RED + "-" + numberFormat.format(removedAmount)
                    + Color.GREY + " / " + Color.GREEN + "+" + numberFormat.format(placedAmount) + Color.WHITE + " = " + formattedNetAmount
                    + Color.WHITE + " " + Color.DARK_AQUA + materialName + Color.WHITE;
            if (dialogMode) {
                chatLines.add(LookupResultUi.ChatLine.component(chatRow));
                String uiRow = Color.DARK_AQUA + Chat.escapeComponentTags(userName) + Color.WHITE + ": " + Color.RED + "-" + numberFormat.format(removedAmount)
                        + Color.GREY + " / " + Color.GREEN + "+" + numberFormat.format(placedAmount) + Color.WHITE + " = " + formattedNetAmount
                        + Color.WHITE + " " + Color.DARK_AQUA + Chat.escapeComponentTags(materialName) + Color.WHITE;
                rowSpecs.add(new LookupResultUi.DetailRowSpec(uiRow, null, Collections.emptyList(), null));
            }
            else {
                Chat.sendComponent(player, chatRow);
            }
        }

        int totalPages = totalRows > request.pageSize ? (int) Math.ceil(totalRows / (request.pageSize + 0.0)) : 1;
        if (totalRows > request.pageSize && senderConnection.isConnected()) {
            String pageNav = ChatUtils.getPageNavigation(command.getName(), request.page, totalPages);
            if (dialogMode) {
                chatLines.add(LookupResultUi.ChatLine.component(pageNav));
            }
            else {
                Chat.sendComponent(player, pageNav);
            }
        }
        if (dialogMode && senderConnection.isConnected()) {
            Player targetPlayer = (Player) player;
            StandardLookupRequest sessionReq = savedEntry != null ? savedEntry.request() : request;
            LookupResultUi.deliverToEntityThread(targetPlayer, requestSeq, uiFlag, () ->
                    LookupResultUi.showStandardResults(targetPlayer, commandLabel, sessionReq, savedEntry, sessionGeneration, requestSeq, null, request.page, request.pageSize, Math.max(1, totalPages), rowSpecs, chatLines, sourceDraft),
                    null);
        }
    }

    static String stripMinecraftNamespace(String name) {
        return name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
    }

    private static String computeLeftPadding(int time, int now) {
        String formatted = ChatUtils.getTimeSince(time, now, false);
        int digits = 0;
        for (int i = 0; i < formatted.length(); i++) {
            char character = formatted.charAt(i);
            if (character >= '0' && character <= '9') {
                digits++;
            }
        }
        int width = 50 + digits * 6;
        return width % 4 == 0 ? " ".repeat(width / 4) : Color.BOLD + " ".repeat(10) + Color.WHITE + " ".repeat((width - 50) / 4);
    }

    private static int trackingRowId(String[] data) {
        if (data.length > 14 && data[13] != null && data[14] != null) {
            int source = Integer.parseInt(data[13]);
            if (source == InventorySources.ENTITY_CONTAINER || source == InventorySources.ENTITY_INTERACTION) {
                return Integer.parseInt(data[14]);
            }
        }
        if (data.length > 7 && data[6] != null && data[7] != null && Integer.parseInt(data[7]) == LookupActions.ENTITY_SPAWN) {
            return Integer.parseInt(data[6]);
        }
        return 0;
    }

    private static EntityDisplayLocation resolveEntityDisplayLocation(String[] data, Map<Integer, EntitySpawnRecord> records, Map<UUID, Location> loadedLocations) {
        int trackingRowId = trackingRowId(data);
        if (trackingRowId == 0 || data.length <= 14) {
            return null;
        }

        EntitySpawnRecord record = records.get(trackingRowId);
        if (record == null) {
            return null;
        }

        int currentWorldId = record.getWorldId();
        int currentX = (int) Math.floor(record.getX());
        int currentY = (int) Math.floor(record.getY());
        int currentZ = (int) Math.floor(record.getZ());
        Location loadedLocation = loadedLocations.get(record.getUuid());
        if (loadedLocation != null && loadedLocation.getWorld() != null) {
            currentWorldId = WorldUtils.getWorldId(loadedLocation.getWorld().getName());
            currentX = loadedLocation.getBlockX();
            currentY = loadedLocation.getBlockY();
            currentZ = loadedLocation.getBlockZ();
        }

        boolean interactionOrigin = data[13] != null && Integer.parseInt(data[13]) == InventorySources.ENTITY_INTERACTION;
        return new EntityDisplayLocation(currentWorldId, currentX, currentY, currentZ, Integer.parseInt(data[9]), Integer.parseInt(data[2]), Integer.parseInt(data[3]), Integer.parseInt(data[4]), interactionOrigin);
    }

    private static final class EntityDisplayLocation {
        private final int worldId;
        private final int x;
        private final int y;
        private final int z;
        private final int originWorldId;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final boolean interactionOrigin;

        private EntityDisplayLocation(int worldId, int x, int y, int z, int originWorldId, int originX, int originY, int originZ, boolean interactionOrigin) {
            this.worldId = worldId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.originWorldId = originWorldId;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.interactionOrigin = interactionOrigin;
        }

        private String getOriginTooltip() {
            if (worldId == originWorldId && x == originX && y == originY && z == originZ) {
                return "";
            }
            Phrase originPhrase = interactionOrigin ? Phrase.LOOKUP_ENTITY_INTERACTION_ORIGIN : Phrase.LOOKUP_ENTITY_ORIGIN;
            return ChatUtils.getCoordinateTooltip(originWorldId, originX, originY, originZ, Phrase.build(originPhrase), true);
        }
    }
}
