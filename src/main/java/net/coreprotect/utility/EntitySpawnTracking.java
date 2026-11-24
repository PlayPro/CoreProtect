package net.coreprotect.utility;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.material.Colorable;
import org.bukkit.persistence.PersistentDataType;

import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Queue;
import net.coreprotect.listener.entity.VehicleDestroyListener;
import net.coreprotect.listener.player.EntityInteractionListener;
import net.coreprotect.listener.player.InventoryChangeListener;
import net.coreprotect.model.entity.EntityInteractionOrigin;
import net.coreprotect.model.entity.EntitySpawnData;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.spigot.SpigotAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.entity.LivingEntityDetails;

public final class EntitySpawnTracking {

    private static final String TRACKING_KEY = "spawn";
    private static final String ORIGIN_SEED_KEY = "entity_origin";
    private static final String PENDING_IDENTITY_KEY = "pending_entity_identity";
    private static final String HIVE_IDENTITY_KEY = "hive_entity_identity";
    private static final int ORIGIN_SEED_SIZE = Integer.BYTES + Double.BYTES * 3;
    private static final int KILL_LOCATION_INDEX = 8;
    private static final long PENDING_CLEAR_TTL_MILLIS = 300_000L;
    private static final long UNLOADED_CACHE_RETENTION_MILLIS = 3_600_000L;
    private static final long CLEANUP_INTERVAL_MILLIS = 60_000L;
    private static final int CHUNK_SCAN_BATCH_SIZE = 64;
    private static final int ENTITY_SCAN_BATCH_SIZE = 256;
    private static final long ENTITY_SCAN_TIMEOUT_SECONDS = 30L;
    private static final Map<UUID, TrackedLocation> trackedLocations = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingClear> pendingClear = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingIdentityConfirmation> pendingIdentityConfirmations = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingIdentityVerification> pendingIdentityVerifications = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingIdentityPromotion> pendingIdentityPromotions = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingTrackingMove> pendingTrackingMoves = new ConcurrentHashMap<>();
    private static final Set<UUID> coreProtectRemovals = ConcurrentHashMap.newKeySet();
    private static final AtomicLong verificationEpoch = new AtomicLong();
    private static final AtomicLong nextCleanup = new AtomicLong();
    private static volatile NamespacedKey trackingKey;
    private static volatile NamespacedKey originSeedKey;
    private static volatile NamespacedKey pendingIdentityKey;
    private static volatile NamespacedKey hiveIdentityKey;

    private EntitySpawnTracking() {
        throw new IllegalStateException("Utility class");
    }

    public static long trackingSession() {
        return EntitySpawnSession.current();
    }

    public static boolean trySessionCommit(long session, BooleanSupplier action) {
        return EntitySpawnSession.tryCommit(session, action);
    }

    public static void applySessionCommit(long session, Runnable action) {
        EntitySpawnSession.applyCommit(session, action);
    }

    public static void clearSession() {
        synchronized (EntitySpawnSession.LOCK) {
            EntitySpawnSession.advance();
            verificationEpoch.incrementAndGet();
            trackedLocations.clear();
            pendingClear.clear();
            pendingIdentityConfirmations.clear();
            pendingIdentityVerifications.clear();
            pendingIdentityPromotions.clear();
            pendingTrackingMoves.clear();
            coreProtectRemovals.clear();
            nextCleanup.set(0L);
        }
    }

    public static boolean isPlacedEntity(Entity entity) {
        return entity instanceof Boat || entity instanceof Minecart || isCushion(entity);
    }

    public static boolean isCushion(Entity entity) {
        return entity != null && entity.getType() != null && entity.getType().name().equals("CUSHION");
    }

    public static boolean isPlacedEntityType(EntityType type) {
        if (type == null) {
            return false;
        }

        Class<? extends Entity> entityClass = type.getEntityClass();
        return type.name().equals("CUSHION") || (entityClass != null && (Boat.class.isAssignableFrom(entityClass) || Minecart.class.isAssignableFrom(entityClass)));
    }

    public static Set<Integer> getPlacedEntityTypeIds() {
        Set<Integer> ids = new LinkedHashSet<>();
        for (EntityType type : EntityType.values()) {
            if (!isPlacedEntityType(type)) {
                continue;
            }

            String name = type.name().toLowerCase(Locale.ROOT);
            Integer id = ConfigHandler.entities.get(name);
            if (id == null) {
                id = ConfigHandler.entities.get("minecraft:" + name);
            }
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    public static boolean isTracked(Entity entity) {
        return entity != null && entity.getPersistentDataContainer().has(getKey(), PersistentDataType.BYTE);
    }

    public static boolean isTrackedOrPendingIdentity(Entity entity) {
        return entity != null && (isTracked(entity) || entity.getPersistentDataContainer().has(getPendingIdentityKey(), PersistentDataType.BYTE));
    }

    public static boolean isTrackedCachedOrMarked(Entity entity) {
        return entity != null && (trackedLocations.containsKey(entity.getUniqueId()) || isTracked(entity));
    }

    public static boolean changesSection(Location from, Location to) {
        if (from == null || to == null || from.getWorld() == null || to.getWorld() == null) {
            return false;
        }
        if (!from.getWorld().getUID().equals(to.getWorld().getUID())) {
            return true;
        }
        return (from.getBlockX() >> 4) != (to.getBlockX() >> 4)
                || (from.getBlockY() >> 4) != (to.getBlockY() >> 4)
                || (from.getBlockZ() >> 4) != (to.getBlockZ() >> 4);
    }

    public static void preserveHiveOccupant(Entity entity) {
        if (!isTrackedOrPendingIdentity(entity)) {
            return;
        }
        NamespacedKey key = getHiveIdentityKey();
        if (key == null) {
            return;
        }
        entity.getPersistentDataContainer().set(key, PersistentDataType.STRING, entity.getUniqueId().toString());
    }

    public static boolean beginDatabaseIdentityPromotion(Entity entity) {
        if (entity == null) {
            return false;
        }

        scheduleCleanup();
        UUID uuid = entity.getUniqueId();
        return runIdentityUpdate(uuid, false, () -> {
            boolean tracked = isTracked(entity);
            boolean pendingMarker = entity.getPersistentDataContainer().has(getPendingIdentityKey(), PersistentDataType.BYTE);
            pendingIdentityPromotions.compute(uuid, (key, promotion) -> promotion == null ? new PendingIdentityPromotion(1, !tracked && !pendingMarker) : promotion.increment());
            try {
                if (!tracked && !pendingMarker) {
                    entity.getPersistentDataContainer().set(getPendingIdentityKey(), PersistentDataType.BYTE, (byte) 1);
                }
            }
            catch (RuntimeException e) {
                cancelDatabaseIdentityPromotion(uuid, entity.getLocation());
                throw e;
            }
            return true;
        });
    }

    public static void cancelDatabaseIdentityPromotion(UUID uuid, Location location) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return;
        }

        PendingIdentityPromotion[] cancelled = new PendingIdentityPromotion[1];
        pendingIdentityPromotions.computeIfPresent(targetUuid, (key, count) -> {
            if (count.count <= 1) {
                cancelled[0] = new PendingIdentityPromotion(0, count.clearMarkerOnCancel, count.session);
                return cancelled[0];
            }
            return count.decrement();
        });
        if (cancelled[0] != null) {
            clearPendingIdentityMarker(targetUuid, location, cancelled[0]);
            PendingClear request = pendingClear.get(targetUuid);
            if (request != null && request.reason == PendingClearReason.RECOVERY_MISSING) {
                long now = System.currentTimeMillis();
                if (request.expiry < now) {
                    expirePendingClear(targetUuid, request, now);
                }
                else {
                    schedulePendingClear(targetUuid, request);
                }
            }
        }
    }

    public static void track(Entity entity) {
        scheduleCleanup();
        UUID uuid = entity.getUniqueId();
        Location location = entity.getLocation();
        runIdentityUpdate(uuid, false, () -> {
            pendingIdentityConfirmations.remove(uuid);
            pendingIdentityVerifications.remove(uuid);
            pendingIdentityPromotions.remove(uuid);
            entity.getPersistentDataContainer().set(getKey(), PersistentDataType.BYTE, (byte) 1);
            entity.getPersistentDataContainer().remove(getPendingIdentityKey());
            entity.getPersistentDataContainer().remove(getOriginSeedKey());
            trackedLocations.compute(uuid, (key, previous) -> TrackedLocation.from(location, true, verificationEpoch.get()));
            return true;
        });
    }

    public static void seedOrigin(Entity entity) {
        if (!isEligibleInteractionEntity(entity) || isTracked(entity)) {
            return;
        }
        byte[] existingSeed = entity.getPersistentDataContainer().get(getOriginSeedKey(), PersistentDataType.BYTE_ARRAY);
        if (existingSeed != null && existingSeed.length == ORIGIN_SEED_SIZE) {
            return;
        }

        Location location = entity.getLocation();
        if (location.getWorld() == null) {
            return;
        }
        int worldId = WorldUtils.getWorldId(location.getWorld().getName());
        if (worldId < 0) {
            return;
        }
        ByteBuffer buffer = ByteBuffer.allocate(ORIGIN_SEED_SIZE);
        buffer.putInt(worldId);
        buffer.putDouble(location.getX());
        buffer.putDouble(location.getY());
        buffer.putDouble(location.getZ());
        entity.getPersistentDataContainer().set(getOriginSeedKey(), PersistentDataType.BYTE_ARRAY, buffer.array());
    }

    public static EntityInteractionOrigin getOrCreateInteractionOrigin(Entity entity) {
        if (entity == null) {
            return null;
        }
        seedOrigin(entity);
        byte[] data = entity.getPersistentDataContainer().get(getOriginSeedKey(), PersistentDataType.BYTE_ARRAY);
        if (data == null || data.length != ORIGIN_SEED_SIZE) {
            Location location = entity.getLocation();
            if (location.getWorld() == null) {
                return null;
            }
            int worldId = WorldUtils.getWorldId(location.getWorld().getName());
            return worldId < 0 ? null : new EntityInteractionOrigin(worldId, location.getX(), location.getY(), location.getZ());
        }

        ByteBuffer buffer = ByteBuffer.wrap(data);
        int worldId = buffer.getInt();
        double x = buffer.getDouble();
        double y = buffer.getDouble();
        double z = buffer.getDouble();
        return new EntityInteractionOrigin(worldId, x, y, z);
    }

    public static boolean isEligibleInteractionEntity(Entity entity) {
        return (entity instanceof LivingEntity && !(entity instanceof Player) && !(entity instanceof ArmorStand)) || isCushion(entity);
    }

    public static void confirmDatabaseIdentity(UUID uuid, Location location) {
        confirmDatabaseIdentity(uuid, location, null);
    }

    private static void confirmDatabaseIdentity(UUID uuid, Location location, PendingIdentityVerification expectedVerification) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null || location == null || location.getWorld() == null) {
            return;
        }

        scheduleCleanup();
        long registrationSession = EntitySpawnSession.current();
        long registrationEpoch = expectedVerification != null ? expectedVerification.epoch : verificationEpoch.get();
        PendingIdentityConfirmation confirmation = new PendingIdentityConfirmation(location, System.currentTimeMillis() + PENDING_CLEAR_TTL_MILLIS, registrationSession, registrationEpoch);
        boolean registered = runIdentityUpdate(targetUuid, true, () -> {
            if (expectedVerification != null && !pendingIdentityVerifications.remove(targetUuid, expectedVerification)) {
                return false;
            }
            pendingIdentityConfirmations.put(targetUuid, confirmation);
            if (expectedVerification == null) {
                pendingIdentityVerifications.remove(targetUuid);
            }
            pendingIdentityPromotions.remove(targetUuid);
            return true;
        });
        if (!registered) {
            if (expectedVerification != null) {
                pendingIdentityVerifications.remove(targetUuid, expectedVerification);
            }
            return;
        }
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }

        try {
            Scheduler.runTask(plugin, () -> {
                if (EntitySpawnSession.current() != confirmation.session) {
                    return;
                }
                Entity entity = Bukkit.getEntity(targetUuid);
                if (entity == null) {
                    return;
                }
                Runnable confirm = () -> applyIdentityConfirmation(entity, confirmation);
                if (ConfigHandler.isFolia && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(entity)) {
                    PaperAdapter.ADAPTER.executeEntityTask(plugin, entity, confirm, () -> {
                    });
                }
                else {
                    confirm.run();
                }
            }, location);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    public static void trackRevivedEntity(Entity entity, UUID previousUuid) {
        track(entity);
        Queue.queueEntitySpawnRevived(previousUuid, entity.getUniqueId(), entity.getLocation());
    }

    public static void handleTransformation(Entity source, List<Entity> replacements) {
        if (replacements.isEmpty() || !isTrackedOrPendingIdentity(source)) {
            return;
        }

        EntityInteractionListener.flushPendingInteractions(source);
        UUID sourceUuid = source.getUniqueId();
        Entity primary = replacements.get(0);
        for (Entity replacement : replacements) {
            if (replacement != source && !sourceUuid.equals(replacement.getUniqueId())) {
                replacement.getPersistentDataContainer().remove(getKey());
                replacement.getPersistentDataContainer().remove(getPendingIdentityKey());
                replacement.getPersistentDataContainer().remove(getOriginSeedKey());
            }
        }

        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        long session = EntitySpawnSession.current();
        Runnable confirm = () -> EntitySpawnSession.applyCommit(session, () -> {
            if (primary != source && primary.isValid() && !primary.isDead()) {
                trackRevivedEntity(primary, sourceUuid);
                if (!sourceUuid.equals(primary.getUniqueId())) {
                    clearTracking(sourceUuid);
                }
            }
        });
        try {
            if (ConfigHandler.isFolia) {
                PaperAdapter.ADAPTER.executeEntityTask(plugin, primary, confirm, null, 1L);
            }
            else {
                Scheduler.scheduleSyncDelayedTask(plugin, confirm, primary, 1);
            }
        }
        catch (RuntimeException e) {
            ErrorReporter.report(e);
        }
    }

    public static void handleLoad(Entity entity) {
        if (clearPendingTracking(entity)) {
            consumeHiveIdentity(entity);
            return;
        }
        UUID hiveUuid = consumeHiveIdentity(entity);
        if (hiveUuid != null && isTrackedOrPendingIdentity(entity)) {
            rebindHiveIdentity(hiveUuid, entity);
        }
        PendingIdentityConfirmation confirmation = pendingIdentityConfirmations.get(entity.getUniqueId());
        if (confirmation != null && !confirmation.isExpired(System.currentTimeMillis())) {
            applyIdentityConfirmation(entity, confirmation);
        }
        if (isTracked(entity)) {
            observe(entity, true);
        }
        else if (entity.getPersistentDataContainer().has(getPendingIdentityKey(), PersistentDataType.BYTE)) {
            verifyPendingDatabaseIdentity(entity.getUniqueId(), entity.getLocation());
        }
    }

    public static void handleUnload(Entity entity) {
        if (clearPendingTracking(entity)) {
            return;
        }
        if (isTracked(entity)) {
            observe(entity, false);
        }
    }

    public static void handleTeleport(Entity entity, Location destination) {
        if (entity == null || destination == null || destination.getWorld() == null || !isTracked(entity)) {
            return;
        }
        observe(entity.getUniqueId(), destination, true);
    }

    public static void handleSectionChange(Entity entity) {
        if (entity == null) {
            return;
        }
        handleSectionChange(entity, entity.getLocation());
    }

    public static void handleSectionChange(Entity entity, Location location) {
        if (entity == null || location == null || location.getWorld() == null || !isTracked(entity)) {
            return;
        }
        UUID uuid = entity.getUniqueId();
        TrackedLocation previous = trackedLocations.get(uuid);
        if (previous != null && previous.matches(location)) {
            return;
        }
        observe(uuid, location, true);
    }

    public static void checkpoint(Entity entity, Location location) {
        if (entity != null && isTracked(entity)) {
            observe(entity.getUniqueId(), location, true);
        }
    }

    public static void initializeLoadedEntities() {
        if (ConfigHandler.isFolia) {
            return;
        }

        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                handleLoad(entity);
            }
        }
    }

    public static LoadedEntityRadius findLoadedEntities(Location location, Integer[] radius, Set<UUID> databaseCandidates) throws Exception {
        Set<UUID> inside = ConcurrentHashMap.newKeySet();
        Set<UUID> loadedCandidates = ConcurrentHashMap.newKeySet();
        if (location == null || location.getWorld() == null || radius == null) {
            return new LoadedEntityRadius(inside, loadedCandidates);
        }
        if (!ConfigHandler.isFolia && databaseCandidates.isEmpty() && trackedLocations.isEmpty()) {
            // Folia skips the startup entity sweep, so its scans can't rely on the tracked location cache being complete.
            return new LoadedEntityRadius(inside, loadedCandidates);
        }

        World world = location.getWorld();
        collectRecentlyUnloadedEntities(world, radius, databaseCandidates, inside, loadedCandidates);
        int minChunkX = radius[1] >> 4;
        int maxChunkX = radius[2] >> 4;
        int minChunkZ = radius[5] >> 4;
        int maxChunkZ = radius[6] >> 4;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(ENTITY_SCAN_TIMEOUT_SECONDS);

        long[] chunks = chunksToScan(world, minChunkX, maxChunkX, minChunkZ, maxChunkZ, deadline);
        BiConsumer<UUID, Entity> collectCandidate = (uuid, entity) -> {
            loadedCandidates.add(uuid);
            if (isTracked(entity) && isWithinRadius(entity.getLocation(), world, radius)) {
                inside.add(uuid);
            }
        };
        if (ConfigHandler.isFolia) {
            scanFoliaChunks(world, chunks, radius, inside, deadline);
            scanLoadedEntities(databaseCandidates, collectCandidate, deadline);
        }
        else {
            scanLoadedEntities(databaseCandidates, collectCandidate, deadline);
            scanBukkitChunks(world, chunks, radius, inside, deadline);
        }

        return new LoadedEntityRadius(inside, loadedCandidates);
    }

    private static long[] chunksToScan(World world, int minChunkX, int maxChunkX, int minChunkZ, int maxChunkZ, long deadline) throws Exception {
        if (minChunkX > maxChunkX || minChunkZ > maxChunkZ) {
            return new long[0];
        }
        long count = ((long) maxChunkX - minChunkX + 1) * ((long) maxChunkZ - minChunkZ + 1);
        if (count <= CHUNK_SCAN_BATCH_SIZE) {
            long[] chunks = new long[(int) count];
            int index = 0;
            for (int x = minChunkX; x <= maxChunkX; x++) {
                for (int z = minChunkZ; z <= maxChunkZ; z++) {
                    chunks[index++] = ((long) x << 32) | (z & 0xffffffffL);
                }
            }
            return chunks;
        }
        CompletableFuture<Chunk[]> completion = new CompletableFuture<>();
        Scheduler.runTask(CoreProtect.getInstance(), () -> {
            try {
                completion.complete(world.getLoadedChunks());
            }
            catch (Exception e) {
                completion.completeExceptionally(e);
            }
        });
        await(completion, deadline);
        Chunk[] loadedChunks = completion.join();
        long[] chunks = new long[loadedChunks.length];
        int size = 0;
        for (Chunk chunk : loadedChunks) {
            int x = chunk.getX();
            int z = chunk.getZ();
            if (x >= minChunkX && x <= maxChunkX && z >= minChunkZ && z <= maxChunkZ) {
                chunks[size++] = ((long) x << 32) | (z & 0xffffffffL);
            }
        }
        return Arrays.copyOf(chunks, size);
    }

    static void scanFoliaChunks(World world, long[] chunks, Integer[] radius, Set<UUID> inside, long deadline) throws Exception {
        List<CompletableFuture<Void>> pending = new ArrayList<>(CHUNK_SCAN_BATCH_SIZE);
        for (long chunk : chunks) {
            int chunkX = (int) (chunk >> 32);
            int chunkZ = (int) chunk;
            CompletableFuture<Void> completion = new CompletableFuture<>();
            pending.add(completion);
            Location chunkLocation = new Location(world, chunkX << 4, 0, chunkZ << 4);
            try {
                Scheduler.runTask(CoreProtect.getInstance(), () -> {
                    try {
                        collectLoadedEntities(world, chunkX, chunkZ, radius, inside);
                        completion.complete(null);
                    }
                    catch (Exception e) {
                        completion.completeExceptionally(e);
                    }
                }, chunkLocation);
            }
            catch (Exception e) {
                completion.completeExceptionally(e);
            }

            if (pending.size() == CHUNK_SCAN_BATCH_SIZE) {
                awaitAll(pending, deadline);
                pending.clear();
            }
        }
        awaitAll(pending, deadline);
    }

    private static void scanBukkitChunks(World world, long[] chunks, Integer[] radius, Set<UUID> inside, long deadline) throws Exception {
        int[] chunkXs = new int[CHUNK_SCAN_BATCH_SIZE];
        int[] chunkZs = new int[CHUNK_SCAN_BATCH_SIZE];
        int batchSize = 0;
        for (long chunk : chunks) {
            int chunkX = (int) (chunk >> 32);
            int chunkZ = (int) chunk;
            chunkXs[batchSize] = chunkX;
            chunkZs[batchSize] = chunkZ;
            batchSize++;
            if (batchSize == CHUNK_SCAN_BATCH_SIZE) {
                scanBukkitChunkBatch(world, radius, inside, chunkXs, chunkZs, batchSize, deadline);
                batchSize = 0;
            }
        }
        if (batchSize > 0) {
            scanBukkitChunkBatch(world, radius, inside, chunkXs, chunkZs, batchSize, deadline);
        }
    }

    private static void scanBukkitChunkBatch(World world, Integer[] radius, Set<UUID> inside, int[] chunkXs, int[] chunkZs, int batchSize, long deadline) throws Exception {
        CompletableFuture<Void> completion = new CompletableFuture<>();
        try {
            Scheduler.runTask(CoreProtect.getInstance(), () -> {
                try {
                    for (int index = 0; index < batchSize; index++) {
                        collectLoadedEntities(world, chunkXs[index], chunkZs[index], radius, inside);
                    }
                    completion.complete(null);
                }
                catch (Exception e) {
                    completion.completeExceptionally(e);
                }
            });
        }
        catch (Exception e) {
            completion.completeExceptionally(e);
        }
        await(completion, deadline);
    }

    private static void scanLoadedEntities(Collection<UUID> uuids, BiConsumer<UUID, Entity> visitor, long deadline) throws Exception {
        if (uuids.isEmpty()) {
            return;
        }
        UUID[] batch = new UUID[ENTITY_SCAN_BATCH_SIZE];
        int batchSize = 0;
        for (UUID uuid : uuids) {
            batch[batchSize++] = uuid;
            if (batchSize == ENTITY_SCAN_BATCH_SIZE) {
                scanLoadedEntityBatch(batch, batchSize, visitor, deadline);
                batchSize = 0;
            }
        }
        if (batchSize > 0) {
            scanLoadedEntityBatch(batch, batchSize, visitor, deadline);
        }
    }

    private static void scanLoadedEntityBatch(UUID[] batch, int batchSize, BiConsumer<UUID, Entity> visitor, long deadline) throws Exception {
        CompletableFuture<Void> completion = new CompletableFuture<>();
        try {
            CoreProtect plugin = CoreProtect.getInstance();
            Scheduler.runTask(plugin, () -> {
                try {
                    List<CompletableFuture<Void>> entityTasks = ConfigHandler.isFolia ? new ArrayList<>(batchSize) : List.of();
                    for (int index = 0; index < batchSize; index++) {
                        UUID uuid = batch[index];
                        Entity entity = Bukkit.getEntity(uuid);
                        if (entity == null) {
                            continue;
                        }
                        if (!ConfigHandler.isFolia) {
                            visitor.accept(uuid, entity);
                            continue;
                        }

                        CompletableFuture<Void> entityCompletion = new CompletableFuture<>();
                        entityTasks.add(entityCompletion);
                        boolean scheduled = PaperAdapter.ADAPTER.executeEntityTask(plugin, entity, () -> {
                            try {
                                visitor.accept(uuid, entity);
                                entityCompletion.complete(null);
                            }
                            catch (Exception e) {
                                entityCompletion.completeExceptionally(e);
                            }
                        }, () -> entityCompletion.complete(null));
                        if (!scheduled) {
                            entityCompletion.complete(null);
                        }
                    }
                    completeWhenAll(entityTasks, completion);
                }
                catch (Exception e) {
                    completion.completeExceptionally(e);
                }
            });
        }
        catch (Exception e) {
            completion.completeExceptionally(e);
        }
        await(completion, deadline);
    }

    private static void completeWhenAll(List<CompletableFuture<Void>> pending, CompletableFuture<Void> completion) {
        CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0])).whenComplete((ignored, throwable) -> {
            if (throwable == null) {
                completion.complete(null);
            }
            else {
                completion.completeExceptionally(throwable);
            }
        });
    }

    private static void awaitAll(List<CompletableFuture<Void>> pending, long deadline) throws Exception {
        if (!pending.isEmpty()) {
            await(CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0])), deadline);
        }
    }

    private static void await(CompletableFuture<?> completion, long deadline) throws Exception {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0L) {
            throw new TimeoutException("Timed out scanning loaded tracked entities");
        }
        completion.get(remaining, TimeUnit.NANOSECONDS);
    }

    public static Map<UUID, Location> findLoadedLocations(Collection<UUID> uuids) throws Exception {
        Map<UUID, Location> locations = new ConcurrentHashMap<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(ENTITY_SCAN_TIMEOUT_SECONDS);
        scanLoadedEntities(uuids, (uuid, entity) -> {
            if (isTracked(entity)) {
                locations.put(uuid, entity.getLocation());
            }
        }, deadline);
        return locations;
    }

    public static Location getCachedLocation(UUID uuid) {
        scheduleCleanup();
        TrackedLocation tracked = trackedLocations.get(uuid);
        if (tracked != null && tracked.isExpired(System.currentTimeMillis())) {
            trackedLocations.remove(uuid, tracked);
            return null;
        }
        return tracked == null ? null : tracked.getLocation();
    }

    public static void forget(UUID uuid) {
        if (uuid != null) {
            trackedLocations.remove(uuid);
        }
    }

    public static void removeWithoutRemovalLog(Entity entity) {
        UUID uuid = entity.getUniqueId();
        VehicleDestroyListener.cancelTntRemoval(entity);
        coreProtectRemovals.add(uuid);
        try {
            entity.remove();
        }
        finally {
            coreProtectRemovals.remove(uuid);
        }
    }

    public static boolean isCoreProtectRemoval(UUID uuid) {
        return coreProtectRemovals.contains(uuid);
    }

    public static void clearTracking(UUID uuid) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return;
        }
        scheduleCleanup();
        PendingClear request = installTerminalClear(targetUuid, true);
        schedulePendingClear(targetUuid, request);
    }

    public static void recordRemoval(Entity entity) {
        if (!isTrackedOrPendingIdentity(entity)) {
            return;
        }
        scheduleCleanup();
        UUID uuid = entity.getUniqueId();
        PendingClear request = installTerminalClear(uuid, false);
        if (request != null) {
            try {
                Queue.queueEntitySpawnRemoved(entity);
            }
            finally {
                schedulePendingClear(uuid, request);
            }
        }
    }

    private static void schedulePendingClear(UUID uuid, PendingClear request) {
        Location location = getCachedLocation(uuid);
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            applyPendingClear(uuid, request, () -> forget(uuid), false);
            return;
        }

        try {
            Scheduler.runTask(CoreProtect.getInstance(), () -> {
                if (EntitySpawnSession.current() != request.session) {
                    return;
                }
                try {
                    Entity entity = Bukkit.getEntity(uuid);
                    if (entity == null) {
                        applyPendingClear(uuid, request, () -> forget(uuid), false);
                        return;
                    }

                    Runnable clear = () -> {
                        applyPendingClear(uuid, request, () -> {
                            entity.getPersistentDataContainer().remove(getKey());
                            entity.getPersistentDataContainer().remove(getPendingIdentityKey());
                            forget(uuid);
                        }, true);
                    };
                    if (ConfigHandler.isFolia && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(entity)) {
                        Runnable retired = () -> applyPendingClear(uuid, request, () -> forget(uuid), false);
                        if (!PaperAdapter.ADAPTER.executeEntityTask(CoreProtect.getInstance(), entity, clear, retired)) {
                            retired.run();
                        }
                    }
                    else {
                        clear.run();
                    }
                }
                catch (Exception e) {
                    ErrorReporter.report(e);
                }
            }, location);
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    public static void queueLoadedLocationsForShutdown() {
        List<CompletableFuture<Void>> pending = new ArrayList<>();
        for (Map.Entry<UUID, TrackedLocation> entry : trackedLocations.entrySet()) {
            CompletableFuture<Void> completion = null;
            try {
                UUID uuid = entry.getKey();
                if (!entry.getValue().isLoaded()) {
                    continue;
                }

                Entity entity = Bukkit.getEntity(uuid);
                if (entity == null) {
                    forget(uuid);
                    continue;
                }

                // Folia grants the shutdown thread entity ownership after region ticking stops.
                // Checkpoint owned entities directly: a newly scheduled task may never run during shutdown.
                if (ConfigHandler.isFolia && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(entity)) {
                    completion = new CompletableFuture<>();
                    pending.add(completion);
                    CompletableFuture<Void> entityCompletion = completion;
                    Runnable retired = () -> {
                        forget(uuid);
                        entityCompletion.complete(null);
                    };
                    boolean scheduled = PaperAdapter.ADAPTER.executeEntityTask(CoreProtect.getInstance(), entity, () -> {
                        try {
                            checkpointLoadedEntity(uuid, entity);
                        }
                        catch (Exception e) {
                            ErrorReporter.report(e);
                        }
                        finally {
                            entityCompletion.complete(null);
                        }
                    }, retired);
                    if (!scheduled) {
                        retired.run();
                    }
                }
                else {
                    checkpointLoadedEntity(uuid, entity);
                }
            }
            catch (Exception e) {
                ErrorReporter.report(e);
                if (completion != null) {
                    completion.complete(null);
                }
            }
        }

        if (!pending.isEmpty()) {
            try {
                CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0])).get(30, TimeUnit.SECONDS);
            }
            catch (Exception e) {
                ErrorReporter.report(e);
            }
        }
    }

    public static void invalidateDatabaseVerification() {
        long epoch = verificationEpoch.incrementAndGet();
        long previousEpoch = epoch - 1L;
        for (UUID uuid : trackedLocations.keySet()) {
            Location[] location = new Location[1];
            boolean[] verify = new boolean[1];
            boolean[] current = new boolean[1];
            trackedLocations.computeIfPresent(uuid, (key, tracked) -> {
                if (epoch != verificationEpoch.get()) {
                    return tracked;
                }
                current[0] = true;
                if (tracked.isVerified(epoch)) {
                    return tracked;
                }
                verify[0] = tracked.isVerified(previousEpoch);
                if (verify[0]) {
                    return tracked.withPendingVerification(epoch);
                }
                location[0] = tracked.getLocation();
                return tracked.withVerifiedEpoch(-1L);
            });
            if (!current[0]) {
                continue;
            }
            if (verify[0]) {
                Queue.queueEntitySpawnUpdate(EntitySpawnData.verify(uuid, epoch));
            }
            else if (location[0] != null) {
                Queue.queueEntitySpawnLocation(uuid, location[0], epoch);
            }
        }
    }

    public static void reverifyDatabaseRow(UUID uuid, Location loggedLocation) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null || loggedLocation == null || loggedLocation.getWorld() == null) {
            return;
        }

        runIdentityUpdate(targetUuid, true, () -> {
            long[] epoch = new long[1];
            Location[] verificationLocation = new Location[1];
            boolean[] verify = new boolean[1];
            trackedLocations.compute(targetUuid, (key, tracked) -> {
                epoch[0] = verificationEpoch.get();
                if (tracked == null) {
                    verificationLocation[0] = loggedLocation;
                    return TrackedLocation.from(loggedLocation, true, -1L);
                }
                verify[0] = tracked.isVerified(epoch[0]);
                if (verify[0]) {
                    return tracked.withPendingVerification(epoch[0]);
                }
                verificationLocation[0] = tracked.getLocation();
                return tracked.withVerifiedEpoch(-1L);
            });
            if (verify[0]) {
                Queue.queueEntitySpawnUpdate(EntitySpawnData.verify(targetUuid, epoch[0]));
            }
            else if (verificationLocation[0] != null) {
                Queue.queueEntitySpawnLocation(targetUuid, verificationLocation[0], epoch[0]);
            }
            return true;
        });
    }

    public static void verifyPendingDatabaseIdentity(UUID uuid, Location location) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null || location == null || location.getWorld() == null) {
            return;
        }

        scheduleCleanup();
        long now = System.currentTimeMillis();
        PendingIdentityVerification verification = new PendingIdentityVerification(location, verificationEpoch.get(), now + PENDING_CLEAR_TTL_MILLIS);
        PendingIdentityVerification registered = pendingIdentityVerifications.compute(targetUuid, (key, current) -> current == null || current.expiry < now || current.epoch != verification.epoch ? verification : current);
        if (registered != verification) {
            return;
        }
        queuePendingDatabaseIdentityVerification(targetUuid, verification);
    }

    private static void queuePendingDatabaseIdentityVerification(UUID uuid, PendingIdentityVerification verification) {
        try {
            if (!Queue.queueEntitySpawnUpdate(EntitySpawnData.verify(uuid, verification.epoch))) {
                pendingIdentityVerifications.remove(uuid, verification);
            }
        }
        catch (RuntimeException exception) {
            pendingIdentityVerifications.remove(uuid, verification);
            throw exception;
        }
    }

    public static void confirmDatabaseIdentityMissing(UUID uuid) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return;
        }
        pendingIdentityVerifications.remove(targetUuid);
        clearTracking(targetUuid);
    }

    public static void confirmDatabaseIdentityMissing(UUID uuid, long epoch) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return;
        }
        scheduleCleanup();
        PendingClear request = installRecoveryClear(targetUuid, epoch);
        if (request != null) {
            schedulePendingClear(targetUuid, request);
        }
    }

    public static boolean retryPendingDatabaseIdentityVerification(UUID uuid) {
        return retryPendingDatabaseIdentityVerification(uuid, null);
    }

    public static boolean retryPendingDatabaseIdentityVerification(UUID uuid, EntitySpawnData data) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return false;
        }
        PendingIdentityVerification verification = pendingIdentityVerifications.get(targetUuid);
        if (verification == null) {
            return false;
        }
        PendingIdentityVerification retry = new PendingIdentityVerification(verification.location, verificationEpoch.get(), System.currentTimeMillis() + PENDING_CLEAR_TTL_MILLIS);
        EntitySpawnData retryData = data == null ? EntitySpawnData.verify(targetUuid, retry.epoch) : data.retryVerification(targetUuid, retry.epoch);
        if (retryData == null) {
            return false;
        }
        if (!pendingIdentityVerifications.replace(targetUuid, verification, retry)) {
            return false;
        }
        try {
            if (!Queue.queueEntitySpawnUpdate(retryData)) {
                pendingIdentityVerifications.remove(targetUuid, retry);
                return false;
            }
        }
        catch (RuntimeException exception) {
            pendingIdentityVerifications.replace(targetUuid, retry, verification);
            throw exception;
        }
        return true;
    }

    public static void abandonDatabaseIdentityVerification(UUID uuid, long epoch) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return;
        }
        pendingClear.compute(targetUuid, (key, request) -> {
            pendingIdentityVerifications.computeIfPresent(targetUuid, (id, verification) -> verification.epoch == epoch ? null : verification);
            trackedLocations.computeIfPresent(targetUuid, (id, tracked) -> tracked.isPendingVerification(epoch) ? tracked.withVerifiedEpoch(-1L) : tracked);
            return request;
        });
    }

    public static void confirmDatabaseVerification(UUID uuid, long epoch) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return;
        }
        runIdentityUpdate(targetUuid, true, () -> {
            boolean[] confirmed = new boolean[1];
            trackedLocations.computeIfPresent(targetUuid, (key, tracked) -> {
                if (epoch == verificationEpoch.get() && tracked.isPendingVerification(epoch)) {
                    confirmed[0] = true;
                    return tracked.withVerifiedEpoch(epoch);
                }
                return tracked;
            });
            return confirmed[0];
        });
        PendingIdentityVerification verification = pendingIdentityVerifications.get(targetUuid);
        if (verification != null && verification.epoch == epoch) {
            confirmDatabaseIdentity(targetUuid, verification.location, verification);
        }
    }

    public static void confirmDatabaseLocation(UUID uuid, Location location, long epoch) {
        UUID targetUuid = currentTrackingUuid(uuid);
        if (targetUuid == null) {
            return;
        }
        Location[] retryLocation = new Location[1];
        runIdentityUpdate(targetUuid, true, () -> {
            boolean[] confirmed = new boolean[1];
            trackedLocations.computeIfPresent(targetUuid, (key, tracked) -> {
                if (epoch != verificationEpoch.get()) {
                    return tracked;
                }
                confirmed[0] = true;
                if (tracked.matches(location)) {
                    return tracked.withVerifiedEpoch(epoch);
                }
                retryLocation[0] = tracked.getLocation();
                return tracked.withVerifiedEpoch(-1L);
            });
            return confirmed[0];
        });
        if (retryLocation[0] != null) {
            Queue.queueEntitySpawnLocation(targetUuid, retryLocation[0], epoch);
        }
    }

    public static List<Object> serializeState(Entity entity) {
        List<Object> state = new ArrayList<>();
        state.add(entity.getCustomName());
        state.add(entity.isCustomNameVisible());

        String variant = null;
        if (entity instanceof Boat) {
            variant = BukkitAdapter.ADAPTER.getBoatVariant((Boat) entity);
        }
        else if (isCushion(entity)) {
            DyeColor color = entity instanceof Colorable ? ((Colorable) entity).getColor() : SpigotAdapter.ADAPTER.getCushionColor(entity);
            variant = color == null ? null : color.name();
        }
        state.add(variant);

        List<Object> inventoryData = null;
        if (entity instanceof InventoryHolder) {
            Inventory inventory = ((InventoryHolder) entity).getInventory();
            inventoryData = new ArrayList<>(inventory.getSize());
            for (ItemStack item : inventory.getContents()) {
                inventoryData.add(serializeItem(item));
            }
        }
        state.add(inventoryData);

        List<Object> equipmentData = null;
        Object bodyEquipment = null;
        if (entity instanceof LivingEntity) {
            EntityEquipment equipment = ((LivingEntity) entity).getEquipment();
            if (equipment != null) {
                equipmentData = new ArrayList<>(6);
                equipmentData.add(serializeItem(equipment.getItemInMainHand()));
                equipmentData.add(serializeItem(equipment.getItemInOffHand()));
                equipmentData.add(serializeItem(equipment.getBoots()));
                equipmentData.add(serializeItem(equipment.getLeggings()));
                equipmentData.add(serializeItem(equipment.getChestplate()));
                equipmentData.add(serializeItem(equipment.getHelmet()));
                LivingEntityDetails.trimTrailingNulls(equipmentData);
                bodyEquipment = LivingEntityDetails.serializeBody(equipment);
            }
        }
        state.add(equipmentData);
        if (isCushion(entity)) {
            Location location = entity.getLocation();
            state.add(Arrays.asList(location.getYaw(), location.getPitch()));
        }
        else if (bodyEquipment != null) {
            state.add(bodyEquipment);
        }
        LivingEntityDetails.trimTrailingNulls(state);
        return state;
    }

    public static List<Object> serializeKillData(Entity entity) {
        List<Object> data = new ArrayList<>();
        data.add(new ArrayList<>());
        data.add(new ArrayList<>());
        data.add(serializeState(entity));
        data.add(entity.isCustomNameVisible());
        data.add(entity.getCustomName());
        data.add(new ArrayList<>());
        data.add(new ArrayList<>());
        data.add(isTracked(entity) ? entity.getUniqueId().toString() : null);

        Location location = entity.getLocation();
        List<Object> serializedLocation = new ArrayList<>();
        serializedLocation.add(location.getX());
        serializedLocation.add(location.getY());
        serializedLocation.add(location.getZ());
        serializedLocation.add(location.getYaw());
        serializedLocation.add(location.getPitch());
        data.add(serializedLocation);
        return data;
    }

    public static EntityType resolveSpawnType(int typeId, List<?> state) {
        String variant = state != null && state.size() > 2 && state.get(2) instanceof String ? (String) state.get(2) : null;
        return EntityUtils.getEntityType(typeId, variant);
    }

    public static EntityType resolveKillType(int typeId, List<?> data) {
        List<?> state = data != null && data.size() > 2 && data.get(2) instanceof List<?> ? (List<?>) data.get(2) : null;
        return resolveSpawnType(typeId, state);
    }

    public static Location getKillRestoreLocation(World world, List<Object> data) {
        if (world == null || data == null || data.size() <= KILL_LOCATION_INDEX || !(data.get(KILL_LOCATION_INDEX) instanceof List<?>)) {
            return null;
        }

        List<?> serializedLocation = (List<?>) data.get(KILL_LOCATION_INDEX);
        if (serializedLocation.size() < 5 || !(serializedLocation.get(0) instanceof Number) || !(serializedLocation.get(1) instanceof Number) || !(serializedLocation.get(2) instanceof Number) || !(serializedLocation.get(3) instanceof Number) || !(serializedLocation.get(4) instanceof Number)) {
            return null;
        }

        return new Location(world, ((Number) serializedLocation.get(0)).doubleValue(), ((Number) serializedLocation.get(1)).doubleValue(), ((Number) serializedLocation.get(2)).doubleValue(), ((Number) serializedLocation.get(3)).floatValue(), ((Number) serializedLocation.get(4)).floatValue());
    }

    public static void restoreKillState(Entity entity, List<Object> data) {
        if (!isPlacedEntity(entity) || data == null || data.size() <= 2 || !(data.get(2) instanceof List<?>)) {
            return;
        }

        @SuppressWarnings("unchecked")
        List<Object> state = (List<Object>) data.get(2);
        restoreState(entity, state);
    }

    public static ItemStack[] deserializeInventoryState(List<Object> state) {
        if (state == null || state.size() <= 3 || !(state.get(3) instanceof List<?>)) {
            return null;
        }

        List<?> inventoryData = (List<?>) state.get(3);
        ItemStack[] contents = new ItemStack[inventoryData.size()];
        for (int slot = 0; slot < contents.length; slot++) {
            contents[slot] = deserializeItem(inventoryData.get(slot));
        }
        return contents;
    }

    public static void restoreState(Entity entity, List<Object> state) {
        if (state == null || state.isEmpty()) {
            return;
        }

        if (state.size() > 0) {
            entity.setCustomName((String) state.get(0));
        }
        if (state.size() > 1 && state.get(1) instanceof Boolean) {
            entity.setCustomNameVisible((Boolean) state.get(1));
        }
        if (entity instanceof Boat && state.size() > 2 && state.get(2) instanceof String) {
            BukkitAdapter.ADAPTER.setBoatVariant((Boat) entity, (String) state.get(2));
        }
        else if (isCushion(entity) && state.size() > 2 && state.get(2) instanceof String) {
            try {
                DyeColor color = DyeColor.valueOf((String) state.get(2));
                if (entity instanceof Colorable) {
                    ((Colorable) entity).setColor(color);
                }
                else {
                    SpigotAdapter.ADAPTER.setCushionColor(entity, color);
                }
            }
            catch (IllegalArgumentException ignored) {
            }
        }
        if (entity instanceof InventoryHolder && state.size() > 3 && state.get(3) instanceof List<?>) {
            Inventory inventory = ((InventoryHolder) entity).getInventory();
            List<?> inventoryData = (List<?>) state.get(3);
            ItemStack[] contents = new ItemStack[inventory.getSize()];
            for (int slot = 0; slot < contents.length && slot < inventoryData.size(); slot++) {
                contents[slot] = deserializeItem(inventoryData.get(slot));
            }
            inventory.setContents(contents);
        }
        if (entity instanceof LivingEntity && state.size() > 4 && state.get(4) instanceof List<?>) {
            EntityEquipment equipment = ((LivingEntity) entity).getEquipment();
            List<?> equipmentData = (List<?>) state.get(4);
            if (equipment != null) {
                equipment.setItemInMainHand(getItem(equipmentData, 0));
                equipment.setItemInOffHand(getItem(equipmentData, 1));
                equipment.setBoots(getItem(equipmentData, 2));
                equipment.setLeggings(getItem(equipmentData, 3));
                equipment.setChestplate(getItem(equipmentData, 4));
                equipment.setHelmet(getItem(equipmentData, 5));
            }
        }
        if (isCushion(entity) && state.size() > 5 && state.get(5) instanceof List<?>) {
            List<?> rotation = (List<?>) state.get(5);
            if (rotation.size() == 2 && rotation.get(0) instanceof Number && rotation.get(1) instanceof Number) {
                entity.setRotation(((Number) rotation.get(0)).floatValue(), ((Number) rotation.get(1)).floatValue());
            }
        }
        else if (entity instanceof LivingEntity && state.size() > 5) {
            LivingEntityDetails.restoreBody(((LivingEntity) entity).getEquipment(), state.get(5));
        }
    }

    private static Object serializeItem(ItemStack item) {
        return item == null || BlockUtils.isAir(item.getType()) ? null : item.serialize();
    }

    private static ItemStack getItem(List<?> items, int index) {
        return index < items.size() ? deserializeItem(items.get(index)) : null;
    }

    private static ItemStack deserializeItem(Object value) {
        if (!(value instanceof Map<?, ?>)) {
            return null;
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> itemData = (Map<String, Object>) value;
        try {
            return ItemStack.deserialize(itemData);
        }
        catch (Exception ignored) {
            return null;
        }
    }

    private static NamespacedKey getKey() {
        NamespacedKey key = trackingKey;
        if (key == null) {
            synchronized (EntitySpawnTracking.class) {
                key = trackingKey;
                if (key == null) {
                    key = new NamespacedKey(CoreProtect.getInstance(), TRACKING_KEY);
                    trackingKey = key;
                }
            }
        }
        return key;
    }

    private static NamespacedKey getOriginSeedKey() {
        NamespacedKey key = originSeedKey;
        if (key == null) {
            synchronized (EntitySpawnTracking.class) {
                key = originSeedKey;
                if (key == null) {
                    key = new NamespacedKey(CoreProtect.getInstance(), ORIGIN_SEED_KEY);
                    originSeedKey = key;
                }
            }
        }
        return key;
    }

    private static NamespacedKey getPendingIdentityKey() {
        NamespacedKey key = pendingIdentityKey;
        if (key == null) {
            synchronized (EntitySpawnTracking.class) {
                key = pendingIdentityKey;
                if (key == null) {
                    key = new NamespacedKey(CoreProtect.getInstance(), PENDING_IDENTITY_KEY);
                    pendingIdentityKey = key;
                }
            }
        }
        return key;
    }

    private static NamespacedKey getHiveIdentityKey() {
        NamespacedKey key = hiveIdentityKey;
        if (key == null) {
            synchronized (EntitySpawnTracking.class) {
                key = hiveIdentityKey;
                if (key == null) {
                    CoreProtect plugin = CoreProtect.getInstance();
                    if (plugin == null) {
                        return null;
                    }
                    key = new NamespacedKey(plugin, HIVE_IDENTITY_KEY);
                    hiveIdentityKey = key;
                }
            }
        }
        return key;
    }

    private static UUID consumeHiveIdentity(Entity entity) {
        if (entity == null) {
            return null;
        }
        NamespacedKey key = getHiveIdentityKey();
        if (key == null) {
            return null;
        }
        String rawUuid = entity.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (rawUuid == null) {
            return null;
        }
        entity.getPersistentDataContainer().remove(key);
        try {
            return UUID.fromString(rawUuid);
        }
        catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void rebindHiveIdentity(UUID previousUuid, Entity current) {
        if (previousUuid == null || current == null) {
            return;
        }
        UUID currentUuid = current.getUniqueId();
        Location location = current.getLocation();
        if (previousUuid.equals(currentUuid) || location == null || location.getWorld() == null) {
            return;
        }

        scheduleCleanup();
        long now = System.currentTimeMillis();
        long retentionExpiry = now + UNLOADED_CACHE_RETENTION_MILLIS;
        boolean[] moved = new boolean[1];
        runIdentityUpdate(currentUuid, true, () -> {
            TrackedLocation previousLocation = trackedLocations.remove(previousUuid);
            if (previousLocation != null || isTracked(current)) {
                trackedLocations.put(currentUuid, TrackedLocation.from(location, true, -1L));
            }
            PendingIdentityConfirmation confirmation = pendingIdentityConfirmations.remove(previousUuid);
            if (confirmation != null && !confirmation.isExpired(now)) {
                pendingIdentityConfirmations.putIfAbsent(currentUuid, confirmation);
            }
            PendingIdentityVerification verification = pendingIdentityVerifications.remove(previousUuid);
            if (verification != null && verification.expiry >= now) {
                pendingIdentityVerifications.putIfAbsent(currentUuid, verification);
            }
            PendingIdentityPromotion promotion = pendingIdentityPromotions.remove(previousUuid);
            if (promotion != null && promotion.expiry >= now) {
                pendingIdentityPromotions.putIfAbsent(currentUuid, promotion);
            }
            pendingTrackingMoves.put(previousUuid, new PendingTrackingMove(currentUuid, retentionExpiry));
            moved[0] = true;
            return true;
        });
        if (moved[0]) {
            pendingClear.computeIfPresent(previousUuid, (key, request) -> request.reason == PendingClearReason.RECOVERY_MISSING ? null : request);
            Queue.queueEntitySpawnRevived(previousUuid, currentUuid, location);
        }
    }

    private static UUID currentTrackingUuid(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        UUID current = uuid;
        long now = System.currentTimeMillis();
        Set<UUID> visited = null;
        while (true) {
            PendingTrackingMove move = pendingTrackingMoves.get(current);
            if (move == null) {
                return current;
            }
            if (move.expiry < now) {
                pendingTrackingMoves.remove(current, move);
                return current;
            }
            if (visited == null) {
                visited = new HashSet<>(4);
            }
            if (!visited.add(current)) {
                return current;
            }
            current = move.targetUuid;
        }
    }

    private static void clearPendingIdentityMarker(UUID uuid, Location location, PendingIdentityPromotion promotion) {
        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            removePendingIdentityPromotion(uuid, promotion);
            return;
        }

        try {
            Scheduler.runTask(plugin, () -> clearPendingIdentityMarker(plugin, uuid, promotion), location);
        }
        catch (Exception e) {
            removePendingIdentityPromotion(uuid, promotion);
            ErrorReporter.report(e);
        }
    }

    private static void clearPendingIdentityMarker(CoreProtect plugin, UUID uuid, PendingIdentityPromotion promotion) {
        if (EntitySpawnSession.current() != promotion.session) {
            return;
        }
        Runnable retired = () -> EntitySpawnSession.applyCommit(promotion.session, () -> removePendingIdentityPromotion(uuid, promotion));
        try {
            Entity entity = Bukkit.getEntity(uuid);
            if (entity == null) {
                retired.run();
                return;
            }
            Runnable clear = () -> EntitySpawnSession.applyCommit(promotion.session, () -> {
                runIdentityUpdate(uuid, false, () -> {
                    if (!pendingIdentityPromotions.remove(uuid, promotion)) {
                        return false;
                    }
                    if (promotion.clearMarkerOnCancel
                            && !pendingIdentityConfirmations.containsKey(uuid)
                            && !pendingIdentityVerifications.containsKey(uuid)
                            && !isTracked(entity)) {
                        entity.getPersistentDataContainer().remove(getPendingIdentityKey());
                    }
                    return true;
                });
            });
            if (ConfigHandler.isFolia && !PaperAdapter.ADAPTER.isOwnedByCurrentRegion(entity)) {
                if (!PaperAdapter.ADAPTER.executeEntityTask(plugin, entity, clear, retired)) {
                    retired.run();
                }
            }
            else {
                clear.run();
            }
        }
        catch (RuntimeException e) {
            retired.run();
            ErrorReporter.report(e);
        }
    }

    private static void removePendingIdentityPromotion(UUID uuid, PendingIdentityPromotion promotion) {
        pendingIdentityPromotions.remove(uuid, promotion);
    }

    private static void applyIdentityConfirmation(Entity entity, PendingIdentityConfirmation confirmation) {
        UUID uuid = entity.getUniqueId();
        boolean[] reverify = new boolean[1];
        boolean applied = EntitySpawnSession.tryCommit(confirmation.session, () -> runIdentityUpdate(uuid, true, () -> {
            if (!pendingIdentityConfirmations.remove(uuid, confirmation)) {
                return false;
            }

            long currentEpoch = verificationEpoch.get();
            if (confirmation.epoch != currentEpoch) {
                reverify[0] = !isTracked(entity) && entity.getPersistentDataContainer().has(getPendingIdentityKey(), PersistentDataType.BYTE);
                return true;
            }

            pendingIdentityVerifications.remove(uuid);
            pendingIdentityPromotions.remove(uuid);
            entity.getPersistentDataContainer().set(getKey(), PersistentDataType.BYTE, (byte) 1);
            entity.getPersistentDataContainer().remove(getPendingIdentityKey());
            entity.getPersistentDataContainer().remove(getOriginSeedKey());
            Location location = entity.getLocation();
            boolean locationConfirmed = TrackedLocation.from(confirmation.location, true, currentEpoch).matches(location);
            trackedLocations.put(uuid, TrackedLocation.from(location, true, locationConfirmed ? currentEpoch : -1L));
            if (!locationConfirmed) {
                Queue.queueEntitySpawnLocation(uuid, location, currentEpoch);
            }
            return true;
        }));
        if (reverify[0]) {
            verifyPendingDatabaseIdentity(uuid, entity.getLocation());
            return;
        }
        if (!applied && confirmation.session == EntitySpawnSession.current()) {
            pendingIdentityConfirmations.remove(uuid, confirmation);
        }
    }

    private static boolean clearPendingTracking(Entity entity) {
        UUID uuid = entity.getUniqueId();
        while (true) {
            PendingClear request = pendingClear.get(uuid);
            if (request == null) {
                return false;
            }
            if (request.expiry < System.currentTimeMillis()) {
                expirePendingClear(uuid, request, System.currentTimeMillis());
                continue;
            }
            if (applyPendingClear(uuid, request, () -> {
                entity.getPersistentDataContainer().remove(getKey());
                entity.getPersistentDataContainer().remove(getPendingIdentityKey());
                forget(uuid);
            }, true)) {
                return true;
            }
            if (pendingClear.get(uuid) == request) {
                return false;
            }
        }
    }

    private static PendingClear installTerminalClear(UUID uuid, boolean replaceExisting) {
        long now = System.currentTimeMillis();
        PendingClear request = new PendingClear(PendingClearReason.TERMINAL, now + PENDING_CLEAR_TTL_MILLIS, EntitySpawnSession.current());
        PendingClear installed = pendingClear.compute(uuid, (key, current) -> {
            if (!replaceExisting && current != null && current.reason == PendingClearReason.TERMINAL && current.expiry >= now) {
                return current;
            }
            pendingIdentityConfirmations.remove(uuid);
            pendingIdentityVerifications.remove(uuid);
            pendingIdentityPromotions.remove(uuid);
            return request;
        });
        return installed == request ? request : null;
    }

    private static PendingClear installRecoveryClear(UUID uuid, long epoch) {
        PendingClear request = new PendingClear(PendingClearReason.RECOVERY_MISSING, System.currentTimeMillis() + PENDING_CLEAR_TTL_MILLIS, EntitySpawnSession.current());
        boolean[] installed = new boolean[1];
        pendingClear.compute(uuid, (key, current) -> {
            long now = System.currentTimeMillis();
            if (current != null && current.expiry < now) {
                current = null;
            }

            PendingIdentityConfirmation confirmation = getPendingIdentityConfirmation(uuid, now);

            boolean[] pendingIdentity = new boolean[1];
            pendingIdentityVerifications.computeIfPresent(uuid, (verificationKey, verification) -> {
                if (verification.epoch != epoch) {
                    return verification;
                }
                pendingIdentity[0] = true;
                return null;
            });
            TrackedLocation tracked = trackedLocations.get(uuid);
            boolean unverified = tracked != null && epoch == verificationEpoch.get() && !tracked.isVerified(epoch);
            if ((!pendingIdentity[0] && !unverified) || confirmation != null) {
                return current;
            }
            if (current != null && current.reason == PendingClearReason.TERMINAL) {
                return current;
            }

            pendingIdentityConfirmations.remove(uuid);
            installed[0] = true;
            return request;
        });
        return installed[0] ? request : null;
    }

    private static boolean runIdentityUpdate(UUID uuid, boolean supersedeRecovery, PendingClearAction action) {
        boolean[] applied = new boolean[1];
        pendingClear.compute(uuid, (key, request) -> {
            if (request != null && request.expiry < System.currentTimeMillis()) {
                request = null;
            }
            if (request != null && request.reason == PendingClearReason.TERMINAL) {
                return request;
            }
            if (!action.run()) {
                return request;
            }
            applied[0] = true;
            return supersedeRecovery ? null : request;
        });
        return applied[0];
    }

    private static boolean applyPendingClear(UUID uuid, PendingClear request, Runnable action, boolean completed) {
        boolean[] applied = new boolean[1];
        EntitySpawnSession.tryCommit(request.session, () -> {
            pendingClear.compute(uuid, (key, current) -> {
                if (current != request) {
                    return current;
                }
                long now = System.currentTimeMillis();
                if (request.expiry < now) {
                    return null;
                }
                if (request.reason == PendingClearReason.RECOVERY_MISSING) {
                    PendingIdentityPromotion promotion = pendingIdentityPromotions.get(uuid);
                    if ((promotion != null && promotion.count > 0)
                            || getPendingIdentityConfirmation(uuid, now) != null
                            || pendingIdentityVerifications.containsKey(uuid)) {
                        return current;
                    }
                    if (promotion != null) {
                        pendingIdentityPromotions.remove(uuid, promotion);
                    }
                }
                action.run();
                applied[0] = true;
                return completed && request.reason == PendingClearReason.RECOVERY_MISSING ? null : current;
            });
            return applied[0];
        });
        return applied[0];
    }

    private static PendingIdentityConfirmation getPendingIdentityConfirmation(UUID uuid, long now) {
        PendingIdentityConfirmation confirmation = pendingIdentityConfirmations.get(uuid);
        if (confirmation != null && confirmation.isExpired(now)) {
            pendingIdentityConfirmations.remove(uuid, confirmation);
            confirmation = pendingIdentityConfirmations.get(uuid);
        }
        return confirmation;
    }

    private static void expirePendingClear(UUID uuid, PendingClear request, long now) {
        pendingClear.computeIfPresent(uuid, (key, current) -> current == request && current.expiry < now ? null : current);
    }

    private static void collectLoadedEntities(World world, int chunkX, int chunkZ, Integer[] radius, Set<UUID> result) {
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            return;
        }

        for (Entity entity : world.getChunkAt(chunkX, chunkZ).getEntities()) {
            if (isTracked(entity) && isWithinRadius(entity.getLocation(), world, radius)) {
                result.add(entity.getUniqueId());
            }
        }
    }

    private static void collectRecentlyUnloadedEntities(World world, Integer[] radius, Set<UUID> databaseCandidates, Set<UUID> inside, Set<UUID> overriddenCandidates) {
        scheduleCleanup();
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, TrackedLocation> entry : trackedLocations.entrySet()) {
            TrackedLocation tracked = entry.getValue();
            if (tracked.isLoaded()) {
                continue;
            }
            if (tracked.isExpired(now)) {
                trackedLocations.remove(entry.getKey(), tracked);
                continue;
            }

            UUID uuid = entry.getKey();
            if (databaseCandidates.contains(uuid)) {
                overriddenCandidates.add(uuid);
            }
            if (tracked.isWithinRadius(world, radius)) {
                inside.add(uuid);
            }
        }
    }

    private static boolean isWithinRadius(Location location, World world, Integer[] radius) {
        if (location.getWorld() == null || !location.getWorld().getUID().equals(world.getUID())) {
            return false;
        }
        if (location.getBlockX() < radius[1] || location.getBlockX() > radius[2] || location.getBlockZ() < radius[5] || location.getBlockZ() > radius[6]) {
            return false;
        }
        return radius[3] == null || radius[4] == null || (location.getBlockY() >= radius[3] && location.getBlockY() <= radius[4]);
    }

    private static void observe(Entity entity, boolean loaded) {
        observe(entity.getUniqueId(), entity.getLocation(), loaded);
    }

    private static void observe(UUID uuid, Location location, boolean loaded) {
        if (uuid == null || location == null || location.getWorld() == null) {
            return;
        }

        scheduleCleanup();
        long now = System.currentTimeMillis();
        long[] updateEpoch = { -1L };
        trackedLocations.compute(uuid, (key, previous) -> {
            long epoch = verificationEpoch.get();
            if (previous != null && previous.isExpired(now)) {
                previous = null;
            }

            boolean update = previous == null || !previous.matches(location) || (loaded && !previous.isLoaded() && !previous.isVerified(epoch));
            if (update) {
                updateEpoch[0] = epoch;
                return TrackedLocation.from(location, loaded, -1L);
            }
            return previous.withLoaded(loaded);
        });
        if (updateEpoch[0] >= 0L) {
            Queue.queueEntitySpawnLocation(uuid, location, updateEpoch[0]);
        }
    }

    private static void checkpointLoadedEntity(UUID uuid, Entity entity) {
        InventoryChangeListener.flushEntityContainer(entity);
        Location location = entity.getLocation();
        long[] updateEpoch = { -1L };
        trackedLocations.computeIfPresent(uuid, (key, tracked) -> {
            long epoch = verificationEpoch.get();
            if (!tracked.isLoaded() || (tracked.matches(location) && tracked.isVerified(epoch))) {
                return tracked;
            }
            updateEpoch[0] = epoch;
            return TrackedLocation.from(location, true, -1L);
        });
        if (updateEpoch[0] >= 0L) {
            Queue.queueEntitySpawnLocation(uuid, location, updateEpoch[0]);
        }
    }

    private static void scheduleCleanup() {
        long now = System.currentTimeMillis();
        long scheduled = nextCleanup.get();
        if (now < scheduled || !nextCleanup.compareAndSet(scheduled, now + CLEANUP_INTERVAL_MILLIS)) {
            return;
        }

        CoreProtect plugin = CoreProtect.getInstance();
        if (plugin == null || !plugin.isEnabled()) {
            nextCleanup.compareAndSet(now + CLEANUP_INTERVAL_MILLIS, 0L);
            return;
        }

        long session = EntitySpawnSession.current();
        long next = now + CLEANUP_INTERVAL_MILLIS;
        try {
            Scheduler.runTaskAsynchronously(plugin, () -> EntitySpawnSession.applyCommit(session, () -> cleanupExpiredEntries(System.currentTimeMillis())));
        }
        catch (Exception e) {
            nextCleanup.compareAndSet(next, 0L);
            ErrorReporter.report(e);
        }
    }

    static void cleanupExpiredEntries(long now) {
        for (Map.Entry<UUID, PendingClear> entry : pendingClear.entrySet()) {
            expirePendingClear(entry.getKey(), entry.getValue(), now);
        }
        for (Map.Entry<UUID, TrackedLocation> entry : trackedLocations.entrySet()) {
            if (entry.getValue().isExpired(now)) {
                trackedLocations.remove(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<UUID, PendingIdentityConfirmation> entry : pendingIdentityConfirmations.entrySet()) {
            if (entry.getValue().isExpired(now)) {
                pendingIdentityConfirmations.remove(entry.getKey(), entry.getValue());
            }
        }
        pendingIdentityVerifications.entrySet().removeIf(entry -> entry.getValue().expiry < now);
        pendingIdentityPromotions.entrySet().removeIf(entry -> entry.getValue().expiry < now);
        pendingTrackingMoves.entrySet().removeIf(entry -> entry.getValue().expiry < now);
    }

    private static final class PendingIdentityConfirmation {

        private final Location location;
        private final long expiry;
        private final long session;
        private final long epoch;

        private PendingIdentityConfirmation(Location location, long expiry) {
            this(location, expiry, EntitySpawnSession.current(), verificationEpoch.get());
        }

        private PendingIdentityConfirmation(Location location, long expiry, long session, long epoch) {
            this.location = location.clone();
            this.expiry = expiry;
            this.session = session;
            this.epoch = epoch;
        }

        private boolean isExpired(long now) {
            return expiry < now;
        }
    }

    private static final class PendingIdentityVerification {

        private final Location location;
        private final long epoch;
        private final long expiry;

        private PendingIdentityVerification(Location location, long epoch, long expiry) {
            this.location = location.clone();
            this.epoch = epoch;
            this.expiry = expiry;
        }
    }

    private static final class PendingIdentityPromotion {

        private final int count;
        private final boolean clearMarkerOnCancel;
        private final long session;
        private final long expiry;

        private PendingIdentityPromotion(int count, boolean clearMarkerOnCancel) {
            this(count, clearMarkerOnCancel, EntitySpawnSession.current());
        }

        private PendingIdentityPromotion(int count, boolean clearMarkerOnCancel, long session) {
            this.count = count;
            this.clearMarkerOnCancel = clearMarkerOnCancel;
            this.session = session;
            this.expiry = System.currentTimeMillis() + PENDING_CLEAR_TTL_MILLIS;
        }

        private PendingIdentityPromotion increment() {
            return new PendingIdentityPromotion(count + 1, clearMarkerOnCancel, session);
        }

        private PendingIdentityPromotion decrement() {
            return new PendingIdentityPromotion(count - 1, clearMarkerOnCancel, session);
        }
    }

    private static final class TrackedLocation {

        private final UUID worldId;
        private final int chunkX;
        private final int chunkZ;
        private final double x;
        private final double y;
        private final double z;
        private final float yaw;
        private final float pitch;
        private final boolean loaded;
        private final long verifiedEpoch;
        private final long pendingVerificationEpoch;
        private final long retainedUntil;

        private TrackedLocation(UUID worldId, int chunkX, int chunkZ, double x, double y, double z, float yaw, float pitch, boolean loaded, long verifiedEpoch, long pendingVerificationEpoch, long retainedUntil) {
            this.worldId = worldId;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.loaded = loaded;
            this.verifiedEpoch = verifiedEpoch;
            this.pendingVerificationEpoch = pendingVerificationEpoch;
            this.retainedUntil = retainedUntil;
        }

        private static TrackedLocation from(Location location, boolean loaded, long verifiedEpoch) {
            long retention = !loaded && verifiedEpoch >= 0L ? System.currentTimeMillis() + UNLOADED_CACHE_RETENTION_MILLIS : 0L;
            return new TrackedLocation(location.getWorld().getUID(), location.getBlockX() >> 4, location.getBlockZ() >> 4, location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(), loaded, verifiedEpoch, -1L, retention);
        }

        private boolean isLoaded() {
            return loaded;
        }

        private boolean isVerified(long epoch) {
            return verifiedEpoch == epoch;
        }

        private boolean isPendingVerification(long epoch) {
            return pendingVerificationEpoch == epoch;
        }

        private TrackedLocation withVerifiedEpoch(long epoch) {
            long retention = !loaded && epoch >= 0L ? System.currentTimeMillis() + UNLOADED_CACHE_RETENTION_MILLIS : 0L;
            return new TrackedLocation(worldId, chunkX, chunkZ, x, y, z, yaw, pitch, loaded, epoch, -1L, retention);
        }

        private TrackedLocation withLoaded(boolean value) {
            if (loaded == value) {
                return this;
            }
            long retention = !value && pendingVerificationEpoch < 0L && verifiedEpoch >= 0L ? System.currentTimeMillis() + UNLOADED_CACHE_RETENTION_MILLIS : 0L;
            return new TrackedLocation(worldId, chunkX, chunkZ, x, y, z, yaw, pitch, value, verifiedEpoch, pendingVerificationEpoch, retention);
        }

        private TrackedLocation withPendingVerification(long epoch) {
            return new TrackedLocation(worldId, chunkX, chunkZ, x, y, z, yaw, pitch, loaded, verifiedEpoch, epoch, 0L);
        }

        private boolean isExpired(long now) {
            return !loaded && retainedUntil > 0L && retainedUntil < now;
        }

        private boolean matches(Location location) {
            return location != null && location.getWorld() != null && worldId.equals(location.getWorld().getUID())
                    && Location.locToBlock(x) == location.getBlockX()
                    && Location.locToBlock(y) == location.getBlockY()
                    && Location.locToBlock(z) == location.getBlockZ();
        }

        private boolean isWithinRadius(World world, Integer[] radius) {
            if (!worldId.equals(world.getUID())) {
                return false;
            }

            int blockX = Location.locToBlock(x);
            int blockY = Location.locToBlock(y);
            int blockZ = Location.locToBlock(z);
            if (blockX < radius[1] || blockX > radius[2] || blockZ < radius[5] || blockZ > radius[6]) {
                return false;
            }
            return radius[3] == null || radius[4] == null || (blockY >= radius[3] && blockY <= radius[4]);
        }

        private Location getLocation() {
            World world = Bukkit.getWorld(worldId);
            return world == null ? null : new Location(world, x, y, z, yaw, pitch);
        }
    }

    @FunctionalInterface
    private interface PendingClearAction {

        boolean run();
    }

    private enum PendingClearReason {
        RECOVERY_MISSING,
        TERMINAL
    }

    private static final class PendingClear {

        private final PendingClearReason reason;
        private final long expiry;
        private final long session;

        private PendingClear(PendingClearReason reason, long expiry, long session) {
            this.reason = reason;
            this.expiry = expiry;
            this.session = session;
        }
    }

    private static final class PendingTrackingMove {

        private final UUID targetUuid;
        private final long expiry;

        private PendingTrackingMove(UUID targetUuid, long expiry) {
            this.targetUuid = targetUuid;
            this.expiry = expiry;
        }
    }

    public static final class LoadedEntityRadius {

        private final Set<UUID> inside;
        private final Set<UUID> loadedCandidates;

        private LoadedEntityRadius(Set<UUID> inside, Set<UUID> loadedCandidates) {
            this.inside = inside;
            this.loadedCandidates = loadedCandidates;
        }

        public Set<UUID> getInside() {
            return inside;
        }

        public Set<UUID> getLoadedCandidates() {
            return loadedCandidates;
        }
    }
}
