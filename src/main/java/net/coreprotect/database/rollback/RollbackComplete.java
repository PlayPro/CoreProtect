package net.coreprotect.database.rollback;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

import net.coreprotect.CoreProtect;
import net.coreprotect.command.ui.RollbackReviewUi;
import net.coreprotect.command.ui.UiBodyLine;
import net.coreprotect.command.ui.UiContext;
import net.coreprotect.command.ui.UiDeliveryMode;
import net.coreprotect.command.ui.UiFlag;
import net.coreprotect.command.ui.UiScope;
import net.coreprotect.command.ui.UiTokenStore;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.model.rollback.SavedRollbackEntry;
import net.coreprotect.model.rollback.SavedRollbackStore;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Util;

public class RollbackComplete {

    public static void output(CommandSender user, Location location, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, String timeString, Integer chunkCount, Double seconds, Integer itemCount, Integer blockCount, Integer entityCount, int rollbackType, Integer[] radius, boolean verbose, boolean restrictWorld, int preview) {
        output(user, location, checkUsers, restrictList, excludeList, excludeUserList, actionList, timeString, chunkCount, seconds, itemCount,
                blockCount, entityCount, rollbackType, radius, verbose, restrictWorld, preview, null);
    }

    public static void output(CommandSender user, Location location, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, String timeString, Integer chunkCount, Double seconds, Integer itemCount, Integer blockCount, Integer entityCount, int rollbackType, Integer[] radius, boolean verbose, boolean restrictWorld, int preview, SavedRollbackEntry expectedEntry) {
        try {
            long requestSeq = UiContext.requestSeq();
            if (preview == 2) {
                if (user instanceof Player && UiDeliveryMode.resolve(user, false) == UiDeliveryMode.DIALOG) {
                    Player player = (Player) user;
                    CoreProtect plugin = CoreProtect.getInstance();
                    if (plugin != null && plugin.isEnabled()) {
                        UiFlag capturedFlag = UiContext.current();
                        Util.SenderConnection senderConnection = Util.captureSenderConnection(player);
                        RollbackReviewUi.SummaryData cancelledSummary = new RollbackReviewUi.SummaryData(
                                preview,
                                rollbackType,
                                Phrase.build(Phrase.PREVIEW_CANCELLED),
                                List.of(UiBodyLine.of(Color.WHITE + Phrase.build(Phrase.PREVIEW_CANCELLED))),
                                location,
                                checkUsers,
                                radius,
                                restrictWorld,
                                restrictList,
                                excludeList,
                                excludeUserList,
                                actionList,
                                null);
                        Scheduler.executeEntityTask(plugin, player, () -> {
                            if (!senderConnection.isConnected() || !CoreProtectRuntime.active().isReadyForCommand()) {
                                return;
                            }
                            try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                                if ((requestSeq > 0 && !UiTokenStore.isLatestRequest(player, requestSeq)) || !RollbackReviewUi.show(player, cancelledSummary, null, 0L)) {
                                    Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_CANCELLED));
                                }
                            }
                        }, () -> Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_CANCELLED)));
                        return;
                    }
                }
                Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PREVIEW_CANCELLED));
                return;
            }

            boolean rollbackItems = preview == 1 && (expectedEntry != null && expectedEntry.target() != null
                    ? expectedEntry.target().rollbackItems : Config.getGlobal() != null && Config.getGlobal().ROLLBACK_ITEMS);
            List<String> summaryLines = buildSummaryLines(location, checkUsers, restrictList, excludeList, excludeUserList, actionList, timeString, chunkCount, seconds, itemCount, blockCount, entityCount, rollbackType, radius, verbose, restrictWorld, preview, rollbackItems);
            String users = formatUsersLabel(location, checkUsers, restrictWorld);

            if ((preview == 0 || preview == 1) && user instanceof Player && UiDeliveryMode.resolve(user, false) == UiDeliveryMode.DIALOG) {
                Player player = (Player) user;
                CoreProtect plugin = CoreProtect.getInstance();
                if (plugin != null && plugin.isEnabled()) {
                    UiFlag capturedFlag = UiContext.current();
                    Util.SenderConnection senderConnection = Util.captureSenderConnection(player);
                    long expectedGeneration = ConfigHandler.savedRollbackStore().generation();

                    String title = preview > 0
                            ? Phrase.build(Phrase.UI_PENDING_PREVIEW, rollbackType == 0 ? Selector.FIRST : Selector.SECOND)
                            : Phrase.build(Phrase.ROLLBACK_COMPLETED, Chat.escapeComponentTags(users), rollbackType == 0 ? Selector.FIRST : Selector.SECOND);

                    List<UiBodyLine> bodyLines = new ArrayList<>(summaryLines.size());
                    for (String line : summaryLines) {
                        bodyLines.add(toSummaryBodyLine(line));
                    }

                    RollbackReviewUi.SummaryData summaryData = new RollbackReviewUi.SummaryData(
                            preview,
                            rollbackType,
                            title,
                            bodyLines,
                            location,
                            checkUsers,
                            radius,
                            restrictWorld,
                            restrictList,
                            excludeList,
                            excludeUserList,
                            actionList,
                            null);

                    Scheduler.executeEntityTask(plugin, player, () -> {
                        if (!senderConnection.isConnected() || !CoreProtectRuntime.active().isReadyForCommand()) {
                            return;
                        }
                        try (UiContext.Scope ignored = UiContext.push(capturedFlag)) {
                            if ((requestSeq > 0 && !UiTokenStore.isLatestRequest(player, requestSeq))
                                    || !isCurrent(player, expectedEntry)
                                    || !RollbackReviewUi.show(player, summaryData, expectedEntry, expectedGeneration)) {
                                sendChatSummary(user, summaryLines, preview, expectedEntry);
                            }
                        }
                    }, () -> sendChatSummary(user, summaryLines, preview, expectedEntry));
                    return;
                }
            }

            sendChatSummary(user, summaryLines, preview, expectedEntry);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    private static UiBodyLine toSummaryBodyLine(String line) {
        if (line == null) {
            return UiBodyLine.of("");
        }
        int sep = line.indexOf(": ");
        int sepLen = 2;
        if (sep < 0) {
            sep = line.indexOf("：");
            sepLen = 1;
        }
        int firstQuote = line.indexOf('"');
        if (sep > 0 && sep < 40 && (firstQuote < 0 || firstQuote > sep)) {
            String key = line.substring(0, sep + 1);
            String val = line.substring(sep + sepLen).trim();
            return UiBodyLine.row(Color.GREY + Chat.escapeComponentTags(key), Color.WHITE + Chat.escapeComponentTags(val));
        }
        return UiBodyLine.of(Color.WHITE + Chat.escapeComponentTags(line));
    }

    private static boolean isCurrent(CommandSender sender, SavedRollbackEntry entry) {
        if (entry == null) {
            return false;
        }
        SavedRollbackStore store = ConfigHandler.savedRollbackStore();
        return store.resolveForCommand(sender, ConfigHandler.lastRollback) == entry.compatList()
                && store.entryFor(sender, entry.compatList()) == entry;
    }

    private static void sendChatSummary(CommandSender user, List<String> summaryLines, int preview, SavedRollbackEntry entry) {
        Chat.sendMessage(user, "-----");
        for (String line : summaryLines) {
            Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + line);
        }
        Chat.sendMessage(user, "-----");
        if (preview == 1 && entry != null && entry.isPreview()) {
            if (entry.target() != null) {
                var target = entry.target();
                Chat.sendMessage(user, Color.DARK_AQUA + UiScope.area(UiScope.targetWorld(target), target.scope.radius()));
                Chat.sendMessage(user, Color.GREY + UiScope.window(target.scope.startTime, target.scope.endTime, false));
            }
            if (isCurrent(user, entry)) {
                Chat.sendMessage(user, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.PLEASE_SELECT, "/co apply", "/co cancel"));
            }
        }
    }

    private static String formatUsersLabel(Location location, List<String> checkUsers, boolean restrictWorld) {
        StringBuilder usersBuilder = new StringBuilder();
        for (String value : checkUsers) {
            if (usersBuilder.length() == 0) {
                usersBuilder.append(value);
            }
            else {
                usersBuilder.append(", ").append(value);
            }
        }
        String users = usersBuilder.toString();
        if (users.equals("#global") && restrictWorld && location != null && location.getWorld() != null) {
            users = "#" + location.getWorld().getName();
        }
        return users;
    }

    private static List<String> buildSummaryLines(Location location, List<String> checkUsers, List<Object> restrictList, Map<Object, Boolean> excludeList, List<String> excludeUserList, List<Integer> actionList, String timeString, Integer chunkCount, Double seconds, Integer itemCount, Integer blockCount, Integer entityCount, int rollbackType, Integer[] radius, boolean verbose, boolean restrictWorld, int preview, boolean rollbackItems) {
        List<String> lines = new ArrayList<>();
        String users = formatUsersLabel(location, checkUsers, restrictWorld);

        if (preview > 0) {
            lines.add(Phrase.build(Phrase.ROLLBACK_COMPLETED, users, Selector.THIRD)); // preview
        }
        else if (rollbackType == 0) {
            lines.add(Phrase.build(Phrase.ROLLBACK_COMPLETED, users, Selector.FIRST)); // rollback
        }
        else if (rollbackType == 1) {
            lines.add(Phrase.build(Phrase.ROLLBACK_COMPLETED, users, Selector.SECOND)); // restore
        }

        if (preview == 1 || rollbackType == 0 || rollbackType == 1) {
            lines.add(Phrase.build(Phrase.ROLLBACK_TIME, timeString));
        }

        if (radius != null) {
            int worldedit = radius[7];
            if (worldedit == 0) {
                Integer rollbackRadius = radius[0];
                lines.add(Phrase.build(Phrase.ROLLBACK_RADIUS, rollbackRadius.toString(), (rollbackRadius == 1 ? Selector.FIRST : Selector.SECOND)));
            }
            else {
                lines.add(Phrase.build(Phrase.ROLLBACK_SELECTION, "#worldedit"));
            }
        }

        if (restrictWorld && radius == null) {
            if (location != null && location.getWorld() != null) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, location.getWorld().getName(), Selector.FIRST));
            }
        }

        if (LookupActions.isInventoryLookup(actionList)) {
            if (actionList.contains(ItemTransactionActions.REMOVE)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "+inventory", Selector.SECOND));
            }
            else if (actionList.contains(ItemTransactionActions.ADD)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "-inventory", Selector.SECOND));
            }
            else {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "inventory", Selector.SECOND));
            }
        }
        else if (actionList.contains(LookupActions.CONTAINER)) {
            if (actionList.contains(ItemTransactionActions.REMOVE)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "-container", Selector.SECOND));
            }
            else if (actionList.contains(ItemTransactionActions.ADD)) {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "+container", Selector.SECOND));
            }
            else {
                lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "container", Selector.SECOND));
            }
        }
        else if (actionList.contains(LookupActions.SIGN)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "sign", Selector.SECOND));
        }
        else if (actionList.contains(LookupActions.BLOCK_BREAK) && actionList.contains(LookupActions.BLOCK_PLACE)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "block", Selector.SECOND));
        }
        else if (actionList.contains(LookupActions.BLOCK_BREAK)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "-block", Selector.SECOND));
        }
        else if (actionList.contains(LookupActions.BLOCK_PLACE)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "+block", Selector.SECOND));
        }

        if (actionList.contains(LookupActions.ENTITY_KILL) && actionList.contains(LookupActions.ENTITY_SPAWN)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "kill, spawn", Selector.SECOND));
        }
        else if (actionList.contains(LookupActions.ENTITY_KILL)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "kill", Selector.SECOND));
        }
        else if (actionList.contains(LookupActions.ENTITY_SPAWN)) {
            lines.add(Phrase.build(Phrase.ROLLBACK_WORLD_ACTION, "spawn", Selector.SECOND));
        }

        if (restrictList.size() > 0) {
            StringBuilder restrictTargets = new StringBuilder();
            boolean material = false;
            boolean item = false;
            boolean entity = false;

            int targetCount = 0;
            for (Object restrictTarget : restrictList) {
                String targetName = "";

                if (restrictTarget instanceof Material) {
                    targetName = ((Material) restrictTarget).name().toLowerCase(Locale.ROOT);
                    item = (!item ? !(((Material) restrictTarget).isBlock()) : item);
                    material = true;
                }
                else if (restrictTarget instanceof String) {
                    targetName = ((String) restrictTarget).toLowerCase(Locale.ROOT);
                    material = true;
                }
                else if (restrictTarget instanceof EntityType) {
                    targetName = ((EntityType) restrictTarget).name().toLowerCase(Locale.ROOT);
                    entity = true;
                }

                if (targetCount == 0) {
                    restrictTargets.append(targetName);
                }
                else {
                    restrictTargets.append(", ").append(targetName);
                }

                targetCount++;
            }

            String targetType = Selector.THIRD;
            if (material && !item && !entity) {
                targetType = Selector.FIRST;
            }
            else if (material && item && !entity) {
                targetType = Selector.THIRD;
            }
            else if (entity && !material) {
                targetType = Selector.SECOND;
            }

            lines.add(Phrase.build(Phrase.ROLLBACK_INCLUDE, restrictTargets.toString(), Selector.FIRST, targetType, (targetCount == 1 ? Selector.FIRST : Selector.SECOND))); // include
        }

        if (excludeList.size() > 0) {
            StringBuilder excludeTargets = new StringBuilder();
            boolean material = false;
            boolean item = false;
            boolean entity = false;

            int excludeCount = 0;
            for (Map.Entry<Object, Boolean> entry : excludeList.entrySet()) {
                Object excludeTarget = entry.getKey();
                Boolean excludeTargetInternal = entry.getValue();

                // don't display default block excludes
                if (Boolean.TRUE.equals(excludeTargetInternal)) {
                    continue;
                }

                // don't display that excluded water/fire/farmland in inventory rollbacks
                if (LookupActions.isInventoryLookup(actionList)) {
                    if (excludeTarget.equals(Material.FIRE) || excludeTarget.equals(Material.WATER) || excludeTarget.equals(Material.FARMLAND)) {
                        continue;
                    }
                }

                String targetName = "";
                if (excludeTarget instanceof Material) {
                    targetName = ((Material) excludeTarget).name().toLowerCase(Locale.ROOT);
                    item = (!item ? !(((Material) excludeTarget).isBlock()) : item);
                    material = true;
                }
                else if (excludeTarget instanceof String) {
                    targetName = ((String) excludeTarget).toLowerCase(Locale.ROOT);
                    material = true;
                }
                else if (excludeTarget instanceof EntityType) {
                    targetName = ((EntityType) excludeTarget).name().toLowerCase(Locale.ROOT);
                    entity = true;
                }

                if (excludeCount == 0) {
                    excludeTargets.append(targetName);
                }
                else {
                    excludeTargets.append(", ").append(targetName);
                }

                excludeCount++;
            }

            String targetType = Selector.THIRD;
            if (material && !item && !entity) {
                targetType = Selector.FIRST;
            }
            else if (material && item && !entity) {
                targetType = Selector.THIRD;
            }
            else if (entity && !material) {
                targetType = Selector.SECOND;
            }

            if (excludeCount > 0) {
                lines.add(Phrase.build(Phrase.ROLLBACK_INCLUDE, excludeTargets.toString(), Selector.SECOND, targetType, (excludeCount == 1 ? Selector.FIRST : Selector.SECOND))); // exclude
            }
        }

        if (excludeUserList.size() > 0) {
            StringBuilder excludeUsers = new StringBuilder();

            int excludeCount = 0;
            for (String excludeUser : excludeUserList) {
                // don't display that excluded #hopper in inventory rollbacks
                if (LookupActions.isInventoryLookup(actionList)) {
                    if (excludeUser.equals("#hopper")) {
                        continue;
                    }
                }

                if (excludeCount == 0) {
                    excludeUsers.append(excludeUser);
                }
                else {
                    excludeUsers.append(", ").append(excludeUser);
                }

                excludeCount++;
            }

            if (excludeCount > 0) {
                lines.add(Phrase.build(Phrase.ROLLBACK_EXCLUDED_USERS, excludeUsers.toString(), (excludeCount == 1 ? Selector.FIRST : Selector.SECOND)));
            }
        }

        StringBuilder modifiedData = new StringBuilder();
        Integer modifyCount = 0;
        if (actionList.contains(LookupActions.INSPECT_CONTAINER)) {
            modifiedData.append(Phrase.build(Phrase.AMOUNT_ITEM, NumberFormat.getInstance().format(itemCount), (itemCount == 1 ? Selector.FIRST : Selector.SECOND)));
            modifyCount++;
        }
        else {
            if (itemCount > 0 || actionList.contains(LookupActions.CONTAINER)) {
                modifiedData.append(Phrase.build(Phrase.AMOUNT_ITEM, NumberFormat.getInstance().format(itemCount), (itemCount == 1 ? Selector.FIRST : Selector.SECOND)));
                modifyCount++;
            }

            if (entityCount > 0) {
                if (modifyCount > 0) {
                    modifiedData.append(", ");
                }
                modifiedData.append(Phrase.build(Phrase.AMOUNT_ENTITY, NumberFormat.getInstance().format(entityCount), (entityCount == 1 ? Selector.FIRST : Selector.SECOND)));
                modifyCount++;
            }

            if (blockCount > 0 || !actionList.contains(LookupActions.CONTAINER) || preview > 0) {
                if (modifyCount > 0) {
                    modifiedData.append(", ");
                }
                modifiedData.append(Phrase.build(Phrase.AMOUNT_BLOCK, NumberFormat.getInstance().format(blockCount), (blockCount == 1 ? Selector.FIRST : Selector.SECOND)));
                modifyCount++;
            }
        }

        StringBuilder modifiedDataVerbose = new StringBuilder();
        if (verbose && preview == 0 && !actionList.contains(LookupActions.ITEM)) {
            if (chunkCount > -1 && modifyCount < 3) {
                if (modifyCount > 0) {
                    modifiedData.append(", ");
                }
                modifiedData.append(Phrase.build(Phrase.AMOUNT_CHUNK, NumberFormat.getInstance().format(chunkCount), (chunkCount == 1 ? Selector.FIRST : Selector.SECOND)));
                modifyCount++;
            }
            else if (chunkCount > 1) {
                modifiedDataVerbose.append(Phrase.build(Phrase.AMOUNT_CHUNK, NumberFormat.getInstance().format(chunkCount), (chunkCount == 1 ? Selector.FIRST : Selector.SECOND)));
            }
        }

        lines.add(Phrase.build(Phrase.ROLLBACK_MODIFIED, modifiedData.toString(), (preview == 0 ? Selector.FIRST : Selector.SECOND)));
        if (preview == 1 && Rollback.includesItems(checkUsers, actionList, restrictList, excludeList, rollbackItems)) {
            lines.add(Color.GOLD + Phrase.build(Phrase.UI_NOTE_ITEMS));
        }
        if (modifiedDataVerbose.length() > 0) {
            lines.add(Phrase.build(Phrase.ROLLBACK_MODIFIED, modifiedDataVerbose.toString(), (preview == 0 ? Selector.FIRST : Selector.SECOND)));
        }

        if (preview == 0) {
            BigDecimal decimalSeconds = new BigDecimal(seconds).setScale(1, RoundingMode.HALF_EVEN);
            lines.add(Phrase.build(Phrase.ROLLBACK_LENGTH, decimalSeconds.stripTrailingZeros().toPlainString(), (decimalSeconds.doubleValue() == 1 ? Selector.FIRST : Selector.SECOND)));
        }

        return lines;
    }

}
