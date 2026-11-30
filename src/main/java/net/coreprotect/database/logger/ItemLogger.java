package net.coreprotect.database.logger;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.database.Database;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.statement.ItemStatement;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.event.CoreProtectPreLogEvent;
import net.coreprotect.model.item.ItemTransactionActions;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.ItemUtils;
import net.coreprotect.utility.MaterialUtils;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.utility.serialize.ItemMetaHandler;

public class ItemLogger {

    public static final int ITEM_REMOVE = ItemTransactionActions.REMOVE;
    public static final int ITEM_ADD = ItemTransactionActions.ADD;
    public static final int ITEM_DROP = ItemTransactionActions.DROP;
    public static final int ITEM_PICKUP = ItemTransactionActions.PICKUP;
    public static final int ITEM_REMOVE_ENDER = ItemTransactionActions.REMOVE_ENDER;
    public static final int ITEM_ADD_ENDER = ItemTransactionActions.ADD_ENDER;
    public static final int ITEM_THROW = ItemTransactionActions.THROW;
    public static final int ITEM_SHOOT = ItemTransactionActions.SHOOT;
    public static final int ITEM_BREAK = ItemTransactionActions.BREAK;
    public static final int ITEM_DESTROY = ItemTransactionActions.DESTROY;
    public static final int ITEM_CREATE = ItemTransactionActions.CREATE;
    public static final int ITEM_SELL = ItemTransactionActions.SELL;
    public static final int ITEM_BUY = ItemTransactionActions.BUY;

    private ItemLogger() {
        throw new IllegalStateException("Database class");
    }

    public static void log(ConsumerWriteBatch preparedStmt, int batchCount, Location location, int offset, String user) {
        try {
            if (ConfigHandler.isBlacklisted(user)) {
                return;
            }

            prepare(location, offset, user).log(preparedStmt, batchCount, user);
        }
        catch (Exception e) {
            Database.handleWriteFailure(e);
        }
    }

    public static PreparedTransaction prepare(Location location, int offset, String user) {
        String key = getLoggingId(user, location);
        ItemStack[][] items = {
                take(ConfigHandler.itemsPickup, key), take(ConfigHandler.itemsDrop, key),
                take(ConfigHandler.itemsThrown, key), take(ConfigHandler.itemsShot, key),
                take(ConfigHandler.itemsBreak, key), take(ConfigHandler.itemsDestroy, key),
                take(ConfigHandler.itemsCreate, key), take(ConfigHandler.itemsSell, key), take(ConfigHandler.itemsBuy, key)
        };
        return new PreparedTransaction(location, (int) (System.currentTimeMillis() / 1000L) - offset, items);
    }

    public static String getLoggingId(String user, Location location) {
        World world = location.getWorld();
        UUID worldId = world == null ? null : world.getUID();
        String worldKey = worldId == null ? (world == null ? "" : world.getName()) : worldId.toString();
        return StringUtils.normalizeUsername(user).toLowerCase(Locale.ROOT) + "." + location.getBlockX() + "." + location.getBlockY() + "." + location.getBlockZ() + "." + worldKey;
    }

    public static Map<String, List<ItemStack>> pendingItems(int action) {
        switch (action) {
            case ITEM_PICKUP: return ConfigHandler.itemsPickup;
            case ITEM_DROP: return ConfigHandler.itemsDrop;
            case ITEM_THROW: return ConfigHandler.itemsThrown;
            case ITEM_SHOOT: return ConfigHandler.itemsShot;
            case ITEM_BREAK: return ConfigHandler.itemsBreak;
            case ITEM_DESTROY: return ConfigHandler.itemsDestroy;
            case ITEM_CREATE: return ConfigHandler.itemsCreate;
            case ITEM_SELL: return ConfigHandler.itemsSell;
            case ITEM_BUY: return ConfigHandler.itemsBuy;
            default: throw new IllegalArgumentException("Unsupported pending item action " + action);
        }
    }

    // Removing the whole list means an item appended after this point starts a new list for the next transaction.
    // Cloning waits for PreparedTransaction.log, so the detached items are stored for a retry before anything can throw
    private static ItemStack[] take(Map<String, List<ItemStack>> source, String key) {
        List<ItemStack> values = source.remove(key);
        return values == null ? new ItemStack[0] : values.toArray(new ItemStack[0]);
    }

    public static PreparedTransaction prepareSpecifiedTransaction(Location location, ItemStack item, int action) {
        ItemStack clonedItem = item == null ? null : item.clone();
        ItemStack capturedItem = clonedItem != null ? clonedItem : item;
        return new PreparedTransaction(location, (int) (System.currentTimeMillis() / 1000L), new int[] { action }, new ItemStack[][] { new ItemStack[] { capturedItem } });
    }

    public static final class PreparedTransaction {
        private static final int[] ACTIONS = { ITEM_PICKUP, ITEM_DROP, ITEM_THROW, ITEM_SHOOT, ITEM_BREAK, ITEM_DESTROY, ITEM_CREATE, ITEM_SELL, ITEM_BUY };
        private final Location location;
        private final int time;
        private final int[] actions;
        private final ItemStack[][] items;

        private PreparedTransaction(Location location, int time, ItemStack[][] items) {
            this(location, time, ACTIONS, items);
        }

        private PreparedTransaction(Location location, int time, int[] actions, ItemStack[][] items) {
            this.location = cloneLocation(location);
            this.time = time;
            this.actions = actions;
            this.items = items;
        }

        public void log(ConsumerWriteBatch batch, int batchCount, String user) {
            if (ConfigHandler.isBlacklisted(user)) {
                return;
            }
            for (int index = 0; index < items.length; index++) {
                // Clone before merging so a retry logs from the untouched detached items
                ItemStack[] group = ItemUtils.getContainerState(items[index]);
                ItemUtils.mergeItems(null, group);
                logTransaction(batch, batchCount, 0, user, cloneLocation(location), group, actions[index], time);
            }
        }

        private static Location cloneLocation(Location location) {
            if (location == null) {
                return null;
            }
            Location cloned = location.clone();
            return cloned != null ? cloned : location;
        }
    }

    protected static void logTransaction(ConsumerWriteBatch preparedStmt, int batchCount, int offset, String user, Location location, ItemStack[] items, int action) {
        logTransaction(preparedStmt, batchCount, offset, user, location, items, action, null, null);
    }

    protected static void logTransaction(ConsumerWriteBatch preparedStmt, int batchCount, int offset, String user, Location location, ItemStack[] items, int action, Integer preparedTime) {
        logTransaction(preparedStmt, batchCount, offset, user, location, items, action, preparedTime, null);
    }

    protected static void logTransaction(ConsumerWriteBatch preparedStmt, int batchCount, int offset, String user, Location location, ItemStack[] items, int action, Integer preparedTime, String containerKey) {
        try {
            if (items == null || ConfigHandler.isBlacklisted(user) || (containerKey != null && ConfigHandler.isFilterBlacklisted(user, containerKey))) {
                return;
            }
            for (ItemStack item : items) {
                Material itemType = item == null ? null : item.getType();
                if (item != null && item.getAmount() > 0 && itemType != null && !BlockUtils.isAir(itemType)) {
                    String itemKey = itemType.getKey().toString();
                    // Object[] metadata = new Object[] { slot, item.getItemMeta() };
                    if (ConfigHandler.isFilterBlacklisted(user, itemKey)) {
                        continue;
                    }

                    CoreProtectPreLogEvent event = LoggerPreLog.fire(user, location, CoreProtectPreLogEvent.Action.ITEM_TRANSACTION, action, itemType, null, null);
                    if (event == null || (containerKey != null && ConfigHandler.isFilterBlacklisted(event.getUser(), containerKey))
                            || ConfigHandler.isFilterBlacklisted(event.getUser(), itemKey)) {
                        continue;
                    }

                    List<List<Map<String, Object>>> data = ItemMetaHandler.serialize(item, null, null, 0);
                    if (data.isEmpty()) {
                        data = null;
                    }

                    int userId = UserStatement.getId(preparedStmt, event.getUser(), true);
                    Location eventLocation = event.getLocation();
                    int wid = WorldUtils.getWorldId(eventLocation.getWorld().getName());
                    int time = preparedTime == null ? (int) (System.currentTimeMillis() / 1000L) - offset : preparedTime;
                    int x = eventLocation.getBlockX();
                    int y = eventLocation.getBlockY();
                    int z = eventLocation.getBlockZ();
                    int typeId = MaterialUtils.getBlockId(itemType.name(), true);
                    int amount = item.getAmount();
                    ItemStatement.insert(preparedStmt, batchCount, time, userId, wid, x, y, z, typeId, data, amount, action);
                }
            }
        }
        catch (Exception e) {
            Database.handleWriteFailure(e);
        }
    }

}
