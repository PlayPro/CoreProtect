package net.coreprotect.config;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.World;

import net.coreprotect.CoreProtect;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.thread.Scheduler;
import net.coreprotect.utility.VersionUtils;

public class Config {

    private static final Map<String, String[]> HEADERS = new HashMap<>();
    private static final Map<String, String> DEFAULT_VALUES = new LinkedHashMap<>();
    private static final Set<String> HIDDEN_KEYS = Set.of(
            "enable-ssl",
            "mysql-allow-public-key-retrieval",
            "disable-wal",
            "hover-events",
            "database-lock",
            "log-cancelled-chat",
            "hopper-filter-meta",
            "duplicate-suppression",
            "exclude-tnt",
            "network-debug",
            "unknown-logging",
            "maximum-pool-size",
            "clickhouse-consumer-delay",
            "use-mysql",
            "duckdb-consumer-delay",
            "duckdb-file",
            "sqlite-database",
            "sqlite-file",
            "sqlite-checkpoint-interval-seconds",
            "auto-purge-time",
            "container-transactions",
            "player-usernames",
            "inspector-ui",
            "lookup-rows");
    private static final Map<String, Config> EXACT_CONFIG_BY_WORLD_NAME = new ConcurrentHashMap<>();
    private static final Map<String, Config> CONFIG_BY_WORLD_NAME = new ConcurrentHashMap<>();
    private static final String DEFAULT_FILE_HEADER = "# CoreProtect Config";
    public static final String LINE_SEPARATOR = "\n";
    public static final int MIN_LOOKUP_ROWS = 1;
    public static final int MAX_LOOKUP_ROWS = 15;

    private static volatile Config global = new Config();
    private final HashMap<String, String> config;
    private Config defaults;

    public String DONATION_KEY;
    public volatile String DATABASE_TYPE;
    public String CLICKHOUSE_HOST;
    public String CLICKHOUSE_DATABASE;
    public String CLICKHOUSE_USERNAME;
    public String CLICKHOUSE_PASSWORD;
    public String DUCKDB_MEMORY_LIMIT;
    public String DUCKDB_MAX_TEMP_DIRECTORY_SIZE;
    public String DUCKDB_FILE = "database.duckdb";
    public String SQLITE_DATABASE;
    public String SQLITE_FILE;
    public volatile String PREFIX;
    public String MYSQL_HOST;
    public String MYSQL_DATABASE;
    public String MYSQL_USERNAME;
    public String MYSQL_PASSWORD;
    public String LANGUAGE;
    public String AUTO_PURGE;
    public String AUTO_PURGE_TIME;
    public boolean ENABLE_SSL;
    public boolean MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL;
    public boolean CLICKHOUSE_TLS;
    public boolean DISABLE_WAL;
    public boolean HOVER_EVENTS;
    public boolean DATABASE_LOCK;
    public boolean LOG_CANCELLED_CHAT;
    public boolean HOPPER_FILTER_META;
    public boolean DUPLICATE_SUPPRESSION;
    public boolean EXCLUDE_TNT;
    public boolean NETWORK_DEBUG;
    public volatile boolean MYSQL;
    public boolean CHECK_UPDATES;
    public boolean ERROR_REPORTING;
    public boolean API_ENABLED;
    public boolean VERBOSE;
    public boolean ROLLBACK_ITEMS;
    public boolean ROLLBACK_ENTITIES;
    public boolean SKIP_GENERIC_DATA;
    public boolean BLOCK_PLACE;
    public boolean BLOCK_BREAK;
    public boolean NATURAL_BREAK;
    public boolean BLOCK_MOVEMENT;
    public boolean PISTONS;
    public boolean DISPENSERS;
    public boolean BLOCK_BURN;
    public boolean BLOCK_IGNITE;
    public boolean FIRE_EXTINGUISH;
    public boolean EXPLOSIONS;
    public boolean ENTITY_CHANGE;
    public boolean ENTITY_KILLS;
    public boolean ENTITY_SPAWNS;
    public boolean SIGN_TEXT;
    public boolean BUCKETS;
    public boolean LEAF_DECAY;
    public boolean TREE_GROWTH;
    public boolean MUSHROOM_GROWTH;
    public boolean VINE_GROWTH;
    public boolean SCULK_SPREAD;
    public boolean PORTALS;
    public boolean WATER_FLOW;
    public boolean LAVA_FLOW;
    public boolean LIQUID_TRACKING;
    public boolean ITEM_TRANSACTIONS;
    public boolean CONTAINER_TRANSACTIONS;
    public boolean ITEM_DROPS;
    public boolean ITEM_PICKUPS;
    public boolean HOPPER_TRANSACTIONS;
    public boolean PLAYER_INTERACTIONS;
    public boolean PLAYER_MESSAGES;
    public boolean PLAYER_COMMANDS;
    public boolean PLAYER_SESSIONS;
    public boolean UNKNOWN_LOGGING;
    public boolean USERNAME_CHANGES;
    public boolean PLAYER_USERNAMES;
    public boolean WORLDEDIT;
    public boolean COMMAND_UI;
    public boolean INSPECTOR_UI;
    public int MAXIMUM_POOL_SIZE;
    public int CLICKHOUSE_PORT;
    public int CLICKHOUSE_CONSUMER_DELAY = 2500;
    public int DUCKDB_CONSUMER_DELAY = 2500;
    public int MYSQL_PORT;
    public int DEFAULT_RADIUS;
    public int DUCKDB_THREADS;
    public int MAX_RADIUS;
    public int LOOKUP_ROWS;
    public int SQLITE_CHECKPOINT_INTERVAL_SECONDS = 30;

    static {
        DEFAULT_VALUES.put("donation-key", "");
        DEFAULT_VALUES.put("database-type", "duckdb");
        DEFAULT_VALUES.put("table-prefix", "co_");
        DEFAULT_VALUES.put("mysql-host", "127.0.0.1");
        DEFAULT_VALUES.put("mysql-port", "3306");
        DEFAULT_VALUES.put("mysql-database", "database");
        DEFAULT_VALUES.put("mysql-username", "root");
        DEFAULT_VALUES.put("mysql-password", "");
        DEFAULT_VALUES.put("clickhouse-host", "127.0.0.1");
        DEFAULT_VALUES.put("clickhouse-port", "8123");
        DEFAULT_VALUES.put("clickhouse-database", "default");
        DEFAULT_VALUES.put("clickhouse-username", "default");
        DEFAULT_VALUES.put("clickhouse-password", "");
        DEFAULT_VALUES.put("clickhouse-tls", "false");
        DEFAULT_VALUES.put("duckdb-memory-limit", "512MB");
        DEFAULT_VALUES.put("duckdb-threads", "3");
        DEFAULT_VALUES.put("duckdb-max-temp-directory-size", "10GB");
        DEFAULT_VALUES.put("language", "en");
        DEFAULT_VALUES.put("auto-purge", "false");
        DEFAULT_VALUES.put("check-updates", "true");
        DEFAULT_VALUES.put("error-reporting", "true");
        DEFAULT_VALUES.put("api-enabled", "true");
        DEFAULT_VALUES.put("verbose", "true");
        DEFAULT_VALUES.put("default-radius", "10");
        DEFAULT_VALUES.put("max-radius", "100");
        DEFAULT_VALUES.put("command-ui", "true");
        DEFAULT_VALUES.put("rollback-items", "true");
        DEFAULT_VALUES.put("rollback-entities", "true");
        DEFAULT_VALUES.put("skip-generic-data", "true");
        DEFAULT_VALUES.put("block-place", "true");
        DEFAULT_VALUES.put("block-break", "true");
        DEFAULT_VALUES.put("natural-break", "true");
        DEFAULT_VALUES.put("block-movement", "true");
        DEFAULT_VALUES.put("pistons", "true");
        DEFAULT_VALUES.put("dispensers", "true");
        DEFAULT_VALUES.put("block-burn", "true");
        DEFAULT_VALUES.put("block-ignite", "true");
        DEFAULT_VALUES.put("fire-extinguish", "false");
        DEFAULT_VALUES.put("explosions", "true");
        DEFAULT_VALUES.put("entity-change", "true");
        DEFAULT_VALUES.put("entity-kills", "true");
        DEFAULT_VALUES.put("entity-spawns", "true");
        DEFAULT_VALUES.put("sign-text", "true");
        DEFAULT_VALUES.put("buckets", "true");
        DEFAULT_VALUES.put("leaf-decay", "true");
        DEFAULT_VALUES.put("tree-growth", "true");
        DEFAULT_VALUES.put("mushroom-growth", "true");
        DEFAULT_VALUES.put("vine-growth", "true");
        DEFAULT_VALUES.put("sculk-spread", "true");
        DEFAULT_VALUES.put("portals", "true");
        DEFAULT_VALUES.put("water-flow", "true");
        DEFAULT_VALUES.put("lava-flow", "true");
        DEFAULT_VALUES.put("liquid-tracking", "true");
        DEFAULT_VALUES.put("item-transactions", "true");
        DEFAULT_VALUES.put("item-drops", "true");
        DEFAULT_VALUES.put("item-pickups", "true");
        DEFAULT_VALUES.put("hopper-transactions", "true");
        DEFAULT_VALUES.put("player-interactions", "true");
        DEFAULT_VALUES.put("player-messages", "true");
        DEFAULT_VALUES.put("player-commands", "true");
        DEFAULT_VALUES.put("player-sessions", "true");
        DEFAULT_VALUES.put("username-changes", "true");
        DEFAULT_VALUES.put("worldedit", "true");

        HEADERS.put("donation-key", new String[] { "# CoreProtect is donationware. Obtain a donation key from coreprotect.net/donate/" });
        HEADERS.put("database-type", new String[] { "# Database engine used by CoreProtect. Valid values are duckdb, clickhouse, sqlite, and mysql.", "# Run /co reload or restart the server after changing the database engine or connection target." });
        HEADERS.put("mysql-host", new String[] { "# Connection settings for MySQL." });
        HEADERS.put("clickhouse-host", new String[] { "# Connection settings for ClickHouse 26.1 or newer.", "# The configured database must already exist; CoreProtect creates its prefixed tables and views.", "# Multiple writers require database-lock disabled, the same version and prefix, separate data directories, and direct connections to one physical server.", "# Keep writer clocks synchronized; a shared prefix is one logical namespace for worlds and players.", "# Do not reassign usernames, and record UUID-bearing logins before UUID-less activity under a changed name.", "# Stop every writer before migration or purge; purge requires database-lock on the remaining server.", "# Replicated, distributed, and load-balanced independent ClickHouse nodes are unsupported." });
        HEADERS.put("duckdb-memory-limit", new String[] { "# Resource limits for the embedded DuckDB database.", "# The memory limit controls DuckDB's buffer manager; the temporary limit caps spill data and is not preallocated." });
        HEADERS.put("language", new String[] { "# If modified, will automatically attempt to translate languages phrases.", "# List of language codes: https://coreprotect.net/languages/" });
        HEADERS.put("auto-purge", new String[] { "# Automatically purge data older than the configured time.", "# Examples: 30d, 12w, 6mo. Set to false to disable." });
        HEADERS.put("check-updates", new String[] { "# If enabled, CoreProtect will check for updates when your server starts up.", "# If an update is available, you'll be notified via your server console.", });
        HEADERS.put("error-reporting", new String[] { "# Automatically sends errors to the plugin author." });
        HEADERS.put("api-enabled", new String[] { "# If enabled, other plugins will be able to utilize the CoreProtect API.", });
        HEADERS.put("verbose", new String[] { "# If enabled, extra data is displayed during rollbacks and restores.", "# Can be manually triggered by adding \"#verbose\" to your rollback command." });
        HEADERS.put("default-radius", new String[] { "# If no radius is specified in a rollback or restore, this value will be", "# used as the radius. Set to \"0\" to disable automatically adding a radius." });
        HEADERS.put("max-radius", new String[] { "# The maximum radius that can be used in a command. Set to \"0\" to disable.", "# To run a rollback or restore without a radius, you can use \"r:#global\"." });
        HEADERS.put("command-ui", new String[] { "# If enabled, CoreProtect opens native dialog menus and interactive lookup UIs for supported clients." });
        HEADERS.put("rollback-items", new String[] { "# If enabled, items taken from containers (etc) will be included in rollbacks." });
        HEADERS.put("rollback-entities", new String[] { "# If enabled, entity kills and player-attributed entity spawns will be included in rollbacks." });
        HEADERS.put("skip-generic-data", new String[] { "# If enabled, generic data, like zombies burning in daylight, won't be logged." });
        HEADERS.put("block-place", new String[] { "# Logs blocks placed by players." });
        HEADERS.put("block-break", new String[] { "# Logs blocks broken by players." });
        HEADERS.put("natural-break", new String[] { "# Logs blocks that break off of other blocks; for example, a sign or torch", "# falling off of a dirt block that a player breaks. This is required for", "# beds/doors to properly rollback." });
        HEADERS.put("block-movement", new String[] { "# Properly track block movement, such as sand or gravel falling." });
        HEADERS.put("pistons", new String[] { "# Properly track blocks moved by pistons." });
        HEADERS.put("dispensers", new String[] { "# Logs block placement and removal events caused by dispensers." });
        HEADERS.put("block-burn", new String[] { "# Logs blocks that burn up in a fire." });
        HEADERS.put("block-ignite", new String[] { "# Logs when a block naturally ignites, such as from fire spreading." });
        HEADERS.put("fire-extinguish", new String[] { "# Logs when fire naturally extinguishes." });
        HEADERS.put("explosions", new String[] { "# Logs explosions, such as TNT and Creepers." });
        HEADERS.put("entity-change", new String[] { "# Track when an entity changes a block, such as an Enderman destroying blocks." });
        HEADERS.put("entity-kills", new String[] { "# Logs killed entities, such as killed cows and enderman." });
        HEADERS.put("entity-spawns", new String[] { "# Logs entities placed or spawned by players, such as boats and spawn-egg mobs." });
        HEADERS.put("sign-text", new String[] { "# Logs text on signs. If disabled, signs will be blank when rolled back." });
        HEADERS.put("buckets", new String[] { "# Logs lava and water sources placed/removed by players who are using buckets." });
        HEADERS.put("leaf-decay", new String[] { "# Logs natural tree leaf decay." });
        HEADERS.put("tree-growth", new String[] { "# Logs tree growth. Trees are linked to the player who planted the sapling." });
        HEADERS.put("mushroom-growth", new String[] { "# Logs mushroom growth." });
        HEADERS.put("vine-growth", new String[] { "# Logs natural vine growth." });
        HEADERS.put("sculk-spread", new String[] { "# Logs the spread of sculk blocks from sculk catalysts." });
        HEADERS.put("portals", new String[] { "# Logs when portals such as Nether portals generate naturally." });
        HEADERS.put("water-flow", new String[] { "# Logs water flow. If water destroys other blocks, such as torches,", "# this allows it to be properly rolled back." });
        HEADERS.put("lava-flow", new String[] { "# Logs lava flow. If lava destroys other blocks, such as torches,", "# this allows it to be properly rolled back." });
        HEADERS.put("liquid-tracking", new String[] { "# Allows liquid to be properly tracked and linked to players.", "# For example, if a player places water which flows and destroys torches,", "# it can all be properly restored by rolling back that single player." });
        HEADERS.put("item-transactions", new String[] { "# Track item transactions, such as when a player takes items from", "# a chest, furnace, or dispenser." });
        HEADERS.put("item-drops", new String[] { "# Logs items dropped by players." });
        HEADERS.put("item-pickups", new String[] { "# Logs items picked up by players." });
        HEADERS.put("hopper-transactions", new String[] { "# Track all hopper transactions, such as when a hopper removes items from a", "# chest, furnace, or dispenser." });
        HEADERS.put("player-interactions", new String[] { "# Track player interactions, such as when a player opens a door, presses", "# a button, or opens a chest. Player interactions can't be rolled back." });
        HEADERS.put("player-messages", new String[] { "# Logs messages that players send in the chat." });
        HEADERS.put("player-commands", new String[] { "# Logs all commands used by players." });
        HEADERS.put("player-sessions", new String[] { "# Logs the logins and logouts of players." });
        HEADERS.put("username-changes", new String[] { "# Logs when a player changes their Minecraft username." });
        HEADERS.put("worldedit", new String[] { "# Logs changes made via the plugin \"WorldEdit\" if it's in use on your server." });
    }

    private void readValues() {
        this.ENABLE_SSL = this.getBoolean("enable-ssl", false);
        this.MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL = this.getBoolean("mysql-allow-public-key-retrieval", false);
        this.DISABLE_WAL = this.getBoolean("disable-wal", false);
        this.HOVER_EVENTS = this.getBoolean("hover-events", true);
        this.DATABASE_LOCK = this.getBoolean("database-lock", true);
        this.LOG_CANCELLED_CHAT = this.getBoolean("log-cancelled-chat", true);
        this.HOPPER_FILTER_META = this.getBoolean("hopper-filter-meta", false);
        this.DUPLICATE_SUPPRESSION = this.getBoolean("duplicate-suppression", true);
        this.EXCLUDE_TNT = this.getBoolean("exclude-tnt", false);
        this.NETWORK_DEBUG = this.getBoolean("network-debug", false);
        this.UNKNOWN_LOGGING = this.getBoolean("unknown-logging", false);
        this.MAXIMUM_POOL_SIZE = this.getInt("maximum-pool-size", 10);
        this.DONATION_KEY = this.getString("donation-key");
        this.DATABASE_TYPE = this.getString("database-type");
        this.CLICKHOUSE_HOST = this.getString("clickhouse-host");
        int clickHousePort = this.getInt("clickhouse-port", 8123);
        this.CLICKHOUSE_PORT = (clickHousePort < 1 || clickHousePort > 65535) ? 8123 : clickHousePort;
        this.CLICKHOUSE_CONSUMER_DELAY = Math.min(5000,
                Math.max(250, this.getInt("clickhouse-consumer-delay", 2500)));
        this.CLICKHOUSE_DATABASE = this.getString("clickhouse-database");
        this.CLICKHOUSE_USERNAME = this.getCredentialString("clickhouse-username");
        this.CLICKHOUSE_PASSWORD = this.getCredentialString("clickhouse-password");
        this.CLICKHOUSE_TLS = this.getBoolean("clickhouse-tls");
        this.MYSQL = this.getBoolean("use-mysql");
        this.PREFIX = this.getString("table-prefix");
        this.MYSQL_HOST = this.getString("mysql-host");
        int mysqlPort = this.getInt("mysql-port", 3306);
        this.MYSQL_PORT = (mysqlPort < 1 || mysqlPort > 65535) ? 3306 : mysqlPort;
        this.MYSQL_DATABASE = this.getString("mysql-database");
        this.MYSQL_USERNAME = this.getCredentialString("mysql-username");
        this.MYSQL_PASSWORD = this.getCredentialString("mysql-password");
        this.DUCKDB_MEMORY_LIMIT = this.getString("duckdb-memory-limit");
        this.DUCKDB_THREADS = this.getInt("duckdb-threads", 3);
        this.DUCKDB_MAX_TEMP_DIRECTORY_SIZE = this.getString("duckdb-max-temp-directory-size");
        this.DUCKDB_CONSUMER_DELAY = Math.min(5000,
                Math.max(500, this.getInt("duckdb-consumer-delay", 2500)));
        this.DUCKDB_FILE = this.getString("duckdb-file", "database.duckdb");
        this.SQLITE_DATABASE = this.getString("sqlite-database");
        this.SQLITE_FILE = this.getStringAny("", "sqlite-file", "sqlite-database");
        this.SQLITE_CHECKPOINT_INTERVAL_SECONDS = Math.max(0,
                this.getInt("sqlite-checkpoint-interval-seconds", 30));
        this.LANGUAGE = this.getString("language");
        this.AUTO_PURGE = this.getString("auto-purge");
        this.AUTO_PURGE_TIME = this.getString("auto-purge-time");
        this.CHECK_UPDATES = this.getBoolean("check-updates");
        this.ERROR_REPORTING = this.getBoolean("error-reporting");
        this.API_ENABLED = this.getBoolean("api-enabled");
        this.VERBOSE = this.getBoolean("verbose");
        this.DEFAULT_RADIUS = this.getInt("default-radius");
        this.MAX_RADIUS = this.getInt("max-radius");
        this.LOOKUP_ROWS = this.readConfiguredLookupRows();
        this.COMMAND_UI = this.getBoolean("command-ui", true);
        this.INSPECTOR_UI = this.getBoolean("inspector-ui", false);
        this.ROLLBACK_ITEMS = this.getBoolean("rollback-items");
        this.ROLLBACK_ENTITIES = this.getBoolean("rollback-entities");
        this.SKIP_GENERIC_DATA = this.getBoolean("skip-generic-data");
        this.BLOCK_PLACE = this.getBoolean("block-place");
        this.BLOCK_BREAK = this.getBoolean("block-break");
        this.NATURAL_BREAK = this.getBoolean("natural-break");
        this.BLOCK_MOVEMENT = this.getBoolean("block-movement");
        this.PISTONS = this.getBoolean("pistons");
        this.DISPENSERS = this.getBoolean("dispensers");
        this.BLOCK_BURN = this.getBoolean("block-burn");
        this.BLOCK_IGNITE = this.getBoolean("block-ignite");
        this.FIRE_EXTINGUISH = this.getBoolean("fire-extinguish");
        this.EXPLOSIONS = this.getBoolean("explosions");
        this.ENTITY_CHANGE = this.getBoolean("entity-change");
        this.ENTITY_KILLS = this.getBoolean("entity-kills");
        this.ENTITY_SPAWNS = this.getBoolean("entity-spawns");
        this.SIGN_TEXT = this.getBoolean("sign-text");
        this.BUCKETS = this.getBoolean("buckets");
        this.LEAF_DECAY = this.getBoolean("leaf-decay");
        this.TREE_GROWTH = this.getBoolean("tree-growth");
        this.MUSHROOM_GROWTH = this.getBoolean("mushroom-growth");
        this.VINE_GROWTH = this.getBoolean("vine-growth");
        this.SCULK_SPREAD = this.getBoolean("sculk-spread");
        this.PORTALS = this.getBoolean("portals");
        this.WATER_FLOW = this.getBoolean("water-flow");
        this.LAVA_FLOW = this.getBoolean("lava-flow");
        this.LIQUID_TRACKING = this.getBoolean("liquid-tracking");
        this.ITEM_TRANSACTIONS = this.getBoolean("item-transactions");
        this.CONTAINER_TRANSACTIONS = this.getBooleanAny(true, "container-transactions", "item-transactions");
        this.ITEM_DROPS = this.getBoolean("item-drops");
        this.ITEM_PICKUPS = this.getBoolean("item-pickups");
        this.HOPPER_TRANSACTIONS = this.getBoolean("hopper-transactions");
        this.PLAYER_INTERACTIONS = this.getBoolean("player-interactions");
        this.PLAYER_MESSAGES = this.getBoolean("player-messages");
        this.PLAYER_COMMANDS = this.getBoolean("player-commands");
        this.PLAYER_SESSIONS = this.getBoolean("player-sessions");
        this.PLAYER_USERNAMES = this.getBooleanAny(true, "player-usernames", "username-changes");
        this.USERNAME_CHANGES = this.PLAYER_USERNAMES;
        this.WORLDEDIT = this.getBoolean("worldedit");
    }

    public static void init() throws IOException {
        parseConfig(loadFiles(ConfigFile.CONFIG));
        // pass variables to ConfigFile.parseConfig(ConfigFile.loadFiles());
    }

    public static Config getGlobal() {
        return global;
    }

    public static Set<String> usedKeys() {
        final Set<String> keys = new LinkedHashSet<>(DEFAULT_VALUES.size() + HIDDEN_KEYS.size());
        for (final String key : DEFAULT_VALUES.keySet()) {
            keys.add(normalizeKey(key));
        }
        for (final String key : HIDDEN_KEYS) {
            keys.add(normalizeKey(key));
        }
        return Collections.unmodifiableSet(keys);
    }

    private static String normalizeKey(final String key) {
        return key == null ? "" : key.strip().toLowerCase(Locale.ROOT);
    }

    private static String normalizeWorldKey(final String key) {
        return normalizeKey(key);
    }

    private static boolean isBlank(final String value) {
        return value == null || value.isBlank();
    }

    static boolean parseBoolean(final String raw, final boolean defaultValue) {
        if (isBlank(raw)) {
            return defaultValue;
        }
        final String normalized = raw.strip().toLowerCase(Locale.ROOT);
        return normalized.equals("true")
                || normalized.equals("t")
                || normalized.equals("1")
                || normalized.equals("yes")
                || normalized.equals("y");
    }

    String getRawOption(final String key) {
        return this.config.get(normalizeKey(key));
    }

    // returns a world specific config if it exists, otherwise the global config
    public static Config getConfig(final World world) {
        if (world == null || (CONFIG_BY_WORLD_NAME.isEmpty() && EXACT_CONFIG_BY_WORLD_NAME.isEmpty())) {
            return getGlobal();
        }

        final Config byName = findConfig(world.getName());
        if (byName != null) {
            return byName;
        }

        if (world instanceof Keyed) {
            try {
                final NamespacedKey worldKey = ((Keyed) world).getKey();
                if (worldKey != null) {
                    final Config byKey = findConfig(worldKey.toString());
                    if (byKey != null) {
                        return byKey;
                    }
                }
            }
            catch (RuntimeException | LinkageError ignored) {
            }
        }

        return getGlobal();
    }

    public static int clampLookupRows(final int rows) {
        return Math.max(MIN_LOOKUP_ROWS, Math.min(MAX_LOOKUP_ROWS, rows));
    }

    private int readConfiguredLookupRows() {
        final String configured = this.get("lookup-rows");
        if (configured == null) {
            return 0;
        }
        final String trimmed = configured.strip();
        if (trimmed.isEmpty()) {
            return 0;
        }
        try {
            return clampLookupRows(Integer.parseInt(trimmed));
        }
        catch (NumberFormatException e) {
            return 0;
        }
    }

    public int lookupRowsPerPage(final int fallbackRows) {
        if (this.LOOKUP_ROWS <= 0) {
            return fallbackRows;
        }
        return clampLookupRows(this.LOOKUP_ROWS);
    }

    public static int lookupRows(final Config config, final int fallbackRows) {
        if (config == null || config.LOOKUP_ROWS <= 0) {
            return fallbackRows;
        }
        return clampLookupRows(config.LOOKUP_ROWS);
    }

    public static int lookupRows(final World world, final int fallbackRows) {
        Config config = world != null ? getConfig(world) : null;
        if (config == null) {
            config = getGlobal();
        }
        return lookupRows(config, fallbackRows);
    }

    public static Config getConfig(final String worldName) {
        final Config match = findConfig(worldName);
        return match != null ? match : getGlobal();
    }

    private static Config findConfig(final String worldName) {
        if (CONFIG_BY_WORLD_NAME.isEmpty() && EXACT_CONFIG_BY_WORLD_NAME.isEmpty()) {
            return null;
        }

        final String key = normalizeWorldKey(worldName);
        if (key.isEmpty()) {
            return null;
        }

        final Config exactMatch = findConfigInMap(EXACT_CONFIG_BY_WORLD_NAME, worldName);
        if (exactMatch != null) {
            return exactMatch;
        }

        return findConfigInMap(CONFIG_BY_WORLD_NAME, key);
    }

    private static Config findConfigInMap(final Map<String, Config> configMap, final String key) {
        if (configMap.isEmpty() || key == null || key.isEmpty()) {
            return null;
        }

        final Config exactMatch = configMap.get(key);
        if (exactMatch != null) {
            return exactMatch;
        }

        final String sanitized = key.replace(':', '_');
        if (!sanitized.equals(key)) {
            final Config sanitizedMatch = configMap.get(sanitized);
            if (sanitizedMatch != null) {
                return sanitizedMatch;
            }
        }

        final String slashSanitized = sanitized.replace('/', '_');
        if (!slashSanitized.equals(sanitized)) {
            final Config slashSanitizedMatch = configMap.get(slashSanitized);
            if (slashSanitizedMatch != null) {
                return slashSanitizedMatch;
            }
        }

        final int namespaceSplit = key.indexOf(':');
        if (namespaceSplit >= 0 && namespaceSplit + 1 < key.length()) {
            final String stripped = key.substring(namespaceSplit + 1);
            final Config strippedMatch = configMap.get(stripped);
            if (strippedMatch != null) {
                return strippedMatch;
            }

            final String strippedSlashSanitized = stripped.replace('/', '_');
            if (!strippedSlashSanitized.equals(stripped)) {
                final Config strippedSlashMatch = configMap.get(strippedSlashSanitized);
                if (strippedSlashMatch != null) {
                    return strippedSlashMatch;
                }
            }
        }

        return null;
    }

    public Config() {
        this.config = new LinkedHashMap<>();
    }

    public void setDefaults(final Config defaults) {
        this.defaults = defaults;
    }

    private String getOwnExactConfigured(final String normalizedKey) {
        final String configured = this.config.get(normalizedKey);
        return (configured == null || configured.isEmpty()) ? null : configured;
    }

    private String getExactConfigured(final String normalizedKey) {
        final String configured = this.getOwnExactConfigured(normalizedKey);
        if (configured != null) {
            return configured;
        }
        return this.defaults != null ? this.defaults.getExactConfigured(normalizedKey) : null;
    }

    private String getCredentialString(final String key) {
        final String normalizedKey = normalizeKey(key);
        final String configured = this.getExactConfigured(normalizedKey);
        if (configured != null) {
            return configured;
        }
        final String defaultValue = DEFAULT_VALUES.get(normalizedKey);
        return defaultValue != null ? defaultValue : "";
    }

    private String getOwnConfigured(final String normalizedKey) {
        final String configured = this.config.get(normalizedKey);
        return isBlank(configured) ? null : configured;
    }

    private String getConfigured(final String normalizedKey) {
        final String configured = this.getOwnConfigured(normalizedKey);
        if (configured != null) {
            return configured;
        }
        return this.defaults != null ? this.defaults.getConfigured(normalizedKey) : null;
    }

    private String getAnyConfigured(final String primary, final String... aliases) {
        final String primaryConfigured = this.getOwnConfigured(primary);
        if (primaryConfigured != null) {
            return primaryConfigured;
        }
        if (aliases != null) {
            for (final String alias : aliases) {
                final String aliasConfigured = this.getOwnConfigured(normalizeKey(alias));
                if (aliasConfigured != null) {
                    return aliasConfigured;
                }
            }
        }
        return this.defaults != null ? this.defaults.getAnyConfigured(primary, aliases) : null;
    }

    private String get(final String key) {
        final String normalizedKey = normalizeKey(key);
        final String configured = this.getConfigured(normalizedKey);
        return configured != null ? configured : DEFAULT_VALUES.get(normalizedKey);
    }

    private boolean getBoolean(final String key) {
        return parseBoolean(this.get(key), false);
    }

    private boolean getBoolean(final String key, final boolean dfl) {
        return parseBoolean(this.get(key), dfl);
    }

    private boolean getBooleanAny(final boolean dfl, final String primaryKey, final String... aliases) {
        final String primary = normalizeKey(primaryKey);
        final String configured = this.getAnyConfigured(primary, aliases);
        if (configured != null) {
            return parseBoolean(configured, dfl);
        }
        final String primaryDefault = DEFAULT_VALUES.get(primary);
        if (!isBlank(primaryDefault)) {
            return parseBoolean(primaryDefault, dfl);
        }
        if (aliases != null) {
            for (final String alias : aliases) {
                final String aliasDefault = DEFAULT_VALUES.get(normalizeKey(alias));
                if (!isBlank(aliasDefault)) {
                    return parseBoolean(aliasDefault, dfl);
                }
            }
        }
        return dfl;
    }

    private int getInt(final String key) {
        return this.getInt(key, 0);
    }

    private int getInt(final String key, final int dfl) {
        String configured = this.get(key);

        if (configured == null) {
            return dfl;
        }

        String trimmed = configured.strip();
        if (trimmed.isEmpty()) {
            return dfl;
        }

        try {
            return Integer.parseInt(trimmed);
        }
        catch (NumberFormatException e) {
            return dfl;
        }
    }

    private String getString(final String key) {
        return this.getString(key, "");
    }

    private String getString(final String key, final String dfl) {
        final String configured = this.get(key);
        if (isBlank(configured)) {
            return dfl;
        }
        return configured.strip();
    }

    private String getStringAny(final String dfl, final String primaryKey, final String... aliases) {
        final String primary = normalizeKey(primaryKey);
        final String configured = this.getAnyConfigured(primary, aliases);
        if (configured != null) {
            return configured.strip();
        }
        final String primaryDefault = DEFAULT_VALUES.get(primary);
        if (!isBlank(primaryDefault)) {
            return primaryDefault.strip();
        }
        if (aliases != null) {
            for (final String alias : aliases) {
                final String aliasDefault = DEFAULT_VALUES.get(normalizeKey(alias));
                if (!isBlank(aliasDefault)) {
                    return aliasDefault.strip();
                }
            }
        }
        return dfl;
    }

    public void clearConfig() {
        this.config.clear();
    }

    public boolean hasOption(String key) {
        return this.config.containsKey(normalizeKey(key));
    }

    public void loadDefaults() {
        this.clearConfig();
        this.readValues();
    }

    public void load(final InputStream in) throws IOException {
        // if we fail reading, we will not corrupt our current config.
        final Map<String, String> newConfig = new LinkedHashMap<>(this.config.size());
        ConfigFile.load(in, newConfig, false);

        this.clearConfig();
        this.config.putAll(newConfig);

        this.readValues();
    }

    private static Map<String, byte[]> loadFiles(String fileName) throws IOException {
        final CoreProtect plugin = CoreProtect.getInstance();
        return loadFiles(plugin.getDataFolder(), fileName);
    }

    static Map<String, byte[]> loadFiles(final File configFolder, final String fileName) throws IOException {
        if (!configFolder.exists()) {
            configFolder.mkdirs();
        }

        final Map<String, byte[]> map = new LinkedHashMap<>();
        final File globalFile = new File(configFolder, fileName);

        if (globalFile.exists()) {
            // we always add options to the global config
            final byte[] data = Files.readAllBytes(globalFile.toPath());
            map.put("config", data);

            // can't modify GLOBAL, we're likely off-main here
            final Config temp = new Config();
            temp.load(new ByteArrayInputStream(data));
            temp.addMissingOptions(globalFile);
        }
        else {
            final Config temp = new Config();
            temp.loadDefaults();
            temp.addMissingOptions(globalFile);
            map.put("config", Files.readAllBytes(globalFile.toPath()));
        }

        final File[] worldConfigFiles = configFolder.listFiles(
                (File file) -> file.isFile() && !file.getName().startsWith(".") && file.getName().toLowerCase(Locale.ROOT).endsWith(".yml"));
        if (worldConfigFiles != null) {
            Arrays.sort(worldConfigFiles, Comparator.comparing(File::getName));
            for (final File worldConfigFile : worldConfigFiles) {
                final String name = worldConfigFile.getName();
                if (name.equalsIgnoreCase(fileName) || name.equalsIgnoreCase(ConfigFile.CONFIG) || name.equalsIgnoreCase(ConfigFile.LANGUAGE)) {
                    continue;
                }

                final String rawWorldName = name.substring(0, name.length() - ".yml".length());
                final String worldKey = normalizeWorldKey(rawWorldName);
                if (worldKey.isEmpty() || worldKey.equals("config") || worldKey.equals("language")) {
                    continue;
                }

                map.put(rawWorldName, Files.readAllBytes(worldConfigFile.toPath()));
            }
        }

        return map;
    }

    static void loadFromDirectory(final File configFolder) throws IOException {
        applyParsedConfig(loadFiles(configFolder, ConfigFile.CONFIG));
    }

    // this should only be called on the main thread
    private static void parseConfig(final Map<String, byte[]> data) {
        if (!Bukkit.isPrimaryThread()) {
            // we call reloads asynchronously
            // for now this solution is good enough to ensure we only modify on the main thread
            final CompletableFuture<Void> complete = new CompletableFuture<>();
            final CompletableFuture<Void> shutdown = Consumer.databaseReloadShutdownSignal();

            Scheduler.runTask(CoreProtect.getInstance(), () -> {
                if (shutdown.isDone()) {
                    return;
                }
                try {
                    applyParsedConfig(data);
                }
                catch (final Throwable thr) {
                    if (thr instanceof ThreadDeath) {
                        throw (ThreadDeath) thr;
                    }
                    complete.completeExceptionally(thr);
                    return;
                }
                complete.complete(null);
            });

            CompletableFuture.anyOf(complete, shutdown).join();
            if (!complete.isDone()) {
                complete.cancel(false);
                throw new CancellationException("Configuration reload cancelled for shutdown");
            }
            complete.join();
            return;
        }

        applyParsedConfig(data);
    }

    static void applyParsedConfig(final Map<String, byte[]> data) {
        final Config newGlobal = new Config();
        // we need to load global first since it is used for config defaults
        final byte[] defaultData = data.get("config");
        if (defaultData != null) {
            try {
                newGlobal.load(new ByteArrayInputStream(defaultData));
            }
            catch (final IOException ex) {
                throw new RuntimeException(ex); // shouldn't happen
            }
        }
        else {
            newGlobal.loadDefaults();
        }

        final Map<String, Config> exactWorldConfigs = new HashMap<>();
        final Map<String, Config> worldConfigs = new HashMap<>();
        final List<Map.Entry<String, byte[]>> sortedEntries = new ArrayList<>(data.entrySet());
        sortedEntries.sort(Map.Entry.comparingByKey());
        for (final Map.Entry<String, byte[]> entry : sortedEntries) {
            final String rawWorldName = entry.getKey();
            final String worldName = normalizeWorldKey(rawWorldName);
            if (worldName.isEmpty() || worldName.equals("config")) {
                continue;
            }

            final byte[] fileData = entry.getValue();
            final Config config = new Config();
            config.setDefaults(newGlobal);

            try {
                config.load(new ByteArrayInputStream(fileData));
            }
            catch (final IOException ex) {
                throw new RuntimeException(ex); // shouldn't happen
            }

            exactWorldConfigs.put(rawWorldName, config);
            worldConfigs.putIfAbsent(worldName, config);
        }

        global = newGlobal;
        // Replace entries instead of clearing first, so a configured world never reads the global config mid reload
        EXACT_CONFIG_BY_WORLD_NAME.putAll(exactWorldConfigs);
        EXACT_CONFIG_BY_WORLD_NAME.keySet().retainAll(exactWorldConfigs.keySet());
        CONFIG_BY_WORLD_NAME.putAll(worldConfigs);
        CONFIG_BY_WORLD_NAME.keySet().retainAll(worldConfigs.keySet());
    }

    public void addMissingOptions(final File file) throws IOException {
        final boolean writeHeader = !file.exists() || file.length() == 0;
        StringBuilder additions = new StringBuilder();
        if (writeHeader) {
            additions.append(DEFAULT_FILE_HEADER).append(LINE_SEPARATOR);
        }

        for (Map.Entry<String, String> entry : DEFAULT_VALUES.entrySet()) {
            String key = entry.getKey();
            if (this.config.get(key) != null || key.equals("auto-purge") && VersionUtils.isCommunityEdition()) {
                continue;
            }

            String defaultValue = entry.getValue();
            if (key.equals("database-type") && !writeHeader) {
                defaultValue = this.getBoolean("use-mysql") ? "mysql" : "sqlite";
            }

            String[] header = HEADERS.get(key);
            if (header != null) {
                additions.append(LINE_SEPARATOR);
                for (String headerLine : header) {
                    additions.append(headerLine).append(LINE_SEPARATOR);
                }
            }

            additions.append(key).append(": ").append(defaultValue).append(LINE_SEPARATOR);
        }

        if (additions.length() > 0) {
            Files.writeString(file.toPath(), additions, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
