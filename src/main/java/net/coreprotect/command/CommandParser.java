package net.coreprotect.command;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import net.coreprotect.command.parser.*;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Hanging;
import org.bukkit.plugin.PluginManager;

/**
 * Main parser class for CoreProtect commands.
 * Delegates to specialized parser classes for specific functionality.
 */
public class CommandParser {

    /**
     * Parse page number from command arguments
     * 
     * @param argumentArray
     *            The command arguments
     * @return The modified argument array
     */
    protected static String[] parsePage(String[] argumentArray) {
        return ActionParser.parsePage(argumentArray);
    }

    /**
     * Parse action type from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return A list of action type integers
     */
    protected static List<Integer> parseAction(String[] inputArguments) {
        return ActionParser.parseAction(inputArguments);
    }

    protected static List<Integer> parseAction(String[] inputArguments, boolean allowMultiple) {
        return ActionParser.parseAction(inputArguments, allowMultiple);
    }

    protected static ActionParser.ParseResult parseActions(String[] inputArguments, boolean allowMultiple) {
        return ActionParser.parseActions(inputArguments, allowMultiple);
    }

    protected static MessageFilterParser.ParseResult parseMessageFilters(String[] inputArguments) {
        return MessageFilterParser.parse(inputArguments);
    }

    protected static RollbackStateParser.ParseResult parseRollbackState(String[] inputArguments) {
        return RollbackStateParser.parse(inputArguments);
    }

    /**
     * Parse coordinates from command arguments
     * 
     * @param location
     *            The base location
     * @param inputArguments
     *            The command arguments
     * @param worldId
     *            The world ID
     * @return The parsed location
     */
    protected static Location parseCoordinates(Location location, String[] inputArguments, int worldId) {
        return LocationParser.parseCoordinates(location, inputArguments, worldId);
    }

    /**
     * Parse count flag from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return true if the count flag is present
     */
    protected static boolean parseCount(String[] inputArguments) {
        return ActionParser.parseCount(inputArguments);
    }

    protected static boolean parseSummary(String[] inputArguments) {
        return ActionParser.parseSummary(inputArguments);
    }

    /**
     * Parse excluded materials and entities from command arguments
     * 
     * @param player
     *            The command sender
     * @param inputArguments
     *            The command arguments
     * @param argAction
     *            The list of actions to include
     * @return A map of excluded materials and entities
     */
    protected static Map<Object, Boolean> parseExcluded(CommandSender player, String[] inputArguments, List<Integer> argAction) {
        return MaterialParser.parseExcluded(player, inputArguments, argAction);
    }

    public static Map<Object, Boolean> parseExcluded(CommandSender player, String[] inputArguments, List<Integer> argAction, Consumer<String> errorSink) {
        return MaterialParser.parseExcluded(player, inputArguments, argAction, errorSink);
    }

    /**
     * Parse excluded users from command arguments
     * 
     * @param player
     *            The command sender
     * @param inputArguments
     *            The command arguments
     * @return A list of excluded users
     */
    protected static List<String> parseExcludedUsers(CommandSender player, String[] inputArguments) {
        return UserParser.parseExcludedUsers(player, inputArguments);
    }

    /**
     * Parse force global flag from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return true if global search should be forced
     */
    protected static boolean parseForceGlobal(String[] inputArguments) {
        return WorldParser.parseForceGlobal(inputArguments);
    }

    /**
     * Parse location from command sender and command arguments
     * 
     * @param user
     *            The command sender
     * @param argumentArray
     *            The command arguments
     * @return The parsed location
     */
    protected static Location parseLocation(CommandSender user, String[] argumentArray) {
        return LocationParser.parseLocation(user, argumentArray);
    }

    static String findUnknownKeyValueArgument(String[] args, boolean allowMessageFilter, boolean allowPaginationKeys) {
        return CommandArguments.findUnknownKeyValueArgument(args, allowMessageFilter, allowPaginationKeys);
    }

    static boolean validateCoordinates(CommandSender player, String[] args) {
        return validateCoordinates(player, args, defaultErrorSink(player));
    }

    public static boolean validateCoordinates(CommandSender player, String[] args, Consumer<String> errorSink) {
        String invalid = LocationParser.findInvalidCoordinateArgument(args);
        if (invalid == null) {
            return true;
        }
        if (errorSink != null) {
            errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_PARAMETER, invalid));
        }
        return false;
    }

    /**
     * Parse noisy/verbose flag from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return 1 if noisy/verbose mode is enabled, 0 otherwise
     */
    protected static int parseNoisy(String[] inputArguments) {
        return ActionParser.parseNoisy(inputArguments);
    }

    /**
     * Parse preview flag from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return 1 for preview, 2 for preview cancel, 0 otherwise
     */
    protected static int parsePreview(String[] inputArguments) {
        return ActionParser.parsePreview(inputArguments);
    }

    /**
     * Parse radius from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @param user
     *            The command sender
     * @param location
     *            The base location
     * @return The parsed radius
     */
    protected static Integer[] parseRadius(String[] inputArguments, CommandSender user, Location location) {
        Integer[] result = LocationParser.parseRadius(inputArguments, user, location);

        // Handle WorldEdit case which LocationParser returned as null
        if (result == null && WorldParser.parseWorldEdit(inputArguments)) {
            Server server = user != null ? user.getServer() : null;
            PluginManager pluginManager = server != null ? server.getPluginManager() : null;
            if (pluginManager != null && pluginManager.getPlugin("WorldEdit") != null) {
                Integer[] worldEditResult = WorldEditHandler.runWorldEditCommand(user);
                if (worldEditResult != null) {
                    result = worldEditResult;
                }
            }
        }

        return result;
    }

    /**
     * Parse restricted materials and entities from command arguments
     * 
     * @param player
     *            The command sender
     * @param inputArguments
     *            The command arguments
     * @param argAction
     *            The list of actions to include
     * @return A list of restricted materials and entities
     */
    protected static List<Object> parseRestricted(CommandSender player, String[] inputArguments, List<Integer> argAction) {
        return MaterialParser.parseRestricted(player, inputArguments, argAction);
    }

    public static List<Object> parseRestricted(CommandSender player, String[] inputArguments, List<Integer> argAction, Consumer<String> errorSink) {
        return MaterialParser.parseRestricted(player, inputArguments, argAction, errorSink);
    }

    /**
     * Parse time from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return An array of two longs - [time1, time2]
     */
    protected static long[] parseTime(String[] inputArguments) {
        return TimeParser.parseTime(inputArguments);
    }

    /**
     * Parse time string from command arguments for display
     * 
     * @param inputArguments
     *            The command arguments
     * @return A formatted time string
     */
    protected static String parseTimeString(String[] inputArguments) {
        return TimeParser.parseTimeString(inputArguments);
    }

    /**
     * Parse rows from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return The number of rows
     */
    protected static int parseRows(String[] inputArguments) {
        return TimeParser.parseRows(inputArguments);
    }

    /**
     * Parse world from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @param processWorldEdit
     *            Whether to process WorldEdit arguments
     * @param requireLoaded
     *            Whether the world must be loaded
     * @return The world ID
     */
    protected static int parseWorld(String[] inputArguments, boolean processWorldEdit, boolean requireLoaded) {
        return WorldParser.parseWorld(inputArguments, processWorldEdit, requireLoaded);
    }

    /**
     * Parse whether to use WorldEdit for radius
     * 
     * @param inputArguments
     *            The command arguments
     * @return true if WorldEdit should be used
     */
    protected static boolean parseWorldEdit(String[] inputArguments) {
        return WorldParser.parseWorldEdit(inputArguments);
    }

    /**
     * Parse world name from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @param processWorldEdit
     *            Whether to process WorldEdit arguments
     * @return The world name
     */
    protected static String parseWorldName(String[] inputArguments, boolean processWorldEdit) {
        return WorldParser.parseWorldName(inputArguments, processWorldEdit);
    }

    /**
     * Get a map of block tags and their associated materials
     * 
     * @return A map of block tags and their associated materials
     */
    protected static Map<String, Set<Material>> getTags() {
        return MaterialParser.getTags();
    }

    /**
     * Check if an argument matches a block tag
     * 
     * @param argument
     *            The argument to check
     * @return true if the argument matches a block tag
     */
    protected static boolean checkTags(String argument) {
        return MaterialParser.checkTags(argument);
    }

    /**
     * Check if an argument matches a block tag and add the associated materials to the list
     * 
     * @param argument
     *            The argument to check
     * @param list
     *            The list to add the associated materials to
     * @return true if the argument matches a block tag
     */
    protected static boolean checkTags(String argument, Map<Object, Boolean> list) {
        return MaterialParser.checkTags(argument, list);
    }

    /**
     * Check if an argument matches a block tag and add the associated materials to the list
     * 
     * @param argument
     *            The argument to check
     * @param list
     *            The list to add the associated materials to
     * @return true if the argument matches a block tag
     */
    protected static boolean checkTags(String argument, List<Object> list) {
        return MaterialParser.checkTags(argument, list);
    }

    /**
     * Parse users from command arguments
     * 
     * @param inputArguments
     *            The command arguments
     * @return A list of parsed users
     */
    protected static List<String> parseUsers(String[] inputArguments) {
        return UserParser.parseUsers(inputArguments);
    }

    protected static Integer parseGivableItemId(String[] inputArguments) {
        return GivableItemIdParser.parseGivableItemId(inputArguments);
    }

    protected static boolean validateTargetCombination(CommandSender player, Iterable<Object> restricted, Iterable<Object> excluded, List<Integer> argAction, EntityActionFilter entityActionFilter, boolean lookup) {
        return validateTargetCombination(player, restricted, excluded, argAction, entityActionFilter, lookup, defaultErrorSink(player));
    }

    public static boolean validateTargetCombination(CommandSender player, Iterable<Object> restricted, Iterable<Object> excluded, List<Integer> argAction, EntityActionFilter entityActionFilter, boolean lookup, Consumer<String> errorSink) {
        boolean[] flags = new boolean[2];
        if (!scanTargets(restricted, argAction, entityActionFilter, lookup, true, flags, errorSink)
                || !scanTargets(excluded, argAction, entityActionFilter, lookup, !lookup, flags, errorSink)) {
            return false;
        }
        if (flags[0] && flags[1]) {
            if (errorSink != null) {
                errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_INCLUDE_COMBO));
            }
            return false;
        }
        return true;
    }

    private static Consumer<String> defaultErrorSink(CommandSender player) {
        return player == null ? null : msg -> Chat.sendMessage(player, msg);
    }

    private static boolean scanTargets(Iterable<Object> targets, List<Integer> argAction, EntityActionFilter entityActionFilter, boolean allowInteraction, boolean inferEntityActions, boolean[] flags, Consumer<String> errorSink) {
        boolean blockAction = argAction.contains(LookupActions.BLOCK_BREAK) || argAction.contains(LookupActions.BLOCK_PLACE);
        for (Object arg : targets) {
            if (arg instanceof Material || arg instanceof String) {
                flags[0] = true;
            }
            else if (arg instanceof EntityType) {
                EntityType entityType = (EntityType) arg;
                if (!(blockAction && isBlockCompatibleEntity(entityType))) {
                    flags[1] = true;
                }
                if (argAction.isEmpty()) {
                    if (inferEntityActions) {
                        argAction.add(LookupActions.ENTITY_KILL);
                        argAction.add(LookupActions.ENTITY_SPAWN);
                    }
                }
                else if (!isAllowedEntityForAction(argAction, entityActionFilter, allowInteraction, entityType)) {
                    if (errorSink != null) {
                        errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.INVALID_INCLUDE_COMBO));
                    }
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isAllowedEntityForAction(List<Integer> argAction, EntityActionFilter entityActionFilter, boolean allowInteraction, EntityType entityType) {
        if (allowInteraction && argAction.contains(LookupActions.INTERACTION)) {
            return true;
        }
        if (entityActionFilter.includesSpawnedEntity(argAction, true) || entityActionFilter.includesKilledEntity(argAction, true)) {
            return true;
        }
        return (entityActionFilter.includesPlacedSpawn(argAction, true) || entityActionFilter.includesVehicleKill(argAction, true))
                && isBlockCompatibleEntity(entityType);
    }

    private static boolean isBlockCompatibleEntity(EntityType entityType) {
        if (entityType == null) {
            return false;
        }
        if (EntitySpawnTracking.isPlacedEntityType(entityType) || entityType == EntityType.ARMOR_STAND || entityType == EntityType.END_CRYSTAL) {
            return true;
        }
        Class<? extends Entity> entityClass = entityType.getEntityClass();
        return entityClass != null && (ArmorStand.class.isAssignableFrom(entityClass) || Hanging.class.isAssignableFrom(entityClass));
    }
}
