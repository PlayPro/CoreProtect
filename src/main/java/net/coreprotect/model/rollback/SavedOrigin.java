package net.coreprotect.model.rollback;

import java.lang.ref.WeakReference;
import java.util.Objects;

import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.zaxxer.hikari.HikariDataSource;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.services.CoreProtectRuntime;

public final class SavedOrigin {
    private final Object senderKey;
    private final String senderName;
    private final WeakReference<Player> playerRef;
    private final boolean wasOnlineAtCapture;
    private final long storeGeneration;
    private final boolean serverRunningAtCapture;
    private final CoreProtectRuntime capturedRuntime;
    private final boolean runtimeActiveAtCapture;
    private final long runtimeFenceGeneration;
    private final Object runtimeDatabaseHandle;
    private final Config configSnapshot;
    private final DatabaseType databaseType;
    private final String tablePrefix;
    private final HikariDataSource pool;
    private final String sqliteFile;
    private final String duckdbFile;

    private SavedOrigin(Object senderKey, String senderName, WeakReference<Player> playerRef, boolean wasOnlineAtCapture,
            long storeGeneration, boolean serverRunningAtCapture, CoreProtectRuntime capturedRuntime,
            boolean runtimeActiveAtCapture, long runtimeFenceGeneration, Object runtimeDatabaseHandle,
            Config configSnapshot, DatabaseType databaseType, String tablePrefix, HikariDataSource pool,
            String sqliteFile, String duckdbFile) {
        this.senderKey = senderKey;
        this.senderName = senderName;
        this.playerRef = playerRef;
        this.wasOnlineAtCapture = wasOnlineAtCapture;
        this.storeGeneration = storeGeneration;
        this.serverRunningAtCapture = serverRunningAtCapture;
        this.capturedRuntime = capturedRuntime;
        this.runtimeActiveAtCapture = runtimeActiveAtCapture;
        this.runtimeFenceGeneration = runtimeFenceGeneration;
        this.runtimeDatabaseHandle = runtimeDatabaseHandle;
        this.configSnapshot = configSnapshot;
        this.databaseType = databaseType;
        this.tablePrefix = tablePrefix;
        this.pool = pool;
        this.sqliteFile = sqliteFile;
        this.duckdbFile = duckdbFile;
    }

    public static SavedOrigin capture(CommandSender sender, long storeGeneration) {
        Object key = senderKey(sender);
        String name = sender != null ? sender.getName() : null;
        WeakReference<Player> playerRef = sender instanceof Player ? new WeakReference<>((Player) sender) : null;
        boolean online = sender instanceof Player && ((Player) sender).isOnline();
        CoreProtectRuntime runtime = CoreProtectRuntime.hasBoundActiveRuntime() ? CoreProtectRuntime.active() : null;
        boolean runtimeActive = runtime != null && !runtime.isShuttingDown() && !runtime.isAdmissionClosed();
        long fenceGeneration = runtime != null ? runtime.databaseFenceGeneration() : 0L;
        Object dbHandle = runtime != null ? runtime.databaseHandle() : null;
        return new SavedOrigin(
                key,
                name,
                playerRef,
                online,
                storeGeneration,
                ConfigHandler.serverRunning,
                runtime,
                runtimeActive,
                fenceGeneration,
                dbHandle,
                Config.getGlobal(),
                ConfigHandler.databaseType,
                ConfigHandler.prefix,
                ConfigHandler.hikariDataSource,
                ConfigHandler.sqlite,
                ConfigHandler.duckdb);
    }

    public Object senderKey() {
        return senderKey;
    }

    public String senderName() {
        return senderName;
    }

    public boolean isCurrent(CommandSender sender, SavedRollbackStore store) {
        if (sender == null || store == null || store.generation() != storeGeneration) {
            return false;
        }
        if (isRuntimeFenceBroken()) {
            return false;
        }
        if (serverRunningAtCapture && !ConfigHandler.serverRunning) {
            return false;
        }
        CoreProtectRuntime currentRuntime = CoreProtectRuntime.hasBoundActiveRuntime() ? CoreProtectRuntime.active() : null;
        if (capturedRuntime != null) {
            if (currentRuntime != capturedRuntime) {
                return false;
            }
            if (runtimeActiveAtCapture && (capturedRuntime.isShuttingDown() || capturedRuntime.isAdmissionClosed())) {
                return false;
            }
            if (capturedRuntime.databaseFenceGeneration() != runtimeFenceGeneration
                    || capturedRuntime.databaseHandle() != runtimeDatabaseHandle) {
                return false;
            }
        }
        else if (currentRuntime != null && (currentRuntime.isShuttingDown() || currentRuntime.isAdmissionClosed())) {
            return false;
        }
        if (Config.getGlobal() != configSnapshot
                || ConfigHandler.databaseType != databaseType
                || !Objects.equals(ConfigHandler.prefix, tablePrefix)
                || ConfigHandler.hikariDataSource != pool
                || !Objects.equals(ConfigHandler.sqlite, sqliteFile)
                || !Objects.equals(ConfigHandler.duckdb, duckdbFile)) {
            return false;
        }
        return matchesSender(sender);
    }

    public static boolean isRuntimeFenceBroken() {
        if (ConfigHandler.converterRunning
                || ConfigHandler.migrationRunning
                || ConfigHandler.purgeRunning
                || Consumer.isDatabaseReloadRunning()) {
            return true;
        }
        if (CoreProtectRuntime.hasBoundActiveRuntime()) {
            CoreProtectRuntime runtime = CoreProtectRuntime.active();
            return runtime.isShuttingDown() || runtime.isAdmissionClosed();
        }
        return false;
    }

    private boolean matchesSender(CommandSender sender) {
        if (senderKey instanceof PlayerConnectionKey) {
            if (!(sender instanceof Player)) {
                return false;
            }
            Player player = (Player) sender;
            if (playerRef == null || playerRef.get() != player) {
                return false;
            }
            return !wasOnlineAtCapture || player.isOnline();
        }
        if (senderKey instanceof BlockSenderKey) {
            if (!(sender instanceof BlockCommandSender)) {
                return false;
            }
            return Objects.equals(senderKey, senderKey(sender));
        }
        if (sender instanceof Player || sender instanceof BlockCommandSender) {
            return false;
        }
        return Objects.equals(senderKey, senderName(sender));
    }

    public static Object senderKey(CommandSender sender) {
        if (sender == null) {
            return null;
        }
        if (sender instanceof Player) {
            return new PlayerConnectionKey((Player) sender);
        }
        if (sender instanceof BlockCommandSender) {
            Block block = ((BlockCommandSender) sender).getBlock();
            if (block != null) {
                World world = block.getWorld();
                Object worldKey = world != null
                        ? (world.getUID() != null ? world.getUID() : (world.getName() != null ? world.getName() : new IdentityKey(world)))
                        : null;
                return new BlockSenderKey(worldKey, block.getX(), block.getY(), block.getZ());
            }
        }
        return senderName(sender);
    }

    private static String senderName(CommandSender sender) {
        String name = sender.getName();
        return name == null ? "" : name;
    }

    public static final class PlayerConnectionKey {
        private final WeakReference<Player> playerRef;
        private final int identityHash;

        public PlayerConnectionKey(Player player) {
            this.playerRef = new WeakReference<>(player);
            this.identityHash = System.identityHashCode(player);
        }

        public boolean isCleared() {
            return playerRef.get() == null;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof PlayerConnectionKey)) {
                return false;
            }
            Player self = playerRef.get();
            Player other = ((PlayerConnectionKey) obj).playerRef.get();
            return self != null && self == other;
        }

        @Override
        public int hashCode() {
            return identityHash;
        }
    }

    private static final class BlockSenderKey {
        private final Object worldKey;
        private final int x;
        private final int y;
        private final int z;

        private BlockSenderKey(Object worldKey, int x, int y, int z) {
            this.worldKey = worldKey;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof BlockSenderKey)) {
                return false;
            }
            BlockSenderKey other = (BlockSenderKey) obj;
            return x == other.x && y == other.y && z == other.z && Objects.equals(worldKey, other.worldKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(worldKey, x, y, z);
        }
    }

    private static final class IdentityKey {
        private final Object target;
        private final int hash;

        private IdentityKey(Object target) {
            this.target = target;
            this.hash = System.identityHashCode(target);
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof IdentityKey && this.target == ((IdentityKey) obj).target;
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
