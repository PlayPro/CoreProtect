package net.coreprotect.consumer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.Bisected.Half;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Bed.Part;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.logger.ContainerLogger;
import net.coreprotect.database.logger.ItemLogger;
import net.coreprotect.listener.block.BlockUtil;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.model.SignState;
import net.coreprotect.model.entity.EntityContainerRollbackUpdate;
import net.coreprotect.model.entity.EntityContainerTransaction;
import net.coreprotect.model.entity.EntityInteraction;
import net.coreprotect.model.entity.EntityInteractionAction;
import net.coreprotect.model.entity.EntityInteractionOrigin;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.thread.CacheHandler;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.BlockUtils;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.EntityUtils;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.StringUtils;
import net.coreprotect.utility.WorldUtils;
import net.coreprotect.worldedit.WorldEditBlockState;

public class Queue {

    private static final int MAX_ROLLBACK_ROWS_PER_RECORD = 100_000;

    public static synchronized void addForceContainer(String id, ItemStack[] container) {
        if (container == null) {
            return;
        }

        ConfigHandler.forceContainer.computeIfAbsent(id, k -> new ArrayList<>()).add(container);
    }

    public static synchronized void setForceContainer(String id, ItemStack[] container) {
        if (container == null) {
            return;
        }

        List<ItemStack[]> forceList = new ArrayList<>();
        forceList.add(container);
        ConfigHandler.forceContainer.put(id, forceList);
    }

    public static ItemStack[] pollForceContainer(String id) {
        return pollForceContainer(id, 0);
    }

    public static synchronized ItemStack[] pollForceContainer(String id, int index) {
        List<ItemStack[]> forceList = ConfigHandler.forceContainer.get(id);
        if (forceList == null) {
            return null;
        }

        ItemStack[] container = index < 0 || index >= forceList.size() ? null : forceList.remove(index);
        if (forceList.isEmpty()) {
            ConfigHandler.forceContainer.remove(id);
        }

        return container;
    }

    public static synchronized ItemStack[] peekForceContainer(String id) {
        List<ItemStack[]> forceList = ConfigHandler.forceContainer.get(id);
        return (forceList == null || forceList.isEmpty()) ? null : forceList.get(0);
    }

    public static synchronized int getForceContainerSize(String id) {
        List<ItemStack[]> forceList = ConfigHandler.forceContainer.get(id);
        return forceList == null ? 0 : forceList.size();
    }

    public static synchronized void removeForceContainer(String id) {
        ConfigHandler.forceContainer.remove(id);
    }

    public static synchronized int getChestId(String id) {
        int chestId = ConfigHandler.loggingChest.getOrDefault(id, -1) + 1;
        ConfigHandler.loggingChest.put(id, chestId);
        return chestId;
    }

    private static boolean queueStandardData(Object[] data, String[] user, Object object, boolean first, long reservation) {
        return queueStandardData(data, user, object, first, null, reservation);
    }

    private static synchronized boolean queueStandardData(Object[] data, String[] user, Object object, boolean first, Object detail, long reservation) {
        boolean rollbackPublication = Process.isRollbackPublication((int) data[1], object);
        if (Consumer.isPersistenceHalted()) {
            Consumer.completeReservation(reservation, 1);
            if (rollbackPublication) {
                throw new IllegalStateException("Database persistence halted before rollback state could be queued");
            }
            return false;
        }
        int currentConsumer = (int) (reservation >>> 32);
        int consumerId = (int) reservation;
        boolean published = false;
        if (rollbackPublication) {
            Consumer.registerRollbackPublications(1);
        }
        try {
            if (user != null && user.length > 0 && user[0] != null) {
                user[0] = StringUtils.normalizeUsername(user[0]);
            }
            data[0] = consumerId;
            Object payload = detail == null ? object : new QueuePayload(object, detail);
            Consumer.consumerUsers.get(currentConsumer).put(consumerId, user);
            Consumer.consumerObjects.get(currentConsumer).put(consumerId, payload);
            if (first) {
                Consumer.consumer.get(currentConsumer).add(0, data);
            }
            else {
                Consumer.consumer.get(currentConsumer).add(data);
            }
            Consumer.registerConsumerRecord(currentConsumer, consumerId, data, user, payload, first);
            published = true;
        }
        finally {
            try {
                if (!published) {
                    Consumer.unregisterConsumerRecord(currentConsumer, data);
                    Consumer.consumer.get(currentConsumer).remove(data);
                    Consumer.consumerUsers.get(currentConsumer).remove(consumerId);
                    Consumer.consumerObjects.get(currentConsumer).remove(consumerId);
                    if (rollbackPublication) {
                        Consumer.completeRollbackPublications(1);
                    }
                }
            }
            finally {
                Consumer.completeReservation(reservation, 1);
            }
        }
        return published;
    }

    private static Location getBlockLocation(Location location) {
        return new Location(location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    protected static void queueArtInsert(int id, String name) {
        queueStandardData(new Object[] { null, Process.ART_INSERT, null, 0, null, 0, id, null }, new String[] { null, null }, name, false, Consumer.reserveConsumer());
    }

    public static void queueBlockBreak(String user, BlockState block, Material type, String blockData, int extraData) {
        queueBlockBreak(user, block, type, blockData, null, extraData, 0, null);
    }

    public static void queueBlockBreak(String user, BlockState block, Material type, String blockData, int extraData, String deferredArtName) {
        queueBlockBreak(user, block, type, blockData, null, extraData, 0, deferredArtName);
    }

    protected static void queueBlockBreakValidate(final String user, final Block block, final BlockState blockState, final Material type, final String blockData, final int extraData, int ticks) {
        Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> {
            try {
                if (!Objects.equals(block.getType(), type)) {
                    queueBlockBreak(user, blockState, type, blockData, null, extraData, 0);
                }
            }
            catch (Exception e) {
                ErrorReporter.report(e);
            }
        }, block.getLocation(), ticks);
    }

    public static void queueBlockBreak(String user, BlockState block, Material type, String blockData, Material breakType, int extraData, int blockNumber) {
        queueBlockBreak(user, block, type, blockData, breakType, extraData, blockNumber, null);
    }

    /** Queue the root player break and its already-captured optional Slimefun state together. */
    public static void queueBlockBreakWithMachineSnapshot(String user, BlockState block, Material type, String blockData, Material breakType, int extraData, int blockNumber, net.coreprotect.slimefun.MachineBreakSnapshot snapshot) {
        queueBlockBreak(user, block, type, blockData, breakType, extraData, blockNumber, snapshot);
    }

    private static void queueBlockBreak(String user, BlockState block, Material type, String blockData, Material breakType, int extraData, int blockNumber, Object capturedDetail) {
        boolean matchingMaterial = type != null && block != null && type == block.getType();
        if (matchingMaterial && type == Material.SPAWNER && block instanceof CreatureSpawner) { // Mob spawner
            CreatureSpawner mobSpawner = (CreatureSpawner) block;
            EntityType spawnedType = mobSpawner.getSpawnedType();
            extraData = spawnedType != null ? EntityUtils.getEntityId(spawnedType) : 0;
        }
        else if (matchingMaterial && BlockGroup.LOGGED_BY_LOWER_HALF.contains(type)) { // Double plant
            if (block.getBlockData() instanceof Bisected) {
                if (((Bisected) block.getBlockData()).getHalf().equals(Half.TOP)) {
                    if (blockNumber == 5) {
                        return;
                    }

                    if (block.getY() > BukkitAdapter.ADAPTER.getMinHeight(block.getWorld())) {
                        block = block instanceof WorldEditBlockState ? ((WorldEditBlockState) block).getLowerHalf() : block.getWorld().getBlockAt(block.getX(), block.getY() - 1, block.getZ()).getState();
                        if (block == null || type != block.getType()) {
                            return;
                        }

                        blockData = block.getBlockData().getAsString();
                    }
                }
            }
        }
        else if (matchingMaterial && type.name().endsWith("_BED") && block.getBlockData() instanceof Bed) {
            if (((Bed) block.getBlockData()).getPart().equals(Part.HEAD)) {
                return;
            }
        }

        Object detail = capturedDetail instanceof net.coreprotect.slimefun.MachineBreakSnapshot ? capturedDetail
                : (extraData < 0 && type == Material.PAINTING && capturedDetail instanceof String && !((String) capturedDetail).isEmpty()) ? capturedDetail : null;
        queueStandardData(new Object[] { null, Process.BLOCK_BREAK, type, extraData, breakType, 0, blockNumber, blockData }, new String[] { user, null }, block, false, detail, Consumer.reserveConsumer());
    }

    public static void queueBlockPlace(String user, BlockState blockLocation, Material blockType, BlockState blockReplaced, Material forceType, int forceD, int forceData, String blockData) {
        queueBlockPlace(user, blockLocation, blockType, blockReplaced, forceType, forceD, forceData, blockData, null);
    }

    public static void queueBlockPlace(String user, BlockState blockLocation, Material blockType, BlockState blockReplaced, Material forceType, int forceD, int forceData, String blockData, String deferredArtName) {
        // If force_data equals "1", current block data will be used in consumer.
        Material type = blockType;
        int data = 0;
        Material replaceType = null;
        int replaceData = 0;

        if (type == Material.SPAWNER && (forceType == null || forceType == type) && blockLocation instanceof CreatureSpawner && blockLocation.getType() == type) { // Mob spawner
            CreatureSpawner mobSpawner = (CreatureSpawner) blockLocation;
            EntityType spawnedType = mobSpawner.getSpawnedType();
            data = spawnedType != null ? EntityUtils.getEntityId(spawnedType) : 0;
            forceData = 1;
        }

        if (blockReplaced != null) {
            replaceType = blockReplaced.getType();
            replaceData = 0;

            if (BlockGroup.LOGGED_BY_LOWER_HALF.contains(replaceType) && blockReplaced.getBlockData() instanceof Bisected
                    && ((Bisected) blockReplaced.getBlockData()).getHalf() == Half.TOP
                    && blockReplaced.getY() > BukkitAdapter.ADAPTER.getMinHeight(blockReplaced.getWorld())) {
                BlockState blockBelow = blockReplaced.getWorld().getBlockAt(blockReplaced.getX(), blockReplaced.getY() - 1, blockReplaced.getZ()).getState();
                if (blockBelow.getType() == replaceType && blockBelow.getBlockData() instanceof Bisected
                        && ((Bisected) blockBelow.getBlockData()).getHalf() == Half.BOTTOM) {
                    Queue.queueBlockBreak(user, blockBelow, replaceType, blockBelow.getBlockData().getAsString(), 0);
                }
            }
        }

        if (forceType != null) {
            type = forceType;
            forceData = 1;
        }

        Object detail = null;
        if (forceD != -1) {
            data = forceD;
            forceData = 1;
        }
        else if (type == Material.PAINTING && deferredArtName != null && !deferredArtName.isEmpty()) {
            data = -1;
            forceData = 1;
            detail = deferredArtName;
        }

        String replacedBlockData = null;
        if (blockReplaced != null) {
            replacedBlockData = blockReplaced.getBlockData().getAsString();
        }

        queueStandardData(new Object[] { null, Process.BLOCK_PLACE, type, data, replaceType, replaceData, forceData, blockData, replacedBlockData }, new String[] { user, null }, blockLocation, false, detail, Consumer.reserveConsumer());
    }

    protected static void queueBlockPlaceDelayed(final String user, final Location placed, final Material type, final String blockData, final BlockState replaced, int ticks) {
        Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> {
            try {
                queueBlockPlace(user, placed.getBlock().getState(), type, replaced, null, -1, 0, blockData);
            }
            catch (Exception e) {
                ErrorReporter.report(e);
            }
        }, placed, ticks);
    }

    public static void queueBlockPlaceValidate(final String user, final BlockState blockLocation, final Block block, final BlockState blockReplaced, final Material forceT, final int forceD, final int forceData, final String blockData, int ticks) {
        queueBlockPlaceValidate(user, blockLocation, block, blockReplaced, forceT, forceD, forceData, blockData, ticks, false);
    }

    public static void queueBlockPlaceValidate(final String user, final BlockState blockLocation, final Block block, final BlockState blockReplaced, final Material forceT, final int forceD, final int forceData, final String blockData, int ticks, boolean cacheLookup) {
        Scheduler.scheduleSyncDelayedTask(CoreProtect.getInstance(), () -> {
            try {
                Material blockType = block.getType();
                BlockState replacedBlock = blockReplaced;
                boolean placed = Objects.equals(blockType, forceT);
                if (!placed && forceT == Material.WATER) {
                    BlockData currentBlockData = block.getBlockData();
                    if (currentBlockData instanceof Waterlogged) {
                        Waterlogged waterlogged = (Waterlogged) currentBlockData;
                        if (waterlogged.isWaterlogged()) {
                            boolean wasWaterlogged = false;
                            if (blockReplaced != null) {
                                BlockData replacedBlockData = blockReplaced.getBlockData();
                                if (replacedBlockData instanceof Waterlogged) {
                                    wasWaterlogged = ((Waterlogged) replacedBlockData).isWaterlogged();
                                }
                            }

                            if (!wasWaterlogged) {
                                placed = true;
                                replacedBlock = null;
                            }
                        }
                    }
                }

                if (placed) {
                    BlockState blockStateLocation = blockLocation;
                    if (blockType != null && Objects.equals(blockType, forceT) && Config.getConfig(blockLocation.getWorld()).BLOCK_MOVEMENT) {
                        blockStateLocation = BlockUtil.gravityScan(blockLocation.getLocation(), blockType, user).getState();
                    }

                    if (cacheLookup) {
                        Location cacheLocation = blockStateLocation.getLocation();
                        CacheHandler.recordBlockSource(cacheLocation.getWorld(), cacheLocation.getBlockX(), cacheLocation.getBlockY(), cacheLocation.getBlockZ(), StringUtils.normalizeUsername(user), forceT);
                    }

                    queueBlockPlace(user, blockStateLocation, blockType, replacedBlock, forceT, forceD, forceData, blockData);
                }
            }
            catch (Exception e) {
                ErrorReporter.report(e);
            }
        }, blockLocation.getLocation(), ticks);
    }

    public static void queueContainerBreak(String user, Location location, Material type, ItemStack[] oldInventory) {
        queueStandardData(new Object[] { null, Process.CONTAINER_BREAK, type, 0, null, 0, 0, null }, new String[] { user, null }, location, false, oldInventory, Consumer.reserveConsumer());
    }

    public static synchronized void queueContainerTransaction(String user, Location location, Material type, Object inventory, int chestId) {
        queueStandardData(new Object[] { null, Process.CONTAINER_TRANSACTION, type, 0, null, 0, chestId, null }, new String[] { user, null }, location, false, inventory, Consumer.reserveConsumer());
    }

    public static void queueSpecifiedContainerTransaction(String user, Location location, Material type, BlockFace face, ItemStack[] before, ItemStack[] after) {
        tryQueueSpecifiedContainerTransaction(user, location, type, face, before, after);
    }

    protected static boolean tryQueueSpecifiedContainerTransaction(String user, Location location, Material type, BlockFace face, ItemStack[] before, ItemStack[] after) {
        if (user == null || user.isEmpty() || location == null || location.getWorld() == null || type == null || before == null || after == null) {
            return false;
        }
        ContainerLogger.PreparedTransaction transaction = ContainerLogger.prepareSpecifiedTransaction(location, type, face, before, after);
        return queueStandardData(new Object[] { null, Process.CONTAINER_TRANSACTION, type, 0, null, 0, 0, null }, new String[] { user, null }, transaction, false, Consumer.reserveConsumer());
    }

    public static void queueEntityContainerTransaction(String user, java.util.UUID entityUuid, Location currentLocation, ItemStack[] oldContents, ItemStack[] newContents) {
        queueEntityContainerTransaction(user, entityUuid, null, currentLocation, oldContents, newContents);
    }

    public static void queueEntityContainerTransaction(String user, java.util.UUID entityUuid, EntityType entityType, Location currentLocation, ItemStack[] oldContents, ItemStack[] newContents) {
        queueEntityContainerTransaction(user, new EntityContainerTransaction(entityUuid, entityType, currentLocation, oldContents, newContents));
    }

    public static void queueEntityContainerTransaction(String user, EntityContainerTransaction transaction) {
        if (user == null || user.isEmpty() || transaction == null) {
            return;
        }
        queueStandardData(new Object[] { null, Process.ENTITY_CONTAINER_TRANSACTION, null, 0, null, 0, 0, null }, new String[] { user, null }, transaction, false, Consumer.reserveConsumer());
    }

    public static void queueEntityInteraction(String user, Entity entity, EntityInteractionAction action) {
        queueEntityInteraction(user, entity, action, null);
    }

    public static void queueEntityInteraction(String user, Entity entity, EntityInteractionAction action, byte[] metadata) {
        if (user == null || user.trim().isEmpty() || entity == null || action == null) {
            return;
        }
        Location currentLocation = entity.getLocation();
        EntityInteractionOrigin origin = EntitySpawnTracking.getOrCreateInteractionOrigin(entity);
        if (origin == null || currentLocation.getWorld() == null) {
            return;
        }
        boolean promotion = EntitySpawnTracking.beginDatabaseIdentityPromotion(entity);
        EntityInteraction interaction = new EntityInteraction(entity.getUniqueId(), entity.getType(), origin, currentLocation, action, metadata).withIdentityPromotion(promotion);
        queueEntityInteraction(user, interaction);
    }

    public static void queueEntityInteraction(String user, EntityInteraction interaction) {
        if (user == null || user.trim().isEmpty() || interaction == null) {
            if (interaction != null && interaction.hasIdentityPromotion()) {
                EntitySpawnTracking.cancelDatabaseIdentityPromotion(interaction.getEntityUuid(), interaction.getCurrentLocation());
            }
            return;
        }
        queueReservedEntityInteraction(user, interaction, reserveEntityInteractionQueue());
    }

    public static long reserveEntityInteractionQueue() {
        return Consumer.reserveConsumer();
    }

    public static void queueReservedEntityInteraction(String user, EntityInteraction interaction, long reservation) {
        boolean queued = false;
        try {
            if (user == null || user.trim().isEmpty() || interaction == null) {
                Consumer.completeReservation(reservation, 1);
                return;
            }
            queued = queueStandardData(new Object[] { null, Process.ENTITY_INTERACTION, null, 0, null, 0, 0, null }, new String[] { user, null }, interaction, false, reservation);
        }
        finally {
            if (!queued && interaction != null && interaction.hasIdentityPromotion()) {
                EntitySpawnTracking.cancelDatabaseIdentityPromotion(interaction.getEntityUuid(), interaction.getCurrentLocation());
            }
        }
    }

    public static void queuePendingItems(String user, Location location, int time, int offset, int action, ItemStack... items) {
        queuePendingItems(user, location, time, offset, Map.of(action, Arrays.asList(items)));
    }

    public static void queuePendingItems(String user, Location location, int time, int offset, Map<Integer, List<ItemStack>> groups) {
        Map<Integer, List<ItemStack>> snapshots = new HashMap<>();
        for (Map.Entry<Integer, List<ItemStack>> entry : groups.entrySet()) {
            List<ItemStack> items = new ArrayList<>();
            for (ItemStack item : entry.getValue()) {
                if (item != null && item.getType() != null && !BlockUtils.isAir(item.getType()) && item.getAmount() > 0) {
                    items.add(item.clone());
                }
            }
            if (!items.isEmpty()) {
                ItemLogger.pendingItems(entry.getKey());
                snapshots.put(entry.getKey(), items);
            }
        }
        if (snapshots.isEmpty()) {
            return;
        }

        Location position = location.clone();
        String key = ItemLogger.getLoggingId(user, position);
        synchronized (Queue.class) {
            int generation = ConfigHandler.loggingItem.getOrDefault(key, -1) + 1;
            if (queueItemTransaction(user, position, time, offset, generation)) {
                snapshots.forEach((action, items) -> ItemLogger.pendingItems(action).computeIfAbsent(key, ignored -> new ArrayList<>()).addAll(items));
                ConfigHandler.loggingItem.put(key, generation);
            }
        }
    }

    protected static boolean queueSpecifiedItemTransaction(String user, Location location, ItemStack item, int action) {
        if (user == null || user.isBlank() || location == null || location.getWorld() == null || item == null || item.getAmount() <= 0 || item.getType() == null || BlockUtils.isAir(item.getType())) {
            return false;
        }
        ItemLogger.PreparedTransaction transaction = ItemLogger.prepareSpecifiedTransaction(location, item, action);
        return queueStandardData(new Object[] { null, Process.ITEM_TRANSACTION, null, 0, null, 0, 0, null }, new String[] { user, null }, transaction, false, Consumer.reserveConsumer());
    }

    public static boolean queueItemTransaction(String user, Location location, int time, int offset, int itemId) {
        return queueStandardData(new Object[] { null, Process.ITEM_TRANSACTION, null, offset, null, time, itemId, null }, new String[] { user, null }, location, false, Consumer.reserveConsumer());
    }

    protected static void queueEntityInsert(int id, String name) {
        queueStandardData(new Object[] { null, Process.ENTITY_INSERT, null, 0, null, 0, id, null }, new String[] { null, null }, name, false, Consumer.reserveConsumer());
    }

    public static void queueEntityKill(String user, Location location, List<Object> data, EntityType type) {
        queueStandardData(new Object[] { null, Process.ENTITY_KILL, null, 0, null, 0, 0, null }, new String[] { user, null }, new Object[] { getBlockLocation(location), type, null }, false, data, Consumer.reserveConsumer());
    }

    protected static void queueEntitySpawn(String user, BlockState block, EntityType type, int data) {
        enqueueEntitySpawn(user, block, type, data);
    }

    protected static void queueEntitySpawn(String user, BlockState block, int storedTypeId, int data) {
        enqueueEntitySpawn(user, block, storedTypeId, data);
    }

    private static void enqueueEntitySpawn(String user, BlockState block, Object type, int data) {
        queueStandardData(new Object[] { null, Process.ENTITY_SPAWN, null, 0, null, 0, data, null }, new String[] { user, null }, new Object[] { block, type }, false, Consumer.reserveConsumer());
    }

    public static void queueEntitySpawnLog(String user, java.util.UUID uuid, EntityType type, Location location) {
        queueEntitySpawnLog(user, EntitySpawnData.log(uuid, type, location));
    }

    public static void queueEntitySpawnLog(String user, EntitySpawnData spawnData) {
        queueStandardData(new Object[] { null, Process.ENTITY_SPAWN_LOG, null, 0, null, 0, 0, null }, new String[] { user, null }, spawnData, false, Consumer.reserveConsumer());
    }

    public static void queueEntitySpawnLocation(java.util.UUID uuid, Location location, long verificationEpoch) {
        queueEntitySpawnUpdate(EntitySpawnData.location(uuid, location, verificationEpoch));
    }

    public static void queueEntitySpawnRemoved(java.util.UUID uuid, Location location) {
        if (uuid == null || location == null || location.getWorld() == null) {
            return;
        }
        int worldId = WorldUtils.getWorldId(location.getWorld().getName());
        if (worldId < 0) {
            queueEntitySpawnUpdate(EntitySpawnData.removed(uuid, location));
            return;
        }
        queueEntitySpawnRemoved(uuid, new EntityInteractionOrigin(worldId, location.getX(), location.getY(), location.getZ()), location);
    }

    public static void queueEntitySpawnRemoved(Entity entity) {
        if (entity == null) {
            return;
        }
        Location location = entity.getLocation();
        EntityInteractionOrigin origin = EntitySpawnTracking.getOrCreateInteractionOrigin(entity);
        if (location.getWorld() == null) {
            return;
        }
        if (origin == null) {
            queueEntitySpawnUpdate(EntitySpawnData.removed(entity.getUniqueId(), location));
            return;
        }
        queueEntitySpawnRemoved(entity.getUniqueId(), origin, location);
    }

    private static void queueEntitySpawnRemoved(java.util.UUID uuid, EntityInteractionOrigin origin, Location location) {
        int time = (int) (System.currentTimeMillis() / 1000L);
        queueEntitySpawnUpdate(EntitySpawnData.removed(uuid, origin, location, time));
    }

    public static void queueEntitySpawnRevived(java.util.UUID previousUuid, java.util.UUID uuid, Location location) {
        queueEntitySpawnUpdate(EntitySpawnData.revived(previousUuid, uuid, location));
    }

    public static boolean queueEntitySpawnUpdate(EntitySpawnData update) {
        return queueStandardData(new Object[] { null, Process.ENTITY_SPAWN_UPDATE, null, 0, null, 0, 0, null }, new String[] { null, null }, update, false, Consumer.reserveConsumer());
    }

    public static void queueEntitySpawnUpdateFirst(EntitySpawnData update) {
        queueStandardData(new Object[] { null, Process.ENTITY_SPAWN_UPDATE, null, 0, null, 0, 0, null }, new String[] { null, null }, update, true, Consumer.reserveConsumer());
    }

    protected static void queueMaterialInsert(int id, String name) {
        queueStandardData(new Object[] { null, Process.MATERIAL_INSERT, null, 0, null, 0, id, null }, new String[] { null, null }, name, false, Consumer.reserveConsumer());
    }

    protected static void queueBlockDataInsert(int id, String data) {
        queueStandardData(new Object[] { null, Process.BLOCKDATA_INSERT, null, 0, null, 0, id, null }, new String[] { null, null }, data, false, Consumer.reserveConsumer());
    }

    public static void queueNaturalBlockBreak(String user, BlockState block, Block relative, Material type, String blockData, int data) {
        queueNaturalBlockBreak(user, block, relative, type, blockData, data, null);
    }

    public static void queueNaturalBlockBreak(String user, BlockState block, Block relative, Material type, String blockData, int data, String deferredArtName) {
        List<BlockState> blockStates = new ArrayList<>();
        if (relative != null) {
            blockStates.add(relative.getState());
        }

        Object[] row = (data < 0 && type == Material.PAINTING && deferredArtName != null && !deferredArtName.isEmpty())
                ? new Object[] { null, Process.NATURAL_BLOCK_BREAK, type, data, null, 0, 0, blockData, deferredArtName }
                : new Object[] { null, Process.NATURAL_BLOCK_BREAK, type, data, null, 0, 0, blockData };
        queueStandardData(row, new String[] { user, null }, block, false, blockStates, Consumer.reserveConsumer());
    }

    public static boolean queuePlayerChat(Player player, String message, long timestamp, boolean cancelled) {
        if (message == null || message.isBlank() || message.startsWith("/")) {
            return false;
        }
        boolean folia = ConfigHandler.isFolia;
        if (folia ? PaperAdapter.ADAPTER.isOwnedByCurrentRegion(player) : Bukkit.isPrimaryThread()) {
            return capturePlayerChat(player, message, timestamp, cancelled);
        }
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null) {
            return false;
        }
        Runnable capture = () -> capturePlayerChat(player, message, timestamp, cancelled);
        if (folia) {
            return PaperAdapter.ADAPTER.executeEntityTask(plugin, player, capture, null);
        }
        Scheduler.runTask(plugin, capture, player);
        return true;
    }

    private static boolean capturePlayerChat(Player player, String message, long timestamp, boolean cancelled) {
        Location location = player.getLocation();
        if (location == null || location.getWorld() == null) {
            return false;
        }
        Config config = Config.getConfig(location.getWorld());
        if (config == null || !config.PLAYER_MESSAGES || (cancelled && !config.LOG_CANCELLED_CHAT)) {
            return false;
        }
        return queueStandardData(new Object[] { null, Process.PLAYER_CHAT, null, 0, null, 0, 0, null }, new String[] { player.getName(), null }, new Object[] { timestamp, location.clone() }, false, message, Consumer.reserveConsumer());
    }

    public static void queuePlayerCommand(Player player, String message, long timestamp) {
        queuePlayerCommand(player, message, timestamp, player.getLocation());
    }

    protected static boolean queuePlayerCommand(Player player, String message, long timestamp, Location location) {
        if (location == null || location.getWorld() == null) {
            return false;
        }
        return queueStandardData(new Object[] { null, Process.PLAYER_COMMAND, null, 0, null, 0, 0, null }, new String[] { player.getName(), null }, new Object[] { timestamp, location.clone() }, false, message, Consumer.reserveConsumer());
    }

    public static void queuePlayerInteraction(String user, BlockState block, Material type) {
        queuePlayerInteraction(user, block.getLocation(), type, block.getBlockData().getAsString());
    }

    public static void queuePlayerInteraction(String user, Location location, Material type, String blockData) {
        queueStandardData(new Object[] { null, Process.PLAYER_INTERACTION, type, 0, null, 0, 0, blockData }, new String[] { user, null }, getBlockLocation(location), false, Consumer.reserveConsumer());
    }

    public static void queuePlayerKill(String user, Location location, String player) {
        queueStandardData(new Object[] { null, Process.PLAYER_KILL, null, 0, null, 0, 0, null }, new String[] { user, null }, new Object[] { getBlockLocation(location), player }, false, Consumer.reserveConsumer());
    }

    public static void queuePlayerLogin(Player player, int time, int configSessions, int configUsernames) {
        String uuid = player.getUniqueId().toString();
        queueStandardData(new Object[] { null, Process.PLAYER_LOGIN, null, configSessions, null, configUsernames, time, null }, new String[] { player.getName(), uuid }, player.getLocation().clone(), false, uuid, Consumer.reserveConsumer());
    }

    public static void queuePlayerQuit(Player player, int time) {
        queueStandardData(new Object[] { null, Process.PLAYER_LOGOUT, null, 0, null, 0, time, null }, new String[] { player.getName(), null }, player.getLocation().clone(), false, Consumer.reserveConsumer());
    }

    protected static void queueRollbackUpdate(String user, Location location, List<Object[]> list, int table, int action) {
        queueRollbackUpdates(user, location, list, table, action, false);
    }

    public static void queueEntityContainerRollbackUpdate(String user, Location location, List<Object[]> rows, int rollbackType, boolean inventoryRollback) {
        queueRollbackUpdates(user, location, rows, Process.ENTITY_CONTAINER_ROLLBACK_UPDATE, rollbackType, inventoryRollback);
    }

    public static void queueEntityContainerRollbackUpdate(String user, EntitySpawnData transition, List<Object[]> rows, int rollbackType, boolean inventoryRollback) {
        EntityContainerRollbackUpdate update = new EntityContainerRollbackUpdate(user, transition, rows, rollbackType, inventoryRollback);
        queueStandardData(new Object[] { null, Process.ENTITY_CONTAINER_TRANSITION_UPDATE, null, 0, null, 0, 0, null }, new String[] { user, null }, update, false, Consumer.reserveConsumer());
    }

    public static synchronized void queueEntityRetriesFirst(List<EntityContainerRollbackUpdate> containerUpdates, List<EntitySpawnData> spawnUpdates) {
        if (Consumer.isPersistenceHalted()) {
            return;
        }
        List<EntityContainerRollbackUpdate> containerRetries = new ArrayList<>(containerUpdates);
        List<EntitySpawnData> spawnRetries = new ArrayList<>(spawnUpdates);
        int updateCount = containerRetries.size() + spawnRetries.size();
        if (updateCount == 0) {
            return;
        }

        List<Object[]> records = new ArrayList<>(updateCount);
        List<ConsumerRecord> tokenRecords = new ArrayList<>(updateCount);
        long reservation = Consumer.reserveConsumers(updateCount);
        int rollbackPublicationCount = containerRetries.size();
        for (EntitySpawnData update : spawnRetries) {
            if (Process.isRollbackPublication(Process.ENTITY_SPAWN_UPDATE, update)) {
                rollbackPublicationCount++;
            }
        }
        Consumer.registerRollbackPublications(rollbackPublicationCount);
        boolean published = false;
        try {
            int currentConsumer = (int) (reservation >>> 32);
            int firstConsumerId = (int) reservation;
            int updateIndex = 0;
            for (EntityContainerRollbackUpdate update : containerRetries) {
                int consumerId = firstConsumerId + updateIndex++;
                Object[] row = new Object[] { consumerId, Process.ENTITY_CONTAINER_TRANSITION_UPDATE, null, 0, null, 0, 0, null };
                String[] userRow = new String[] { StringUtils.normalizeUsername(update.getUser()), null };
                records.add(row);
                Consumer.consumerUsers.get(currentConsumer).put(consumerId, userRow);
                Consumer.consumerObjects.get(currentConsumer).put(consumerId, update);
                tokenRecords.add(new ConsumerRecord(consumerId, row, userRow, update));
            }
            for (EntitySpawnData update : spawnRetries) {
                int consumerId = firstConsumerId + updateIndex++;
                Object[] row = new Object[] { consumerId, Process.ENTITY_SPAWN_UPDATE, null, 0, null, 0, 0, null };
                String[] userRow = new String[] { null, null };
                records.add(row);
                Consumer.consumerUsers.get(currentConsumer).put(consumerId, userRow);
                Consumer.consumerObjects.get(currentConsumer).put(consumerId, update);
                tokenRecords.add(new ConsumerRecord(consumerId, row, userRow, update));
            }
            Consumer.consumer.get(currentConsumer).addAll(0, records);
            Consumer.registerConsumerRecordsFirst(currentConsumer, tokenRecords);
            published = true;
        }
        finally {
            try {
                if (!published) {
                    int currentConsumer = (int) (reservation >>> 32);
                    int firstConsumerId = (int) reservation;
                    for (Object[] record : records) {
                        Consumer.unregisterConsumerRecord(currentConsumer, record);
                    }
                    Consumer.consumer.get(currentConsumer).removeAll(records);
                    for (int index = 0; index < updateCount; index++) {
                        int consumerId = firstConsumerId + index;
                        Consumer.consumerUsers.get(currentConsumer).remove(consumerId);
                        Consumer.consumerObjects.get(currentConsumer).remove(consumerId);
                    }
                    Consumer.completeRollbackPublications(rollbackPublicationCount);
                }
            }
            finally {
                Consumer.completeReservation(reservation, updateCount);
            }
        }
    }

    private static synchronized void queueRollbackUpdates(String user, Location location, List<Object[]> rows, int table, int action, boolean inventoryRollback) {
        Objects.requireNonNull(rows, "rows");
        if (rows.isEmpty()) {
            return;
        }
        int recordCount = ((rows.size() - 1) / MAX_ROLLBACK_ROWS_PER_RECORD) + 1;
        long reservation = Consumer.reserveConsumers(recordCount);
        int currentConsumer = (int) (reservation >>> 32);
        int firstConsumerId = (int) reservation;
        List<Object[]> records = new ArrayList<>(recordCount);
        List<ConsumerRecord> tokenRecords = new ArrayList<>(recordCount);
        boolean registered = false;
        boolean published = false;
        try {
            if (Consumer.isPersistenceHalted()) {
                throw new IllegalStateException("Database persistence halted before rollback state could be queued");
            }
            Consumer.registerRollbackPublications(recordCount);
            registered = true;
            String normalizedUser = StringUtils.normalizeUsername(user);
            for (int recordIndex = 0; recordIndex < recordCount; recordIndex++) {
                int fromIndex = recordIndex * MAX_ROLLBACK_ROWS_PER_RECORD;
                int toIndex = Math.min(fromIndex + MAX_ROLLBACK_ROWS_PER_RECORD, rows.size());
                int consumerId = firstConsumerId + recordIndex;
                Object[] record = new Object[] { consumerId, table, null, inventoryRollback ? 1 : 0, null, 0, action, null };
                String[] userRow = new String[] { normalizedUser, null };
                records.add(record);
                Consumer.consumerUsers.get(currentConsumer).put(consumerId, userRow);
                QueuePayload payload = new QueuePayload(location, new ArrayList<>(rows.subList(fromIndex, toIndex)));
                Consumer.consumerObjects.get(currentConsumer).put(consumerId, payload);
                tokenRecords.add(new ConsumerRecord(consumerId, record, userRow, payload));
            }
            Consumer.consumer.get(currentConsumer).addAll(records);
            Consumer.registerConsumerRecords(currentConsumer, tokenRecords);
            published = true;
        }
        finally {
            try {
                if (!published) {
                    for (Object[] record : records) {
                        Consumer.unregisterConsumerRecord(currentConsumer, record);
                    }
                    Consumer.consumer.get(currentConsumer).removeAll(records);
                    for (int recordIndex = 0; recordIndex < recordCount; recordIndex++) {
                        int consumerId = firstConsumerId + recordIndex;
                        Consumer.consumerUsers.get(currentConsumer).remove(consumerId);
                        Consumer.consumerObjects.get(currentConsumer).remove(consumerId);
                    }
                    if (registered) {
                        Consumer.completeRollbackPublications(recordCount);
                    }
                }
            }
            finally {
                Consumer.completeReservation(reservation, recordCount);
            }
        }
    }

    public static void queueSignText(String user, Location location, int action, SignState state, boolean isFront, int offset) {
        queueSignText(user, location, action, state.getColor(true), state.getColor(false), state.isGlowing(true), state.isGlowing(false), state.isWaxed(), isFront,
                state.getLine(0), state.getLine(1), state.getLine(2), state.getLine(3), state.getLine(4), state.getLine(5), state.getLine(6), state.getLine(7), offset);
    }

    public static void queueSignText(String user, Location location, int action, int color, int colorSecondary, boolean frontGlowing, boolean backGlowing, boolean isWaxed, boolean isFront, String line1, String line2, String line3, String line4, String line5, String line6, String line7, String line8, int offset) {
        Object[] signData = new Object[] { colorSecondary, BlockUtils.getSignData(frontGlowing, backGlowing), isWaxed, isFront, line1, line2, line3, line4, line5, line6, line7, line8 };
        queueStandardData(new Object[] { null, Process.SIGN_TEXT, null, color, null, action, offset, null }, new String[] { user, null }, location, false, signData, Consumer.reserveConsumer());
    }

    protected static void queueSignUpdate(int userId, BlockState block, int action, int time) {
        queueStandardData(new Object[] { null, Process.SIGN_UPDATE, null, action, null, userId, time, null }, new String[] { null, null }, block, false, Consumer.reserveConsumer());
    }

    protected static void queueSkullUpdate(String user, BlockState block, int rowId) {
        queueStandardData(new Object[] { null, Process.SKULL_UPDATE, null, 0, null, 0, rowId, null }, new String[] { user, null }, block, false, Consumer.reserveConsumer());
    }

    protected static void queueStructureGrow(String user, BlockState block, List<BlockState> blockList, int replacedListSize) {
        queueStandardData(new Object[] { null, Process.STRUCTURE_GROWTH, null, 0, null, 0, replacedListSize, null }, new String[] { user, null }, block, false, blockList, Consumer.reserveConsumer());
    }

    protected static void queueWorldInsert(int id, String world) {
        queueStandardData(new Object[] { null, Process.WORLD_INSERT, null, 0, null, 0, id, null }, new String[] { null, null }, world, false, Consumer.reserveConsumer());
    }

    public static boolean tryQueueIdentifierInsert(int action, int id, String value) {
        return queueStandardData(new Object[] { null, action, null, 0, null, 0, id, null }, new String[] { null, null }, value, false, Consumer.reserveConsumer());
    }
}
