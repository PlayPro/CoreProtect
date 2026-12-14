package net.coreprotect;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.api.BlockAPI;
import net.coreprotect.api.EntityAPI;
import net.coreprotect.api.InventoryAPI;
import net.coreprotect.api.ItemAPI;
import net.coreprotect.api.LookupOptions;
import net.coreprotect.api.MessageAPI;
import net.coreprotect.api.QueueLookup;
import net.coreprotect.api.SessionLookup;
import net.coreprotect.api.SignAPI;
import net.coreprotect.api.UsernameAPI;
import net.coreprotect.api.result.BlockResult;
import net.coreprotect.api.result.ContainerResult;
import net.coreprotect.api.result.EntityResult;
import net.coreprotect.api.result.InventoryResult;
import net.coreprotect.api.result.ItemResult;
import net.coreprotect.api.result.MessageResult;
import net.coreprotect.api.result.SignResult;
import net.coreprotect.api.result.SessionResult;
import net.coreprotect.api.result.UsernameResult;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Queue;
import net.coreprotect.database.Database;
import net.coreprotect.database.Lookup;
import net.coreprotect.database.rollback.Rollback;
import net.coreprotect.language.Phrase;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Util;

/**
 * The main API class for CoreProtect.
 * <p>
 * This class provides methods for interacting with the CoreProtect database,
 * including lookups, rollbacks, and logging operations.
 */
public class CoreProtectAPI extends Queue {

    /**
     * Current version of the API
     */
    private static final int API_VERSION = 13;
    private static final AtomicLong API_ROLLBACK_SEQUENCE = new AtomicLong();
    private final CoreProtect plugin;

    public CoreProtectAPI() {
        this(null);
    }

    public CoreProtectAPI(CoreProtect plugin) {
        this.plugin = plugin;
    }

    public static class ParseResult extends net.coreprotect.api.result.ParseResult {

        /**
         * Creates a new ParseResult from string array data.
         * 
         * @param data
         *            The string array data to parse
         */
        public ParseResult(String[] data) {
            super(data);
        }
    }

    /**
     * Converts a list of objects to a map for internal processing
     * 
     * @param list
     *            List of objects to convert
     * @return Map with objects as keys and Boolean false as values
     */
    private static Map<Object, Boolean> parseList(List<Object> list) {
        Map<Object, Boolean> result = new HashMap<>();

        if (list != null) {
            for (Object value : list) {
                if (value instanceof Integer) {
                    value = MaterialUtils.getType((Integer) value);
                }
                if (value instanceof Material || value instanceof EntityType || value instanceof String) {
                    result.put(value, false);
                }
            }
        }

        return result;
    }

    private static boolean isSupportedLegacyAction(Integer action, int lookup) {
        return action != null && (action == LookupActions.BLOCK_BREAK || action == LookupActions.BLOCK_PLACE || action == LookupActions.INTERACTION || (lookup == 1 && action == LookupActions.CONTAINER) || action == LookupActions.ENTITY_KILL || action == LookupActions.ENTITY_SPAWN);
    }

    /**
     * Returns the current API version.
     * 
     * @return The API version as an integer
     */
    public int APIVersion() {
        return API_VERSION;
    }

    /**
     * Performs a block lookup at the specified block.
     * 
     * @param block
     *            The block to look up
     * @param time
     *            Time constraint in seconds
     * @return List of results or null if API is disabled
     */
    public List<String[]> blockLookup(Block block, int time) {
        if (isEnabled()) {
            return BlockAPI.performLookup(block, time);
        }
        return null;
    }

    /**
     * Performs a typed block lookup at the specified block.
     *
     * @param block
     *            The block to look up
     * @param options
     *            Lookup options. World, location, and radius are ignored because the block supplies the exact location.
     * @return List of results or null if API is disabled
     */
    public List<BlockResult> blockLookup(Block block, LookupOptions options) {
        if (isEnabled()) {
            return BlockAPI.performLookup(block, options);
        }
        return null;
    }

    /**
     * Performs a typed lookup of block breaks, placements, and interactions using shared lookup options. Entity events are excluded.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<BlockResult> blockLookup(LookupOptions options) {
        if (isEnabled()) {
            return BlockAPI.performLookup(options);
        }
        return null;
    }

    /**
     * Performs a typed lookup of entity spawn and kill events.
     *
     * @param options
     *            Lookup options
     * @return List of results in an EntityResult format
     */
    public List<EntityResult> entityLookup(LookupOptions options) {
        if (isEnabled()) {
            return EntityAPI.performLookup(options);
        }
        return null;
    }

    /**
     * Performs a lookup on the queue data for the specified block.
     * 
     * @param block
     *            The block to look up
     * @return List of results
     */
    public List<String[]> queueLookup(Block block) {
        return QueueLookup.performLookup(block);
    }

    /**
     * Performs a container lookup at the specified location.
     * 
     * @param location
     *            The location to look up
     * @param time
     *            Time constraint in seconds
     * @return List of results or null if API is disabled
     */
    public List<ContainerResult> containerLookup(Location location, int time) {
        if (isEnabled()) {
            return BlockAPI.performContainerLookup(location, time);
        }
        return null;
    }

    /**
     * Performs a container lookup with shared lookup options.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<ContainerResult> containerLookup(LookupOptions options) {
        if (isEnabled()) {
            return BlockAPI.performContainerLookup(options);
        }
        return null;
    }

    /**
     * Performs a typed lookup on world item transactions.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<ItemResult> itemLookup(LookupOptions options) {
        if (isEnabled()) {
            return ItemAPI.performLookup(options);
        }
        return null;
    }

    /**
     * Performs a typed lookup on player inventory transactions.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<InventoryResult> inventoryLookup(LookupOptions options) {
        if (isEnabled()) {
            return InventoryAPI.performLookup(options);
        }
        return null;
    }

    /**
     * Performs a lookup on session data for the specified user.
     * 
     * @param user
     *            The user to look up
     * @param time
     *            Time constraint in seconds
     * @return List of results
     */
    public List<String[]> sessionLookup(String user, int time) {
        return SessionLookup.performLookup(user, time);
    }

    /**
     * Performs a typed lookup on session data.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<SessionResult> sessionLookup(LookupOptions options) {
        if (isEnabled()) {
            return SessionLookup.performLookup(options);
        }
        return null;
    }

    /**
     * Performs a username history lookup for the specified user.
     *
     * @param user
     *            The user or UUID to look up, or #global/null for all users
     * @param time
     *            Time constraint in seconds
     * @return List of results or null if API is disabled
     */
    public List<UsernameResult> usernameLookup(String user, int time) {
        if (isEnabled()) {
            return UsernameAPI.performLookup(user, time);
        }
        return null;
    }

    /**
     * Performs a username history lookup with shared lookup options.
     *
     * @param options
     *            Lookup options. User, time, and limit are applied; location and radius are ignored.
     * @return List of results or null if API is disabled
     */
    public List<UsernameResult> usernameLookup(LookupOptions options) {
        if (isEnabled()) {
            return UsernameAPI.performLookup(options);
        }
        return null;
    }

    /**
     * Performs a chat message lookup for the specified user.
     *
     * @param user
     *            The user to look up, or #global/null for all users
     * @param time
     *            Time constraint in seconds
     * @return List of results or null if API is disabled
     */
    public List<MessageResult> chatLookup(String user, int time) {
        if (isEnabled()) {
            return MessageAPI.performChatLookup(user, time);
        }
        return null;
    }

    /**
     * Performs a chat message lookup with shared lookup options.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<MessageResult> chatLookup(LookupOptions options) {
        if (isEnabled()) {
            return MessageAPI.performChatLookup(options);
        }
        return null;
    }

    /**
     * Performs a command lookup for the specified user.
     *
     * @param user
     *            The user to look up, or #global/null for all users
     * @param time
     *            Time constraint in seconds
     * @return List of results or null if API is disabled
     */
    public List<MessageResult> commandLookup(String user, int time) {
        if (isEnabled()) {
            return MessageAPI.performCommandLookup(user, time);
        }
        return null;
    }

    /**
     * Performs a command lookup with shared lookup options.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<MessageResult> commandLookup(LookupOptions options) {
        if (isEnabled()) {
            return MessageAPI.performCommandLookup(options);
        }
        return null;
    }

    /**
     * Performs a sign text lookup at the specified location.
     *
     * @param location
     *            The location to look up
     * @param time
     *            Time constraint in seconds
     * @return List of results or null if API is disabled
     */
    public List<SignResult> signLookup(Location location, int time) {
        if (isEnabled()) {
            return SignAPI.performLookup(location, time);
        }
        return null;
    }

    /**
     * Performs a sign text lookup with shared lookup options.
     *
     * @param options
     *            Lookup options
     * @return List of results or null if API is disabled
     */
    public List<SignResult> signLookup(LookupOptions options) {
        if (isEnabled()) {
            return SignAPI.performLookup(options);
        }
        return null;
    }

    /**
     * Determines if a user has placed a block at the specified location.
     * 
     * @param user
     *            The username to check
     * @param block
     *            The block to check
     * @param time
     *            Time constraint in seconds
     * @param offset
     *            Offset in seconds for the check
     * @return True if the user has placed the block within the specified time frame
     */
    public boolean hasPlaced(String user, Block block, int time, int offset) {
        return hasBlockAction(user, block, time, offset, LookupActions.BLOCK_PLACE);
    }

    /**
     * Determines if a user has removed a block at the specified location.
     * 
     * @param user
     *            The username to check
     * @param block
     *            The block to check
     * @param time
     *            Time constraint in seconds
     * @param offset
     *            Offset in seconds for the check
     * @return True if the user has removed the block within the specified time frame
     */
    public boolean hasRemoved(String user, Block block, int time, int offset) {
        return hasBlockAction(user, block, time, offset, LookupActions.BLOCK_BREAK);
    }

    private boolean hasBlockAction(String user, Block block, int time, int offset, int action) {
        if (!isEnabled() || user == null || user.isBlank() || block == null) {
            return false;
        }

        long timestamp = getCurrentTimeMillis();
        long offsetTime = timestamp - offset * 1000L;
        List<String[]> check = blockLookup(block, time);
        if (check == null) {
            return false;
        }

        for (String[] value : check) {
            ParseResult result = parseResult(value);
            if (user.equalsIgnoreCase(result.getPlayer()) && result.getActionId() == action && result.getTimestamp() <= offsetTime) {
                return true;
            }
        }

        return false;
    }

    /**
     * Gets the current time in milliseconds. Protected to allow mocking in tests.
     * 
     * @return Current time in milliseconds
     */
    protected long getCurrentTimeMillis() {
        return System.currentTimeMillis();
    }

    /**
     * Checks if the CoreProtect API is enabled.
     * 
     * @return True if the API is enabled
     */
    public boolean isEnabled() {
        return Config.getGlobal().API_ENABLED && (this.plugin == null || this.plugin.isEnabled());
    }

    /**
     * Logs a chat message for a player.
     * 
     * @param player
     *            The player who sent the message
     * @param message
     *            The chat message
     * @return True if the message was logged
     */
    public boolean logChat(Player player, String message) {
        if (!isEnabledForPlayer(player) || message == null || message.isBlank() || message.startsWith("/")) {
            return false;
        }

        String actor = player.getName();
        if (actor == null || actor.isBlank() || ConfigHandler.isBlacklisted(actor) || Consumer.isPersistenceHalted()) {
            return false;
        }

        return Queue.queuePlayerChat(player, message, System.currentTimeMillis() / 1000L, false);
    }

    /**
     * Logs a command executed by a player.
     * 
     * @param player
     *            The player who executed the command
     * @param command
     *            The command
     * @return True if the command was logged
     */
    public boolean logCommand(Player player, String command) {
        if (!isEnabledForPlayer(player) || command == null) {
            return false;
        }

        String content = command.trim();
        if (!content.startsWith("/")) {
            return false;
        }

        String actor = player.getName();
        if (actor == null || actor.isBlank() || ConfigHandler.isCommandBlacklisted(actor, content) || Consumer.isPersistenceHalted()) {
            return false;
        }

        Location location = player.getLocation();
        World world = location == null ? null : location.getWorld();
        if (world == null) {
            return false;
        }

        Config config = Config.getConfig(world);
        return config != null && config.PLAYER_COMMANDS
                && queuePlayerCommand(player, content, System.currentTimeMillis() / 1000L, location);
    }

    /**
     * Logs an interaction by a user at a location.
     * 
     * @param user
     *            The username
     * @param location
     *            The location
     * @return True if the interaction was logged
     */
    public boolean logInteraction(String user, Location location) {
        if (!isEnabled() || !isValidUserAndLocation(user, location)) {
            return false;
        }

        Block block = location.getBlock();
        Queue.queuePlayerInteraction(user, block.getLocation(), block.getType(), block.getBlockData().getAsString());
        return true;
    }

    /**
     * Logs a container transaction by a user at a location.
     * 
     * @param user
     *            The username
     * @param location
     *            The location
     * @return True if the transaction was logged
     */
    public boolean logContainerTransaction(String user, Location location) {
        if (!isEnabled() || !isValidUserAndLocation(user, location)) {
            return false;
        }

        return InventoryChangeListener.inventoryTransaction(user, location, null);
    }

    /**
     * Logs a container item transaction by a user at a location.
     *
     * @param user
     *            The username
     * @param location
     *            The container location
     * @param item
     *            The item moved
     * @param action
     *            The container action ("add" or "remove")
     * @return True if the transaction was logged
     */
    public boolean logContainerTransaction(String user, Location location, ItemStack item, String action) {
        if (!isEnabled() || !isValidUserAndLocation(user, location) || !isValidTransactionItem(item) || Consumer.isPersistenceHalted()) {
            return false;
        }

        Material itemType = item.getType();
        if (ConfigHandler.isBlacklisted(user) || ConfigHandler.isFilterBlacklisted(user, getMaterialKey(itemType))) {
            return false;
        }

        Location clonedLocation = location.clone();
        Location capturedLocation = clonedLocation != null ? clonedLocation : location;
        ItemStack clonedItem = item.clone();
        ItemStack capturedItem = clonedItem != null ? clonedItem : item;
        int parsedAction = parseContainerAction(action);
        World world = capturedLocation.getWorld();
        if (ConfigHandler.isFolia && PaperAdapter.ADAPTER != null
                && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(world, capturedLocation.getBlockX() >> 4, capturedLocation.getBlockZ() >> 4)) {
            CoreProtect plugin = CoreProtect.getInstance();
            if (plugin == null || !plugin.isEnabled()) {
                return false;
            }
            Scheduler.runTask(plugin, () -> {
                if (isEnabled() && !Consumer.isPersistenceHalted()) {
                    queueContainerItemTransaction(user, capturedLocation, capturedItem, parsedAction);
                }
            }, capturedLocation);
            return true;
        }

        return queueContainerItemTransaction(user, capturedLocation, capturedItem, parsedAction);
    }

    /**
     * Logs a world item transaction by a user at a location.
     *
     * @param user
     *            The username
     * @param location
     *            The transaction location
     * @param item
     *            The item involved
     * @param action
     *            The item transaction action name
     * @return True if the transaction was logged
     */
    public boolean logItemTransaction(String user, Location location, ItemStack item, String action) {
        if (!isEnabled() || !isValidUserAndLocation(user, location) || !isValidTransactionItem(item) || Consumer.isPersistenceHalted()) {
            return false;
        }

        Material itemType = item.getType();
        if (ConfigHandler.isBlacklisted(user) || ConfigHandler.isFilterBlacklisted(user, getMaterialKey(itemType))) {
            return false;
        }

        int parsedAction = ItemTransactionActions.parseAction(action);
        return Queue.queueSpecifiedItemTransaction(user, location, item, parsedAction);
    }

    /**
     * Logs a block placement by a user.
     * 
     * @param user
     *            The username
     * @param blockState
     *            The state of the block being placed
     * @return True if the placement was logged
     */
    public boolean logPlacement(String user, BlockState blockState) {
        if (!isEnabled() || !isValidUserAndBlockState(user, blockState)) {
            return false;
        }

        Queue.queueBlockPlace(user, blockState, blockState.getType(), null, blockState.getType(), -1, 0, blockState.getBlockData().getAsString());
        return true;
    }

    /**
     * Logs a block placement by a user with a specific material and block data.
     * 
     * @param user
     *            The username
     * @param location
     *            The location
     * @param type
     *            The material type
     * @param blockData
     *            The block data
     * @return True if the placement was logged
     */
    public boolean logPlacement(String user, Location location, Material type, BlockData blockData) {
        if (type == null || !isEnabled() || !isValidUserAndLocation(user, location)) {
            return false;
        }

        BlockState blockState = location.getBlock().getState();
        String blockDataString = blockData == null ? null : blockData.getAsString();
        Queue.queueBlockPlace(user, blockState, type, null, type, -1, 0, blockDataString);
        return true;
    }

    /**
     * Logs a block placement by a user with specific block data.
     *
     * @param user
     *            The username
     * @param location
     *            The location
     * @param blockData
     *            The block data
     * @return True if the placement was logged
     */
    public boolean logPlacement(String user, Location location, BlockData blockData) {
        return blockData != null && logPlacement(user, location, blockData.getMaterial(), blockData);
    }

    /**
     * Logs a block placement by a user with a specific material and data value.
     * 
     * @param user
     *            The username
     * @param location
     *            The location
     * @param type
     *            The material type
     * @param data
     *            The data value
     * @return True if the placement was logged
     * @deprecated Use {@link #logPlacement(String, Location, Material, BlockData)} instead
     */
    @Deprecated
    public boolean logPlacement(String user, Location location, Material type, byte data) {
        if (type == null || !isEnabled() || !isValidUserAndLocation(user, location)) {
            return false;
        }

        Queue.queueBlockPlace(user, location.getBlock().getState(), type, null, type, data, 1, null);
        return true;
    }

    /**
     * Logs a block removal by a user.
     * 
     * @param user
     *            The username
     * @param blockState
     *            The state of the block being removed
     * @return True if the removal was logged
     */
    public boolean logRemoval(String user, BlockState blockState) {
        if (!isEnabled() || !isValidUserAndBlockState(user, blockState)) {
            return false;
        }

        Queue.queueBlockBreak(user, blockState, blockState.getType(), blockState.getBlockData().getAsString(), 0);
        return true;
    }

    /**
     * Logs a block removal by a user with a specific material and block data.
     * 
     * @param user
     *            The username
     * @param location
     *            The location
     * @param type
     *            The material type
     * @param blockData
     *            The block data
     * @return True if the removal was logged
     */
    public boolean logRemoval(String user, Location location, Material type, BlockData blockData) {
        if (type == null || !isEnabled() || !isValidUserAndLocation(user, location)) {
            return false;
        }

        String blockDataString = blockData == null ? null : blockData.getAsString();
        Block block = location.getBlock();
        if (block.getType() == type) {
            Database.containerBreakCheck(user, type, block, null, location);
        }
        Queue.queueBlockBreak(user, block.getState(), type, blockDataString, 0);
        return true;
    }

    /**
     * Logs a block removal by a user with specific block data.
     *
     * @param user
     *            The username
     * @param location
     *            The location
     * @param blockData
     *            The block data
     * @return True if the removal was logged
     */
    public boolean logRemoval(String user, Location location, BlockData blockData) {
        return blockData != null && logRemoval(user, location, blockData.getMaterial(), blockData);
    }

    /**
     * Logs a block removal by a user with a specific material and data value.
     * 
     * @param user
     *            The username
     * @param location
     *            The location
     * @param type
     *            The material type
     * @param data
     *            The data value
     * @return True if the removal was logged
     * @deprecated Use {@link #logRemoval(String, Location, Material, BlockData)} instead
     */
    @Deprecated
    public boolean logRemoval(String user, Location location, Material type, byte data) {
        if (type == null || !type.isBlock() || !isEnabled() || !isValidUserAndLocation(user, location)) {
            return false;
        }

        Queue.queueBlockBreak(user, location.getBlock().getState(), type, type.createBlockData().getAsString(), data);
        return true;
    }

    /**
     * Parses lookup results into a ParseResult object.
     * 
     * @param results
     *            The results to parse
     * @return A ParseResult object containing the parsed data
     */
    public ParseResult parseResult(String[] results) {
        return new ParseResult(results);
    }

    /**
     * Performs a lookup operation with various filters.
     * 
     * @param time
     *            Time constraint in seconds
     * @param restrictUsers
     *            List of users to include in the lookup
     * @param excludeUsers
     *            List of users to exclude from the lookup
     * @param restrictBlocks
     *            List of blocks to include in the lookup
     * @param excludeBlocks
     *            List of blocks to exclude from the lookup
     * @param actionList
     *            List of actions to include in the lookup
     * @param radius
     *            Radius to search within
     * @param radiusLocation
     *            Center location for the radius search
     * @return List of results or null if the API is disabled
     */
    public List<String[]> performLookup(int time, List<String> restrictUsers, List<String> excludeUsers, List<Object> restrictBlocks, List<Object> excludeBlocks, List<Integer> actionList, int radius, Location radiusLocation) {
        if (!isEnabled()) {
            return null;
        }

        return processData(time, radius, radiusLocation, parseList(restrictBlocks), parseList(excludeBlocks), restrictUsers, excludeUsers, actionList, 0, 1, -1, -1, false);
    }

    /**
     * Performs a lookup operation with basic filters.
     * 
     * @param user
     *            The user to include in the lookup
     * @param time
     *            Time constraint in seconds
     * @param radius
     *            Radius to search within
     * @param location
     *            Center location for the radius search
     * @param restrict
     *            List of blocks to include in the lookup
     * @param exclude
     *            List of blocks to exclude from the lookup
     * @return List of results or null if the API is disabled
     * @deprecated Use {@link #performLookup(int, List, List, List, List, List, int, Location)} instead
     */
    @Deprecated
    public List<String[]> performLookup(String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude) {
        if (!isEnabled()) {
            return null;
        }

        return processData(user, time, radius, location, parseList(restrict), parseList(exclude), 0, 1, -1, -1, false);
    }

    /**
     * Performs a partial lookup operation with various filters and pagination support.
     * 
     * @param time
     *            Time constraint in seconds
     * @param restrictUsers
     *            List of users to include in the lookup
     * @param excludeUsers
     *            List of users to exclude from the lookup
     * @param restrictBlocks
     *            List of blocks to include in the lookup
     * @param excludeBlocks
     *            List of blocks to exclude from the lookup
     * @param actionList
     *            List of actions to include in the lookup
     * @param radius
     *            Radius to search within
     * @param radiusLocation
     *            Center location for the radius search
     * @param limitOffset
     *            Offset for pagination
     * @param limitCount
     *            Maximum number of results to return
     * @return List of results or null if the API is disabled
     */
    public List<String[]> performPartialLookup(int time, List<String> restrictUsers, List<String> excludeUsers, List<Object> restrictBlocks, List<Object> excludeBlocks, List<Integer> actionList, int radius, Location radiusLocation, int limitOffset, int limitCount) {
        if (!isEnabled()) {
            return null;
        }

        return processData(time, radius, radiusLocation, parseList(restrictBlocks), parseList(excludeBlocks), restrictUsers, excludeUsers, actionList, 0, 1, limitOffset, limitCount, true);
    }

    /**
     * Performs a partial lookup operation with basic filters and pagination support.
     * 
     * @param user
     *            The user to include in the lookup
     * @param time
     *            Time constraint in seconds
     * @param radius
     *            Radius to search within
     * @param location
     *            Center location for the radius search
     * @param restrict
     *            List of blocks to include in the lookup
     * @param exclude
     *            List of blocks to exclude from the lookup
     * @param limitOffset
     *            Offset for pagination
     * @param limitCount
     *            Maximum number of results to return
     * @return List of results or null if the API is disabled
     * @deprecated Use {@link #performPartialLookup(int, List, List, List, List, List, int, Location, int, int)} instead
     */
    @Deprecated
    public List<String[]> performPartialLookup(String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude, int limitOffset, int limitCount) {
        if (!isEnabled()) {
            return null;
        }

        return processData(user, time, radius, location, parseList(restrict), parseList(exclude), 0, 1, limitOffset, limitCount, true);
    }

    /**
     * Performs a database purge operation.
     * 
     * @param time
     *            Time in seconds for the purge operation
     */
    public void performPurge(int time) {
        if (time <= 0 || !isEnabled()) {
            return;
        }
        Server server = Bukkit.getServer();
        if (server == null) {
            return;
        }
        Runnable purge = () -> {
            if (isEnabled()) {
                server.dispatchCommand(server.getConsoleSender(), "co purge t:" + time + "s");
            }
        };
        if (!ConfigHandler.isFolia && server.isPrimaryThread()) {
            purge.run();
        }
        else {
            CoreProtect plugin = CoreProtect.getInstance();
            if (plugin != null) {
                Scheduler.runTask(plugin, purge);
            }
        }
    }

    /**
     * Performs a restore operation with various filters.
     * 
     * @param time
     *            Time constraint in seconds
     * @param restrictUsers
     *            List of users to include in the restore
     * @param excludeUsers
     *            List of users to exclude from the restore
     * @param restrictBlocks
     *            List of blocks to include in the restore
     * @param excludeBlocks
     *            List of blocks to exclude from the restore
     * @param actionList
     *            List of actions to include in the restore
     * @param radius
     *            Radius to restore within
     * @param radiusLocation
     *            Center location for the radius restore
     * @return List of results or null if the API is disabled
     */
    public List<String[]> performRestore(int time, List<String> restrictUsers, List<String> excludeUsers, List<Object> restrictBlocks, List<Object> excludeBlocks, List<Integer> actionList, int radius, Location radiusLocation) {
        if (!isEnabled()) {
            return null;
        }

        return processData(time, radius, radiusLocation, parseList(restrictBlocks), parseList(excludeBlocks), restrictUsers, excludeUsers, actionList, 1, 2, -1, -1, false);
    }

    /**
     * Performs a restore operation with basic filters.
     * 
     * @param user
     *            The user to include in the restore
     * @param time
     *            Time constraint in seconds
     * @param radius
     *            Radius to restore within
     * @param location
     *            Center location for the radius restore
     * @param restrict
     *            List of blocks to include in the restore
     * @param exclude
     *            List of blocks to exclude from the restore
     * @return List of results or null if the API is disabled
     * @deprecated Use {@link #performRestore(int, List, List, List, List, List, int, Location)} instead
     */
    @Deprecated
    public List<String[]> performRestore(String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude) {
        if (!isEnabled()) {
            return null;
        }

        return processData(user, time, radius, location, parseList(restrict), parseList(exclude), 1, 2, -1, -1, false);
    }

    /**
     * Performs a rollback operation with various filters.
     * 
     * @param time
     *            Time constraint in seconds
     * @param restrictUsers
     *            List of users to include in the rollback
     * @param excludeUsers
     *            List of users to exclude from the rollback
     * @param restrictBlocks
     *            List of blocks to include in the rollback
     * @param excludeBlocks
     *            List of blocks to exclude from the rollback
     * @param actionList
     *            List of actions to include in the rollback
     * @param radius
     *            Radius to rollback within
     * @param radiusLocation
     *            Center location for the radius rollback
     * @return List of results or null if the API is disabled
     */
    public List<String[]> performRollback(int time, List<String> restrictUsers, List<String> excludeUsers, List<Object> restrictBlocks, List<Object> excludeBlocks, List<Integer> actionList, int radius, Location radiusLocation) {
        if (!isEnabled()) {
            return null;
        }

        return processData(time, radius, radiusLocation, parseList(restrictBlocks), parseList(excludeBlocks), restrictUsers, excludeUsers, actionList, 0, 2, -1, -1, false);
    }

    /**
     * Performs a rollback operation with basic filters.
     * 
     * @param user
     *            The user to include in the rollback
     * @param time
     *            Time constraint in seconds
     * @param radius
     *            Radius to rollback within
     * @param location
     *            Center location for the radius rollback
     * @param restrict
     *            List of blocks to include in the rollback
     * @param exclude
     *            List of blocks to exclude from the rollback
     * @return List of results or null if the API is disabled
     * @deprecated Use {@link #performRollback(int, List, List, List, List, List, int, Location)} instead
     */
    @Deprecated
    public List<String[]> performRollback(String user, int time, int radius, Location location, List<Object> restrict, List<Object> exclude) {
        if (!isEnabled()) {
            return null;
        }

        return processData(user, time, radius, location, parseList(restrict), parseList(exclude), 0, 2, -1, -1, false);
    }

    /**
     * Processes a data request with various filters.
     * 
     * @param time
     *            Time constraint in seconds
     * @param radius
     *            Radius for the operation
     * @param location
     *            Center location for the radius
     * @param restrictBlocksMap
     *            Map of blocks to include in the operation
     * @param excludeBlocks
     *            Map of blocks to exclude from the operation
     * @param restrictUsers
     *            List of users to include in the operation
     * @param excludeUsers
     *            List of users to exclude from the operation
     * @param actionList
     *            List of actions to include in the operation
     * @param action
     *            Action type for the operation
     * @param lookup
     *            Lookup type for the operation
     * @param offset
     *            Offset for pagination
     * @param rowCount
     *            Maximum number of results to return
     * @param useLimit
     *            Whether to use pagination limits
     * @return List of results or null if the parameters are invalid
     */
    private List<String[]> processData(int time, int radius, Location location, Map<Object, Boolean> restrictBlocksMap, Map<Object, Boolean> excludeBlocks, List<String> restrictUsers, List<String> excludeUsers, List<Integer> actionList, int action, int lookup, int offset, int rowCount, boolean useLimit) {
        boolean restrictWorld = location != null;
        if ((restrictWorld && !location.isWorldLoaded()) || (!restrictWorld && radius > 0)) {
            return null;
        }
        List<String[]> result = new ArrayList<>();
        List<String> uuids = new ArrayList<>();

        restrictUsers = restrictUsers == null ? new ArrayList<>() : new ArrayList<>(restrictUsers);
        restrictUsers.removeIf(Objects::isNull);
        restrictUsers.replaceAll(user -> "#global".equalsIgnoreCase(user) ? "#global" : user);
        excludeUsers = excludeUsers == null ? new ArrayList<>() : new ArrayList<>(excludeUsers);
        excludeUsers.removeIf(Objects::isNull);
        boolean explicitActions = actionList != null && !actionList.isEmpty();
        actionList = actionList == null ? new ArrayList<>() : new ArrayList<>(actionList);
        if (explicitActions) {
            actionList.removeIf(actionListItem -> !isSupportedLegacyAction(actionListItem, lookup));
            if (actionList.isEmpty()) {
                return result;
            }
        }

        List<Object> restrictBlocks = new ArrayList<>(restrictBlocksMap.keySet());
        if (actionList.isEmpty() && !restrictBlocks.isEmpty()) {
            boolean addedMaterial = false;
            boolean addedEntity = false;

            for (Object argBlock : restrictBlocks) {
                if (argBlock instanceof Material && !addedMaterial) {
                    actionList.add(LookupActions.BLOCK_BREAK);
                    actionList.add(LookupActions.BLOCK_PLACE);
                    addedMaterial = true;
                }
                else if (argBlock instanceof EntityType && !addedEntity) {
                    actionList.add(LookupActions.ENTITY_KILL);
                    addedEntity = true;
                }
            }
        }

        if (actionList.isEmpty()) {
            actionList.add(LookupActions.BLOCK_BREAK);
            actionList.add(LookupActions.BLOCK_PLACE);
        }

        if (restrictUsers.isEmpty()) {
            restrictUsers.add("#global");
        }

        long timestamp = System.currentTimeMillis() / 1000L;
        long startTime = timestamp - time;
        long endTime = 0;

        if (radius < 1 && restrictUsers.contains("#global")) {
            return null;
        }

        if (lookup != 1 && Bukkit.isPrimaryThread()) {
            Chat.console(Phrase.build(Phrase.PRIMARY_THREAD_ERROR));
            return result;
        }

        Integer[] argRadius = null;
        if (radius > 0) {
            int x = location.getBlockX();
            int z = location.getBlockZ();
            int xMin = Util.clampCoordinate((long) x - radius);
            int xMax = Util.clampCoordinate((long) x + radius);
            int zMin = Util.clampCoordinate((long) z - radius);
            int zMax = Util.clampCoordinate((long) z + radius);
            argRadius = new Integer[] { radius, xMin, xMax, null, null, zMin, zMax, 0 };
        }

        if (lookup == 1 && CoreProtectRuntime.isReadGated() && !CoreProtectRuntime.active().canAcquireUnscopedRead()) {
            return result;
        }

        try (Connection connection = lookup == 1
                ? CoreProtectRuntime.acquirePostOpenReadConnection(Database.getConnection(false, 1000))
                : Database.getConnection(false, 1000)) {
            if (connection == null) {
                return result;
            }
            try (Statement statement = connection.createStatement()) {
                if (lookup == 1) {
                    if (useLimit) {
                        result = Lookup.performPartialLookup(statement, null, uuids, restrictUsers, restrictBlocks, excludeBlocks, excludeUsers, actionList, location, argRadius, null, startTime, endTime, offset, rowCount, restrictWorld, true);
                    }
                    else {
                        result = Lookup.performLookup(statement, null, uuids, restrictUsers, restrictBlocks, excludeBlocks, excludeUsers, actionList, location, argRadius, startTime, endTime, restrictWorld, true);
                    }
                }
                else {
                    String rollbackKey = "#api-" + API_ROLLBACK_SEQUENCE.incrementAndGet();
                    if (Consumer.claimRollback(rollbackKey) == Consumer.OperationStartResult.STARTED) {
                        try {
                            boolean verbose = false;
                            result = Rollback.performRollbackRestore(statement, null, uuids, restrictUsers, null, restrictBlocks, excludeBlocks, excludeUsers, actionList, location, argRadius, startTime, endTime, restrictWorld, false, verbose, action, 0);
                        }
                        finally {
                            Consumer.releaseRollback(rollbackKey);
                        }
                    }
                    else { // only print exception on development branch
                        ErrorReporter.report(new IllegalStateException("API rollback skipped: another database operation is active or persistence is halted"), ConfigHandler.EDITION_BRANCH.contains("-dev"));
                    }
                }
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }

        return result;
    }

    /**
     * Processes a data request with basic filters.
     * 
     * @param user
     *            The user to include in the operation
     * @param time
     *            Time constraint in seconds
     * @param radius
     *            Radius for the operation
     * @param location
     *            Center location for the radius
     * @param restrictBlocks
     *            Map of blocks to include in the operation
     * @param excludeBlocks
     *            Map of blocks to exclude from the operation
     * @param action
     *            Action type for the operation
     * @param lookup
     *            Lookup type for the operation
     * @param offset
     *            Offset for pagination
     * @param rowCount
     *            Maximum number of results to return
     * @param useLimit
     *            Whether to use pagination limits
     * @return List of results
     * @deprecated Use {@link #processData(int, int, Location, Map, Map, List, List, List, int, int, int, int, boolean)} instead
     */
    @Deprecated
    private List<String[]> processData(String user, int time, int radius, Location location, Map<Object, Boolean> restrictBlocks, Map<Object, Boolean> excludeBlocks, int action, int lookup, int offset, int rowCount, boolean useLimit) {
        ArrayList<String> restrictUsers = new ArrayList<>();
        if (user != null) {
            restrictUsers.add(user);
        }

        return processData(time, radius, location, restrictBlocks, excludeBlocks, restrictUsers, null, null, action, lookup, offset, rowCount, useLimit);
    }

    /**
     * Tests the API functionality.
     */
    public void testAPI() {
        Chat.console(Phrase.build(Phrase.API_TEST));
    }

    /**
     * Helper method to check if the API is enabled and the player is not null.
     * 
     * @param player
     *            The player to check
     * @return True if the API is enabled and the player is not null
     */
    private boolean isEnabledForPlayer(Player player) {
        return isEnabled() && player != null;
    }

    /**
     * Helper method to check if a user and location are valid.
     * 
     * @param user
     *            The username to check
     * @param location
     *            The location to check
     * @return True if the user and location are valid
     */
    private static boolean isValidUserAndLocation(String user, Location location) {
        if (user == null || user.isBlank() || location == null) {
            return false;
        }
        try {
            return location.getWorld() != null;
        }
        catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean isValidTransactionItem(ItemStack item) {
        if (item == null || item.getAmount() <= 0) {
            return false;
        }
        Material itemType = item.getType();
        return itemType != null && !BlockUtils.isAir(itemType);
    }

    private static String getMaterialKey(Material material) {
        return material.getKey() == null ? material.name() : material.getKey().toString();
    }

    private static int parseContainerAction(String action) {
        if (action == null) {
            return ItemTransactionActions.REMOVE;
        }
        String normalized = action.trim().toLowerCase(Locale.ROOT);
        return ("add".equals(normalized) || "container_add".equals(normalized))
                ? ItemTransactionActions.ADD
                : ItemTransactionActions.REMOVE;
    }

    private static boolean queueContainerItemTransaction(String user, Location location, ItemStack item, int action) {
        Block block = location.getBlock();
        Material containerType = block != null && block.getType() != null ? block.getType() : Material.CHEST;
        if (ConfigHandler.isBlacklisted(user) || ConfigHandler.isFilterBlacklisted(user, getMaterialKey(containerType))) {
            return false;
        }
        ItemStack[] empty = new ItemStack[0];
        ItemStack[] items = new ItemStack[] { item };
        InventoryChangeListener.flushCapturedContainerTransactions(location);
        return action == ItemTransactionActions.ADD
                ? tryQueueSpecifiedContainerTransaction(user, location, containerType, null, empty, items)
                : tryQueueSpecifiedContainerTransaction(user, location, containerType, null, items, empty);
    }

    private static boolean isValidUserAndBlockState(String user, BlockState blockState) {
        if (user == null || user.isBlank() || blockState == null) {
            return false;
        }
        try {
            return blockState.getWorld() != null;
        }
        catch (IllegalArgumentException | IllegalStateException ignored) {
            return false;
        }
    }
}
