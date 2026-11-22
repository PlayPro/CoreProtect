package net.coreprotect.config;

import java.io.BufferedReader;
import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import net.coreprotect.model.lookup.LookupSession;
import net.coreprotect.CoreProtect;
import net.coreprotect.bukkit.BukkitAdapter;
import net.coreprotect.command.CommandHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Queue;
import net.coreprotect.consumer.process.Process;
import net.coreprotect.database.ConsumerWriteBatch;
import net.coreprotect.database.ConsumerWriteBatch.ReferenceKind;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBNativeSupport;
import net.coreprotect.database.RelationalDatabaseLock;
import net.coreprotect.database.clickhouse.ClickHouseDatabase;
import net.coreprotect.database.clickhouse.ClickHouseJdbcConfig;
import net.coreprotect.database.statement.UserStatement;
import net.coreprotect.language.LanguageService;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.listener.ListenerHandler;
import net.coreprotect.model.BlockGroup;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.patch.Patch;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.services.DonationKeyService;
import net.coreprotect.services.UpdateCheckService;
import net.coreprotect.spigot.SpigotAdapter;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.SystemUtils;
import net.coreprotect.utility.VersionUtils;

public class ConfigHandler {

    public enum CacheType {
        MATERIALS(
                ReferenceKind.MATERIAL
        ),
        BLOCKDATA(
                ReferenceKind.BLOCK_DATA
        ),
        ART(
                ReferenceKind.ART
        ),
        ENTITIES(
                ReferenceKind.ENTITY
        ),
        WORLDS(
                ReferenceKind.WORLD
        );

        private final ReferenceKind kind;

        CacheType(ReferenceKind kind) {
            this.kind = kind;
        }
    }

    public static int SERVER_VERSION = 0;
    public static final int EDITION_VERSION = 2;
    public static final String EDITION_BRANCH = VersionUtils.getBranch();
    public static final String EDITION_NAME = VersionUtils.getPluginName();
    public static final String COMMUNITY_EDITION = "Community Edition";
    public static final String JAVA_VERSION = "11.0";
    public static final String MINECRAFT_VERSION = "1.16.5";
    public static final String PATCH_VERSION = "25.0";
    public static final String LATEST_VERSION = "26.3";
    private static final String DEFAULT_SQLITE_DATABASE = "database.db";
    private static final String DEFAULT_DUCKDB_DATABASE = "database.duckdb";
    private static final Pattern TABLE_PREFIX_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    public static String path = "plugins/CoreProtect/";
    public static String sqlite = DEFAULT_SQLITE_DATABASE;
    public static String duckdb = DEFAULT_DUCKDB_DATABASE;
    public static String duckdbMemoryLimit = "512MB";
    public static String duckdbMaxTempDirectorySize = "10GB";
    public static int duckdbThreads = 3;
    public static String host = "127.0.0.1";
    public static int port = 3306;
    public static String database = "database";
    public static String username = "root";
    public static String password = "";
    public static String prefix = "co_";
    public static String prefixConfig = "co_";
    public static int maximumPoolSize = 10;
    public static volatile int sqliteCheckpointIntervalSeconds = 30;
    public static DatabaseType databaseType = DatabaseType.SQLITE;

    public static String getDescendingEventOrder() {
        return databaseType != null && databaseType.isClickHouse() ? "time DESC,rowid DESC" : "rowid DESC";
    }

    public static String getAscendingEventOrder() {
        return databaseType != null && databaseType.isClickHouse() ? "time ASC,rowid ASC" : "rowid ASC";
    }

    public static final String BLACKLIST_COMMENT_SEPARATOR = ";";
    public static final String BLACKLIST_FILTER_SEPARATOR = "@";
    public static final String BLACKLIST_FILENAME = "blacklist.txt";

    public static HikariDataSource hikariDataSource = null;
    public static final SystemUtils.ProcessorInfo processorInfo = SystemUtils.getProcessorInfo();
    public static final boolean isSpigot = VersionUtils.isSpigot();
    public static final boolean isPaper = VersionUtils.isPaper();
    public static final boolean isFolia = VersionUtils.isFolia();
    public static volatile boolean serverRunning = false;
    public static volatile boolean shutdownDrainRunning = false;
    public static volatile boolean converterRunning = false;
    public static volatile boolean purgeRunning = false;
    public static volatile boolean migrationRunning = false;
    public static volatile boolean pauseConsumer = false;
    public static volatile boolean worldeditEnabled = false;
    public static volatile boolean databaseReachable = true;
    public static volatile int worldId = 0;
    public static volatile int materialId = 0;
    public static volatile int blockdataId = 0;
    public static volatile int entityId = 0;
    public static volatile int artId = 0;
    public static final AtomicLong autoPurgeRowsPurged = new AtomicLong(0);
    private static boolean duckDBFallbackAllowed = false;

    public static final int MAX_USER_CACHE_ENTRIES = 16_384;

    private static <K, V> Map<K, V> syncMap() {
        return Collections.synchronizedMap(new HashMap<>());
    }

    private static <K, V> Map<K, V> syncMap(Map<K, V> values) {
        return Collections.synchronizedMap(new HashMap<>(values));
    }

    private static <K, V> Map<K, V> syncLruMap(int maxEntries) {
        return Collections.synchronizedMap(new LinkedHashMap<K, V>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxEntries;
            }
        });
    }

    private static IdentifierCache loadIdentifierCache(Statement statement, String table, String valueColumn) throws SQLException {
        Map<String, Integer> values = new HashMap<>();
        Map<Integer, String> reversed = new HashMap<>();
        int maximumId = 0;
        try (ResultSet resultSet = statement.executeQuery("SELECT id," + valueColumn + " FROM " + ConfigHandler.prefix + table)) {
            while (resultSet.next()) {
                int id = resultSet.getInt("id");
                String value = resultSet.getString(valueColumn);
                values.put(value, id);
                reversed.put(id, value);
                maximumId = Math.max(maximumId, id);
            }
        }
        return new IdentifierCache(values, reversed, maximumId);
    }

    private static final class IdentifierCache {

        private final Map<String, Integer> values;
        private final Map<Integer, String> reversed;
        private int maximumId;

        private IdentifierCache(Map<String, Integer> values, Map<Integer, String> reversed, int maximumId) {
            this.values = values;
            this.reversed = reversed;
            this.maximumId = maximumId;
        }
    }

    private static final class IdentifierStore {
        private final ReferenceKind kind;
        private final String table;
        private final String valueColumn;
        private final Supplier<Map<String, Integer>> values;
        private final java.util.function.Consumer<Map<String, Integer>> valuesSetter;
        private final Supplier<Map<Integer, String>> reversed;
        private final java.util.function.Consumer<Map<Integer, String>> reversedSetter;
        private final IntSupplier maximum;
        private final IntConsumer maximumSetter;

        private IdentifierStore(ReferenceKind kind, String table, String valueColumn, Supplier<Map<String, Integer>> values, java.util.function.Consumer<Map<String, Integer>> valuesSetter, Supplier<Map<Integer, String>> reversed, java.util.function.Consumer<Map<Integer, String>> reversedSetter, IntSupplier maximum, IntConsumer maximumSetter) {
            this.kind = kind;
            this.table = table;
            this.valueColumn = valueColumn;
            this.values = values;
            this.valuesSetter = valuesSetter;
            this.reversed = reversed;
            this.reversedSetter = reversedSetter;
            this.maximum = maximum;
            this.maximumSetter = maximumSetter;
        }

        private boolean store(int id, String value) {
            if (!canStore(id, value)) {
                return false;
            }
            Map<String, Integer> names = values.get();
            Map<Integer, String> identifiers = reversed.get();
            names.put(value, id);
            identifiers.put(id, value);
            maximumSetter.accept(Math.max(maximum.getAsInt(), id));
            return true;
        }

        private boolean canStore(int id, String value) {
            if (id < 1) {
                return false;
            }
            Map<String, Integer> names = values.get();
            Map<Integer, String> identifiers = reversed.get();
            Integer storedId = names.get(value);
            String storedValue = identifiers.get(id);
            if ((storedId != null && storedId != id) || (storedValue != null && !storedValue.equals(value))) {
                throw new IllegalStateException("CoreProtect " + kind.name().toLowerCase(Locale.ROOT) + " identifier " + id + "='" + value + "' conflicts with cached " + storedId + "='" + storedValue + "'");
            }
            return true;
        }

    }

    public static volatile Map<String, Integer> worlds = syncMap();
    public static volatile Map<Integer, String> worldsReversed = syncMap();
    public static volatile Map<String, Integer> materials = syncMap();
    public static volatile Map<Integer, String> materialsReversed = syncMap();
    public static volatile Map<String, Integer> blockdata = syncMap();
    public static volatile Map<Integer, String> blockdataReversed = syncMap();
    public static volatile Map<String, Integer> entities = syncMap();
    public static volatile Map<Integer, String> entitiesReversed = syncMap();
    public static volatile Map<String, Integer> art = syncMap();
    public static volatile Map<Integer, String> artReversed = syncMap();
    private static final Map<ReferenceKind, IdentifierStore> IDENTIFIER_STORES = identifierStores();
    public static Map<String, int[]> rollbackHash = syncMap();
    public static Map<String, Boolean> inspecting = syncMap();
    private static final Object BLACKLIST_LOCK = new Object();
    public static volatile Map<String, Boolean> blacklist = new ConcurrentHashMap<>();
    public static volatile Map<String, HashSet<String>> FilteredBlacklist = new ConcurrentHashMap<>();
    public static Map<String, Integer> loggingChest = syncMap();
    public static Map<String, Integer> loggingItem = syncMap();
    public static ConcurrentHashMap<String, List<ItemStack[]>> oldContainer = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Set<String>> oldContainerViewers = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsPickup = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsDrop = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsThrown = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsShot = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsBreak = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsDestroy = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsCreate = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsSell = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, List<ItemStack>> itemsBuy = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Object[]> hopperAbort = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Object[]> hopperSuccess = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, ConcurrentHashMap<String, Long>> dispenserNoChange = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, Object[]> dispenserPending = new ConcurrentHashMap<>();
    public static Map<String, List<ItemStack[]>> forceContainer = syncMap();
    public static Map<String, Integer> lookupType = syncMap();
    public static Map<String, Object[]> lookupThrottle = syncMap();
    public static Map<String, Object[]> teleportThrottle = syncMap();
    public static Map<String, Integer> lookupPage = syncMap();
    public static Map<String, String> lookupCommand = syncMap();
    public static Map<String, LookupSession> lookupSessions = syncMap();
    public static Map<String, Integer> lookupEntityContainer = syncMap();
    public static Map<String, Integer> lookupEntityInteraction = syncMap();
    public static Map<String, String> uuidCache = syncLruMap(MAX_USER_CACHE_ENTRIES);
    public static Map<String, String> uuidCacheReversed = syncLruMap(MAX_USER_CACHE_ENTRIES);
    public static Map<String, Integer> playerIdCache = syncLruMap(MAX_USER_CACHE_ENTRIES);
    public static Map<Integer, String> playerIdCacheReversed = syncLruMap(MAX_USER_CACHE_ENTRIES);
    public static Map<String, List<Object>> lastRollback = syncMap();
    public static Map<String, Boolean> activeRollbacks = syncMap();
    public static Map<String, Object[]> entityBlockMapper = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<UUID, ConcurrentHashMap<Long, Long>> populatedChunks = new ConcurrentHashMap<>();
    public static ConcurrentHashMap<String, String> language = new ConcurrentHashMap<>();
    public static List<String> databaseTables = new ArrayList<>();

    private static final class PlayerSnapshot {
        private final String name;
        private final String uuid;

        private PlayerSnapshot(String name, String uuid) {
            this.name = name;
            this.uuid = uuid;
        }
    }

    private static final class ServerStateSnapshot {
        private final List<PlayerSnapshot> onlinePlayers;
        private final List<String> worldNames;

        private ServerStateSnapshot(List<PlayerSnapshot> onlinePlayers, List<String> worldNames) {
            this.onlinePlayers = onlinePlayers;
            this.worldNames = worldNames;
        }
    }

    public static void checkPlayers(Connection connection) {
        checkPlayers(connection, supplyOnPrimaryThread(ConfigHandler::captureOnlinePlayers));
    }

    private static void checkPlayers(Connection connection, List<PlayerSnapshot> onlinePlayers) {
        ConfigHandler.playerIdCache.clear();
        ConfigHandler.playerIdCacheReversed.clear();
        if (ConfigHandler.databaseType != null && ConfigHandler.databaseType.isClickHouse()) {
            if (onlinePlayers.isEmpty()) {
                return;
            }
            try (ConsumerWriteBatch batch = Database.openConsumerWriteBatch(connection)) {
                batch.begin();
                int time = (int) (System.currentTimeMillis() / 1_000L);
                for (PlayerSnapshot player : onlinePlayers) {
                    batch.recordUsername(player.name, player.uuid, 0, time);
                }
                if (!batch.commit()) {
                    throw new IllegalStateException("Unable to initialize ClickHouse player records");
                }
            }
            catch (Exception exception) {
                throw new IllegalStateException("Unable to initialize ClickHouse player records", exception);
            }
            return;
        }
        for (PlayerSnapshot player : onlinePlayers) {
            if (ConfigHandler.playerIdCache.get(player.name.toLowerCase(Locale.ROOT)) == null) {
                UserStatement.loadId(connection, player.name, player.uuid);
            }
        }
    }

    private static List<PlayerSnapshot> captureOnlinePlayers() {
        List<PlayerSnapshot> players = new ArrayList<>();
        for (Player player : Bukkit.getServer().getOnlinePlayers()) {
            players.add(new PlayerSnapshot(player.getName(), player.getUniqueId().toString()));
        }
        return players;
    }

    private static List<String> captureWorldNames() {
        List<String> worldNames = new ArrayList<>();
        for (World world : Bukkit.getServer().getWorlds()) {
            worldNames.add(world.getName());
        }
        return worldNames;
    }

    private static ServerStateSnapshot captureServerStateSnapshot() {
        return new ServerStateSnapshot(captureOnlinePlayers(), captureWorldNames());
    }

    private static <T> T supplyOnPrimaryThread(Supplier<T> supplier) {
        if (Bukkit.isPrimaryThread()) {
            return supplier.get();
        }
        final CompletableFuture<T> complete = new CompletableFuture<>();
        final CompletableFuture<Void> shutdown = Consumer.databaseReloadShutdownSignal();
        Scheduler.runTask(CoreProtect.getInstance(), () -> {
            if (shutdown.isDone()) {
                return;
            }
            try {
                complete.complete(supplier.get());
            }
            catch (Throwable throwable) {
                if (throwable instanceof ThreadDeath) {
                    throw (ThreadDeath) throwable;
                }
                complete.completeExceptionally(throwable);
            }
        });
        CompletableFuture.anyOf(complete, shutdown).join();
        if (!complete.isDone()) {
            complete.cancel(false);
            throw new CancellationException("Configuration reload cancelled for shutdown");
        }
        return complete.join();
    }

    private static void runOnPrimaryThread(Runnable task) {
        supplyOnPrimaryThread(() -> {
            task.run();
            return null;
        });
    }

    public static void addOldContainerViewer(String locationSuffix, String loggingId) {
        ConfigHandler.oldContainerViewers.compute(locationSuffix, (key, viewers) -> {
            if (viewers == null) {
                viewers = ConcurrentHashMap.newKeySet();
            }
            viewers.add(loggingId);
            return viewers;
        });
    }

    public static void removeOldContainerViewer(String locationSuffix, String loggingId) {
        ConfigHandler.oldContainerViewers.computeIfPresent(locationSuffix, (key, viewers) -> {
            viewers.remove(loggingId);
            return viewers.isEmpty() ? null : viewers;
        });
    }

    private static String stripWhitespaceAndBom(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\uFEFF' && !Character.isWhitespace(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String normalizeBlacklistKey(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return stripWhitespaceAndBom(value).toLowerCase(Locale.ROOT);
    }

    private static String extractCommandToken(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        int length = message.length();
        int start = 0;
        while (start < length && (message.charAt(start) == '\uFEFF' || Character.isWhitespace(message.charAt(start)))) {
            start++;
        }
        if (start == length) {
            return "";
        }
        StringBuilder sb = new StringBuilder(length - start);
        for (int i = start; i < length; i++) {
            char c = message.charAt(i);
            if (Character.isWhitespace(c)) {
                break;
            }
            if (c != '\uFEFF') {
                sb.append(c);
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    public static boolean isBlacklisted(String user) {
        return isBlacklisted(blacklist, user);
    }

    private static boolean isBlacklisted(Map<String, Boolean> entries, String user) {
        String normalizedUser = normalizeBlacklistKey(user);
        return !normalizedUser.isEmpty() && entries.containsKey(normalizedUser);
    }

    public static boolean isBlacklisted(String user, String object) {
        Map<String, Boolean> direct;
        Map<String, HashSet<String>> filtered;
        synchronized (BLACKLIST_LOCK) {
            direct = blacklist;
            filtered = FilteredBlacklist;
        }
        String normalizedUser = normalizeBlacklistKey(user);
        if (!normalizedUser.isEmpty() && direct.containsKey(normalizedUser)) {
            return true;
        }
        String normalizedObject = normalizeBlacklistKey(object);
        if (normalizedObject.isEmpty()) {
            return false;
        }
        return isObjectBlacklisted(direct, normalizedObject) || isNormalizedFilterBlacklisted(filtered, normalizedUser, normalizedObject);
    }

    private static boolean isObjectBlacklisted(Map<String, Boolean> entries, String normalizedObject) {
        if (normalizedObject == null || normalizedObject.isEmpty()) {
            return false;
        }
        if (entries.containsKey(normalizedObject)) {
            return true;
        }
        String alias = objectAlias(normalizedObject);
        return alias != null && entries.containsKey(alias);
    }

    public static boolean isFilterBlacklisted(String user, String object) {
        return isFilterBlacklisted(FilteredBlacklist, user, object);
    }

    private static boolean isFilterBlacklisted(Map<String, HashSet<String>> entries, String user, String object) {
        String normalizedUser = normalizeBlacklistKey(user);
        String normalizedObject = normalizeBlacklistKey(object);
        return isNormalizedFilterBlacklisted(entries, normalizedUser, normalizedObject);
    }

    private static boolean isNormalizedFilterBlacklisted(Map<String, HashSet<String>> entries, String normalizedUser, String normalizedObject) {
        if (normalizedUser.isEmpty() || normalizedObject.isEmpty()) {
            return false;
        }
        if (containsFilteredUser(entries, normalizedObject, normalizedUser)) {
            return true;
        }
        String alias = objectAlias(normalizedObject);
        return alias != null && containsFilteredUser(entries, alias, normalizedUser);
    }

    private static boolean containsFilteredUser(Map<String, HashSet<String>> entries, String objectKey, String normalizedUser) {
        HashSet<String> blUserSet = entries.get(objectKey);
        return blUserSet != null && blUserSet.contains(normalizedUser);
    }

    private static String objectAlias(String normalizedObject) {
        if (normalizedObject.startsWith("/")) {
            return null;
        }
        if (normalizedObject.startsWith("minecraft:")) {
            String stripped = normalizedObject.substring("minecraft:".length());
            return stripped.isEmpty() ? null : stripped;
        }
        if (!normalizedObject.contains(":")) {
            return "minecraft:" + normalizedObject;
        }
        return null;
    }

    public static boolean isCommandBlacklisted(String message) {
        return isCommandBlacklisted(null, message);
    }

    public static boolean isCommandBlacklisted(String user, String message) {
        Map<String, Boolean> direct;
        Map<String, HashSet<String>> filtered;
        synchronized (BLACKLIST_LOCK) {
            direct = blacklist;
            filtered = FilteredBlacklist;
        }
        String normalizedUser = normalizeBlacklistKey(user);
        if (!normalizedUser.isEmpty() && direct.containsKey(normalizedUser)) {
            return true;
        }
        String token = extractCommandToken(message);
        if (token.isEmpty()) {
            return false;
        }
        if (isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, token)) {
            return true;
        }
        int slashEnd = 0;
        while (slashEnd < token.length() && token.charAt(slashEnd) == '/') {
            slashEnd++;
        }
        if (slashEnd == token.length()) {
            return false;
        }
        String bareWithNamespace = token.substring(slashEnd);
        if (slashEnd != 1 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "/" + bareWithNamespace)) {
            return true;
        }
        if (slashEnd > 0 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, bareWithNamespace)) {
            return true;
        }
        if (slashEnd == 0 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "/" + bareWithNamespace)) {
            return true;
        }
        int colon = bareWithNamespace.indexOf(':');
        if (colon >= 0 && colon + 1 < bareWithNamespace.length()) {
            String bareCommand = bareWithNamespace.substring(colon + 1);
            if (isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "/" + bareCommand)
                    || isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, bareCommand)
                    || (slashEnd >= 2 && (isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, "//" + bareCommand)
                            || (slashEnd > 2 && isExactOrFilteredBlacklisted(direct, filtered, normalizedUser, token.substring(0, slashEnd) + bareCommand))))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExactOrFilteredBlacklisted(Map<String, Boolean> direct, Map<String, HashSet<String>> filtered, String normalizedUser, String key) {
        if (direct.containsKey(key)) {
            return true;
        }
        if (normalizedUser.isEmpty()) {
            return false;
        }
        return containsFilteredUser(filtered, key, normalizedUser);
    }

    private static void loadBlacklist() {
        Map<String, Boolean> loadedBlacklist = new ConcurrentHashMap<>();
        Map<String, HashSet<String>> loadedFiltered = new ConcurrentHashMap<>();
        try {
            File file = new File(ConfigHandler.path, BLACKLIST_FILENAME);
            if (file.exists() && file.length() > 0) {
                try (BufferedReader blfile = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                    String blLine;
                    while ((blLine = blfile.readLine()) != null) {
                        int commentIndex = blLine.indexOf(BLACKLIST_COMMENT_SEPARATOR);
                        if (commentIndex >= 0) {
                            blLine = blLine.substring(0, commentIndex);
                        }
                        blLine = normalizeBlacklistKey(blLine);
                        if (blLine.isEmpty()) {
                            continue;
                        }
                        String[] blSplit = blLine.split(BLACKLIST_FILTER_SEPARATOR, 2);
                        if (blSplit.length == 1) {
                            loadedBlacklist.put(blLine, true);
                        }
                        else if (blSplit.length == 2 && !blSplit[0].isEmpty() && !blSplit[1].isEmpty()) {
                            loadedFiltered.computeIfAbsent(blSplit[0], k -> new HashSet<>()).add(blSplit[1]);
                        }
                    }
                }
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return;
        }
        synchronized (BLACKLIST_LOCK) {
            blacklist = loadedBlacklist;
            FilteredBlacklist = loadedFiltered;
        }
    }

    private static void loadConfig() throws Exception {
        File configFolder = new File(ConfigHandler.path);
        File configFile = new File(configFolder, ConfigFile.CONFIG);
        File[] existingFiles = configFolder.listFiles();
        duckDBFallbackAllowed = !configFile.exists() && (!configFolder.exists() || (existingFiles != null && existingFiles.length == 0));

        Config.init();
        Path languageDataDir = (ConfigHandler.path != null && !ConfigHandler.path.isBlank())
                ? Paths.get(ConfigHandler.path)
                : (CoreProtect.getInstance() != null && CoreProtect.getInstance().getDataFolder() != null
                        ? CoreProtect.getInstance().getDataFolder().toPath()
                        : Paths.get("."));
        LanguageService.loadLocal(languageDataDir, Config.getGlobal().LANGUAGE, null);

        Config global = Config.getGlobal();
        if (global.hasOption("database-type")) {
            String rawDatabaseType = global.getRawOption("database-type");
            String databaseTypeValue = (rawDatabaseType != null && rawDatabaseType.isBlank()) ? rawDatabaseType : global.DATABASE_TYPE;
            ConfigHandler.databaseType = DatabaseType.parse(databaseTypeValue, global.MYSQL);
            if (global.hasOption("use-mysql") && global.MYSQL != ConfigHandler.databaseType.isMySQL()) {
                Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_TYPE_OVERRIDE));
            }
        }
        else {
            ConfigHandler.databaseType = global.MYSQL ? DatabaseType.MYSQL : DatabaseType.SQLITE;
        }
        global.MYSQL = ConfigHandler.databaseType.isMySQL();

        ConfigHandler.prefixConfig = global.PREFIX;
        // Embedded databases use the fixed prefix expected by maintenance operations.
        if (ConfigHandler.databaseType.isEmbedded()) {
            global.PREFIX = "co_";
        }
        else {
            String rawPrefix = global.getRawOption("table-prefix");
            if (rawPrefix != null && rawPrefix.isBlank()) {
                throw new IllegalArgumentException("Invalid table-prefix \"" + rawPrefix + "\"; must match [A-Za-z_][A-Za-z0-9_]*");
            }
            if (global.PREFIX == null || !TABLE_PREFIX_PATTERN.matcher(global.PREFIX).matches()) {
                throw new IllegalArgumentException("Invalid table-prefix \"" + global.PREFIX + "\"; must match [A-Za-z_][A-Za-z0-9_]*");
            }
        }

        ConfigHandler.host = global.MYSQL_HOST;
        ConfigHandler.port = global.MYSQL_PORT;
        ConfigHandler.database = global.MYSQL_DATABASE;
        ConfigHandler.username = global.MYSQL_USERNAME;
        ConfigHandler.password = global.MYSQL_PASSWORD;
        ConfigHandler.maximumPoolSize = global.MAXIMUM_POOL_SIZE;
        ConfigHandler.duckdbMemoryLimit = global.DUCKDB_MEMORY_LIMIT;
        ConfigHandler.duckdbThreads = Math.max(1, global.DUCKDB_THREADS);
        ConfigHandler.duckdbMaxTempDirectorySize = global.DUCKDB_MAX_TEMP_DIRECTORY_SIZE;
        ConfigHandler.prefix = global.PREFIX;

        // Optional custom SQLite database filename (hidden option) inside the CoreProtect data folder.
        String rawSqliteFile = global.getRawOption("sqlite-file");
        if (rawSqliteFile != null && rawSqliteFile.indexOf('\0') >= 0) {
            validateSqliteDatabaseFilename(rawSqliteFile, "sqlite-file");
        }
        boolean hasSqliteFile = rawSqliteFile != null && !rawSqliteFile.isBlank();
        if (!hasSqliteFile) {
            String rawSqliteDatabase = global.getRawOption("sqlite-database");
            if (rawSqliteDatabase != null && rawSqliteDatabase.indexOf('\0') >= 0) {
                validateSqliteDatabaseFilename(rawSqliteDatabase, "sqlite-database");
            }
        }
        String sqliteKey = hasSqliteFile ? "sqlite-file" : "sqlite-database";
        if (global.SQLITE_FILE != null && global.SQLITE_FILE.indexOf('\0') >= 0) {
            validateSqliteDatabaseFilename(global.SQLITE_FILE, sqliteKey);
        }
        String configuredSqlite = global.SQLITE_FILE;
        if (configuredSqlite == null || configuredSqlite.isBlank()) {
            if (global.SQLITE_DATABASE != null && global.SQLITE_DATABASE.indexOf('\0') >= 0) {
                validateSqliteDatabaseFilename(global.SQLITE_DATABASE, "sqlite-database");
            }
            configuredSqlite = global.SQLITE_DATABASE;
        }
        String sqliteDatabase = configuredSqlite == null ? "" : configuredSqlite.strip();
        ConfigHandler.sqlite = sqliteDatabase.isEmpty()
                ? DEFAULT_SQLITE_DATABASE
                : validateSqliteDatabaseFilename(sqliteDatabase, sqliteKey);

        // Optional custom DuckDB database path (hidden option), relative to the CoreProtect data folder or absolute.
        String rawDuckdbFile = global.getRawOption("duckdb-file");
        if (rawDuckdbFile != null && rawDuckdbFile.indexOf('\0') >= 0) {
            validateDuckDbPath(rawDuckdbFile);
        }
        if (global.DUCKDB_FILE != null && global.DUCKDB_FILE.indexOf('\0') >= 0) {
            validateDuckDbPath(global.DUCKDB_FILE);
        }
        String duckdbFile = global.DUCKDB_FILE == null ? "" : global.DUCKDB_FILE.strip();
        ConfigHandler.duckdb = duckdbFile.isEmpty() ? DEFAULT_DUCKDB_DATABASE : validateDuckDbPath(duckdbFile);
        ConfigHandler.sqliteCheckpointIntervalSeconds = effectiveSqliteCheckpointIntervalSeconds(global);

        ConfigHandler.loadBlacklist(); // Load the blacklist file if it exists.
    }

    public static int effectiveSqliteCheckpointIntervalSeconds(Config global) {
        if (global == null || ConfigHandler.databaseType == null || !ConfigHandler.databaseType.isSQLite() || global.DISABLE_WAL) {
            return 0;
        }
        return Math.max(0, global.SQLITE_CHECKPOINT_INTERVAL_SECONDS);
    }

    private static String validateSqliteDatabaseFilename(String sqliteDatabase) {
        return validateSqliteDatabaseFilename(sqliteDatabase, "sqlite-database");
    }

    private static String validateSqliteDatabaseFilename(String sqliteDatabase, String optionKey) {
        if (sqliteDatabase.indexOf('/') >= 0 || sqliteDatabase.indexOf('\\') >= 0 || sqliteDatabase.indexOf('\0') >= 0
                || sqliteDatabase.chars().anyMatch(Character::isISOControl)
                || ".".equals(sqliteDatabase) || "..".equals(sqliteDatabase)) {
            throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"");
        }
        try {
            Path baseDir = Paths.get(ConfigHandler.path).toAbsolutePath().normalize();
            Path candidate = Paths.get(sqliteDatabase);
            if (candidate.isAbsolute() || candidate.getRoot() != null || candidate.getNameCount() != 1) {
                throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"");
            }
            Path resolved = baseDir.resolve(candidate).normalize();
            if (!baseDir.equals(resolved.getParent())) {
                throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"");
            }
            return sqliteDatabase;
        }
        catch (InvalidPathException exception) {
            throw new IllegalArgumentException("Invalid " + optionKey + " filename \"" + sqliteDatabase + "\"", exception);
        }
    }

    private static String validateDuckDbPath(String duckdbFile) {
        if (duckdbFile.indexOf('\0') >= 0 || duckdbFile.chars().anyMatch(Character::isISOControl)
                || duckdbFile.endsWith("/") || duckdbFile.endsWith("\\")) {
            throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
        }
        try {
            Path candidate = Paths.get(duckdbFile);
            Path candidateFileName = candidate.getFileName();
            if (candidateFileName == null) {
                throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
            }
            String candidateName = candidateFileName.toString();
            if (candidateName.isEmpty() || ".".equals(candidateName) || "..".equals(candidateName)) {
                throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
            }
            Path normalized = candidate.normalize();
            Path fileName = normalized.getFileName();
            if (fileName == null) {
                throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
            }
            String name = fileName.toString();
            if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
            }
            if (resolveDatabasePath(duckdbFile).getFileName() == null) {
                throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"");
            }
            return duckdbFile;
        }
        catch (InvalidPathException exception) {
            throw new IllegalArgumentException("Invalid duckdb-file path \"" + duckdbFile + "\"", exception);
        }
    }

    public static Path resolveDatabasePath(String file) {
        if (file == null || file.isBlank()) {
            throw new IllegalArgumentException("Database path cannot be null or empty");
        }
        Path candidate = Paths.get(file);
        if (candidate.isAbsolute()) {
            return candidate.toAbsolutePath().normalize();
        }
        if (ConfigHandler.path == null || ConfigHandler.path.isBlank()) {
            return candidate.toAbsolutePath().normalize();
        }
        return Paths.get(ConfigHandler.path).resolve(candidate).toAbsolutePath().normalize();
    }

    public static void loadDatabase() {
        loadDatabase(null, false);
    }

    public static void loadMigrationDatabase(ClickHouseDatabase preparedClickHouse) {
        if (preparedClickHouse == null) {
            throw new IllegalArgumentException("Prepared ClickHouse database cannot be null");
        }
        loadDatabase(preparedClickHouse, false);
    }

    private static boolean loadDatabase(ClickHouseDatabase preparedClickHouse, boolean startup) {
        if (preparedClickHouse != null && !ConfigHandler.databaseType.isClickHouse()) {
            throw new IllegalArgumentException("A prepared ClickHouse database can only activate a ClickHouse target");
        }
        ConfigHandler.databaseReachable = false;
        Database.closeConnection();
        try {
            if (preparedClickHouse != null) {
                Database.installClickHouseDatabase(preparedClickHouse);
            }
            else if (!initializeDatabase(startup)) {
                ConfigHandler.databaseReachable = false;
                return false;
            }
            if (preparedClickHouse == null && Database.hasIncompleteMigrationMarker()) {
                throw new IllegalStateException("Database contains an incomplete CoreProtect migration and cannot be activated");
            }
            ConfigHandler.databaseReachable = true;
            return true;
        }
        catch (Exception exception) {
            Database.closeConnection();
            ConfigHandler.databaseReachable = false;
            if (isIncompleteMigrationException(exception)) {
                throw new IllegalStateException("Database contains an incomplete CoreProtect migration and cannot be activated", exception);
            }
            if (exception instanceof RuntimeException) {
                throw (RuntimeException) exception;
            }
            throw new IllegalStateException("Failed to initialize database", exception);
        }
    }

    public static String mysqlJdbcUrl() {
        return mysqlJdbcUrl(host, port, database);
    }

    public static String mysqlJdbcUrl(String host, int port, String database) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("MySQL port must be between 1 and 65535");
        }
        if (database == null || database.isBlank() || database.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("MySQL database must be nonempty and cannot contain NUL characters");
        }
        try {
            URI endpoint = new URI("mysql", null, host, port, null, null, null);
            if (endpoint.getPort() != port || !(host.equals(endpoint.getHost()) || ("[" + host + "]").equals(endpoint.getHost()))) {
                throw new IllegalArgumentException("MySQL host must be a hostname or IP address");
            }
            String encodedDatabase = URLEncoder.encode(database, StandardCharsets.UTF_8).replace("+", "%20");
            return "jdbc:" + endpoint.toASCIIString() + "/" + encodedDatabase;
        }
        catch (URISyntaxException exception) {
            throw new IllegalArgumentException("MySQL host must be a hostname or IP address", exception);
        }
    }

    public static Properties mysqlConnectionProperties() {
        Config global = Config.getGlobal();
        Properties properties = new Properties();
        properties.setProperty("characterEncoding", "UTF-8");
        properties.setProperty("connectionCollation", "utf8mb4_unicode_ci");
        properties.setProperty("connectTimeout", "10000");
        properties.setProperty("allowPublicKeyRetrieval",
                Boolean.toString(global != null && global.MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL));
        properties.setProperty("useSSL", Boolean.toString(global != null && global.ENABLE_SSL));
        return properties;
    }

    public static HikariConfig createMysqlHikariConfig() {
        HikariConfig config = new HikariConfig();
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            config.setDriverClassName("com.mysql.cj.jdbc.Driver");
        }
        catch (Exception e) {
            config.setDriverClassName("com.mysql.jdbc.Driver");
        }

        config.setPoolName("CoreProtect-MySQL");
        config.setJdbcUrl(mysqlJdbcUrl());
        config.setUsername(ConfigHandler.username);
        config.setPassword(ConfigHandler.password);
        config.setMaximumPoolSize(ConfigHandler.maximumPoolSize);
        config.setConnectionTimeout(10000);
        // Keep connection age below short limits used by some managed MySQL hosts.
        config.setMaxLifetime(60000);
        config.setKeepaliveTime(0);
        config.setConnectionTestQuery("SELECT 1");
        config.setDataSourceProperties(mysqlConnectionProperties());
        /* https://github.com/brettwooldridge/HikariCP/wiki/MySQL-Configuration */
        /*
         * https://cdn.oreillystatic.com/en/assets/1/event/21/Connector_J%20Performance%
         * 20Gems%20Presentation.pdf
         */
        config.addDataSourceProperty("cachePrepStmts", "true");
        config.addDataSourceProperty("prepStmtCacheSize", "250");
        config.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
        config.addDataSourceProperty("useServerPrepStmts", "true");
        config.addDataSourceProperty("useLocalSessionState", "true");
        config.addDataSourceProperty("rewriteBatchedStatements", "true");
        config.addDataSourceProperty("cacheServerConfiguration", "true");
        config.addDataSourceProperty("maintainTimeStats", "false");
        return config;
    }

    private static boolean initializeDatabase(boolean startup) throws SQLException {
        if (ConfigHandler.databaseType.isClickHouse()) {
            try {
                Config global = Config.getGlobal();
                ClickHouseJdbcConfig config = new ClickHouseJdbcConfig(global.CLICKHOUSE_HOST, global.CLICKHOUSE_PORT, global.CLICKHOUSE_DATABASE, global.CLICKHOUSE_USERNAME, global.CLICKHOUSE_PASSWORD, global.CLICKHOUSE_TLS);
                Database.initializeClickHouse(config, ConfigHandler.prefix);
            }
            catch (Exception exception) {
                throw new IllegalStateException("Failed to initialize ClickHouse", exception);
            }
            return true;
        }

        if (ConfigHandler.databaseType.isEmbedded()) {
            try {
                if (ConfigHandler.databaseType.isDuckDB() && duckDBFallbackAllowed) {
                    try {
                        DuckDBNativeSupport.verifyAvailable();
                    }
                    catch (Throwable failure) {
                        if (!DuckDBNativeSupport.isNativeUnavailable(failure)) {
                            throw new IllegalStateException("Unable to verify DuckDB on this system. For native-library extraction or loading errors, check free space and permissions in the JVM temporary directory. " + "To select another directory, add -Djava.io.tmpdir=/absolute/path/to/cache before -jar and fully restart the server. " + "The directory must already exist, have sufficient space, and permit writing and native-library loading.", failure);
                        }
                        DatabaseConfigWriter.persistDatabaseType(DatabaseType.SQLITE);
                        ConfigHandler.databaseType = DatabaseType.SQLITE;
                        Config global = Config.getGlobal();
                        global.DATABASE_TYPE = DatabaseType.SQLITE.name().toLowerCase(Locale.ROOT);
                        global.MYSQL = false;
                        Chat.sendConsoleMessage(Color.YELLOW + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_FALLBACK, DatabaseType.DUCKDB.getDisplayName(), DatabaseType.SQLITE.getDisplayName()));
                    }
                    finally {
                        duckDBFallbackAllowed = false;
                    }
                }

                Class.forName(ConfigHandler.databaseType.isDuckDB() ? "org.duckdb.DuckDBDriver" : "org.sqlite.JDBC");
            }
            catch (Exception e) {
                throw new IllegalStateException("Failed to initialize " + ConfigHandler.databaseType.getDisplayName(), e);
            }
        }
        else {
            ConfigHandler.hikariDataSource = new HikariDataSource(createMysqlHikariConfig());
        }

        return initializeSchema(startup);
    }

    private static boolean initializeSchema(boolean startup) throws SQLException {
        boolean lockManagedByRelationalLease = !ConfigHandler.databaseType.isClickHouse() && !Database.isMigrationLeaseActive();
        Long retainedTime = lockManagedByRelationalLease ? resolveRetainedLockTime() : null;
        boolean needsPostSchemaClaim = false;
        boolean lockEnabled = Config.getGlobal().DATABASE_LOCK;
        boolean fallbackToLegacyCheck = false;

        if (lockManagedByRelationalLease) {
            try {
                Database.LockClaimOutcome outcome = Database.claimRelationalDatabaseLock(lockEnabled, retainedTime, startup);
                if (outcome == null) {
                    fallbackToLegacyCheck = true;
                }
            }
            catch (RelationalDatabaseLock.DatabaseMigrationIncompleteException incompleteException) {
                throw incompleteException;
            }
            catch (RelationalDatabaseLock.DatabaseLockClaimException claimException) {
                if (startup) {
                    return false;
                }
                throw claimException;
            }
            catch (RelationalDatabaseLock.DatabaseLockMissingRowException missingRowException) {
                needsPostSchemaClaim = lockEnabled;
            }
            catch (SQLException exception) {
                if (isMissingDatabaseLockTable(exception)) {
                    needsPostSchemaClaim = lockEnabled;
                }
                else if (startup && ConfigHandler.databaseType.isMySQL()) {
                    ErrorReporter.report(exception);
                    return false;
                }
                else {
                    throw exception;
                }
            }
        }

        if (fallbackToLegacyCheck && startup && ConfigHandler.databaseType.isMySQL() && lockEnabled) {
            try (Connection connection = Database.getConnection(true, 0)) {
                if (connection == null) {
                    return false;
                }
                try (Statement statement = connection.createStatement()) {
                    if (!checkDatabaseLock(statement, true)) {
                        return false;
                    }
                }
            }
        }

        Database.createDatabaseTables(ConfigHandler.prefix, false, null, ConfigHandler.databaseType, false);

        if (needsPostSchemaClaim && !Database.isMigrationLeaseActive()) {
            try {
                Database.claimRelationalDatabaseLock(true, retainedTime, startup);
            }
            catch (RelationalDatabaseLock.DatabaseLockClaimException claimException) {
                if (startup) {
                    return false;
                }
                throw claimException;
            }
        }
        return true;
    }

    public static void acquireRelationalLockAfterMigration(Long retainedTime) throws SQLException {
        if (ConfigHandler.databaseType == null || ConfigHandler.databaseType.isClickHouse() || !Config.getGlobal().DATABASE_LOCK) {
            return;
        }
        Database.claimRelationalDatabaseLock(true, retainedTime, false);
    }

    private static Long resolveRetainedLockTime() {
        CoreProtectRuntime.RetainedDatabaseLockTarget retainedTarget = CoreProtectRuntime.active().retainedDatabaseLockTarget();
        if (retainedTarget == null || retainedTarget.lockTime() == null
                || !ConfigHandler.databaseType.isDuckDB()
                || ConfigHandler.duckdb == null || ConfigHandler.duckdb.isBlank()) {
            return null;
        }
        if (!retainedTarget.matches(ConfigHandler.databaseType, resolveDatabasePath(ConfigHandler.duckdb), ConfigHandler.prefix)) {
            return null;
        }
        return retainedTarget.lockTime();
    }

    private static boolean isIncompleteMigrationException(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        if (failure != null) {
            pending.add(failure);
        }
        while (!pending.isEmpty()) {
            Throwable current = pending.removeLast();
            if (!visited.add(current)) {
                continue;
            }
            if (current instanceof RelationalDatabaseLock.DatabaseMigrationIncompleteException) {
                return true;
            }
            if (current instanceof SQLException) {
                SQLException next = ((SQLException) current).getNextException();
                if (next != null) {
                    pending.add(next);
                }
            }
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
            for (Throwable suppressed : current.getSuppressed()) {
                if (suppressed != null) {
                    pending.add(suppressed);
                }
            }
        }
        return false;
    }

    private static boolean isMissingDatabaseLockTable(SQLException exception) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        if (exception != null) {
            pending.add(exception);
        }
        while (!pending.isEmpty()) {
            Throwable current = pending.removeLast();
            if (!visited.add(current)) {
                continue;
            }
            if (current instanceof SQLException) {
                SQLException sqlException = (SQLException) current;
                if (sqlException.getErrorCode() == 1146 && "42S02".equals(sqlException.getSQLState())) {
                    return true;
                }
                String message = sqlException.getMessage();
                if (message != null) {
                    String lower = message.toLowerCase(Locale.ROOT);
                    if (lower.contains("no such table") || lower.contains("does not exist") || lower.contains("catalog error")) {
                        return true;
                    }
                }
                if (sqlException.getNextException() != null) {
                    pending.add(sqlException.getNextException());
                }
            }
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
            for (Throwable suppressed : current.getSuppressed()) {
                if (suppressed != null) {
                    pending.add(suppressed);
                }
            }
        }
        return false;
    }

    public static boolean loadMaterials(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.MATERIAL);
    }

    public static boolean loadBlockdata(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.BLOCK_DATA);
    }

    public static boolean loadArt(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.ART);
    }

    public static boolean loadEntities(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.ENTITY);
    }

    public static boolean loadTypes(Statement statement) {
        boolean loaded = loadMaterials(statement);
        loaded &= loadBlockdata(statement);
        loaded &= loadArt(statement);
        loaded &= loadEntities(statement);
        if (loaded && databaseType.isClickHouse() && !Config.getGlobal().DATABASE_LOCK) {
            for (EntityType type : EntityType.values()) {
                if (EntitySpawnTracking.isPlacedEntityType(type)) {
                    resolveIdentifierId(CacheType.ENTITIES, type.name().toLowerCase(Locale.ROOT), true);
                }
            }
        }
        return loaded;
    }

    /**
     * Reloads an identifier cache when multi-server cache refresh is permitted.
     *
     * @param type
     *            The type of cache to reload
     * @param name
     *            The name to look up after reload
     * @return The ID if found after reload, or -1 if not found
     */
    public static synchronized int reloadAndGetId(CacheType type, String name) {
        if (Config.getGlobal().DATABASE_LOCK || !reloadIdentifierCache(type.kind)) {
            return -1;
        }
        return identifierStore(type.kind).values.get().getOrDefault(name, -1);
    }

    public static int resolveIdentifierId(CacheType type, String value, boolean create) {
        IdentifierStore store = identifierStore(type.kind);
        Integer cached = store.values.get().get(value);
        if (cached != null) {
            return cached;
        }
        if (create && CoreProtectRuntime.hasBoundActiveRuntime() && !CoreProtectRuntime.active().canAcquireUnscopedRead()
                && !Consumer.isWriteLockedByCurrentThread()) {
            return -1;
        }
        if (!Consumer.tryLockDatabaseAccess()) {
            return -1;
        }
        try {
            return resolveMissingIdentifierId(store, value, create);
        }
        finally {
            Consumer.unlockDatabaseAccess();
        }
    }

    private static int resolveMissingIdentifierId(IdentifierStore store, String value, boolean create) {
        final int id;
        final boolean clickHouse;
        synchronized (ConfigHandler.class) {
            Integer cached = store.values.get().get(value);
            if (cached != null) {
                return cached;
            }

            if (databaseType == null) {
                return -1;
            }
            clickHouse = databaseType.isClickHouse();
            if (clickHouse) {
                int foundId;
                try {
                    foundId = Database.findClickHouseIdentifierId(store.kind, value);
                }
                catch (Exception exception) {
                    throw new IllegalStateException("Unable to resolve ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value, exception);
                }
                if (foundId > 0) {
                    store.store(foundId, value);
                    return foundId;
                }
            }
            else if (create && !Config.getGlobal().DATABASE_LOCK && reloadIdentifierCache(store.kind)) {
                cached = store.values.get().get(value);
                if (cached != null) {
                    return cached;
                }
            }
            if (!create) {
                return -1;
            }

            id = allocateIdentifierId(store, value, store.maximum.getAsInt());
            if (id == -1 || !store.canStore(id, value)) {
                if (clickHouse) {
                    throw new IllegalStateException("Unable to resolve ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value);
                }
                return -1;
            }
            if (clickHouse) {
                publishClickHouseIdentifiers(store.kind, Map.of(id, value));
            }
            store.store(id, value);
        }
        if (!clickHouse) {
            queueIdentifier(store.kind, id, value);
        }
        return id;
    }

    private static void publishClickHouseIdentifiers(ReferenceKind kind, Map<Integer, String> identifiers) {
        if (identifiers.isEmpty()) {
            return;
        }
        if (Consumer.isPersistenceHalted()) {
            throw new IllegalStateException("Database persistence halted before the ClickHouse identifiers could be published");
        }
        try {
            Database.publishClickHouseIdentifiers(kind, identifiers);
        }
        catch (SQLException exception) {
            throw new IllegalStateException("Unable to publish ClickHouse " + kind.name().toLowerCase(Locale.ROOT) + " identifiers", exception);
        }
    }

    private static boolean queueIdentifier(ReferenceKind kind, int id, String value) {
        switch (kind) {
            case ART:
                return Queue.tryQueueIdentifierInsert(Process.ART_INSERT, id, value);
            case BLOCK_DATA:
                return Queue.tryQueueIdentifierInsert(Process.BLOCKDATA_INSERT, id, value);
            case ENTITY:
                return Queue.tryQueueIdentifierInsert(Process.ENTITY_INSERT, id, value);
            case MATERIAL:
                return Queue.tryQueueIdentifierInsert(Process.MATERIAL_INSERT, id, value);
            case WORLD:
                return Queue.tryQueueIdentifierInsert(Process.WORLD_INSERT, id, value);
            default:
                throw new IllegalArgumentException("Unsupported identifier cache: " + kind);
        }
    }

    public static synchronized void cachePublishedIdentifier(ReferenceKind kind, int id, String value) {
        IdentifierStore store = identifierStore(kind);
        if (store.canStore(id, value)) {
            store.store(id, value);
        }
    }

    public static void insertQueuedIdentifier(ConsumerWriteBatch batch, Statement statement, ReferenceKind kind, int index, Object candidate, int id) throws Exception {
        if (!(candidate instanceof String)) {
            return;
        }
        String value = (String) candidate;
        IdentifierStore store = identifierStore(kind);
        boolean clickHouse = databaseType != null && databaseType.isClickHouse();
        if (!clickHouse) {
            boolean exists;
            try (ResultSet rows = statement.executeQuery("SELECT id FROM " + prefix + store.table + " WHERE id=" + id + " LIMIT 1")) {
                exists = rows.next();
            }
            if (exists) {
                Chat.console(Phrase.build(Phrase.CACHE_ERROR, kind == ReferenceKind.BLOCK_DATA ? "blockdata" : store.valueColumn));
                Chat.console(Phrase.build(Phrase.CACHE_RELOAD, kind == ReferenceKind.WORLD ? Selector.SECOND : Selector.FIRST));
                loadIdentifierCache(statement, kind, true);
                return;
            }
        }
        synchronized (ConfigHandler.class) {
            if (!store.canStore(id, value)) {
                throw new SQLException("Identifier mapping changed for " + store.table + " row " + id);
            }
            batch.addReference(kind, index, id, value);
            if (!(databaseType != null && databaseType.isClickHouse())) {
                store.store(id, value);
            }
        }
    }

    public static String getIdentifierValue(CacheType type, int id) {
        IdentifierStore store = identifierStore(type.kind);
        String value = store.reversed.get().get(id);
        if (value != null || id < 1 || databaseType == null || !databaseType.isClickHouse()) {
            return value;
        }
        if (!Consumer.tryLockDatabaseAccess()) {
            return null;
        }
        try {
            return databaseType != null && databaseType.isClickHouse() ? loadMissingIdentifierValue(store, id) : store.reversed.get().get(id);
        }
        finally {
            Consumer.unlockDatabaseAccess();
        }
    }

    private static synchronized String loadMissingIdentifierValue(IdentifierStore store, int id) {
        String value = store.reversed.get().get(id);
        if (value != null) {
            return value;
        }

        try {
            value = Database.findClickHouseIdentifierValue(store.kind, id);
        }
        catch (Exception exception) {
            throw new IllegalStateException("Unable to resolve ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier " + id, exception);
        }
        if (value != null) {
            store.store(id, value);
        }
        return value;
    }

    private static int allocateIdentifierId(IdentifierStore store, String value, int currentMaximum) {
        if (ConfigHandler.databaseType == null || !ConfigHandler.databaseType.isClickHouse()) {
            return currentMaximum + 1;
        }

        try {
            return Database.nextClickHouseIdentifierId(store.kind, value, currentMaximum);
        }
        catch (Exception exception) {
            throw new IllegalStateException("Unable to allocate ClickHouse " + store.kind.name().toLowerCase(Locale.ROOT) + " identifier for " + value, exception);
        }
    }

    private static IdentifierStore identifierStore(ReferenceKind kind) {
        IdentifierStore store = IDENTIFIER_STORES.get(kind);
        if (store == null) {
            throw new IllegalArgumentException("Unsupported identifier cache: " + kind);
        }
        return store;
    }

    private static Map<ReferenceKind, IdentifierStore> identifierStores() {
        Map<ReferenceKind, IdentifierStore> stores = new EnumMap<>(ReferenceKind.class);
        stores.put(ReferenceKind.MATERIAL, new IdentifierStore(ReferenceKind.MATERIAL, "material_map", "material", () -> materials, map -> materials = map, () -> materialsReversed, map -> materialsReversed = map, () -> materialId, id -> materialId = id));
        stores.put(ReferenceKind.BLOCK_DATA, new IdentifierStore(ReferenceKind.BLOCK_DATA, "blockdata_map", "data", () -> blockdata, map -> blockdata = map, () -> blockdataReversed, map -> blockdataReversed = map, () -> blockdataId, id -> blockdataId = id));
        stores.put(ReferenceKind.ART, new IdentifierStore(ReferenceKind.ART, "art_map", "art", () -> art, map -> art = map, () -> artReversed, map -> artReversed = map, () -> artId, id -> artId = id));
        stores.put(ReferenceKind.ENTITY, new IdentifierStore(ReferenceKind.ENTITY, "entity_map", "entity", () -> entities, map -> entities = map, () -> entitiesReversed, map -> entitiesReversed = map, () -> entityId, id -> entityId = id));
        stores.put(ReferenceKind.WORLD, new IdentifierStore(ReferenceKind.WORLD, "world", "world", () -> worlds, map -> worlds = map, () -> worldsReversed, map -> worldsReversed = map, () -> worldId, id -> worldId = id));
        return stores;
    }

    private static boolean loadIdentifierCache(Statement statement, ReferenceKind kind) {
        return loadIdentifierCache(statement, kind, false);
    }

    private static synchronized boolean loadIdentifierCache(Statement statement, ReferenceKind kind, boolean preserveQueued) {
        IdentifierStore store = identifierStore(kind);
        try {
            IdentifierCache cache = loadIdentifierCache(statement, store.table, store.valueColumn);
            if (preserveQueued) {
                Map<Integer, String> existing = store.reversed.get();
                synchronized (existing) {
                    existing.forEach((id, value) -> {
                        if (!cache.reversed.containsKey(id) && !cache.values.containsKey(value)) {
                            cache.reversed.put(id, value);
                            cache.values.put(value, id);
                        }
                    });
                }
                cache.maximumId = Math.max(cache.maximumId, store.maximum.getAsInt());
            }
            store.valuesSetter.accept(syncMap(cache.values));
            store.reversedSetter.accept(syncMap(cache.reversed));
            store.maximumSetter.accept(cache.maximumId);
            return true;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean reloadIdentifierCache(ReferenceKind kind) {
        try (Connection connection = Database.getConnection(true)) {
            if (connection == null) {
                return false;
            }
            try (Statement statement = connection.createStatement()) {
                return loadIdentifierCache(statement, kind, true);
            }
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean loadWorldsFromDatabase(Statement statement) {
        return loadIdentifierCache(statement, ReferenceKind.WORLD);
    }

    public static boolean loadWorlds(Statement statement) {
        if (Bukkit.isPrimaryThread()) {
            return loadWorlds(statement, captureWorldNames());
        }
        return loadWorldsFromDatabase(statement);
    }

    private static synchronized boolean loadWorlds(Statement statement, List<String> worldNames) {
        try {
            IdentifierCache cache = loadIdentifierCache(statement, "world", "world");
            Map<Integer, String> queuedWorlds = new HashMap<>();
            for (String worldname : worldNames) {
                if (!cache.values.containsKey(worldname)) {
                    int id = allocateIdentifierId(identifierStore(ReferenceKind.WORLD), worldname, cache.maximumId);
                    if (id == -1) {
                        return false;
                    }
                    cache.maximumId = Math.max(cache.maximumId, id);
                    cache.values.put(worldname, id);
                    cache.reversed.put(id, worldname);
                    queuedWorlds.put(id, worldname);
                }
            }
            boolean clickHouse = databaseType != null && databaseType.isClickHouse();
            if (clickHouse) {
                publishClickHouseIdentifiers(ReferenceKind.WORLD, queuedWorlds);
            }
            ConfigHandler.worlds = syncMap(cache.values);
            ConfigHandler.worldsReversed = syncMap(cache.reversed);
            worldId = cache.maximumId;
            if (!clickHouse) {
                queueIdentifiers(ReferenceKind.WORLD, queuedWorlds);
            }
            return true;
        }
        catch (Exception e) {
            if (databaseType != null && databaseType.isClickHouse() && e instanceof IllegalStateException) {
                throw (IllegalStateException) e;
            }
            ErrorReporter.report(e);
            return false;
        }
    }

    private static boolean queueIdentifiers(ReferenceKind kind, Map<Integer, String> identifiers) {
        for (Map.Entry<Integer, String> identifier : identifiers.entrySet()) {
            if (!queueIdentifier(kind, identifier.getKey(), identifier.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean checkDatabaseLock(Statement statement) {
        return checkDatabaseLock(statement, false);
    }

    private static boolean checkDatabaseLock(Statement statement, boolean allowMissingMySQLTable) {
        try {
            if (Config.getGlobal().DATABASE_LOCK) {
                boolean locked = true;
                boolean lockMessage = false;
                int unixtimestamp = (int) (System.currentTimeMillis() / 1000L);
                int waitTime = unixtimestamp + 15;
                while (locked) {
                    locked = false;
                    unixtimestamp = (int) (System.currentTimeMillis() / 1000L);
                    int checkTime = unixtimestamp - 15;
                    CoreProtectRuntime.RetainedDatabaseLockTarget retainedTarget = CoreProtectRuntime.active().retainedDatabaseLockTarget();
                    String retainedClause = "";
                    if (retainedTarget != null && retainedTarget.lockTime() != null
                            && ConfigHandler.databaseType.isDuckDB()
                            && ConfigHandler.duckdb != null && !ConfigHandler.duckdb.isBlank()
                            && retainedTarget.matches(ConfigHandler.databaseType, resolveDatabasePath(ConfigHandler.duckdb), ConfigHandler.prefix)) {
                        retainedClause = " AND time != '" + retainedTarget.lockTime() + "'";
                    }
                    String query = "SELECT * FROM " + ConfigHandler.prefix + "database_lock WHERE rowid='1' AND (status='" + Database.DATABASE_LOCK_MIGRATION_INCOMPLETE + "' OR (status='" + Database.DATABASE_LOCK_ACTIVE + "' AND time >= '" + checkTime + "'" + retainedClause + ")) LIMIT 1";
                    try (ResultSet rs = statement.executeQuery(query)) {
                        while (rs.next()) {
                            if (unixtimestamp < waitTime) {
                                if (!lockMessage) {
                                    Chat.sendConsoleMessage("[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_1));
                                    lockMessage = true;
                                }
                                Thread.sleep(1000);
                            }
                            else {
                                Chat.sendConsoleMessage(Color.RED + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_2));
                                Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_3));
                                Chat.sendConsoleMessage(Color.GREY + "[CoreProtect] " + Phrase.build(Phrase.DATABASE_LOCKED_4));
                                return false;
                            }

                            locked = true;
                        }
                    }
                    catch (SQLException e) {
                        if (allowMissingMySQLTable && e.getErrorCode() == 1146 && "42S02".equals(e.getSQLState())) {
                            return true;
                        }
                        throw e;
                    }
                }
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }

        return true;
    }

    private static void cleanupFailedInitialization(boolean startup) {
        if (startup) {
            ConfigHandler.serverRunning = false;
            ListenerHandler.unregisterNetworking();
        }
        Database.closeConnection();
    }

    public static boolean performInitialization(boolean startup) {
        try {
            BukkitAdapter.loadAdapter();
            SpigotAdapter.loadAdapter();
            PaperAdapter.loadAdapter();
            BlockGroup.initialize();

            ConfigHandler.loadConfig(); // Load (or create) the configuration file.
            if (!loadDatabase(null, startup)) {
                cleanupFailedInitialization(startup);
                return false;
            }

            if (startup) {
                ListenerHandler.registerNetworking(); // Register channels for networking API
            }
        }
        catch (CancellationException e) {
            cleanupFailedInitialization(startup);
            throw e;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            cleanupFailedInitialization(startup);
            return false;
        }

        boolean initialized = false;
        try {
            if (!prepareDatabaseInitialization(startup)) {
                return false;
            }
            if (startup) {
                ConfigHandler.serverRunning = true;
            }
            initialized = Patch.versionCheck(startup);
            return initialized;
        }
        catch (CancellationException e) {
            throw e;
        }
        catch (Exception e) {
            ErrorReporter.report(e);
            return false;
        }
        finally {
            if (!initialized) {
                cleanupFailedInitialization(startup);
            }
        }
    }

    private static boolean prepareDatabaseInitialization(boolean startup) throws SQLException {
        try (Connection connection = Database.getConnection(true, 0)) {
            if (connection == null) {
                return false;
            }
            try (Statement statement = connection.createStatement()) {
                ServerStateSnapshot snapshot = supplyOnPrimaryThread(ConfigHandler::captureServerStateSnapshot);

                ConfigHandler.checkPlayers(connection, snapshot.onlinePlayers);
                boolean worldsLoaded = ConfigHandler.loadWorlds(statement, snapshot.worldNames); // Load world ID's into memory.
                boolean typesLoaded = ConfigHandler.loadTypes(statement); // Load material ID's into memory.
                if (ConfigHandler.databaseType.isColumnar() && (!worldsLoaded || !typesLoaded)) {
                    throw new IllegalStateException("Unable to initialize columnar database identifier caches");
                }

                // Initialize WorldEdit logging
                runOnPrimaryThread(() -> {
                    if (VersionUtils.checkWorldEdit()) {
                        PluginManager pluginManager = Bukkit.getServer().getPluginManager();
                        Plugin worldEditPlugin = pluginManager.getPlugin("WorldEdit");
                        if (worldEditPlugin != null && worldEditPlugin.isEnabled()) {
                            VersionUtils.loadWorldEdit();
                        }
                    }
                    else if (ConfigHandler.worldeditEnabled) {
                        VersionUtils.unloadWorldEdit();
                    }
                });

                return !startup || Database.hasActiveRelationalLock() || checkDatabaseLock(statement);
            }
        }
    }

    public static void clearPlayerState(String playerName) {
        if (playerName == null || playerName.isEmpty()) {
            return;
        }
        synchronized (lookupThrottle) {
            inspecting.remove(playerName);
            lookupThrottle.remove(playerName);
            teleportThrottle.remove(playerName);
            lookupType.remove(playerName);
            lookupPage.remove(playerName);
            lookupCommand.remove(playerName);
            lookupSessions.remove(playerName);
            lookupEntityContainer.remove(playerName);
            lookupEntityInteraction.remove(playerName);
        }
    }

    public static void clearLookupHistory() {
        synchronized (lookupThrottle) {
            lookupThrottle.clear();
            lookupType.clear();
            lookupPage.clear();
            lookupCommand.clear();
            lookupSessions.clear();
            lookupEntityContainer.clear();
            lookupEntityInteraction.clear();
        }
    }

    public static void clearTransientPlayerState() {
        synchronized (lookupThrottle) {
            inspecting.clear();
            teleportThrottle.clear();
            clearLookupHistory();
        }
        hopperAbort.clear();
        hopperSuccess.clear();
        dispenserNoChange.clear();
        dispenserPending.clear();
        populatedChunks.clear();
        CommandHandler.clearVersionAlerts();
    }

    public static final class ReloadSnapshot {

        private final DatabaseType databaseType;
        private final String sqliteFile;
        private final String duckdbFile;
        private final String duckdbMemoryLimit;
        private final int duckdbThreads;
        private final String duckdbMaxTempDirectorySize;
        private final int duckdbConsumerDelayMillis;
        private final String clickhouseHost;
        private final int clickhousePort;
        private final String clickhouseDatabase;
        private final String clickhouseUsername;
        private final String clickhousePassword;
        private final boolean clickhouseTls;
        private final int clickhouseConsumerDelayMillis;
        private final String mysqlHost;
        private final int mysqlPort;
        private final String mysqlDatabase;
        private final String mysqlUsername;
        private final String mysqlPassword;
        private final boolean mysqlUseSsl;
        private final boolean mysqlAllowPublicKeyRetrieval;
        private final int maximumPoolSize;
        private final String tablePrefix;
        private final boolean disableWal;
        private final boolean databaseLockEnabled;
        private final int sqliteCheckpointIntervalSeconds;

        public ReloadSnapshot(DatabaseType databaseType, String sqliteFile, String duckdbFile, String duckdbMemoryLimit, int duckdbThreads, String duckdbMaxTempDirectorySize, String clickhouseHost, int clickhousePort, String clickhouseDatabase, boolean clickhouseTls, String tablePrefix, boolean disableWal) {
            this(databaseType, sqliteFile, duckdbFile, duckdbMemoryLimit, duckdbThreads, duckdbMaxTempDirectorySize, 2500,
                    clickhouseHost, clickhousePort, clickhouseDatabase, "", "", clickhouseTls, 500,
                    "127.0.0.1", 3306, "database", "root", "", false, false, 10,
                    tablePrefix, disableWal, true, 0);
        }

        public ReloadSnapshot(DatabaseType databaseType, String sqliteFile, String duckdbFile, String duckdbMemoryLimit, int duckdbThreads, String duckdbMaxTempDirectorySize, int duckdbConsumerDelayMillis, String clickhouseHost, int clickhousePort, String clickhouseDatabase, String clickhouseUsername, String clickhousePassword, boolean clickhouseTls, int clickhouseConsumerDelayMillis, String mysqlHost, int mysqlPort, String mysqlDatabase, String mysqlUsername, String mysqlPassword, boolean mysqlUseSsl, int maximumPoolSize, String tablePrefix, boolean disableWal, boolean databaseLockEnabled, int sqliteCheckpointIntervalSeconds) {
            this(databaseType, sqliteFile, duckdbFile, duckdbMemoryLimit, duckdbThreads, duckdbMaxTempDirectorySize, duckdbConsumerDelayMillis,
                    clickhouseHost, clickhousePort, clickhouseDatabase, clickhouseUsername, clickhousePassword, clickhouseTls, clickhouseConsumerDelayMillis,
                    mysqlHost, mysqlPort, mysqlDatabase, mysqlUsername, mysqlPassword, mysqlUseSsl, false, maximumPoolSize,
                    tablePrefix, disableWal, databaseLockEnabled, sqliteCheckpointIntervalSeconds);
        }

        public ReloadSnapshot(DatabaseType databaseType, String sqliteFile, String duckdbFile, String duckdbMemoryLimit, int duckdbThreads, String duckdbMaxTempDirectorySize, int duckdbConsumerDelayMillis, String clickhouseHost, int clickhousePort, String clickhouseDatabase, String clickhouseUsername, String clickhousePassword, boolean clickhouseTls, int clickhouseConsumerDelayMillis, String mysqlHost, int mysqlPort, String mysqlDatabase, String mysqlUsername, String mysqlPassword, boolean mysqlUseSsl, boolean mysqlAllowPublicKeyRetrieval, int maximumPoolSize, String tablePrefix, boolean disableWal, boolean databaseLockEnabled, int sqliteCheckpointIntervalSeconds) {
            this.databaseType = databaseType;
            this.sqliteFile = sqliteFile;
            this.duckdbFile = duckdbFile;
            this.duckdbMemoryLimit = duckdbMemoryLimit;
            this.duckdbThreads = duckdbThreads;
            this.duckdbMaxTempDirectorySize = duckdbMaxTempDirectorySize;
            this.duckdbConsumerDelayMillis = duckdbConsumerDelayMillis;
            this.clickhouseHost = clickhouseHost;
            this.clickhousePort = clickhousePort;
            this.clickhouseDatabase = clickhouseDatabase;
            this.clickhouseUsername = clickhouseUsername;
            this.clickhousePassword = clickhousePassword;
            this.clickhouseTls = clickhouseTls;
            this.clickhouseConsumerDelayMillis = clickhouseConsumerDelayMillis;
            this.mysqlHost = mysqlHost;
            this.mysqlPort = mysqlPort;
            this.mysqlDatabase = mysqlDatabase;
            this.mysqlUsername = mysqlUsername;
            this.mysqlPassword = mysqlPassword;
            this.mysqlUseSsl = mysqlUseSsl;
            this.mysqlAllowPublicKeyRetrieval = mysqlAllowPublicKeyRetrieval;
            this.maximumPoolSize = maximumPoolSize;
            this.tablePrefix = tablePrefix;
            this.disableWal = disableWal;
            this.databaseLockEnabled = databaseLockEnabled;
            this.sqliteCheckpointIntervalSeconds = sqliteCheckpointIntervalSeconds;
        }

        public DatabaseType databaseType() {
            return databaseType;
        }

        public String sqliteFile() {
            return sqliteFile;
        }

        public String duckdbFile() {
            return duckdbFile;
        }

        public String duckdbMemoryLimit() {
            return duckdbMemoryLimit;
        }

        public int duckdbThreads() {
            return duckdbThreads;
        }

        public String duckdbMaxTempDirectorySize() {
            return duckdbMaxTempDirectorySize;
        }

        public int duckdbConsumerDelayMillis() {
            return duckdbConsumerDelayMillis;
        }

        public String clickhouseHost() {
            return clickhouseHost;
        }

        public int clickhousePort() {
            return clickhousePort;
        }

        public String clickhouseDatabase() {
            return clickhouseDatabase;
        }

        public String clickhouseUsername() {
            return clickhouseUsername;
        }

        public String clickhousePassword() {
            return clickhousePassword;
        }

        public boolean clickhouseTls() {
            return clickhouseTls;
        }

        public int clickhouseConsumerDelayMillis() {
            return clickhouseConsumerDelayMillis;
        }

        public String mysqlHost() {
            return mysqlHost;
        }

        public int mysqlPort() {
            return mysqlPort;
        }

        public String mysqlDatabase() {
            return mysqlDatabase;
        }

        public String mysqlUsername() {
            return mysqlUsername;
        }

        public String mysqlPassword() {
            return mysqlPassword;
        }

        public boolean mysqlUseSsl() {
            return mysqlUseSsl;
        }

        public boolean mysqlAllowPublicKeyRetrieval() {
            return mysqlAllowPublicKeyRetrieval;
        }

        public int maximumPoolSize() {
            return maximumPoolSize;
        }

        public String tablePrefix() {
            return tablePrefix;
        }

        public boolean disableWal() {
            return disableWal;
        }

        public boolean databaseLockEnabled() {
            return databaseLockEnabled;
        }

        public int sqliteCheckpointIntervalSeconds() {
            return sqliteCheckpointIntervalSeconds;
        }
    }

    public static ReloadSnapshot captureReloadSnapshot() {
        Config global = Config.getGlobal();
        return new ReloadSnapshot(
                ConfigHandler.databaseType,
                ConfigHandler.sqlite,
                ConfigHandler.duckdb,
                ConfigHandler.duckdbMemoryLimit,
                ConfigHandler.duckdbThreads,
                ConfigHandler.duckdbMaxTempDirectorySize,
                global != null ? Math.min(5000, Math.max(500, global.DUCKDB_CONSUMER_DELAY)) : 2500,
                global != null ? global.CLICKHOUSE_HOST : null,
                global != null ? global.CLICKHOUSE_PORT : 0,
                global != null ? global.CLICKHOUSE_DATABASE : null,
                global != null ? global.CLICKHOUSE_USERNAME : null,
                global != null ? global.CLICKHOUSE_PASSWORD : null,
                global != null && global.CLICKHOUSE_TLS,
                global != null ? Math.min(5000, Math.max(250, global.CLICKHOUSE_CONSUMER_DELAY)) : 2500,
                ConfigHandler.host,
                ConfigHandler.port,
                ConfigHandler.database,
                ConfigHandler.username,
                ConfigHandler.password,
                global != null && global.ENABLE_SSL,
                global != null && global.MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL,
                ConfigHandler.maximumPoolSize,
                ConfigHandler.prefix,
                global != null && global.DISABLE_WAL,
                global == null || global.DATABASE_LOCK,
                effectiveSqliteCheckpointIntervalSeconds(global));
    }

    public static List<String> configNotes(ReloadSnapshot previous, ReloadSnapshot next) {
        if (previous == null || next == null) {
            return Collections.emptyList();
        }
        List<String> notes = new ArrayList<>();
        if (previous.databaseType != null && next.databaseType != null && previous.databaseType != next.databaseType) {
            notes.add("Database type changed (" + previous.databaseType.getDisplayName() + " \u2192 " + next.databaseType.getDisplayName() + ").");
        }
        if (((previous.databaseType != null && previous.databaseType.isSQLite()) || (next.databaseType != null && next.databaseType.isSQLite()))
                && !Objects.equals(previous.sqliteFile, next.sqliteFile)) {
            notes.add("SQLite file changed (" + previous.sqliteFile + " \u2192 " + next.sqliteFile + ").");
        }
        if (((previous.databaseType != null && previous.databaseType.isDuckDB()) || (next.databaseType != null && next.databaseType.isDuckDB()))
                && !Objects.equals(previous.duckdbFile, next.duckdbFile)) {
            notes.add("DuckDB file changed (" + previous.duckdbFile + " \u2192 " + next.duckdbFile + ").");
        }
        if (previous.databaseType != null && next.databaseType != null && previous.databaseType.isDuckDB() && next.databaseType.isDuckDB()
                && (!Objects.equals(previous.duckdbMemoryLimit, next.duckdbMemoryLimit)
                        || previous.duckdbThreads != next.duckdbThreads
                        || !Objects.equals(previous.duckdbMaxTempDirectorySize, next.duckdbMaxTempDirectorySize))) {
            notes.add("DuckDB resource settings changed.");
        }
        if (previous.databaseType != null && next.databaseType != null && previous.databaseType.isClickHouse() && next.databaseType.isClickHouse()
                && (!Objects.equals(previous.clickhouseHost, next.clickhouseHost)
                        || previous.clickhousePort != next.clickhousePort
                        || !Objects.equals(previous.clickhouseDatabase, next.clickhouseDatabase)
                        || previous.clickhouseTls != next.clickhouseTls)) {
            notes.add("ClickHouse endpoint settings changed.");
        }
        if (!Objects.equals(previous.tablePrefix, next.tablePrefix)) {
            notes.add("Table prefix changed (" + previous.tablePrefix + " \u2192 " + next.tablePrefix + ").");
        }
        if (previous.disableWal != next.disableWal) {
            notes.add("SQLite WAL mode changed (" + (!previous.disableWal ? "WAL" : "DELETE") + " \u2192 " + (!next.disableWal ? "WAL" : "DELETE") + ").");
        }
        return notes.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(notes);
    }

    public static void performDisable() {
        try {
            clearTransientPlayerState();
            UpdateCheckService.reset();
            DonationKeyService.reset();
            Database.closeConnection();
            ListenerHandler.unregisterNetworking(); // Unregister channels for networking API
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

}
