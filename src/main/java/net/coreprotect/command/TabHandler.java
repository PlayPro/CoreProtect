package net.coreprotect.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.util.StringUtil;

import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.model.lookup.LookupSessionStore;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.MaterialParser;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.command.parser.RollbackStateParser;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.paper.PaperAdapter;

public class TabHandler implements TabCompleter {

    private static final String[] HELP = { "reference", "inspect", "i", "rollback", "restore", "lookup", "near", "page", "purge", "teleport", "tp", "status", "stats", "version",
            "params", "users", "time", "radius", "c:", "coord:", "coords:", "location:", "action", "include", "i:", "exclude", "filter" };
    private static final String[] UI_FLAGS = { "#chat", "#ui" };
    private static final String[] PARAMS = new String[] { "user:", "time:", "radius:", "action:", "include:", "exclude:", "filter:", "#container" };
    private static final String[] ACTIONS = new String[] { "block", "+block", "-block", "click", "kill", "spawn", "+container", "-container", "container", "chat", "command", "+inventory", "-inventory", "inventory", "item", "+item", "-item", "sign", "session", "+session", "-session", "username" };
    private static final String[] NUMBERS = new String[] { "0", "1", "2", "3", "4", "5", "6", "7", "8", "9" };
    private static final String[] TIMES = new String[] { "w", "d", "h", "m", "s" };
    private static final String[] MATERIAL_PREFIXES = {
            "i:", "include:", "item:", "items:", "b:", "block:", "blocks:", "type:", "e:", "exclude:"
    };
    private static volatile List<String> materials = null;
    private final CommandRouter router;

    public TabHandler() {
        this(CommandRouter.createDefault());
    }

    TabHandler(CommandRouter router) {
        this.router = Objects.requireNonNull(router, "router");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player) || args.length == 0) {
            return null;
        }

        if (args.length == 1) {
            return getFirstLevelCompletions(sender, args[0]);
        }

        String argument0 = args[0].toLowerCase(Locale.ROOT);
        String currentArg = args[args.length - 1].toLowerCase(Locale.ROOT).trim();
        String lastArg = args.length > 1 ? args[args.length - 2].toLowerCase(Locale.ROOT).trim() : "";

        if (isUiFlagPrefix(lastArg, currentArg) && !hasLookupCommand(argument0, sender)
                && !hasUiFlag(args, args.length - 1) && canCompleteUiFlagsForSubcommand(sender, argument0)) {
            return StringUtil.copyPartialMatches(currentArg, Arrays.asList(UI_FLAGS), new ArrayList<>(UI_FLAGS.length));
        }

        if (argument0.equals("menu")) {
            return Collections.emptyList();
        }

        if (argument0.equals("help")) {
            if (args.length == 2 && sender.hasPermission("coreprotect.help")) {
                return StringUtil.copyPartialMatches(currentArg, getHelpTopics(sender), new ArrayList<>());
            }
            return Collections.emptyList();
        }

        ParamState paramState = getParamState(sender, args);
        boolean fixedNear = argument0.equals("near") && !sender.hasPermission("coreprotect.lookup");
        paramState.hasRadius |= fixedNear;

        // Handle param-specific completions
        if (isActionParam(lastArg, currentArg) && hasActionOrMaterialPermission(argument0, sender)) {
            return handleActionParamCompletions(currentArg, lastArg, argument0);
        }
        else if (isUserParam(lastArg, currentArg) && hasLookupPermission(argument0, sender)) {
            return handleUserParamCompletions(currentArg);
        }
        else if (isTimeParam(lastArg, currentArg) && hasTimePermission(argument0, sender)) {
            return handleTimeParamCompletions(currentArg, lastArg);
        }
        else if (isPageParam(lastArg, currentArg) && hasPagePermission(sender)) {
            return handlePageParamCompletions(currentArg);
        }
        else if (!fixedNear && isRadiusParam(lastArg, currentArg) && hasRadiusPermission(argument0, sender)) {
            return handleRadiusParamCompletions(currentArg, lastArg, argument0);
        }
        else if (isMaterialParam(lastArg, currentArg) && hasActionOrMaterialPermission(argument0, sender)) {
            return handleMaterialParamCompletions(currentArg, lastArg);
        }
        else if (args.length == 2) {
            return handleSecondArgCompletions(sender, argument0, args[1], paramState);
        }
        else if (args.length == 3 && argument0.equals("purge") && sender.hasPermission("coreprotect.purge")) {
            return handlePurgeThirdArgCompletions(args[1], args[2]);
        }
        else if (args.length == 4 && argument0.equals("purge") && sender.hasPermission("coreprotect.purge")
                && isBarePurgePrefix(args[1]) && isCompletedSpacedPurgeValue(args[1], args[2])) {
            return handlePurgeThirdArgCompletions(args[1], args[3]);
        }
        else if (hasLookupCommand(argument0, sender) && (!argument0.equals("l") && !argument0.equals("lookup") || !paramState.hasPage)) {
            return handleGenericLookupCompletions(argument0, currentArg, paramState);
        }
        else if (isUiFlagPrefix(lastArg, currentArg) && !hasUiFlag(args, args.length - 1) && canCompleteUiFlagsForSubcommand(sender, argument0)) {
            return StringUtil.copyPartialMatches(currentArg, Arrays.asList(UI_FLAGS), new ArrayList<>(UI_FLAGS.length));
        }

        return Arrays.asList("");
    }

    private List<String> getHelpTopics(CommandSender sender) {
        List<String> topics = new ArrayList<>(HELP.length);
        for (String topic : HELP) {
            if (canViewHelpTopic(sender, topic)) {
                topics.add(topic);
            }
        }
        return topics;
    }

    private boolean canViewHelpTopic(CommandSender sender, String topic) {
        switch (topic) {
            case "reference":
                return sender.hasPermission("coreprotect.help");
            case "inspect":
            case "i":
                return canUseSubcommand(sender, "inspect");
            case "rollback":
                return canUseSubcommand(sender, "rollback");
            case "restore":
                return canUseSubcommand(sender, "restore");
            case "lookup":
                return canUseSubcommand(sender, "lookup");
            case "near":
                return canUseSubcommand(sender, "near");
            case "page":
                return canUseSubcommand(sender, "page");
            case "purge":
                return canUseSubcommand(sender, "purge");
            case "teleport":
            case "tp":
                return canUseSubcommand(sender, "teleport");
            case "status":
            case "stats":
            case "version":
                return canUseSubcommand(sender, "status");
            case "filter":
                return sender.hasPermission("coreprotect.lookup");
            default:
                return sender.hasPermission("coreprotect.lookup")
                        || sender.hasPermission("coreprotect.rollback")
                        || sender.hasPermission("coreprotect.restore")
                        || sender.hasPermission("coreprotect.lookup.near");
        }
    }

    private boolean canUseSubcommand(CommandSender sender, String name) {
        Subcommand subcommand = router.find(name);
        return subcommand != null && subcommand.canUse(sender);
    }

    private List<String> getFirstLevelCompletions(CommandSender sender, String argument) {
        String arg = argument.toLowerCase(Locale.ROOT);
        List<String> completions = new ArrayList<>();
        boolean anyPermitted = false;
        for (String name : router.subcommandNames()) {
            Subcommand subcommand = router.find(name);
            if (subcommand != null && subcommand.canUse(sender)) {
                completions.add(name);
                anyPermitted = true;
            }
        }
        if (anyPermitted && arg.startsWith("#")) {
            completions.addAll(Arrays.asList(UI_FLAGS));
        }
        return StringUtil.copyPartialMatches(arg, completions, new ArrayList<>(completions.size()));
    }

    private boolean isUiFlagPrefix(String lastArg, String currentArg) {
        return currentArg.startsWith("#") && !lastArg.endsWith(":");
    }

    private static boolean hasUiFlag(String[] args, int limitExclusive) {
        for (int i = 0; i < limitExclusive; i++) {
            if (args[i] == null) {
                continue;
            }
            String normalized = args[i].trim().toLowerCase(Locale.ROOT);
            if ("#chat".equals(normalized) || "#ui".equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private boolean canCompleteUiFlagsForSubcommand(CommandSender sender, String subcommandName) {
        if ("help".equals(subcommandName)) {
            return sender.hasPermission("coreprotect.help");
        }
        return canUseSubcommand(sender, subcommandName);
    }

    private boolean hasLookupPermission(String baseCommand, CommandSender sender) {
        if (baseCommand.equals("near")) {
            return sender.hasPermission("coreprotect.lookup.near");
        }
        if (baseCommand.equals("purge")) {
            return false;
        }
        return sender.hasPermission("coreprotect.lookup") || sender.hasPermission("coreprotect.rollback") || sender.hasPermission("coreprotect.restore");
    }

    private boolean hasActionOrMaterialPermission(String baseCommand, CommandSender sender) {
        return hasLookupPermission(baseCommand, sender) || (baseCommand.equals("purge") && sender.hasPermission("coreprotect.purge"));
    }

    private boolean hasTimePermission(String baseCommand, CommandSender sender) {
        return hasLookupPermission(baseCommand, sender) || (baseCommand.equals("purge") && sender.hasPermission("coreprotect.purge"));
    }

    private boolean hasRadiusPermission(String baseCommand, CommandSender sender) {
        return hasTimePermission(baseCommand, sender);
    }

    private boolean hasPagePermission(CommandSender sender) {
        return sender.hasPermission("coreprotect.lookup") || sender.hasPermission("coreprotect.lookup.near") || sender.hasPermission("coreprotect.inspect");
    }

    private boolean hasLookupCommand(String cmd, CommandSender sender) {
        return (sender.hasPermission("coreprotect.lookup") && (cmd.equals("l") || cmd.equals("lookup"))) || (sender.hasPermission("coreprotect.lookup.near") && cmd.equals("near")) || (sender.hasPermission("coreprotect.rollback") && (cmd.equals("rollback") || cmd.equals("rb") || cmd.equals("ro"))) || (sender.hasPermission("coreprotect.restore") && (cmd.equals("restore") || cmd.equals("rs") || cmd.equals("re")));
    }

    private static boolean isRollbackOrRestoreCommand(String cmd) {
        return cmd.equals("rollback") || cmd.equals("rb") || cmd.equals("ro")
                || cmd.equals("restore") || cmd.equals("rs") || cmd.equals("re");
    }

    private boolean isActionParam(String lastArg, String currentArg) {
        return lastArg.equals("a:") || lastArg.equals("action:") || currentArg.startsWith("a:") || currentArg.startsWith("action:");
    }

    private boolean isUserParam(String lastArg, String currentArg) {
        int separator = currentArg.indexOf(':');
        String key = separator < 0 ? lastArg : currentArg.substring(0, separator + 1);
        return key.equals("u:") || key.equals("user:") || key.equals("users:") || key.equals("p:");
    }

    private boolean isTimeParam(String lastArg, String currentArg) {
        return lastArg.equals("t:") || lastArg.equals("time:") || currentArg.startsWith("t:") || currentArg.startsWith("time:");
    }

    private boolean isPageParam(String lastArg, String currentArg) {
        return currentArg.startsWith("page:") || (lastArg.equals("page:") && currentArg.indexOf(':') < 0);
    }

    private boolean isRadiusParam(String lastArg, String currentArg) {
        return lastArg.equals("r:") || lastArg.equals("radius:") || currentArg.startsWith("r:") || currentArg.startsWith("radius:");
    }

    private boolean isMaterialParam(String lastArg, String currentArg) {
        for (String prefix : MATERIAL_PREFIXES) {
            if (lastArg.equals(prefix) || currentArg.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static class ParamState {
        boolean hasUser;
        boolean hasAction;
        boolean hasInclude;
        boolean hasExclude;
        boolean hasFilter;
        boolean hasRadius;
        boolean hasTime;
        boolean hasContainer;
        boolean hasCount;
        boolean hasSummary;
        boolean hasRollbackState;
        boolean hasPreview;
        boolean hasUiFlag;
        boolean hasPage;
        boolean validContainer;
        boolean pageLookup;
    }

    private ParamState getParamState(CommandSender sender, String[] args) {
        ParamState state = new ParamState();
        String senderName = sender.getName();

        LookupSessionStore.Session lookupSession = ConfigHandler.resolveLookupSession(senderName);
        InspectSessionStore.InspectSession inspectSession = ConfigHandler.resolveInspectSession(senderName);
        state.pageLookup = lookupSession != null
                || (inspectSession != null && (inspectSession.page() > 0 || inspectSession.history() != null));

        for (int i = 1; i < args.length; i++) {
            String arg = ParserUtils.normalize(args[i]);
            if (arg.equals("#container")) {
                state.hasContainer = true;
            }
            else if (arg.equals("#count") || arg.equals("#sum") || arg.equals("count") || arg.equals("sum")) {
                state.hasCount = true;
            }
            else if (arg.equals("#summary")) {
                state.hasSummary = true;
            }
            else if (RollbackStateParser.isModifier(arg)) {
                state.hasRollbackState = true;
            }
            else if (ActionParser.isPreviewArgument(arg)) {
                state.hasPreview = true;
            }
            else if (arg.equals("#chat") || arg.equals("#ui")) {
                if (i < args.length - 1) {
                    state.hasUiFlag = true;
                }
            }
            else if (arg.startsWith("f:") || arg.startsWith("filter:")) {
                state.hasFilter = true;
            }
            else if ((!arg.contains(":") && !args[i - 1].contains(":") && args.length > (i + 1) && !ActionParser.isModifier(arg)) || arg.startsWith("u:") || arg.startsWith("user:") || arg.startsWith("users:") || arg.startsWith("p:")) {
                state.hasUser = true;
            }
            else if (arg.startsWith("page:")) {
                state.hasPage = true;
            }
            else if (arg.startsWith("a:") || arg.startsWith("action:")) {
                state.hasAction = true;
            }
            else if (MaterialParser.stripIncludePrefix(arg) != null) {
                state.hasInclude = true;
            }
            else if (arg.startsWith("t:") || arg.startsWith("time:")) {
                state.hasTime = true;
            }
            else if (MaterialParser.stripExcludePrefix(arg) != null) {
                state.hasExclude = true;
            }
            else if (arg.startsWith("r:") || arg.startsWith("radius:")) {
                state.hasRadius = true;
            }
        }

        if (!state.hasContainer) {
            state.validContainer = LookupCommand.hasContainerHistory(senderName);
        }

        return state;
    }

    private List<String> handleActionParamCompletions(String currentArg, String lastArg, String baseCommand) {
        String arg = "";
        String filter = lastArg;

        if (currentArg.contains(":")) {
            String[] split = currentArg.split(":", 2);
            filter = split[0] + ":";
            if (split.length > 1) {
                arg = split[1];
            }
        }
        else {
            filter = "";
            arg = currentArg;
        }

        List<String> completions = baseCommand.equals("purge") ? new ArrayList<>(List.of("kill")) : new ArrayList<>(Arrays.asList(ACTIONS));
        for (int index = 0; index < completions.size(); index++) {
            completions.set(index, filter + completions.get(index));
        }
        return StringUtil.copyPartialMatches(filter + arg, completions, new ArrayList<>(completions.size()));
    }

    private List<String> handleUserParamCompletions(String currentArg) {
        String prefix = currentArg.substring(0, currentArg.indexOf(':') + 1);
        List<String> completions = Bukkit.getOnlinePlayers().stream().map(player -> prefix + player.getName()).collect(Collectors.toList());
        return StringUtil.copyPartialMatches(currentArg, completions, new ArrayList<>(completions.size()));
    }

    private List<String> handleTimeParamCompletions(String currentArg, String lastArg) {
        String filter = lastArg;
        String arg = "";
        if (currentArg.contains(":")) {
            String[] split = currentArg.split(":", 2);
            filter = split[0] + ":";
            if (split.length > 1) {
                arg = split[1];
            }
        }
        else {
            filter = "";
            arg = currentArg;
        }

        List<String> completions = new ArrayList<>();
        if (arg.chars().allMatch(Character::isDigit)) {
            boolean addNumbers = true;
            if (currentArg.length() > 0) {
                char lastChar = currentArg.charAt(currentArg.length() - 1);
                if (Character.isDigit(lastChar)) {
                    completions.addAll(Arrays.asList(TIMES));
                    addNumbers = false;
                }
            }
            if (addNumbers) {
                completions.addAll(Arrays.asList(NUMBERS));
            }
        }

        completions = new ArrayList<>(completions);
        for (int index = 0; index < completions.size(); index++) {
            completions.set(index, filter + arg + completions.get(index));
        }

        return StringUtil.copyPartialMatches(filter + arg, completions, new ArrayList<>(completions.size()));
    }

    private List<String> handlePageParamCompletions(String currentArg) {
        String page = currentArg.substring(currentArg.indexOf(':') + 1);
        if (!page.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return Arrays.stream(NUMBERS).filter(digit -> LookupCommand.parsePositiveInt(page + digit) > 0)
                .map(digit -> currentArg + digit).collect(Collectors.toList());
    }

    private List<String> handleRadiusParamCompletions(String currentArg, String lastArg, String baseCommand) {
        String filter = lastArg;
        String arg = "";
        if (currentArg.contains(":")) {
            String[] split = currentArg.split(":", 2);
            filter = split[0] + ":";
            if (split.length > 1) {
                arg = split[1];
            }
        }
        else {
            filter = "";
            arg = currentArg;
        }

        if (!baseCommand.equals("purge") && arg.chars().allMatch(Character::isDigit)) {
            List<String> completions = new ArrayList<>(Arrays.asList(NUMBERS));
            if (arg.length() < 2) {
                for (int index = 0; index < completions.size(); index++) {
                    completions.set(index, filter + arg + completions.get(index));
                }
            }
            return StringUtil.copyPartialMatches(filter + arg, completions, new ArrayList<>(completions.size()));
        }
        else if (baseCommand.equals("purge") || arg.startsWith("#")) {
            ArrayList<String> params = new ArrayList<>();
            params.add("#global");
            if (!baseCommand.equals("purge") && Bukkit.getServer().getPluginManager().getPlugin("WorldEdit") != null) {
                params.add("#worldedit");
            }
            List<World> worlds = Bukkit.getServer().getWorlds();
            for (World world : worlds) {
                params.add("#" + world.getName());
            }
            List<String> completions = new ArrayList<>(params);
            for (int index = 0; index < completions.size(); index++) {
                completions.set(index, filter + completions.get(index));
            }
            return StringUtil.copyPartialMatches(filter + arg, completions, new ArrayList<>(completions.size()));
        }

        return null;
    }

    private List<String> handleMaterialParamCompletions(String currentArg, String lastArg) {
        String filter = lastArg;
        String arg = "";
        if (currentArg.contains(":")) {
            String[] split = currentArg.split(":", 2);
            filter = split[0] + ":";
            if (split.length > 1) {
                arg = split[1];
            }
        }
        else {
            filter = "";
            arg = currentArg;
        }

        initializeMaterialsIfNeeded();

        List<String> completions = new ArrayList<>(materials);
        for (int index = 0; index < completions.size(); index++) {
            completions.set(index, filter + completions.get(index));
        }
        return StringUtil.copyPartialMatches(filter + arg, completions, new ArrayList<>(completions.size()));
    }

    private void initializeMaterialsIfNeeded() {
        if (materials == null) {
            Set<String> materialList = new HashSet<>();

            for (Material material : Material.values()) {
                if (material.isBlock() || material.isItem()) {
                    materialList.add(material.name().toLowerCase(Locale.ROOT));
                }
            }
            materialList.add(Material.ARMOR_STAND.name().toLowerCase(Locale.ROOT));
            materialList.addAll(CommandParser.getTags().keySet());

            materials = new ArrayList<>(materialList);
        }
    }

    private List<String> handleSecondArgCompletions(CommandSender sender, String cmd0, String cmd1, ParamState paramState) {
        String argument0 = cmd0.toLowerCase(Locale.ROOT);
        String argument1 = cmd1.toLowerCase(Locale.ROOT);

        if (argument0.equals("purge") && sender.hasPermission("coreprotect.purge")) {
            List<String> completions = new ArrayList<>(Arrays.asList("t:", "r:", "i:", "e:", "a:kill"));
            return StringUtil.copyPartialMatches(argument1, completions, new ArrayList<>(completions.size()));
        }
        else if ((argument0.equals("inspect") || argument0.equals("i") || argument0.equals("inspector")) && sender.hasPermission("coreprotect.inspect")) {
            List<String> completions = new ArrayList<>(Arrays.asList("on", "off"));
            if ((PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.supportsCommandUi(sender)) || argument1.startsWith("u")) {
                completions.add("ui");
            }
            return StringUtil.copyPartialMatches(argument1, completions, new ArrayList<>(completions.size()));
        }
        else if (hasLookupCommand(argument0, sender)) {
            List<String> completions = new ArrayList<>(filterParams(true, argument0, argument1, paramState));
            completions.addAll(Bukkit.getOnlinePlayers().stream().filter(player -> player.getName().toLowerCase(Locale.ROOT).startsWith(argument1)).map(Player::getName).collect(Collectors.toList()));
            return StringUtil.copyPartialMatches(argument1, completions, new ArrayList<>(completions.size()));
        }

        return null;
    }

    private List<String> handlePurgeThirdArgCompletions(String arg1, String arg2) {
        String argument1 = ParserUtils.normalize(arg1);
        String argument2 = arg2.toLowerCase(Locale.ROOT);

        if (argument1.startsWith("t:") || argument1.startsWith("time:")) {
            List<String> completions = new ArrayList<>(Arrays.asList("r:", "i:", "e:", "a:kill"));
            return StringUtil.copyPartialMatches(argument2, completions, new ArrayList<>(completions.size()));
        }
        else if (argument1.startsWith("r:") || argument1.startsWith("radius:")
                || argument1.startsWith("a:") || argument1.startsWith("action:")
                || MaterialParser.stripIncludePrefix(argument1) != null
                || MaterialParser.stripExcludePrefix(argument1) != null) {
            List<String> completions = new ArrayList<>(Arrays.asList("t:"));
            return StringUtil.copyPartialMatches(argument2, completions, new ArrayList<>(completions.size()));
        }
        return Arrays.asList("");
    }

    private static boolean isBarePurgePrefix(String arg) {
        String normalized = ParserUtils.normalize(arg);
        return normalized.equals("t:") || normalized.equals("time:")
                || normalized.equals("r:") || normalized.equals("radius:")
                || normalized.equals("a:") || normalized.equals("action:")
                || "".equals(MaterialParser.stripIncludePrefix(normalized))
                || "".equals(MaterialParser.stripExcludePrefix(normalized));
    }

    private static boolean isCompletedSpacedPurgeValue(String prefix, String value) {
        String normalizedPrefix = ParserUtils.normalize(prefix);
        String normalizedValue = ParserUtils.normalize(value);
        if (normalizedValue.isEmpty() || normalizedValue.endsWith(",")
                || "#worldedit".equals(normalizedValue) || "#we".equals(normalizedValue)) {
            return false;
        }
        boolean isRadiusPrefix = normalizedPrefix.equals("r:") || normalizedPrefix.equals("radius:");
        boolean isMaterialPrefix = MaterialParser.stripIncludePrefix(normalizedPrefix) != null
                || MaterialParser.stripExcludePrefix(normalizedPrefix) != null;
        if (CommandArguments.isLookupTerminator(normalizedValue)) {
            if (isRadiusPrefix && "#global".equals(normalizedValue)) {
                return true;
            }
            if (isMaterialPrefix && "#container".equals(normalizedValue)) {
                return true;
            }
            return false;
        }
        if (normalizedValue.indexOf(':') < 0) {
            return true;
        }
        if (isRadiusPrefix) {
            return normalizedValue.startsWith("#");
        }
        return isMaterialPrefix;
    }

    private List<String> handleGenericLookupCompletions(String cmd, String currentArg, ParamState paramState) {
        ArrayList<String> params = filterParams(false, cmd, currentArg, paramState);
        List<String> completions = new ArrayList<>(params);
        return StringUtil.copyPartialMatches(currentArg, completions, new ArrayList<>(completions.size()));
    }

    private ArrayList<String> filterParams(boolean firstParam, String lastArgument, String argument, ParamState state) {
        ArrayList<String> params = new ArrayList<>();
        for (String param : PARAMS) {
            if (param.equals("user:") && !state.hasUser) {
                params.add(param);
            }
            else if (param.equals("action:") && !state.hasAction) {
                params.add(param);
            }
            else if (param.equals("include:") && !state.hasInclude) {
                params.add(param);
            }
            else if (param.equals("exclude:") && !state.hasExclude) {
                params.add(param);
            }
            else if (param.equals("filter:") && !state.hasFilter && (lastArgument.equals("l") || lastArgument.equals("lookup"))) {
                params.add(param);
            }
            else if (param.equals("radius:") && !state.hasRadius) {
                params.add(param);
            }
            else if (param.equals("time:") && !state.hasTime) {
                params.add(param);
            }
            else if (param.equals("#container") && !state.hasContainer && !state.hasRadius && state.validContainer) {
                params.add(param);
            }
        }
        if (firstParam && state.pageLookup && (lastArgument.equals("l") || lastArgument.equals("lookup"))) {
            params.add("page:");
        }
        if (argument.startsWith("#")) {
            if (!state.hasCount && !state.hasSummary && (lastArgument.equals("l") || lastArgument.equals("lookup"))) {
                params.add("#count");
                params.add("#summary");
            }
            if (!state.hasRollbackState && (lastArgument.equals("l") || lastArgument.equals("lookup"))) {
                params.add("#rolledback");
                params.add("#restored");
            }
            if (!state.hasPreview && isRollbackOrRestoreCommand(lastArgument)) {
                params.add("#preview");
            }
            if (!state.hasUiFlag) {
                params.add("#chat");
                params.add("#ui");
            }
        }

        return params;
    }
}
