package net.coreprotect.language;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.ChatColor;

public class Language {

    private static final String HELP_TIME_EXAMPLE = "t:2w5d7h2m10s";
    private static final String HELP_INCLUDE_EXAMPLE = "i:stone,oak_wood,bedrock";
    private static ConcurrentHashMap<Phrase, String> phrases = new ConcurrentHashMap<>();
    private static ConcurrentHashMap<Phrase, String> userPhrases = new ConcurrentHashMap<>();
    private static ConcurrentHashMap<Phrase, String> translatedPhrases = new ConcurrentHashMap<>();

    public static String getPhrase(Phrase phrase) {
        return phrases.get(phrase);
    }

    public static String getUserPhrase(Phrase phrase) {
        return userPhrases.get(phrase);
    }

    public static String getTranslatedPhrase(Phrase phrase) {
        return translatedPhrases.get(phrase);
    }

    public static void setUserPhrase(Phrase phrase, String value) {
        if (phrase == null || value == null) {
            return;
        }
        userPhrases.put(phrase, formatPhrase(phrase, value));
    }

    public static void setTranslatedPhrase(Phrase phrase, String value) {
        if (phrase == null || value == null) {
            return;
        }
        translatedPhrases.put(phrase, formatPhrase(phrase, value));
    }

    private static String formatPhrase(Phrase phrase, String value) {
        if (phrase == Phrase.HELP_TIME_2) {
            value = value.replace("t:2w,5d,7h,2m,10s", HELP_TIME_EXAMPLE);
        }
        else if (phrase == Phrase.HELP_INCLUDE_2) {
            value = value.replace("i:stone,wood,bedrock", HELP_INCLUDE_EXAMPLE);
        }
        return ChatColor.translateAlternateColorCodes('&', value);
    }

    public static void loadPhrases() {
        Map<Phrase, String> defaults = new EnumMap<>(Phrase.class);
        defaults.put(Phrase.ACTION_NOT_SUPPORTED, "That action is not supported by the command.");
        defaults.put(Phrase.AMOUNT_BLOCK, "{0} {block|blocks}");
        defaults.put(Phrase.AMOUNT_CHUNK, "{0} {chunk|chunks}");
        defaults.put(Phrase.AMOUNT_ENTITY, "{0} {entity|entities}");
        defaults.put(Phrase.AMOUNT_ITEM, "{0} {item|items}");
        defaults.put(Phrase.API_TEST, "API test successful.");
        defaults.put(Phrase.CACHE_ERROR, "WARNING: Error while validating {0} cache.");
        defaults.put(Phrase.CACHE_RELOAD, "Forcing reload of {mapping|world} caches from database.");
        defaults.put(Phrase.CHECK_CONFIG, "Please check config.yml");
        defaults.put(Phrase.COMMAND_CONSOLE, "Please run the command from the console.");
        defaults.put(Phrase.COMMAND_NOT_FOUND, "Command \"{0}\" not found.");
        defaults.put(Phrase.COMMAND_PLAYERS, "Please run the command in-game.");
        defaults.put(Phrase.COMMAND_THROTTLED, "Please wait a moment and try again.");
        defaults.put(Phrase.CONSUMER_ERROR, "Consumer queue processing already {paused|resumed}.");
        defaults.put(Phrase.CONSUMER_TOGGLED, "Consumer queue processing has been {paused|resumed}.");
        defaults.put(Phrase.CONTAINER_HEADER, "Container Transactions");
        defaults.put(Phrase.CORE_NOT_READY, "CoreProtect is not ready.");
        defaults.put(Phrase.CPU_CORES, "CPU cores.");
        defaults.put(Phrase.DATABASE_BUSY, "Database busy. Please try again later.");
        defaults.put(Phrase.DATABASE_FALLBACK, "Unable to load {0}. Using {1}; config.yml updated.");
        defaults.put(Phrase.DATABASE_INDEX_ERROR, "Unable to validate database indexes.");
        defaults.put(Phrase.DATABASE_LOCKED_1, "Database locked. Waiting up to 15 seconds...");
        defaults.put(Phrase.DATABASE_LOCKED_2, "Database is already in use. Please try again.");
        defaults.put(Phrase.DATABASE_LOCKED_3, "To disable database locking, set \"database-lock: false\".");
        defaults.put(Phrase.DATABASE_LOCKED_4, "Disabling database locking can result in data corruption.");
        defaults.put(Phrase.DATABASE_PERSISTENCE_HALTED, "Database writes halted. Please restart the server.");
        defaults.put(Phrase.DATABASE_QUEUE_LOSS, "Queued data will be lost when the server stops.");
        defaults.put(Phrase.DATABASE_RECOVERY_FAILED, "Database recovery failed after {0} attempts.");
        defaults.put(Phrase.DATABASE_RECOVERY_STARTED, "Database became unavailable. Attempting database recovery.");
        defaults.put(Phrase.DATABASE_RECOVERY_SUCCESS, "Database recovery completed. Queued writes will resume.");
        defaults.put(Phrase.DATABASE_TYPE_OVERRIDE, "Option \"database-type\" overrides \"use-mysql\".");
        defaults.put(Phrase.DATABASE_UNREACHABLE, "Database is unreachable. Discarding data and shutting down.");
        defaults.put(Phrase.DEVELOPMENT_BRANCH, "Development branch detected, skipping patch scripts.");
        defaults.put(Phrase.DIRT_BLOCK, "Placed a temporary safety block under you.");
        defaults.put(Phrase.DISABLE_SUCCESS, "Success! Disabled {0}");
        defaults.put(Phrase.DONATION_KEY_REQUIRED, "A valid donation key is required for that command.");
        defaults.put(Phrase.ENABLE_FAILED, "{0} was unable to start.");
        defaults.put(Phrase.ENABLE_SUCCESS, "{0} has been successfully enabled!");
        defaults.put(Phrase.ENJOY_COREPROTECT, "Enjoy {0}? Join our Discord!");
        defaults.put(Phrase.FINISHING_CONVERSION, "Finishing up data conversion. Please wait...");
        defaults.put(Phrase.FINISHING_LOGGING, "Finishing up data logging. Please wait...");
        defaults.put(Phrase.FIRST_VERSION, "Initial DB: {0}");
        defaults.put(Phrase.GLOBAL_LOOKUP, "Don't specify a radius to do a global lookup.");
        defaults.put(Phrase.GLOBAL_ROLLBACK, "Use \"{0}\" to do a global {rollback|restore}");
        defaults.put(Phrase.HELP_ACTION_1, "Restrict the lookup to a certain action.");
        defaults.put(Phrase.HELP_ACTION_2, "Examples: [a:block], [a:+block], [a:-block], [a:click], [a:container], [a:inventory], [a:item], [a:kill], [a:spawn], [a:chat], [a:command], [a:sign], [a:session], [a:username]");
        defaults.put(Phrase.HELP_AVAILABLE_COMMANDS, "Available commands:");
        defaults.put(Phrase.HELP_COMMAND, "Display more info for that command.");
        defaults.put(Phrase.HELP_CONSUMER_COMMAND, "Pause or resume the database consumer.");
        defaults.put(Phrase.HELP_COORDINATES, "Set the center of a radius using coordinates.");
        defaults.put(Phrase.HELP_EXCLUDE_1, "Exclude blocks/users.");
        defaults.put(Phrase.HELP_EXCLUDE_2, "Examples: [e:stone], [e:Notch], [e:stone,Notch]");
        defaults.put(Phrase.HELP_FILTER_1, "Filter chat, command, or sign text.");
        defaults.put(Phrase.HELP_FILTER_2, "Examples: [a:command f:/co], [a:sign f:-Shop]");
        defaults.put(Phrase.HELP_HEADER, "{0} Help");
        defaults.put(Phrase.HELP_INCLUDE_1, "Include specific blocks/entities.");
        defaults.put(Phrase.HELP_INCLUDE_2, "Examples: [i:stone], [i:zombie], [" + HELP_INCLUDE_EXAMPLE + "]");
        defaults.put(Phrase.HELP_INSPECT_1, "With the inspector enabled, you can do the following:");
        defaults.put(Phrase.HELP_INSPECT_2, "Left-click a block to see who placed that block.");
        defaults.put(Phrase.HELP_INSPECT_3, "Right-click a block to see what adjacent block was broken.");
        defaults.put(Phrase.HELP_INSPECT_4, "Place a block to see what block was broken at that location.");
        defaults.put(Phrase.HELP_INSPECT_5, "Place a block in liquid (etc) to see who placed it.");
        defaults.put(Phrase.HELP_INSPECT_6, "Right-click on a door, chest, etc, to see who last used it.");
        defaults.put(Phrase.HELP_INSPECT_7, "Tip: You can use just \"/co i\" for quicker access.");
        defaults.put(Phrase.HELP_INSPECT_COMMAND, "Turns the block inspector on or off.");
        defaults.put(Phrase.HELP_LIST, "Displays a list of all commands.");
        defaults.put(Phrase.HELP_LOOKUP_1, "Command shortcut.");
        defaults.put(Phrase.HELP_LOOKUP_2, "Use after inspecting a block to view logs.");
        defaults.put(Phrase.HELP_LOOKUP_COMMAND, "Advanced block data lookup.");
        defaults.put(Phrase.HELP_NEAR_COMMAND, "Look up nearby activity.");
        defaults.put(Phrase.HELP_NO_INFO, "Information for command \"{0}\" not found.");
        defaults.put(Phrase.HELP_PARAMETER, "Please see \"{0}\" for detailed parameter info.");
        defaults.put(Phrase.HELP_PARAMS_1, "Perform the {lookup|rollback|restore}.");
        defaults.put(Phrase.HELP_PARAMS_2, "Specify the user(s) to {lookup|rollback|restore}.");
        defaults.put(Phrase.HELP_PARAMS_3, "Specify the amount of time to {lookup|rollback|restore}.");
        defaults.put(Phrase.HELP_PARAMS_4, "Specify a radius area to limit the {lookup|rollback|restore} to.");
        defaults.put(Phrase.HELP_PARAMS_5, "Restrict the {lookup|rollback|restore} to a certain action.");
        defaults.put(Phrase.HELP_PARAMS_6, "Include specific blocks/entities in the {lookup|rollback|restore}.");
        defaults.put(Phrase.HELP_PARAMS_7, "Exclude blocks/users from the {lookup|rollback|restore}.");
        defaults.put(Phrase.HELP_PURGE_1, "Delete data older than specified time.");
        defaults.put(Phrase.HELP_PURGE_2, "For example, \"{0}\" will delete all data older than one month, and only keep the last 30 days of data.");
        defaults.put(Phrase.HELP_PURGE_3, "Specify the amount of time to purge.");
        defaults.put(Phrase.HELP_PURGE_4, "Specify a world or radius to limit the purge to.");
        defaults.put(Phrase.HELP_PURGE_5, "Include specific blocks or entity kills in the purge.");
        defaults.put(Phrase.HELP_PURGE_6, "Keep entity kills of these types.");
        defaults.put(Phrase.HELP_PURGE_7, "Only purge entity kills.");
        defaults.put(Phrase.HELP_PURGE_COMMAND, "Delete old block data.");
        defaults.put(Phrase.HELP_RADIUS_1, "Specify a radius area.");
        defaults.put(Phrase.HELP_RADIUS_2, "Examples: [r:10] (Only make changes within 10 blocks of you)");
        defaults.put(Phrase.HELP_RELOAD_COMMAND, "Reloads the configuration file.");
        defaults.put(Phrase.HELP_RESTORE_COMMAND, "Restore block data.");
        defaults.put(Phrase.HELP_ROLLBACK_COMMAND, "Rollback block data.");
        defaults.put(Phrase.HELP_STATUS, "View the plugin status and version information.");
        defaults.put(Phrase.HELP_STATUS_COMMAND, "Displays the plugin status.");
        defaults.put(Phrase.HELP_TELEPORT, "Teleport to a location.");
        defaults.put(Phrase.HELP_TIME_1, "Specify the amount of time to lookup.");
        defaults.put(Phrase.HELP_TIME_2, "Examples: [" + HELP_TIME_EXAMPLE + "], [t:5d2h], [t:2.50h]");
        defaults.put(Phrase.HELP_TIP, "Tip: {0}");
        defaults.put(Phrase.HELP_UNDO_COMMAND, "Undo the last rollback/restore.");
        defaults.put(Phrase.HELP_USER_1, "Specify the user(s) to lookup.");
        defaults.put(Phrase.HELP_USER_2, "Examples: [u:Notch], [u:Notch,#enderman]");
        defaults.put(Phrase.INCOMPATIBLE_ACTION, "\"{0}\" can't be used with that action.");
        defaults.put(Phrase.INSPECTOR_ERROR, "Inspector already {enabled|disabled}.");
        defaults.put(Phrase.INSPECTOR_TOGGLED, "Inspector now {enabled|disabled}.");
        defaults.put(Phrase.INTEGRATION_ERROR, "Unable to {initialize|disable} {0} logging.");
        defaults.put(Phrase.INTEGRATION_SUCCESS, "{0} logging successfully {initialized|disabled}.");
        defaults.put(Phrase.INTEGRATION_VERSION, "Invalid {0} version found.");
        defaults.put(Phrase.INTERACTIONS_HEADER, "Player Interactions");
        defaults.put(Phrase.INVALID_ACTION, "That is not a valid action.");
        defaults.put(Phrase.INVALID_BRANCH_1, "Invalid plugin version (branch has not been set).");
        defaults.put(Phrase.INVALID_BRANCH_2, "To continue, set project branch to \"development\".");
        defaults.put(Phrase.INVALID_BRANCH_3, "Running development code may result in data corruption.");
        defaults.put(Phrase.INVALID_CONTAINER, "Please inspect a valid container first.");
        defaults.put(Phrase.INVALID_DONATION_KEY, "Invalid donation key.");
        defaults.put(Phrase.INVALID_INCLUDE, "\"{0}\" is an invalid block/entity name.");
        defaults.put(Phrase.INVALID_INCLUDE_COMBO, "That is an invalid block/entity combination.");
        defaults.put(Phrase.INVALID_PARAMETER, "\"{0}\" is not a supported parameter.");
        defaults.put(Phrase.INVALID_ITEM_ID, "Please enter a valid item id.");
        defaults.put(Phrase.INVALID_RADIUS, "Please enter a valid radius.");
        defaults.put(Phrase.INVALID_SELECTION, "{0} selection not found.");
        defaults.put(Phrase.INVALID_TIME_RANGE, "Invalid time range. Use an older value first, such as {0}.");
        defaults.put(Phrase.INVALID_USERNAME, "\"{0}\" is an invalid username.");
        defaults.put(Phrase.INVALID_WORLD, "Please specify a valid world.");
        defaults.put(Phrase.INVENTORY_FULL, "Your inventory does not have enough space for that item.");
        defaults.put(Phrase.LATEST_VERSION, "Latest Version: {0}");
        defaults.put(Phrase.LINK_DISCORD, "Discord: {0}");
        defaults.put(Phrase.LINK_DOWNLOAD, "Download: {0}");
        defaults.put(Phrase.LINK_PATREON, "Patreon: {0}");
        defaults.put(Phrase.LINK_WIKI_BLOCK, "Block Names: {0}");
        defaults.put(Phrase.LINK_WIKI_ENTITY, "Entity Names: {0}");
        defaults.put(Phrase.LOGGING_ITEMS, "{0} items left to log. Please wait...");
        defaults.put(Phrase.LOGGING_TIME_LIMIT, "Logging time limit reached. Discarding data and shutting down.");
        defaults.put(Phrase.LOOKUP_BLOCK, "{0} {placed|broke} {1}.");
        defaults.put(Phrase.LOOKUP_CONTAINER, "{0} {added|removed} {1} {2}.");
        defaults.put(Phrase.LOOKUP_FAILED, "Lookup failed: {0}");
        defaults.put(Phrase.LOOKUP_HEADER, "{0} Lookup Results");
        defaults.put(Phrase.LOOKUP_INTERACTION, "{0} {clicked|killed} {1}.");
        defaults.put(Phrase.LOOKUP_ENTITY_INTERACTION, "{0} {clicked|sheared|leashed|unleashed} {1}.");
        defaults.put(Phrase.LOOKUP_ENTITY_INTERACTION_ORIGIN, "Origin location");
        defaults.put(Phrase.LOOKUP_ENTITY_ORIGIN, "Spawn location");
        defaults.put(Phrase.LOOKUP_ENTITY_SPAWN, "{0} spawned {1}.");
        defaults.put(Phrase.LOOKUP_ITEM, "{0} {picked up|dropped} {1} {2}.");
        defaults.put(Phrase.LOOKUP_LOGIN, "{0} logged {in|out}.");
        defaults.put(Phrase.LOOKUP_PAGE, "Page {0}");
        defaults.put(Phrase.LOOKUP_PREVIOUS_MISSING, "No previous lookup data found.");
        defaults.put(Phrase.LOOKUP_PROJECTILE, "{0} {threw|shot} {1} {2}.");
        defaults.put(Phrase.LOOKUP_ROWS_FOUND, "{0} {row|rows} found.");
        defaults.put(Phrase.LOOKUP_SEARCHING, "Lookup searching. Please wait...");
        defaults.put(Phrase.LOOKUP_STORAGE, "{0} {deposited|withdrew} {1} {2}.");
        defaults.put(Phrase.LOOKUP_TIME, "{0} ago");
        defaults.put(Phrase.LOOKUP_TOOLTIP_DATA, "Data: {0}");
        defaults.put(Phrase.LOOKUP_TOOLTIP_ROLLED_BACK, "Rolled back: yes");
        defaults.put(Phrase.LOOKUP_TOOLTIP_SLOT, "Slot: {0}");
        defaults.put(Phrase.LOOKUP_TOOLTIP_TYPE, "Type: {0}");
        defaults.put(Phrase.LOOKUP_USERNAME, "{0} logged in as {1}.");
        defaults.put(Phrase.MAXIMUM_PURGE_RADIUS, "The maximum purge radius is {0}.");
        defaults.put(Phrase.MAXIMUM_RADIUS, "The maximum {lookup|rollback|restore} radius is {0}.");
        defaults.put(Phrase.MESSAGE_FILTER_TOO_SHORT, "Minimum message filter length is {0} characters.");
        defaults.put(Phrase.MISSING_ACTION_USER, "To use that action, please specify a user.");
        defaults.put(Phrase.MISSING_LOOKUP_TIME, "Please specify the amount of time to {lookup|rollback|restore}.");
        defaults.put(Phrase.MISSING_LOOKUP_USER, "Please specify a user or {block|radius} to lookup.");
        defaults.put(Phrase.MISSING_PARAMETERS, "Please use \"{0}\".");
        defaults.put(Phrase.MISSING_ROLLBACK_RADIUS, "You did not specify a {rollback|restore} radius.");
        defaults.put(Phrase.MISSING_ROLLBACK_USER, "You did not specify a {rollback|restore} user.");
        defaults.put(Phrase.MYSQL_UNAVAILABLE, "Unable to connect to MySQL server.");
        defaults.put(Phrase.NETWORK_CONNECTION, "Connection by {0} {successful|failed}. Using {1} {2}.");
        defaults.put(Phrase.NETWORK_DEBUG_UNAVAILABLE, "Network debug is unavailable.");
        defaults.put(Phrase.NETWORK_TEST, "Network test data has been successfully sent.");
        defaults.put(Phrase.NO_DATA, "No data found at {0}.");
        defaults.put(Phrase.NO_DATA_LOCATION, "No {data|transactions|interactions|messages} found at this location.");
        defaults.put(Phrase.NO_PERMISSION, "You do not have permission to do that.");
        defaults.put(Phrase.NO_RESULTS, "No results found.");
        defaults.put(Phrase.NO_RESULTS_PAGE, "No {results|data} found for that page.");
        defaults.put(Phrase.NO_ROLLBACK, "No {pending|previous} rollback/restore found.");
        defaults.put(Phrase.PATCH_INTERRUPTED, "Upgrade interrupted. Will try again on restart.");
        defaults.put(Phrase.PATCH_OUTDATED_1, "Unable to upgrade databases older than {0}.");
        defaults.put(Phrase.PATCH_OUTDATED_2, "Please upgrade with a supported version of CoreProtect.");
        defaults.put(Phrase.PATCH_PROCESSING, "Processing new data. Please wait...");
        defaults.put(Phrase.PATCH_SKIP_UPDATE, "Skipping {table|index} {update|creation|removal} on {0}.");
        defaults.put(Phrase.PATCH_STARTED, "Performing {0} upgrade. Please wait...");
        defaults.put(Phrase.PATCH_SUCCESS, "Successfully upgraded to {0}.");
        defaults.put(Phrase.PATCH_TABLE_COMPLETED, "Successfully updated {0} table.");
        defaults.put(Phrase.PATCH_TABLE_STARTED, "Updating {0} table. Please wait...");
        defaults.put(Phrase.PATCH_UPGRADING, "Database upgrade in progress. Please wait...");
        defaults.put(Phrase.PLEASE_SELECT, "Please select: \"{0}\" or \"{1}\".");
        defaults.put(Phrase.PREVIEW_CANCELLED, "Preview cancelled.");
        defaults.put(Phrase.PREVIEW_CANCELLING, "Cancelling preview...");
        defaults.put(Phrase.PREVIEW_IN_GAME, "You can only preview rollbacks in-game.");
        defaults.put(Phrase.PREVIEW_TRANSACTION, "You can't preview {container|inventory} transactions.");
        defaults.put(Phrase.PRIMARY_THREAD_ERROR, "That API method can't be used on the primary thread.");
        defaults.put(Phrase.PURGE_ABORTED, "Purge failed. Database may be corrupt.");
        defaults.put(Phrase.PURGE_COMMIT_UNKNOWN, "Unable to confirm whether the data purge committed. Check the database before retrying.");
        defaults.put(Phrase.PURGE_ERROR, "Unable to process {0} data!");
        defaults.put(Phrase.PURGE_FAILED, "Purge failed. Please try again later.");
        defaults.put(Phrase.PURGE_INCOMPLETE, "Data purge incomplete. Some rows may already have been deleted.");
        defaults.put(Phrase.PURGE_IN_PROGRESS, "Purge in progress. Please try again later.");
        defaults.put(Phrase.PURGE_MAINTENANCE_FAILED, "Data purge completed. Post-purge maintenance failed.");
        defaults.put(Phrase.PURGE_MINIMUM_TIME, "You can only purge data older than {0} {days|hours}.");
        defaults.put(Phrase.PURGE_NOTICE_1, "Please note that this may take some time.");
        defaults.put(Phrase.PURGE_NOTICE_2, "Do not restart your server until completed.");
        defaults.put(Phrase.PURGE_OPTIMIZING, "Optimizing database. Please wait...");
        defaults.put(Phrase.PURGE_PROCESSING, "Processing {0} data...");
        defaults.put(Phrase.PURGE_REOPEN_REQUIRED, "DuckDB purge outcome could not be confirmed. Run /co reload to reopen the database.");
        defaults.put(Phrase.PURGE_REPAIRING, "Attempting to repair. This may take some time...");
        defaults.put(Phrase.PURGE_ROWS, "{0} {row|rows} of data deleted.");
        defaults.put(Phrase.PURGE_STARTED, "Data purge started on \"{0}\".");
        defaults.put(Phrase.PURGE_SUCCESS, "Data purge successful.");
        defaults.put(Phrase.RAM_STATS, "{0} GiB / {1} GiB RAM");
        defaults.put(Phrase.RELOAD_FAILED, "Database reload failed. Please try again.");
        defaults.put(Phrase.RELOAD_IN_PROGRESS, "Reload already in progress.");
        defaults.put(Phrase.RELOAD_STARTED, "Reloading configuration - please wait.");
        defaults.put(Phrase.RELOAD_SUCCESS, "Configuration successfully reloaded.");
        defaults.put(Phrase.ROLLBACK_ABORTED, "Rollback or restore aborted.");
        defaults.put(Phrase.ROLLBACK_CHUNKS_FOUND, "Found {0} {chunk|chunks} to modify.");
        defaults.put(Phrase.ROLLBACK_CHUNKS_MODIFIED, "Modified {0}/{1} {chunk|chunks}.");
        defaults.put(Phrase.ROLLBACK_COMPLETED, "{Rollback|Restore|Preview} completed for \"{0}\".");
        defaults.put(Phrase.ROLLBACK_EXCLUDED_USERS, "Excluded {user|users}: \"{0}\".");
        defaults.put(Phrase.ROLLBACK_FAILED, "{0} failed: {1}");
        defaults.put(Phrase.ROLLBACK_FINALIZE_FAILED, "{0} completed, but failed to finalize rollback status updates: {1}");
        defaults.put(Phrase.ROLLBACK_INCLUDE, "{Included|Excluded} {block|entity|target} {type|types}: \"{0}\".");
        defaults.put(Phrase.ROLLBACK_IN_PROGRESS, "A rollback/restore is already in progress.");
        defaults.put(Phrase.ROLLBACK_LENGTH, "Time taken: {0} {second|seconds}.");
        defaults.put(Phrase.ROLLBACK_MARKERS_PENDING, "Database persistence was interrupted. Rollback markers remain queued.");
        defaults.put(Phrase.ROLLBACK_MODIFIED, "{Modified|Modifying} {0}.");
        defaults.put(Phrase.ROLLBACK_PROCESSED_CHUNKS, "Processed {0} {chunk|chunks}.");
        defaults.put(Phrase.ROLLBACK_RADIUS, "Radius: {0} {block|blocks}.");
        defaults.put(Phrase.ROLLBACK_SELECTION, "Radius set to \"{0}\".");
        defaults.put(Phrase.ROLLBACK_SKIPPED_CHUNKS, "Skipped chunks: {0}.");
        defaults.put(Phrase.ROLLBACK_SKIPPED_SUFFIX, " ({0} skipped)");
        defaults.put(Phrase.ROLLBACK_SKIPPED_WORLDS, "Skipped worlds: {0}.");
        defaults.put(Phrase.ROLLBACK_STARTED, "{Rollback|Restore|Preview} started on \"{0}\".");
        defaults.put(Phrase.ROLLBACK_STARTED_SIMPLE, "{0} started.");
        defaults.put(Phrase.ROLLBACK_SUMMARY, "{0} completed. {1} modified.{2}");
        defaults.put(Phrase.ROLLBACK_TIME, "Time range: {0}.");
        defaults.put(Phrase.ROLLBACK_WORLD_ACTION, "Restricted to {world|action} \"{0}\".");
        defaults.put(Phrase.SERVER_NOT_READY, "Server is not ready.");
        defaults.put(Phrase.SIGN_HEADER, "Sign Messages");
        defaults.put(Phrase.STATUS_AUTO_PURGE, "Cleanup: {0} {row|rows} auto purged since restart.");
        defaults.put(Phrase.STATUS_CONSUMER, "Consumer: {0} {item|items} in queue.");
        defaults.put(Phrase.STATUS_DATABASE, "Database: Using {0}.");
        defaults.put(Phrase.STATUS_DATABASE_STATE, "({writes halted|unreachable})");
        defaults.put(Phrase.STATUS_INITIALIZED, "Initialized");
        defaults.put(Phrase.STATUS_INTEGRATION, "{0}: Integration {enabled|disabled}.");
        defaults.put(Phrase.STATUS_LICENSE, "License: {0}");
        defaults.put(Phrase.STATUS_NOT_INITIALIZED, "Not initialized");
        defaults.put(Phrase.STATUS_NOT_RUNNING, "Not running");
        defaults.put(Phrase.STATUS_SYSTEM, "System: {0}");
        defaults.put(Phrase.STATUS_VERSION, "Version: {0}");
        defaults.put(Phrase.TELEPORTED, "Teleported to {0}.");
        defaults.put(Phrase.TELEPORTED_SAFETY, "Teleported you to safety.");
        defaults.put(Phrase.TELEPORT_PLAYERS, "Teleport command can only be used by players.");
        defaults.put(Phrase.TELEPORT_UNSAFE, "No safe teleport destination was found.");
        defaults.put(Phrase.TIME_DAYS, "{0} {day|days}");
        defaults.put(Phrase.TIME_HOURS, "{0} {hour|hours}");
        defaults.put(Phrase.TIME_MINUTES, "{0} {minute|minutes}");
        defaults.put(Phrase.TIME_MONTHS, "{0} {month|months}");
        defaults.put(Phrase.TIME_SECONDS, "{0} {second|seconds}");
        defaults.put(Phrase.TIME_UNITS, "{/m|/h|/d}");
        defaults.put(Phrase.TIME_WEEKS, "{0} {week|weeks}");
        defaults.put(Phrase.TIME_YEARS, "{0} {year|years}");
        defaults.put(Phrase.UPDATE_ERROR, "An error occurred while checking for updates.");
        defaults.put(Phrase.UPDATE_HEADER, "{0} Update");
        defaults.put(Phrase.UPDATE_NOTICE, "Notice: {0} is now available.");
        defaults.put(Phrase.UPGRADE_IN_PROGRESS, "Upgrade in progress. Please try again later.");
        defaults.put(Phrase.USER_NOT_FOUND, "User \"{0}\" not found.");
        defaults.put(Phrase.USER_OFFLINE, "The user \"{0}\" is not online.");
        defaults.put(Phrase.USING_DATABASE, "Using {0} for data storage.");
        defaults.put(Phrase.USING_MYSQL, "Using MySQL for data storage.");
        defaults.put(Phrase.USING_SQLITE, "Using SQLite for data storage.");
        defaults.put(Phrase.VALID_DONATION_KEY, "Valid donation key.");
        defaults.put(Phrase.VERSION_NOTICE, "Version {0} is now available.");
        defaults.put(Phrase.VERSION_INCOMPATIBLE, "{0} {1} is not supported.");
        defaults.put(Phrase.VERSION_REQUIRED, "{0} {1} or higher is required.");
        defaults.put(Phrase.WORLD_NOT_FOUND, "World \"{0}\" not found.");

        phrases.putAll(defaults);
        userPhrases.putAll(defaults);
        translatedPhrases.putAll(defaults);
    }

}
