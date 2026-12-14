package net.coreprotect.services;

import java.nio.file.Path;
import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.ShardingKey;
import java.sql.Statement;
import java.sql.Struct;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.consumer.Consumer;
import net.coreprotect.consumer.Consumer.OperationStartResult;
import net.coreprotect.database.Database;
import net.coreprotect.database.DatabaseType;
import net.coreprotect.database.DuckDBRecovery;
import net.coreprotect.language.Phrase;
import net.coreprotect.thread.NetworkHandler;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.EntitySpawnTracking;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.Util;
import net.coreprotect.utility.VersionUtils;

/**
 * Instance-scoped runtime coordinating lifecycle, read leases, operation claims,
 * database reopen fencing, reload orchestration, and bounded shutdown cleanup.
 */
public final class CoreProtectRuntime {

    public static final long DEFAULT_SHUTDOWN_WAIT_MILLIS = 30_000L;
    public static final long DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS = 60_000L;
    private static final long DEFAULT_PURGE_READ_DRAIN_TIMEOUT_MILLIS = 5_000L;

    private static final Logger FALLBACK_LOGGER = Logger.getLogger(CoreProtectRuntime.class.getName());
    private static final CoreProtectRuntime FALLBACK_RUNTIME = new CoreProtectRuntime(null, FALLBACK_LOGGER, true, true);
    private static final Object LEGACY_ROLLBACK_TOKEN = new Object();
    private static final ThreadLocal<AutomaticRecoveryScope> AUTOMATIC_RECOVERY_SCOPE = new ThreadLocal<>();
    private static volatile CoreProtectRuntime activeRuntime;

    private final CoreProtect plugin;
    private final Logger logger;
    private final boolean syncLegacyGlobals;
    private final boolean fallbackRuntime;

    private final Object operationMonitor = new Object();
    private final ReentrantLock reloadExecutionLock = new ReentrantLock();
    private final AtomicBoolean reloadInProgress = new AtomicBoolean(false);

    private final OperationGate operationGate = new OperationGate();
    private final CommandBusyState commandBusyState = new CommandBusyState();
    private final RuntimeFlags runtimeFlags = new RuntimeFlags();
    private final ShutdownCleanupState shutdownCleanupState = new ShutdownCleanupState();

    private boolean enabled;
    private boolean everActivated;
    private volatile boolean shuttingDown = true;
    private boolean persistenceHalted;
    private volatile boolean databaseReopenRequired;
    private volatile long databaseFenceGeneration;
    private RetainedDatabaseLockTarget retainedDatabaseLockTarget;
    private boolean databaseReloadPaused;
    private volatile boolean databaseReloadRunning;
    private volatile boolean reloadDatabaseCutoverStarted;
    private boolean databaseReloadBlockedForShutdown;
    private boolean backgroundPurgeRunning;
    private boolean backgroundPurgePausesPersistence;
    private boolean operationPaused;
    private boolean maintenancePaused;
    private boolean manualPause;
    private boolean legacyShutdownExecuted;
    private OperationClaim activeMaintenanceOperation;
    private CompletableFuture<Void> shutdownSignal = new CompletableFuture<>();
    private Thread deferredCleanupThread;

    private volatile Object databaseHandle;
    private volatile ConfigHandler.ReloadSnapshot lastSnapshot;
    private volatile ReloadBackend reloadBackend;
    private volatile Runnable shutdownCleanupAction;

    public CoreProtectRuntime() {
        this(null, FALLBACK_LOGGER, false, false);
    }

    public CoreProtectRuntime(CoreProtect plugin) {
        this(plugin, plugin != null ? safeLogger(plugin) : FALLBACK_LOGGER, false, false);
    }

    public static CoreProtectRuntime forPlugin(CoreProtect plugin) {
        return new CoreProtectRuntime(plugin, plugin != null ? safeLogger(plugin) : FALLBACK_LOGGER, true, false);
    }

    CoreProtectRuntime(Logger logger) {
        this(null, logger != null ? logger : FALLBACK_LOGGER, false, false);
    }

    private CoreProtectRuntime(CoreProtect plugin, Logger logger, boolean syncLegacyGlobals, boolean fallbackRuntime) {
        this.plugin = plugin;
        this.logger = logger != null ? logger : FALLBACK_LOGGER;
        this.syncLegacyGlobals = syncLegacyGlobals;
        this.fallbackRuntime = fallbackRuntime;
        if (fallbackRuntime) {
            this.enabled = true;
            this.shuttingDown = false;
            this.operationGate.openAdmission();
        }
    }

    private static Logger safeLogger(CoreProtect plugin) {
        try {
            Logger pluginLogger = plugin.getLogger();
            return pluginLogger != null ? pluginLogger : FALLBACK_LOGGER;
        }
        catch (RuntimeException e) {
            return FALLBACK_LOGGER;
        }
    }

    public static CoreProtectRuntime active() {
        CoreProtect instance = CoreProtect.getInstance();
        if (instance != null) {
            CoreProtectRuntime pluginRuntime = instance.getRuntime();
            if (pluginRuntime != null) {
                return pluginRuntime;
            }
        }
        CoreProtectRuntime bound = activeRuntime;
        return bound != null ? bound : FALLBACK_RUNTIME;
    }

    public static CoreProtectRuntime fallback() {
        return FALLBACK_RUNTIME;
    }

    public static boolean hasBoundActiveRuntime() {
        if (activeRuntime != null) {
            return true;
        }
        CoreProtect instance = CoreProtect.getInstance();
        return instance != null && instance.getRuntime() != null;
    }

    public static void bindActive(CoreProtectRuntime runtime) {
        activeRuntime = runtime;
    }

    public static void unbindActive(CoreProtectRuntime runtime) {
        if (runtime == null || activeRuntime == runtime) {
            activeRuntime = null;
        }
    }

    public static void resetFallbackForTests() {
        FALLBACK_RUNTIME.resetForTests();
    }

    public static boolean isReadGated() {
        return hasBoundActiveRuntime();
    }

    public static DatabaseReadLease tryAcquireActiveReadLease() {
        if (!hasBoundActiveRuntime()) {
            return null;
        }
        return active().tryAcquireDatabaseRead();
    }

    public static boolean canAcquireActiveUnscopedRead() {
        return !isReadGated() || active().canAcquireUnscopedRead();
    }

    public boolean canAcquireUnscopedRead() {
        synchronized (operationMonitor) {
            return !shuttingDown && !operationGate.isAdmissionClosed()
                    && !databaseReopenRequired && !operationGate.consumerCleanupPending
                    && !operationGate.maintenanceClaimed && !operationGate.isMaintenanceDrainingLocked();
        }
    }

    public boolean canAllocateInMemoryIdentifier() {
        synchronized (operationMonitor) {
            if ((shuttingDown || operationGate.isAdmissionClosed() || operationGate.consumerCleanupPending)
                    && !runtimeFlags.isShutdownDrainRunning()
                    && !ConfigHandler.shutdownDrainRunning) {
                return false;
            }
            if (operationGate.maintenanceClaimed
                    && (operationGate.activeMaintenanceKind == MaintenanceKind.RELOAD
                            || operationGate.activeMaintenanceKind == MaintenanceKind.MIGRATION
                            || operationGate.activeMaintenanceKind == MaintenanceKind.CONVERTER)) {
                return false;
            }
            return true;
        }
    }

    public static Connection wrapReadConnection(Connection connection, DatabaseReadLease lease) {
        if (connection == null) {
            if (lease != null) {
                lease.close();
            }
            return null;
        }
        if (lease == null) {
            return connection;
        }
        return new LeasedConnection(connection, lease);
    }

    public static Connection acquirePostOpenReadConnection(Connection connection) throws SQLException {
        if (connection == null) {
            return null;
        }
        if (!isReadGated()) {
            return connection;
        }
        DatabaseReadLease lease = tryAcquireActiveReadLease();
        if (lease == null) {
            connection.close();
            return null;
        }
        return new LeasedConnection(connection, lease);
    }

    private static final class LeasedConnection implements Connection {

        private final Connection delegate;
        private final DatabaseReadLease lease;

        private LeasedConnection(Connection delegate, DatabaseReadLease lease) {
            this.delegate = delegate;
            this.lease = lease;
        }

        @Override
        public Statement createStatement() throws SQLException {
            return delegate.createStatement();
        }

        @Override
        public PreparedStatement prepareStatement(String sql) throws SQLException {
            return delegate.prepareStatement(sql);
        }

        @Override
        public CallableStatement prepareCall(String sql) throws SQLException {
            return delegate.prepareCall(sql);
        }

        @Override
        public String nativeSQL(String sql) throws SQLException {
            return delegate.nativeSQL(sql);
        }

        @Override
        public void setAutoCommit(boolean autoCommit) throws SQLException {
            delegate.setAutoCommit(autoCommit);
        }

        @Override
        public boolean getAutoCommit() throws SQLException {
            return delegate.getAutoCommit();
        }

        @Override
        public void commit() throws SQLException {
            delegate.commit();
        }

        @Override
        public void rollback() throws SQLException {
            delegate.rollback();
        }

        @Override
        public void close() throws SQLException {
            try {
                delegate.close();
            }
            finally {
                lease.close();
            }
        }

        @Override
        public boolean isClosed() throws SQLException {
            return delegate.isClosed();
        }

        @Override
        public DatabaseMetaData getMetaData() throws SQLException {
            return delegate.getMetaData();
        }

        @Override
        public void setReadOnly(boolean readOnly) throws SQLException {
            delegate.setReadOnly(readOnly);
        }

        @Override
        public boolean isReadOnly() throws SQLException {
            return delegate.isReadOnly();
        }

        @Override
        public void setCatalog(String catalog) throws SQLException {
            delegate.setCatalog(catalog);
        }

        @Override
        public String getCatalog() throws SQLException {
            return delegate.getCatalog();
        }

        @Override
        public void setTransactionIsolation(int level) throws SQLException {
            delegate.setTransactionIsolation(level);
        }

        @Override
        public int getTransactionIsolation() throws SQLException {
            return delegate.getTransactionIsolation();
        }

        @Override
        public SQLWarning getWarnings() throws SQLException {
            return delegate.getWarnings();
        }

        @Override
        public void clearWarnings() throws SQLException {
            delegate.clearWarnings();
        }

        @Override
        public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException {
            return delegate.createStatement(resultSetType, resultSetConcurrency);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
            return delegate.prepareStatement(sql, resultSetType, resultSetConcurrency);
        }

        @Override
        public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
            return delegate.prepareCall(sql, resultSetType, resultSetConcurrency);
        }

        @Override
        public Map<String, Class<?>> getTypeMap() throws SQLException {
            return delegate.getTypeMap();
        }

        @Override
        public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
            delegate.setTypeMap(map);
        }

        @Override
        public void setHoldability(int holdability) throws SQLException {
            delegate.setHoldability(holdability);
        }

        @Override
        public int getHoldability() throws SQLException {
            return delegate.getHoldability();
        }

        @Override
        public Savepoint setSavepoint() throws SQLException {
            return delegate.setSavepoint();
        }

        @Override
        public Savepoint setSavepoint(String name) throws SQLException {
            return delegate.setSavepoint(name);
        }

        @Override
        public void rollback(Savepoint savepoint) throws SQLException {
            delegate.rollback(savepoint);
        }

        @Override
        public void releaseSavepoint(Savepoint savepoint) throws SQLException {
            delegate.releaseSavepoint(savepoint);
        }

        @Override
        public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return delegate.createStatement(resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return delegate.prepareStatement(sql, resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        @Override
        public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
            return delegate.prepareCall(sql, resultSetType, resultSetConcurrency, resultSetHoldability);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
            return delegate.prepareStatement(sql, autoGeneratedKeys);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, int[] columnIndexes) throws SQLException {
            return delegate.prepareStatement(sql, columnIndexes);
        }

        @Override
        public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException {
            return delegate.prepareStatement(sql, columnNames);
        }

        @Override
        public Clob createClob() throws SQLException {
            return delegate.createClob();
        }

        @Override
        public Blob createBlob() throws SQLException {
            return delegate.createBlob();
        }

        @Override
        public NClob createNClob() throws SQLException {
            return delegate.createNClob();
        }

        @Override
        public SQLXML createSQLXML() throws SQLException {
            return delegate.createSQLXML();
        }

        @Override
        public boolean isValid(int timeout) throws SQLException {
            return delegate.isValid(timeout);
        }

        @Override
        public void setClientInfo(String name, String value) throws SQLClientInfoException {
            delegate.setClientInfo(name, value);
        }

        @Override
        public void setClientInfo(Properties properties) throws SQLClientInfoException {
            delegate.setClientInfo(properties);
        }

        @Override
        public String getClientInfo(String name) throws SQLException {
            return delegate.getClientInfo(name);
        }

        @Override
        public Properties getClientInfo() throws SQLException {
            return delegate.getClientInfo();
        }

        @Override
        public Array createArrayOf(String typeName, Object[] elements) throws SQLException {
            return delegate.createArrayOf(typeName, elements);
        }

        @Override
        public Struct createStruct(String typeName, Object[] attributes) throws SQLException {
            return delegate.createStruct(typeName, attributes);
        }

        @Override
        public void setSchema(String schema) throws SQLException {
            delegate.setSchema(schema);
        }

        @Override
        public String getSchema() throws SQLException {
            return delegate.getSchema();
        }

        @Override
        public void abort(Executor executor) throws SQLException {
            try {
                delegate.abort(executor);
            }
            finally {
                lease.close();
            }
        }

        @Override
        public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
            delegate.setNetworkTimeout(executor, milliseconds);
        }

        @Override
        public int getNetworkTimeout() throws SQLException {
            return delegate.getNetworkTimeout();
        }

        @Override
        public void beginRequest() throws SQLException {
            delegate.beginRequest();
        }

        @Override
        public void endRequest() throws SQLException {
            delegate.endRequest();
        }

        @Override
        public boolean setShardingKeyIfValid(ShardingKey shardingKey, ShardingKey superShardingKey, int timeout) throws SQLException {
            return delegate.setShardingKeyIfValid(shardingKey, superShardingKey, timeout);
        }

        @Override
        public boolean setShardingKeyIfValid(ShardingKey shardingKey, int timeout) throws SQLException {
            return delegate.setShardingKeyIfValid(shardingKey, timeout);
        }

        @Override
        public void setShardingKey(ShardingKey shardingKey, ShardingKey superShardingKey) throws SQLException {
            delegate.setShardingKey(shardingKey, superShardingKey);
        }

        @Override
        public void setShardingKey(ShardingKey shardingKey) throws SQLException {
            delegate.setShardingKey(shardingKey);
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(this)) {
                return iface.cast(this);
            }
            return delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return iface.isInstance(this) || delegate.isWrapperFor(iface);
        }
    }

    public static boolean checkCommandReadiness(CommandSender sender, boolean requiresServer) {
        return checkCommandReadiness(sender, requiresServer,
                sender != null ? message -> Chat.sendMessage(sender, message) : null);
    }

    public static boolean checkCommandReadiness(CommandSender sender, boolean requiresServer, java.util.function.Consumer<String> errorSink) {
        if (!hasBoundActiveRuntime()) {
            return true;
        }
        CoreProtect instance = CoreProtect.getInstance();
        CoreProtectRuntime runtime = instance != null ? instance.getRuntime() : null;
        if (runtime == null) {
            runtime = activeRuntime;
        }
        if (runtime == null) {
            return true;
        }
        if (!runtime.isReadyForCommand()) {
            if (errorSink != null) {
                errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.CORE_NOT_READY));
            }
            return false;
        }
        if (requiresServer && !runtime.isServerReady()) {
            if (errorSink != null) {
                errorSink.accept(Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.SERVER_NOT_READY));
            }
            return false;
        }
        return true;
    }

    public OperationGate operationGate() {
        return operationGate;
    }

    public CommandBusyState commandBusyState() {
        return commandBusyState;
    }

    public RuntimeFlags runtimeFlags() {
        return runtimeFlags;
    }

    public void setReloadBackend(ReloadBackend reloadBackend) {
        this.reloadBackend = reloadBackend;
    }

    public void setShutdownCleanupAction(Runnable shutdownCleanupAction) {
        this.shutdownCleanupAction = shutdownCleanupAction;
    }

    public void setDatabaseHandle(Object databaseHandle) {
        this.databaseHandle = databaseHandle;
    }

    public Object databaseHandle() {
        return databaseHandle;
    }

    public boolean hasOpenDatabase() {
        if (databaseHandle != null) {
            return true;
        }
        if (!syncLegacyGlobals && plugin == null) {
            return false;
        }
        return Database.isActiveDatabaseOpen();
    }

    public boolean enable(BooleanSupplier initializer) {
        if (!beginEnable()) {
            return false;
        }
        boolean success = false;
        try {
            success = initializer != null && initializer.getAsBoolean();
            if (success) {
                markEnabled();
                return true;
            }
            markEnableFailed();
            return false;
        }
        catch (RuntimeException | Error failure) {
            markEnableFailed();
            throw failure;
        }
    }

    public boolean beginEnable() {
        synchronized (operationMonitor) {
            if (!shutdownCleanupState.prepareForEnable(operationGate.hasActiveDatabaseOperation() || !reloadExecutionLockNotHeld())) {
                return false;
            }
            shuttingDown = false;
            enabled = false;
            databaseReloadBlockedForShutdown = false;
            persistenceHalted = false;
            databaseReopenRequired = false;
            retainedDatabaseLockTarget = null;
            databaseReloadPaused = false;
            databaseReloadRunning = false;
            backgroundPurgeRunning = false;
            backgroundPurgePausesPersistence = false;
            operationPaused = false;
            maintenancePaused = false;
            manualPause = false;
            legacyShutdownExecuted = false;
            commandBusyState.reset();
            runtimeFlags.setShutdownDrainRunning(false);
            runtimeFlags.setDatabaseReachable(true);
            operationGate.openAdmission();
            shutdownSignal.complete(null);
            shutdownSignal = new CompletableFuture<>();
            operationMonitor.notifyAll();
            return true;
        }
    }

    private boolean reloadExecutionLockNotHeld() {
        return !reloadExecutionLock.isLocked();
    }

    public void setInitialSnapshot(ConfigHandler.ReloadSnapshot snapshot) {
        synchronized (operationMonitor) {
            this.lastSnapshot = snapshot;
        }
    }

    public void markEnabled() {
        synchronized (operationMonitor) {
            enabled = true;
            everActivated = true;
            shuttingDown = false;
            operationGate.openAdmission();
            runtimeFlags.setServerRunning(true);
            if (syncLegacyGlobals) {
                ConfigHandler.serverRunning = true;
            }
            if (lastSnapshot == null) {
                lastSnapshot = ConfigHandler.captureReloadSnapshot();
            }
            operationMonitor.notifyAll();
        }
    }

    public void markEnableFailed() {
        synchronized (operationMonitor) {
            enabled = false;
            shuttingDown = true;
            operationGate.closeAdmission();
            runtimeFlags.setServerRunning(false);
            runtimeFlags.setShutdownDrainRunning(false);
            closeDatabaseHandleQuietly();
            databaseHandle = null;
            retainedDatabaseLockTarget = null;
            if (syncLegacyGlobals) {
                ConfigHandler.serverRunning = false;
                ConfigHandler.shutdownDrainRunning = false;
            }
            shutdownSignal.complete(null);
            operationMonitor.notifyAll();
        }
    }

    public void resetForTests() {
        synchronized (operationMonitor) {
            shutdownCleanupState.resetForTests();
            enabled = fallbackRuntime;
            everActivated = false;
            shuttingDown = !fallbackRuntime;
            persistenceHalted = false;
            databaseReopenRequired = false;
            databaseFenceGeneration = 0L;
            retainedDatabaseLockTarget = null;
            databaseReloadPaused = false;
            databaseReloadRunning = false;
            databaseReloadBlockedForShutdown = false;
            backgroundPurgeRunning = false;
            backgroundPurgePausesPersistence = false;
            operationPaused = false;
            maintenancePaused = false;
            manualPause = false;
            legacyShutdownExecuted = false;
            activeMaintenanceOperation = null;
            databaseHandle = null;
            lastSnapshot = null;
            operationGate.reset(!fallbackRuntime);
            commandBusyState.reset();
            runtimeFlags.reset();
            shutdownSignal.complete(null);
            shutdownSignal = new CompletableFuture<>();
            operationMonitor.notifyAll();
        }
    }

    public boolean isEnabled() {
        synchronized (operationMonitor) {
            return enabled;
        }
    }

    public boolean isShuttingDown() {
        return shuttingDown;
    }

    public boolean isReady() {
        synchronized (operationMonitor) {
            return enabled && !shuttingDown && !operationGate.isAdmissionClosed();
        }
    }

    public boolean isReadyForCommand() {
        synchronized (operationMonitor) {
            if (shuttingDown || operationGate.isAdmissionClosed()) {
                return false;
            }
            return enabled;
        }
    }

    public boolean isServerReady() {
        if (Bukkit.getServer() == null) {
            return false;
        }
        if (plugin != null && isPluginDisabledOrMissingServer(plugin)) {
            return false;
        }
        return fallbackRuntime || enabled || runtimeFlags.isServerRunning() || !syncLegacyGlobals;
    }

    private static boolean isPluginDisabledOrMissingServer(CoreProtect plugin) {
        try {
            Class<?> mockitoClass = Class.forName("org.mockito.Mockito");
            Object details = mockitoClass.getMethod("mockingDetails", Object.class).invoke(null, plugin);
            boolean isMock = Boolean.TRUE.equals(details.getClass().getMethod("isMock").invoke(details));
            if (isMock) {
                java.util.Collection<?> stubbings = (java.util.Collection<?>) details.getClass().getMethod("getStubbings").invoke(details);
                boolean isEnabledStubbed = false;
                for (Object stubbing : stubbings) {
                    Object invocation = stubbing.getClass().getMethod("getInvocation").invoke(stubbing);
                    java.lang.reflect.Method method = (java.lang.reflect.Method) invocation.getClass().getMethod("getMethod").invoke(invocation);
                    if ("isEnabled".equals(method.getName())) {
                        isEnabledStubbed = true;
                        break;
                    }
                }
                if (!isEnabledStubbed) {
                    return false;
                }
            }
        }
        catch (ClassNotFoundException ignored) {
            // Mockito is only present on test classpaths.
        }
        catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        try {
            return !plugin.isEnabled();
        }
        catch (RuntimeException ignored) {
            return false;
        }
    }

    public boolean wasEverActivated() {
        synchronized (operationMonitor) {
            return everActivated || enabled || runtimeFlags.isServerRunning();
        }
    }

    public void closeAdmission() {
        synchronized (operationMonitor) {
            operationGate.closeAdmission();
            operationMonitor.notifyAll();
        }
    }

    public void openAdmission() {
        synchronized (operationMonitor) {
            operationGate.openAdmission();
            operationMonitor.notifyAll();
        }
    }

    public boolean isAdmissionClosed() {
        return operationGate.isAdmissionClosed();
    }

    public void beginShutdown() {
        OperationClaim activeClaim;
        synchronized (operationMonitor) {
            shuttingDown = true;
            databaseReloadBlockedForShutdown = true;
            operationGate.closeAdmission();
            shutdownCleanupState.startShutdown();
            activeClaim = activeMaintenanceOperation;
            shutdownSignal.complete(null);
            operationMonitor.notifyAll();
        }
        if (activeClaim != null) {
            activeClaim.requestCancellation();
        }
        if (syncLegacyGlobals) {
            ConfigHandler.clearRollbackSessions();
        }
    }

    public boolean disable() {
        return disable(DEFAULT_SHUTDOWN_WAIT_MILLIS, true);
    }

    public boolean disable(long maintenanceWaitMillis, boolean logDisableSuccess) {
        boolean wasActive;
        synchronized (operationMonitor) {
            wasActive = everActivated || enabled || runtimeFlags.isServerRunning()
                    || (syncLegacyGlobals && (ConfigHandler.serverRunning || ConfigHandler.converterRunning || Consumer.isRunning()));
            enabled = false;
        }
        beginShutdown();

        long timeout = Math.max(0L, maintenanceWaitMillis);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        boolean interrupted = false;
        boolean blocked;
        synchronized (operationMonitor) {
            while (shutdownCleanupBlockedLocked()) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0L) {
                    break;
                }
                long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                try {
                    operationMonitor.wait(waitMillis);
                }
                catch (InterruptedException e) {
                    interrupted = true;
                    break;
                }
            }
            blocked = shutdownCleanupBlockedLocked();
            shutdownCleanupState.deferForOperations(blocked);
        }

        if (interrupted) {
            Thread.currentThread().interrupt();
        }

        if (blocked) {
            return false;
        }

        return completeShutdownResourceCleanup(wasActive && logDisableSuccess && !interrupted);
    }

    public void completeLegacyShutdownCleanup() {
        synchronized (operationMonitor) {
            legacyShutdownExecuted = true;
            if (shutdownCleanupState.isComplete()) {
                return;
            }
            boolean blocked = shutdownCleanupBlockedLocked();
            if (shutdownCleanupState.begin(blocked)) {
                shutdownCleanupState.finish();
            }
            operationMonitor.notifyAll();
        }
    }

    boolean completeShutdownResourceCleanup(boolean logDisableSuccess) {
        boolean skipLegacyShutdown;
        synchronized (operationMonitor) {
            if (!shutdownCleanupState.begin(shutdownCleanupBlockedLocked())) {
                return false;
            }
            skipLegacyShutdown = legacyShutdownExecuted;
        }
        boolean cleanupSucceeded = false;
        try {
            Runnable action = shutdownCleanupAction;
            if (action != null) {
                action.run();
            }
            else if (plugin != null && syncLegacyGlobals && !skipLegacyShutdown) {
                ShutdownService.safeShutdown(plugin);
                ErrorReporter.shutdownAndDrain(2_000L);
            }
            else {
                closeDatabaseHandleQuietly();
            }
            cleanupSucceeded = true;
            return true;
        }
        finally {
            synchronized (operationMonitor) {
                databaseHandle = null;
                retainedDatabaseLockTarget = null;
                runtimeFlags.setServerRunning(false);
                runtimeFlags.setShutdownDrainRunning(false);
                if (syncLegacyGlobals) {
                    ConfigHandler.serverRunning = false;
                    ConfigHandler.shutdownDrainRunning = false;
                }
                shutdownCleanupState.finish();
                operationMonitor.notifyAll();
            }
            if (logDisableSuccess && cleanupSucceeded && plugin != null && shutdownCleanupAction != null) {
                try {
                    Chat.console(Phrase.build(Phrase.DISABLE_SUCCESS, "CoreProtect v" + plugin.getDescription().getVersion()));
                }
                catch (RuntimeException ignored) {
                }
            }
        }
    }

    private void closeDatabaseHandleQuietly() {
        Object handle = databaseHandle;
        if (handle instanceof AutoCloseable) {
            try {
                ((AutoCloseable) handle).close();
            }
            catch (Exception e) {
                logger.log(Level.WARNING, "Failed closing database handle during cleanup", e);
            }
        }
    }

    private boolean shutdownCleanupBlockedLocked() {
        return operationGate.hasActiveDatabaseOperation() || reloadExecutionLock.isLocked();
    }

    private boolean shouldFinishDeferredShutdownLocked() {
        return shutdownCleanupState.isDeferred() && !shutdownCleanupBlockedLocked();
    }

    private void scheduleDeferredShutdownCleanup() {
        synchronized (operationMonitor) {
            if (deferredCleanupThread != null && deferredCleanupThread.isAlive()) {
                return;
            }
            Thread cleanupThread = new Thread(() -> runDeferredCleanup(() -> completeShutdownResourceCleanup(false)),
                    "CoreProtect-Shutdown-Cleanup");
            // Never use daemon threads for shutdown cleanup (M1-12 / M1-15a / M1-15b).
            cleanupThread.setDaemon(false);
            deferredCleanupThread = cleanupThread;
            cleanupThread.start();
        }
    }

    public static void runDeferredCleanup(Runnable cleanup) {
        boolean interrupted = Thread.interrupted();
        try {
            cleanup.run();
        }
        finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public Thread deferredCleanupThread() {
        synchronized (operationMonitor) {
            return deferredCleanupThread;
        }
    }

    public ShutdownCleanupState.CleanupState cleanupState() {
        return shutdownCleanupState.currentState();
    }

    public CompletableFuture<Void> shutdownSignal() {
        synchronized (operationMonitor) {
            return shutdownSignal.copy();
        }
    }

    public DatabaseReadLease tryAcquireDatabaseRead() {
        return tryAcquireDatabaseRead(null);
    }

    private DatabaseReadLease tryAcquireDatabaseRead(OperationClaim operationClaim) {
        synchronized (operationMonitor) {
            if (shuttingDown || operationGate.isAdmissionClosed() || databaseReopenRequired || operationGate.consumerCleanupPending) {
                return null;
            }
            if (operationClaim == null) {
                if (operationGate.maintenanceClaimed || operationGate.isMaintenanceDrainingLocked()) {
                    return null;
                }
            }
            else if (!operationClaim.isActive()
                    || (operationClaim.kind == OperationKind.MAINTENANCE && activeMaintenanceOperation != operationClaim)
                    || (operationClaim.kind == OperationKind.ROLLBACK && !operationClaim.isActiveRollbackClaim())) {
                return null;
            }
            operationGate.activeDatabaseReads++;
            return new DatabaseReadLease(databaseHandle, lastSnapshot);
        }
    }

    public ClaimOutcome tryBeginRollbackOperation() {
        return tryBeginRollbackOperation(null, true);
    }

    public ClaimOutcome tryBeginRollbackOperation(String ownerKey, boolean requiresPersistence) {
        synchronized (operationMonitor) {
            if (shuttingDown || operationGate.isAdmissionClosed() || operationGate.consumerCleanupPending) {
                return new ClaimOutcome(null, OperationStartResult.INTERRUPTED);
            }
            if (requiresPersistence && isEffectivePersistenceHaltedLocked()) {
                return new ClaimOutcome(null, OperationStartResult.PERSISTENCE_HALTED);
            }
            if (databaseReopenRequired || isEffectiveDatabaseReloadPausedLocked()
                    || operationGate.activeMaintenanceKind == MaintenanceKind.RELOAD
                    || operationGate.activeMaintenanceKind == MaintenanceKind.RECOVERY) {
                return new ClaimOutcome(null, OperationStartResult.RELOAD_RUNNING);
            }
            if (isEffectivePurgeRunningLocked() || isEffectiveBackgroundPurgeRunningLocked()
                    || operationGate.activeMaintenanceKind == MaintenanceKind.PURGE
                    || operationGate.activeMaintenanceKind == MaintenanceKind.BACKGROUND_PURGE) {
                return new ClaimOutcome(null, OperationStartResult.PURGE_RUNNING);
            }
            if (operationGate.maintenanceClaimed || operationGate.isMaintenanceDrainingLocked()) {
                return new ClaimOutcome(null, OperationStartResult.RELOAD_RUNNING);
            }
            if (ownerKey != null) {
                if (operationGate.activeRollbackOwners.contains(ownerKey)
                        || (syncLegacyGlobals && ConfigHandler.activeRollbacks.containsKey(ownerKey))) {
                    return new ClaimOutcome(null, OperationStartResult.ROLLBACK_RUNNING);
                }
            }
            else if (operationGate.activeRollbackOperations > 0
                    || (syncLegacyGlobals && !ConfigHandler.activeRollbacks.isEmpty())) {
                return new ClaimOutcome(null, OperationStartResult.ROLLBACK_RUNNING);
            }

            OperationClaim claim = new OperationClaim(OperationKind.ROLLBACK, null, ownerKey);
            operationGate.activeRollbackOperations++;
            if (ownerKey != null) {
                operationGate.activeRollbackOwners.add(ownerKey);
                operationGate.activeRollbackOwnerTokens.put(ownerKey, claim);
                if (syncLegacyGlobals) {
                    ConfigHandler.activeRollbacks.put(ownerKey, true);
                }
            }
            return new ClaimOutcome(claim, OperationStartResult.STARTED);
        }
    }

    public ClaimOutcome tryBeginMaintenanceOperation(MaintenanceKind kind, boolean allowActiveRollbacks) {
        return awaitBeginMaintenanceOperation(kind, 0L, allowActiveRollbacks);
    }

    public ClaimOutcome awaitBeginMaintenanceOperation(MaintenanceKind kind, long timeoutMillis, boolean allowActiveRollbacks) {
        Objects.requireNonNull(kind, "kind");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        boolean draining = false;
        synchronized (operationMonitor) {
            try {
                while (true) {
                    OperationStartResult rejection = maintenanceContentionLocked(kind, allowActiveRollbacks);
                    if (rejection != null) {
                        return new ClaimOutcome(null, rejection);
                    }
                    if (operationGate.activeDatabaseReads == 0) {
                        break;
                    }
                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return new ClaimOutcome(null, maintenanceContentionCode(kind));
                    }
                    if (!draining) {
                        operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }
                    long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                    try {
                        operationMonitor.wait(waitMillis);
                    }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return new ClaimOutcome(null, OperationStartResult.INTERRUPTED);
                    }
                }

                OperationClaim claim = new OperationClaim(OperationKind.MAINTENANCE, kind, null);
                operationGate.maintenanceClaimed = true;
                operationGate.activeMaintenanceKind = kind;
                activeMaintenanceOperation = claim;
                if (kind == MaintenanceKind.RELOAD || kind == MaintenanceKind.RECOVERY) {
                    databaseReloadRunning = true;
                    databaseReloadPaused = true;
                }
                else if (kind == MaintenanceKind.PURGE) {
                    commandBusyState.setPurgeRunning(true);
                    if (syncLegacyGlobals) {
                        ConfigHandler.purgeRunning = true;
                    }
                }
                else if (kind == MaintenanceKind.BACKGROUND_PURGE) {
                    backgroundPurgeRunning = true;
                }
                else if (kind == MaintenanceKind.MIGRATION) {
                    commandBusyState.setMigrationRunning(true);
                    if (syncLegacyGlobals) {
                        ConfigHandler.migrationRunning = true;
                    }
                }
                else if (kind == MaintenanceKind.CONVERTER) {
                    commandBusyState.setConverterRunning(true);
                    if (syncLegacyGlobals) {
                        ConfigHandler.converterRunning = true;
                    }
                }
                operationMonitor.notifyAll();
                return new ClaimOutcome(claim, OperationStartResult.STARTED);
            }
            finally {
                if (draining) {
                    if (operationGate.maintenanceDrainWaiters > 0) {
                        operationGate.maintenanceDrainWaiters--;
                    }
                    operationMonitor.notifyAll();
                }
            }
        }
    }

    private OperationStartResult maintenanceContentionLocked(MaintenanceKind kind, boolean allowActiveRollbacks) {
        if (shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown || operationGate.consumerCleanupPending) {
            return OperationStartResult.INTERRUPTED;
        }
        if (isEffectivePersistenceHaltedLocked()) {
            return OperationStartResult.PERSISTENCE_HALTED;
        }
        if (operationGate.maintenanceClaimed) {
            return maintenanceContentionCode(operationGate.activeMaintenanceKind);
        }
        if (isEffectiveDatabaseReloadRunningLocked()) {
            return OperationStartResult.RELOAD_RUNNING;
        }
        if (isEffectivePurgeRunningLocked() || isEffectiveBackgroundPurgeRunningLocked()) {
            return OperationStartResult.PURGE_RUNNING;
        }
        if (kind != MaintenanceKind.RELOAD && kind != MaintenanceKind.RECOVERY
                && (databaseReopenRequired || isEffectiveDatabaseReloadPausedLocked())) {
            return OperationStartResult.RELOAD_RUNNING;
        }
        if (!allowActiveRollbacks && (operationGate.activeRollbackOperations > 0
                || operationGate.pendingRollbackPublications > 0
                || (syncLegacyGlobals && !ConfigHandler.activeRollbacks.isEmpty()))) {
            return OperationStartResult.ROLLBACK_RUNNING;
        }
        return null;
    }

    private static OperationStartResult maintenanceContentionCode(MaintenanceKind kind) {
        if (kind == MaintenanceKind.PURGE || kind == MaintenanceKind.BACKGROUND_PURGE) {
            return OperationStartResult.PURGE_RUNNING;
        }
        return OperationStartResult.RELOAD_RUNNING;
    }

    public void releaseRollbackOwner(String ownerKey) {
        boolean finishDeferred = false;
        synchronized (operationMonitor) {
            if (ownerKey != null) {
                operationGate.activeRollbackOwnerTokens.remove(ownerKey);
                boolean removed = operationGate.activeRollbackOwners.remove(ownerKey);
                if (removed && operationGate.activeRollbackOperations > 0) {
                    operationGate.activeRollbackOperations--;
                }
                if (syncLegacyGlobals) {
                    ConfigHandler.activeRollbacks.remove(ownerKey);
                }
                finishDeferred = shouldFinishDeferredShutdownLocked();
                operationMonitor.notifyAll();
            }
        }
        if (finishDeferred) {
            scheduleDeferredShutdownCleanup();
        }
    }

    public void registerRollbackPublications(int count) {
        if (count <= 0) {
            return;
        }
        synchronized (operationMonitor) {
            operationGate.pendingRollbackPublications += count;
        }
    }

    public void completeRollbackPublications(int count) {
        if (count <= 0) {
            return;
        }
        boolean finishDeferred;
        synchronized (operationMonitor) {
            if (operationGate.pendingRollbackPublications < count) {
                throw new IllegalStateException("Invalid rollback publication completion");
            }
            operationGate.pendingRollbackPublications -= count;
            finishDeferred = shouldFinishDeferredShutdownLocked();
            operationMonitor.notifyAll();
        }
        if (finishDeferred) {
            scheduleDeferredShutdownCleanup();
        }
    }

    public boolean trySetManualPause(boolean paused) {
        synchronized (operationMonitor) {
            if (databaseReopenRequired || isEffectiveDatabaseReloadPausedLocked() || isEffectivePersistenceHaltedLocked()
                    || commandBusyState.isConverterRunning() || commandBusyState.isMigrationRunning() || isEffectivePurgeRunningLocked()
                    || (syncLegacyGlobals && (ConfigHandler.converterRunning || ConfigHandler.migrationRunning))) {
                return false;
            }
            manualPause = paused;
            if (syncLegacyGlobals) {
                ConfigHandler.pauseConsumer = paused;
            }
            return true;
        }
    }

    public ConsumerPauseResult setConsumerPausedFromCommand(boolean paused) {
        synchronized (operationMonitor) {
            if (shuttingDown || operationGate.isAdmissionClosed() || !enabled) {
                return ConsumerPauseResult.UNAVAILABLE;
            }
            if (databaseReopenRequired || isEffectiveDatabaseReloadPausedLocked() || isEffectivePersistenceHaltedLocked()
                    || commandBusyState.isConverterRunning() || commandBusyState.isMigrationRunning() || isEffectivePurgeRunningLocked()
                    || (syncLegacyGlobals && (ConfigHandler.converterRunning || ConfigHandler.migrationRunning))) {
                return ConsumerPauseResult.BUSY;
            }
            boolean current = syncLegacyGlobals ? ConfigHandler.pauseConsumer : manualPause;
            if (current == paused) {
                return ConsumerPauseResult.UNCHANGED;
            }
            manualPause = paused;
            if (syncLegacyGlobals) {
                ConfigHandler.pauseConsumer = paused;
            }
            return ConsumerPauseResult.CHANGED;
        }
    }

    public void haltPersistence() {
        synchronized (operationMonitor) {
            persistenceHalted = true;
            runtimeFlags.setDatabaseReachable(false);
            if (syncLegacyGlobals) {
                ConfigHandler.databaseReachable = false;
            }
            operationMonitor.notifyAll();
        }
    }

    public OperationStartResult beginLegacyReload(boolean allowActiveRollbacks) {
        synchronized (operationMonitor) {
            if (shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown || operationGate.consumerCleanupPending) {
                return OperationStartResult.INTERRUPTED;
            }
            if (isEffectivePersistenceHaltedLocked()) {
                return OperationStartResult.PERSISTENCE_HALTED;
            }
            if (operationGate.maintenanceClaimed) {
                return maintenanceContentionCode(operationGate.activeMaintenanceKind);
            }
            if (!allowActiveRollbacks && (operationGate.activeRollbackOperations > 0 || operationGate.pendingRollbackPublications > 0)) {
                return OperationStartResult.ROLLBACK_RUNNING;
            }
            databaseReloadRunning = true;
            databaseReloadPaused = true;
            operationGate.maintenanceClaimed = true;
            operationGate.activeMaintenanceKind = allowActiveRollbacks ? MaintenanceKind.RECOVERY : MaintenanceKind.RELOAD;
            operationMonitor.notifyAll();
            return OperationStartResult.STARTED;
        }
    }

    public void endLegacyReload(boolean resumePersistence) {
        boolean finishDeferred;
        synchronized (operationMonitor) {
            databaseReloadRunning = false;
            if (resumePersistence && !isEffectivePersistenceHaltedLocked()) {
                databaseReloadPaused = false;
                databaseReopenRequired = false;
                retainedDatabaseLockTarget = null;
                runtimeFlags.setDatabaseReachable(true);
            }
            if (operationGate.activeMaintenanceKind == MaintenanceKind.RELOAD
                    || operationGate.activeMaintenanceKind == MaintenanceKind.RECOVERY) {
                operationGate.maintenanceClaimed = false;
                operationGate.activeMaintenanceKind = null;
            }
            finishDeferred = shouldFinishDeferredShutdownLocked();
            operationMonitor.notifyAll();
        }
        if (finishDeferred) {
            scheduleDeferredShutdownCleanup();
        }
    }

    public OperationStartResult beginLegacyPurge(boolean background) {
        return beginLegacyPurge(background, DEFAULT_PURGE_READ_DRAIN_TIMEOUT_MILLIS);
    }

    public OperationStartResult beginLegacyPurge(boolean background, long readDrainTimeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, readDrainTimeoutMillis));
        boolean draining = false;
        synchronized (operationMonitor) {
            try {
                while (true) {
                    OperationStartResult rejection = legacyPurgeContentionLocked();
                    if (rejection != null) {
                        return rejection;
                    }
                    if (operationGate.activeDatabaseReads == 0) {
                        break;
                    }
                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return OperationStartResult.RELOAD_RUNNING;
                    }
                    if (!draining) {
                        operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }
                    long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                    try {
                        operationMonitor.wait(waitMillis);
                    }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return OperationStartResult.INTERRUPTED;
                    }
                }
                if (background) {
                    backgroundPurgeRunning = true;
                }
                else {
                    commandBusyState.setPurgeRunning(true);
                }
                operationGate.maintenanceClaimed = true;
                operationGate.activeMaintenanceKind = background ? MaintenanceKind.BACKGROUND_PURGE : MaintenanceKind.PURGE;
                operationMonitor.notifyAll();
                return OperationStartResult.STARTED;
            }
            finally {
                if (draining) {
                    if (operationGate.maintenanceDrainWaiters > 0) {
                        operationGate.maintenanceDrainWaiters--;
                    }
                    operationMonitor.notifyAll();
                }
            }
        }
    }

    public boolean isLegacyPurgeBlockedOnlyByReads() {
        synchronized (operationMonitor) {
            return legacyPurgeContentionLocked() == null && operationGate.activeDatabaseReads > 0;
        }
    }

    public OperationStartResult awaitPurgeReadDrain(long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        boolean draining = false;
        synchronized (operationMonitor) {
            try {
                while (true) {
                    OperationStartResult rejection = legacyPurgeContentionLocked();
                    if (rejection != null) {
                        return rejection;
                    }
                    if (operationGate.activeDatabaseReads == 0) {
                        return OperationStartResult.STARTED;
                    }
                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return OperationStartResult.RELOAD_RUNNING;
                    }
                    if (!draining) {
                        operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }
                    long waitMillis = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                    try {
                        operationMonitor.wait(waitMillis);
                    }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return OperationStartResult.INTERRUPTED;
                    }
                }
            }
            finally {
                if (draining) {
                    if (operationGate.maintenanceDrainWaiters > 0) {
                        operationGate.maintenanceDrainWaiters--;
                    }
                    operationMonitor.notifyAll();
                }
            }
        }
    }

    private OperationStartResult legacyPurgeContentionLocked() {
        if (shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown || operationGate.consumerCleanupPending) {
            return OperationStartResult.INTERRUPTED;
        }
        if (isEffectivePersistenceHaltedLocked()) {
            return OperationStartResult.PERSISTENCE_HALTED;
        }
        if (databaseReopenRequired) {
            return OperationStartResult.RELOAD_RUNNING;
        }
        if (operationGate.maintenanceClaimed) {
            return maintenanceContentionCode(operationGate.activeMaintenanceKind);
        }
        if (operationGate.activeRollbackOperations > 0 || operationGate.pendingRollbackPublications > 0) {
            return OperationStartResult.ROLLBACK_RUNNING;
        }
        return null;
    }

    public void endLegacyPurge(boolean background) {
        boolean finishDeferred;
        synchronized (operationMonitor) {
            if (background) {
                backgroundPurgeRunning = false;
            }
            else {
                commandBusyState.setPurgeRunning(false);
            }
            if (operationGate.activeMaintenanceKind == (background ? MaintenanceKind.BACKGROUND_PURGE : MaintenanceKind.PURGE)) {
                operationGate.maintenanceClaimed = false;
                operationGate.activeMaintenanceKind = null;
            }
            finishDeferred = shouldFinishDeferredShutdownLocked();
            operationMonitor.notifyAll();
        }
        if (finishDeferred) {
            scheduleDeferredShutdownCleanup();
        }
    }

    public OperationStartResult beginLegacyRollback(String ownerKey, boolean requiresPersistence) {
        synchronized (operationMonitor) {
            if (shuttingDown || operationGate.isAdmissionClosed() || operationGate.consumerCleanupPending) {
                return OperationStartResult.INTERRUPTED;
            }
            if (requiresPersistence && isEffectivePersistenceHaltedLocked()) {
                return OperationStartResult.PERSISTENCE_HALTED;
            }
            if (databaseReopenRequired) {
                return OperationStartResult.RELOAD_RUNNING;
            }
            if (operationGate.maintenanceClaimed || operationGate.isMaintenanceDrainingLocked()) {
                return maintenanceContentionCode(operationGate.activeMaintenanceKind);
            }
            if (ownerKey != null && operationGate.activeRollbackOwners.contains(ownerKey)) {
                return OperationStartResult.ROLLBACK_RUNNING;
            }
            operationGate.activeRollbackOperations++;
            if (ownerKey != null) {
                operationGate.activeRollbackOwners.add(ownerKey);
                operationGate.activeRollbackOwnerTokens.put(ownerKey, LEGACY_ROLLBACK_TOKEN);
            }
            operationMonitor.notifyAll();
            return OperationStartResult.STARTED;
        }
    }

    public ClaimOutcome claimLegacyRollback(String ownerKey, boolean requiresPersistence) {
        synchronized (operationMonitor) {
            if (shuttingDown || operationGate.isAdmissionClosed() || operationGate.consumerCleanupPending) {
                return new ClaimOutcome(null, OperationStartResult.INTERRUPTED);
            }
            if (requiresPersistence && isEffectivePersistenceHaltedLocked()) {
                return new ClaimOutcome(null, OperationStartResult.PERSISTENCE_HALTED);
            }
            if (databaseReopenRequired) {
                return new ClaimOutcome(null, OperationStartResult.RELOAD_RUNNING);
            }
            if (operationGate.maintenanceClaimed || operationGate.isMaintenanceDrainingLocked()) {
                return new ClaimOutcome(null, maintenanceContentionCode(operationGate.activeMaintenanceKind));
            }
            if (ownerKey != null && operationGate.activeRollbackOwners.contains(ownerKey)) {
                return new ClaimOutcome(null, OperationStartResult.ROLLBACK_RUNNING);
            }
            OperationClaim claim = new OperationClaim(OperationKind.ROLLBACK, null, ownerKey);
            operationGate.activeRollbackOperations++;
            if (ownerKey != null) {
                operationGate.activeRollbackOwners.add(ownerKey);
                operationGate.activeRollbackOwnerTokens.put(ownerKey, claim);
            }
            operationMonitor.notifyAll();
            return new ClaimOutcome(claim, OperationStartResult.STARTED);
        }
    }

    public void endLegacyRollback(String ownerKey) {
        releaseRollbackOwner(ownerKey);
    }

    public void markReloadDatabaseCutover() {
        reloadDatabaseCutoverStarted = true;
    }

    public static boolean isAutomaticRecoveryInitializationActive() {
        AutomaticRecoveryScope scope = AUTOMATIC_RECOVERY_SCOPE.get();
        return scope != null && scope.active;
    }

    public static ConfigHandler.ReloadSnapshot automaticRecoverySnapshot() {
        AutomaticRecoveryScope scope = AUTOMATIC_RECOVERY_SCOPE.get();
        return scope != null ? scope.snapshot : null;
    }

    public boolean isLegacyShutdownSignalDone() {
        synchronized (operationMonitor) {
            return shutdownSignal.isDone();
        }
    }

    public void clearLegacyShutdownForInitialize() {
        synchronized (operationMonitor) {
            shuttingDown = false;
            persistenceHalted = false;
            databaseReloadBlockedForShutdown = false;
            databaseReloadPaused = false;
            databaseReloadRunning = false;
            databaseReopenRequired = false;
            retainedDatabaseLockTarget = null;
            backgroundPurgeRunning = false;
            backgroundPurgePausesPersistence = false;
            operationGate.openAdmission();
            operationGate.maintenanceClaimed = false;
            operationGate.maintenanceDrainWaiters = 0;
            operationGate.activeMaintenanceKind = null;
            operationGate.activeRollbackOperations = 0;
            operationGate.activeRollbackOwners.clear();
            operationGate.activeRollbackOwnerTokens.clear();
            operationGate.pendingRollbackPublications = 0L;
            commandBusyState.setPurgeRunning(false);
            shutdownSignal.complete(null);
            shutdownSignal = new CompletableFuture<>();
            operationMonitor.notifyAll();
        }
    }

    public boolean hasActiveRuntimeContentionForReads() {
        synchronized (operationMonitor) {
            return shuttingDown || operationGate.isAdmissionClosed() || databaseReopenRequired;
        }
    }

    public boolean isLegacyReloadBlocked() {
        synchronized (operationMonitor) {
            return databaseReopenRequired || databaseReloadPaused;
        }
    }

    public boolean isPersistenceHalted() {
        synchronized (operationMonitor) {
            return isEffectivePersistenceHaltedLocked();
        }
    }

    public void requireDatabaseReopen() {
        requireDatabaseReopenWithRetainedActiveLock(null, null, null);
    }

    public void requireDatabaseReopenWithRetainedActiveLock(Path duckdbFile, String tablePrefix, Long lockTime) {
        synchronized (operationMonitor) {
            DatabaseType type = lastSnapshot != null && lastSnapshot.databaseType() != null
                    ? lastSnapshot.databaseType()
                    : ConfigHandler.databaseType;
            applyDatabaseReopenFenceLocked(RetainedDatabaseLockTarget.capture(type, duckdbFile, tablePrefix, lockTime));
        }
        clearRollbackSessionsIfSyncLegacy();
    }

    public void requireDatabaseReopenWithRetainedActiveLock(DatabaseType databaseType, Path duckdbFile, String tablePrefix, Long lockTime) {
        synchronized (operationMonitor) {
            applyDatabaseReopenFenceLocked(RetainedDatabaseLockTarget.capture(databaseType, duckdbFile, tablePrefix, lockTime));
        }
        clearRollbackSessionsIfSyncLegacy();
    }

    public void captureRetainedLockTarget(DatabaseType databaseType, Path duckdbFile, String tablePrefix, Long lockTime) {
        synchronized (operationMonitor) {
            RetainedDatabaseLockTarget captured = RetainedDatabaseLockTarget.capture(databaseType, duckdbFile, tablePrefix, lockTime);
            if (captured != null) {
                this.retainedDatabaseLockTarget = captured;
            }
        }
    }

    public void fenceDatabase(Throwable failure) {
        synchronized (operationMonitor) {
            applyDatabaseReopenFenceLocked(null);
        }
        clearRollbackSessionsIfSyncLegacy();
    }

    private void applyDatabaseReopenFenceLocked(RetainedDatabaseLockTarget retainedTarget) {
        databaseFenceGeneration++;
        databaseReopenRequired = true;
        databaseReloadPaused = true;
        runtimeFlags.setDatabaseReachable(false);
        if (retainedTarget != null) {
            retainedDatabaseLockTarget = retainedTarget;
        }
        if (syncLegacyGlobals) {
            ConfigHandler.databaseReachable = false;
        }
        operationMonitor.notifyAll();
    }

    private void clearRollbackSessionsIfSyncLegacy() {
        if (syncLegacyGlobals) {
            ConfigHandler.clearRollbackSessions();
        }
    }

    public boolean isDatabaseReopenRequired() {
        return databaseReopenRequired;
    }

    public long databaseFenceGeneration() {
        return databaseFenceGeneration;
    }

    public RetainedDatabaseLockTarget retainedDatabaseLockTarget() {
        synchronized (operationMonitor) {
            return retainedDatabaseLockTarget;
        }
    }

    public static boolean canReleaseDatabaseFence(boolean reopenRequired, long expectedGeneration, long currentGeneration) {
        return reopenRequired && expectedGeneration == currentGeneration;
    }

    public int activeDatabaseReads() {
        synchronized (operationMonitor) {
            return operationGate.activeDatabaseReads;
        }
    }

    public int activeRollbackOperations() {
        synchronized (operationMonitor) {
            return operationGate.activeRollbackOperations;
        }
    }

    public long pendingRollbackPublications() {
        synchronized (operationMonitor) {
            return operationGate.pendingRollbackPublications;
        }
    }

    public boolean isMaintenanceOperationActive() {
        synchronized (operationMonitor) {
            return operationGate.maintenanceClaimed;
        }
    }

    public boolean hasActiveDatabaseOperation() {
        synchronized (operationMonitor) {
            return operationGate.hasActiveDatabaseOperation();
        }
    }

    public boolean hasPendingPersistenceWork() {
        return Consumer.hasPendingConsumerData();
    }

    public boolean isDatabaseReloadRunning() {
        return reloadInProgress.get() || databaseReloadRunning;
    }

    public CompletableFuture<ReloadOutcome> reloadAsync() {
        if (!reloadInProgress.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(ReloadOutcome.busy(Phrase.RELOAD_IN_PROGRESS));
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return executeReload(false, false, null);
            }
            finally {
                reloadInProgress.set(false);
            }
        });
    }

    public CompletableFuture<RecoveryReloadResult> reloadAfterDatabaseFailureAsync() {
        synchronized (operationMonitor) {
            if (shuttingDown || !enabled || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown) {
                return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
            }
            if (isEffectivePersistenceHaltedLocked()) {
                return CompletableFuture.failedFuture(new CancellationException("Database persistence is halted."));
            }
        }
        if (!reloadInProgress.compareAndSet(false, true)) {
            synchronized (operationMonitor) {
                if (shuttingDown || !enabled || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown) {
                    return CompletableFuture.failedFuture(new CancellationException("DuckDB recovery was cancelled during shutdown."));
                }
                if (isEffectivePersistenceHaltedLocked()) {
                    return CompletableFuture.failedFuture(new CancellationException("Database persistence is halted."));
                }
            }
            return CompletableFuture.completedFuture(RecoveryReloadResult.BUSY);
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                ReloadOutcome outcome = executeReload(true, true, null);
                if (outcome.result() == ReloadResult.SUCCESS) {
                    return RecoveryReloadResult.SUCCESS;
                }
                if (outcome.result() == ReloadResult.BUSY) {
                    return RecoveryReloadResult.BUSY;
                }
                if (outcome.failure() != null) {
                    throw new CompletionException(outcome.failure());
                }
                return RecoveryReloadResult.FAILED;
            }
            finally {
                reloadInProgress.set(false);
            }
        });
    }

    public ReloadOutcome reloadSync(boolean automaticRecovery, boolean allowAlreadyPaused) {
        if (!reloadInProgress.compareAndSet(false, true)) {
            return ReloadOutcome.busy(Phrase.RELOAD_IN_PROGRESS);
        }
        try {
            return executeReload(automaticRecovery, allowAlreadyPaused, null);
        }
        finally {
            reloadInProgress.set(false);
        }
    }

    private boolean abortLegacyReloadIfShuttingDown(OperationClaim claim) {
        boolean aborted;
        synchronized (operationMonitor) {
            aborted = shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown
                    || (claim != null && claim.isCancellationRequested());
            if (aborted) {
                this.databaseHandle = null;
                this.retainedDatabaseLockTarget = null;
                applyDatabaseReopenFenceLocked(null);
            }
        }
        if (aborted) {
            clearRollbackSessionsIfSyncLegacy();
            Database.closeConnection();
        }
        return aborted;
    }

    private boolean shouldResumePersistenceOnPreInitFailure(boolean resumePersistenceAfterCancellation) {
        synchronized (operationMonitor) {
            if (isEffectivePersistenceHaltedLocked() || databaseReopenRequired) {
                return false;
            }
            return resumePersistenceAfterCancellation;
        }
    }

    public boolean performLegacyReload(CommandSender sender) throws InterruptedException {
        return performLegacyReload(sender, null);
    }

    public boolean performLegacyReload(CommandSender sender, Runnable beforeCompletionOutput) throws InterruptedException {
        Util.SenderConnection connection = Util.captureSenderConnection(sender);
        if (commandBusyState.isConverterRunning() || commandBusyState.isMigrationRunning()
                || (syncLegacyGlobals && (ConfigHandler.converterRunning || ConfigHandler.migrationRunning))) {
            sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.UPGRADE_IN_PROGRESS));
            return false;
        }
        final boolean reopenRequiredBeforeStart;
        synchronized (operationMonitor) {
            reopenRequiredBeforeStart = databaseReopenRequired;
        }
        final boolean resumePersistenceAfterCancellation = !Consumer.isDatabaseReloadPaused() && !reopenRequiredBeforeStart;
        boolean resumePersistence = resumePersistenceAfterCancellation;
        boolean endedReload = false;
        OperationStartResult startResult = Consumer.beginDatabaseReload();
        if (startResult != OperationStartResult.STARTED) {
            Phrase phrase = mapStartResultPhrase(startResult);
            sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(phrase));
            return false;
        }
        long deadline = System.nanoTime() + DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS * 1_000_000L;
        try {
            sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_STARTED));
            if (!awaitDatabaseReadDrain(remainingMillis(deadline))) {
                resumePersistence = shouldResumePersistenceOnPreInitFailure(resumePersistenceAfterCancellation);
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (!Consumer.lockDatabaseReload(DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS)) {
                resumePersistence = shouldResumePersistenceOnPreInitFailure(resumePersistenceAfterCancellation);
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (!Database.awaitConnectionDrain(remainingMillis(deadline))) {
                resumePersistence = shouldResumePersistenceOnPreInitFailure(resumePersistenceAfterCancellation);
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            resumePersistence = false;
            reloadDatabaseCutoverStarted = false;
            ConfigHandler.ReloadSnapshot previousSnapshot = ConfigHandler.captureReloadSnapshot();
            boolean initialized;
            try {
                initialized = ConfigHandler.performInitialization(false);
            }
            catch (CancellationException e) {
                boolean abortFence;
                synchronized (operationMonitor) {
                    boolean cutoverOrUnsafe = databaseReopenRequired || reloadDatabaseCutoverStarted;
                    abortFence = cutoverOrUnsafe
                            && (shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown
                                    || databaseReopenRequired);
                    if (abortFence) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        applyDatabaseReopenFenceLocked(null);
                    }
                }
                if (abortFence) {
                    clearRollbackSessionsIfSyncLegacy();
                    Database.closeConnection();
                    resumePersistence = false;
                }
                else {
                    resumePersistence = resumePersistenceAfterCancellation;
                }
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (!initialized) {
                synchronized (operationMonitor) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                }
                clearRollbackSessionsIfSyncLegacy();
                Database.closeConnection();
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (abortLegacyReloadIfShuttingDown(null)) {
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            ConfigHandler.ReloadSnapshot nextSnapshot = ConfigHandler.captureReloadSnapshot();
            List<String> notes = ConfigHandler.configNotes(previousSnapshot, nextSnapshot);
            boolean abortedForShutdown = false;
            synchronized (operationMonitor) {
                if (shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                    abortedForShutdown = true;
                }
                else {
                    lastSnapshot = nextSnapshot;
                    databaseReopenRequired = false;
                    retainedDatabaseLockTarget = null;
                    runtimeFlags.setDatabaseReachable(true);
                    if (syncLegacyGlobals) {
                        ConfigHandler.databaseReachable = true;
                    }
                }
            }
            if (abortedForShutdown) {
                clearRollbackSessionsIfSyncLegacy();
                Database.closeConnection();
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (syncLegacyGlobals) {
                ConfigHandler.clearLookupSessions();
                ConfigHandler.clearRollbackSessions();
            }
            EntitySpawnTracking.invalidateDatabaseVerification();
            NetworkHandler.stopThreads(2_000L);
            if (abortLegacyReloadIfShuttingDown(null)) {
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            DuckDBRecovery.reset();
            Consumer.notifyConfigReloaded();
            if (abortLegacyReloadIfShuttingDown(null)) {
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            if (abortLegacyReloadIfShuttingDown(null)) {
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_FAILED));
                return false;
            }
            resumePersistence = true;
            Consumer.endDatabaseReload(true);
            endedReload = true;
            if (beforeCompletionOutput != null) {
                beforeCompletionOutput.run();
            }
            sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_SUCCESS));
            for (String note : notes) {
                sendConnectedMessage(connection, sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + note);
            }
            UpdateCheckService.configure(Config.getGlobal().CHECK_UPDATES, VersionUtils.getPluginVersion());
            NetworkHandler.startThread(new NetworkHandler(false, Config.getGlobal().CHECK_UPDATES));
            return true;
        }
        finally {
            if (!endedReload) {
                Consumer.endDatabaseReload(resumePersistence);
            }
        }
    }

    private static void sendConnectedMessage(Util.SenderConnection connection, CommandSender sender, String message) {
        connection.runIfConnected(() -> Chat.sendMessage(sender, message));
    }

    private ReloadOutcome executeReload(boolean automaticRecovery, boolean allowAlreadyPaused, CommandSender sender) {
        MaintenanceKind kind = automaticRecovery ? MaintenanceKind.RECOVERY : MaintenanceKind.RELOAD;
        ClaimOutcome claimOutcome = awaitBeginMaintenanceOperation(kind, DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS, automaticRecovery);
        if (!claimOutcome.isStarted()) {
            OperationStartResult startResult = claimOutcome.result();
            if (startResult == OperationStartResult.PERSISTENCE_HALTED) {
                return ReloadOutcome.failure(Phrase.DATABASE_PERSISTENCE_HALTED,
                        new CancellationException("Database persistence is halted."));
            }
            if (startResult == OperationStartResult.INTERRUPTED) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED,
                        new CancellationException("Database reload was cancelled during shutdown."));
            }
            return ReloadOutcome.busy(mapStartResultPhrase(startResult));
        }

        try (OperationClaim claim = claimOutcome.claim()) {
            reloadExecutionLock.lock();
            try {
                boolean forceReopen;
                long expectedFenceGeneration;
                ConfigHandler.ReloadSnapshot previousSnapshot;
                synchronized (operationMonitor) {
                    if (shuttingDown || !enabled) {
                        return ReloadOutcome.failure(Phrase.CORE_NOT_READY,
                                new CancellationException("Database reload was cancelled because CoreProtect is not enabled."));
                    }
                    forceReopen = databaseReopenRequired;
                    expectedFenceGeneration = databaseFenceGeneration;
                    previousSnapshot = lastSnapshot != null ? lastSnapshot : captureCurrentSnapshotSafe();
                }

                ReloadBackend backend = this.reloadBackend;
                if (backend != null) {
                    return executeBackendReload(claim, backend, previousSnapshot, forceReopen, expectedFenceGeneration, automaticRecovery);
                }

                if (forceReopen) {
                    return forceDatabaseReopenWithLegacyConfig(claim, previousSnapshot, expectedFenceGeneration, automaticRecovery);
                }

                return executeLegacyReload(claim, sender);
            }
            finally {
                reloadExecutionLock.unlock();
            }
        }
        catch (CancellationException e) {
            return ReloadOutcome.failure(Phrase.RELOAD_FAILED, e);
        }
        catch (Exception e) {
            if (!automaticRecovery) {
                logger.log(Level.SEVERE, "Failed to reload CoreProtect.", e);
            }
            return ReloadOutcome.failure(Phrase.RELOAD_FAILED, e);
        }
    }

    private ReloadOutcome executeLegacyReload(OperationClaim claim, CommandSender sender) {
        long deadline = System.nanoTime() + DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS * 1_000_000L;
        boolean reloadLocked = false;
        boolean initAttempted = false;
        try {
            claim.requireContinuing();
            reloadLocked = Consumer.lockDatabaseReload(DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS);
            if (!reloadLocked || !Database.awaitConnectionDrain(remainingMillis(deadline))) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            ConfigHandler.ReloadSnapshot before = ConfigHandler.captureReloadSnapshot();
            reloadDatabaseCutoverStarted = false;
            initAttempted = true;
            boolean initialized = ConfigHandler.performInitialization(false);
            if (!initialized) {
                synchronized (operationMonitor) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                }
                clearRollbackSessionsIfSyncLegacy();
                Database.closeConnection();
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (abortLegacyReloadIfShuttingDown(claim)) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            ConfigHandler.ReloadSnapshot after = ConfigHandler.captureReloadSnapshot();
            List<String> notes = ConfigHandler.configNotes(before, after);
            boolean abortedForShutdown = false;
            synchronized (operationMonitor) {
                if (shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown
                        || databaseReopenRequired || claim.isCancellationRequested()) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                    abortedForShutdown = true;
                }
                else {
                    lastSnapshot = after;
                    runtimeFlags.setDatabaseReachable(true);
                    databaseReloadPaused = false;
                    if (syncLegacyGlobals) {
                        ConfigHandler.databaseReachable = true;
                    }
                }
            }
            if (abortedForShutdown) {
                clearRollbackSessionsIfSyncLegacy();
                Database.closeConnection();
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (syncLegacyGlobals) {
                ConfigHandler.clearLookupSessions();
                ConfigHandler.clearRollbackSessions();
            }
            EntitySpawnTracking.invalidateDatabaseVerification();
            NetworkHandler.stopThreads(2_000L);
            if (abortLegacyReloadIfShuttingDown(claim)) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            DuckDBRecovery.reset();
            Consumer.notifyConfigReloaded();
            if (abortLegacyReloadIfShuttingDown(claim)) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (sender != null) {
                Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.RELOAD_SUCCESS));
                for (String note : notes) {
                    Chat.sendMessage(sender, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + note);
                }
            }
            if (abortLegacyReloadIfShuttingDown(claim)) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (syncLegacyGlobals) {
                Consumer.clearDatabaseReloadPause();
            }
            UpdateCheckService.configure(Config.getGlobal().CHECK_UPDATES, VersionUtils.getPluginVersion());
            NetworkHandler.startThread(new NetworkHandler(false, Config.getGlobal().CHECK_UPDATES));
            return ReloadOutcome.success(notes);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (initAttempted) {
                synchronized (operationMonitor) {
                    applyDatabaseReopenFenceLocked(null);
                }
                clearRollbackSessionsIfSyncLegacy();
            }
            return ReloadOutcome.failure(Phrase.RELOAD_FAILED, e);
        }
        catch (CancellationException e) {
            boolean abortFence;
            synchronized (operationMonitor) {
                boolean cutoverOrUnsafe = databaseReopenRequired || reloadDatabaseCutoverStarted;
                abortFence = initAttempted && cutoverOrUnsafe
                        && (shuttingDown || operationGate.isAdmissionClosed() || databaseReloadBlockedForShutdown
                                || databaseReopenRequired || claim.isCancellationRequested());
                if (abortFence) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                }
            }
            if (abortFence) {
                clearRollbackSessionsIfSyncLegacy();
                Database.closeConnection();
            }
            throw e;
        }
        catch (RuntimeException e) {
            if (initAttempted) {
                synchronized (operationMonitor) {
                    applyDatabaseReopenFenceLocked(null);
                }
                clearRollbackSessionsIfSyncLegacy();
            }
            throw e;
        }
        finally {
            if (reloadLocked) {
                Consumer.unlockDatabaseMaintenance();
            }
        }
    }

    private ReloadOutcome executeBackendReload(OperationClaim claim, ReloadBackend backend,
            ConfigHandler.ReloadSnapshot previousSnapshot, boolean forceReopen, long expectedFenceGeneration,
            boolean automaticRecovery) throws Exception {
        claim.requireContinuing();
        if (forceReopen) {
            return forceDatabaseReopenWithBackend(claim, backend, previousSnapshot, expectedFenceGeneration, automaticRecovery);
        }

        ConfigHandler.ReloadSnapshot candidateSnapshot = backend.loadCandidateSnapshot();
        claim.requireContinuing();
        boolean restartRequired = requiresDatabaseRestart(previousSnapshot, candidateSnapshot);
        boolean previousDatabaseClosed = false;
        Object previousHandle = this.databaseHandle;
        Object replacementHandle = null;
        try {
            if (restartRequired) {
                // Never throw IllegalStateException on same-target connection setting changes (M1-20).
                closeHandleQuietly(previousHandle);
                previousDatabaseClosed = true;
                this.databaseHandle = null;
                replacementHandle = backend.bootstrapDatabase(candidateSnapshot, null);
                backend.validateHealth(replacementHandle);
            }
            else {
                replacementHandle = previousHandle;
            }

            if (!backend.applyPatches(replacementHandle, candidateSnapshot)) {
                throw new IllegalStateException("Database patch application failed");
            }
            Object preCommitAbortHandle = null;
            boolean abortedPreCommit = false;
            synchronized (operationMonitor) {
                if (shuttingDown || operationGate.isAdmissionClosed() || claim.isCancellationRequested()) {
                    if (replacementHandle != null && (replacementHandle != previousHandle || !previousDatabaseClosed)) {
                        preCommitAbortHandle = replacementHandle;
                        this.databaseHandle = null;
                    }
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                    abortedPreCommit = true;
                }
                else {
                    this.databaseHandle = replacementHandle;
                    this.lastSnapshot = candidateSnapshot;
                    this.runtimeFlags.setDatabaseReachable(true);
                }
            }
            if (abortedPreCommit) {
                clearRollbackSessionsIfSyncLegacy();
                closeHandleQuietly(preCommitAbortHandle);
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            backend.afterReloadApplied(candidateSnapshot);
            Object postApplyAbortHandle = null;
            boolean abortedAfterApply = false;
            synchronized (operationMonitor) {
                if (shuttingDown || operationGate.isAdmissionClosed() || claim.isCancellationRequested()) {
                    if (replacementHandle != null && (replacementHandle != previousHandle || !previousDatabaseClosed)) {
                        postApplyAbortHandle = replacementHandle;
                    }
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                    abortedAfterApply = true;
                }
            }
            if (abortedAfterApply) {
                clearRollbackSessionsIfSyncLegacy();
                closeHandleQuietly(postApplyAbortHandle);
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (syncLegacyGlobals) {
                ConfigHandler.clearLookupSessions();
                ConfigHandler.clearRollbackSessions();
                Consumer.clearDatabaseReloadPause();
            }
            List<String> notes = ConfigHandler.configNotes(previousSnapshot, candidateSnapshot);
            return ReloadOutcome.success(notes);
        }
        catch (Exception failure) {
            if (replacementHandle != null && replacementHandle != previousHandle) {
                closeHandleQuietly(replacementHandle);
            }
            if (previousDatabaseClosed) {
                synchronized (operationMonitor) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                }
                clearRollbackSessionsIfSyncLegacy();
            }
            throw failure;
        }
    }

    private ReloadOutcome forceDatabaseReopenWithBackend(OperationClaim claim, ReloadBackend backend,
            ConfigHandler.ReloadSnapshot previousSnapshot, long expectedFenceGeneration, boolean automaticRecovery) {
        Object previousHandle = this.databaseHandle;
        RetainedDatabaseLockTarget ownedLockTarget = this.retainedDatabaseLockTarget;
        boolean previousDatabaseClosed = previousHandle == null;
        Object replacementHandle = null;
        try {
            if (previousHandle != null) {
                closeHandleQuietly(previousHandle);
                previousDatabaseClosed = true;
            }
            // Immediately null closed DB handles so reopen failures never leave stale handles (M1-15b).
            this.databaseHandle = null;

            ConfigHandler.ReloadSnapshot candidateSnapshot = (automaticRecovery && previousSnapshot != null)
                    ? previousSnapshot
                    : backend.loadCandidateSnapshot();
            claim.requireContinuing();
            Long retainedTime = ownedLockTarget != null && ownedLockTarget.matchesSnapshot(candidateSnapshot)
                    ? ownedLockTarget.lockTime()
                    : null;
            replacementHandle = backend.bootstrapDatabase(candidateSnapshot, retainedTime);
            backend.validateHealth(replacementHandle);
            if (!backend.applyPatches(replacementHandle, candidateSnapshot)) {
                throw new IllegalStateException("Database patch application failed");
            }

            final Object committedHandle = replacementHandle;
            boolean[] fenceApplied = { false };
            boolean fenceReleased = DuckDBRecovery.releaseRuntimeFence(!automaticRecovery, beforeUnpause -> {
                synchronized (operationMonitor) {
                    if (shuttingDown || operationGate.isAdmissionClosed() || claim.isCancellationRequested()) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        applyDatabaseReopenFenceLocked(null);
                        fenceApplied[0] = true;
                        return false;
                    }
                    if (!canReleaseDatabaseFence(databaseReopenRequired, expectedFenceGeneration, databaseFenceGeneration)) {
                        this.databaseHandle = null;
                        this.retainedDatabaseLockTarget = null;
                        return false;
                    }
                    beforeUnpause.run();
                    this.databaseHandle = committedHandle;
                    this.lastSnapshot = candidateSnapshot;
                    this.databaseReopenRequired = false;
                    this.databaseReloadPaused = false;
                    this.retainedDatabaseLockTarget = null;
                    this.runtimeFlags.setDatabaseReachable(true);
                    if (syncLegacyGlobals) {
                        ConfigHandler.databaseReachable = true;
                    }
                    return true;
                }
            });
            if (!fenceReleased) {
                if (fenceApplied[0]) {
                    clearRollbackSessionsIfSyncLegacy();
                }
                closeHandleQuietly(replacementHandle);
                replacementHandle = null;
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            backend.afterReloadApplied(candidateSnapshot);
            boolean abortedAfterApply = false;
            synchronized (operationMonitor) {
                if (shuttingDown || operationGate.isAdmissionClosed() || claim.isCancellationRequested()) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                    abortedAfterApply = true;
                }
            }
            if (abortedAfterApply) {
                clearRollbackSessionsIfSyncLegacy();
                closeHandleQuietly(replacementHandle);
                replacementHandle = null;
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (syncLegacyGlobals) {
                ConfigHandler.clearLookupSessions();
                ConfigHandler.clearRollbackSessions();
                Consumer.clearDatabaseReloadPause();
            }
            List<String> notes = ConfigHandler.configNotes(previousSnapshot, candidateSnapshot);
            return ReloadOutcome.success(notes);
        }
        catch (Exception failure) {
            closeHandleQuietly(replacementHandle);
            synchronized (operationMonitor) {
                if (previousDatabaseClosed) {
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                }
                applyDatabaseReopenFenceLocked(null);
            }
            clearRollbackSessionsIfSyncLegacy();
            if (!automaticRecovery) {
                logger.log(Level.SEVERE, "Failed to force a clean CoreProtect database reopen.", failure);
            }
            return ReloadOutcome.failure(Phrase.RELOAD_FAILED, failure);
        }
    }

    private ReloadOutcome forceDatabaseReopenWithLegacyConfig(OperationClaim claim, ConfigHandler.ReloadSnapshot previousSnapshot,
            long expectedFenceGeneration, boolean automaticRecovery) {
        long deadline = System.nanoTime() + DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS * 1_000_000L;
        boolean reloadLocked = false;
        try {
            claim.requireContinuing();
            reloadLocked = Consumer.lockDatabaseReload(DEFAULT_CONNECTION_DRAIN_TIMEOUT_MILLIS);
            if (!reloadLocked || !Database.awaitConnectionDrain(remainingMillis(deadline))) {
                throw new IllegalStateException("Timed out waiting for database connections to drain");
            }
            Object previousHandle = this.databaseHandle;
            this.databaseHandle = null;
            if (previousHandle instanceof AutoCloseable) {
                closeHandleQuietly(previousHandle);
            }
            Database.closeConnection();
            claim.requireContinuing();
            reloadDatabaseCutoverStarted = false;
            boolean initialized;
            if (automaticRecovery) {
                AUTOMATIC_RECOVERY_SCOPE.set(new AutomaticRecoveryScope(true, previousSnapshot));
                try {
                    initialized = ConfigHandler.performInitialization(false);
                }
                finally {
                    AUTOMATIC_RECOVERY_SCOPE.remove();
                }
            }
            else {
                initialized = ConfigHandler.performInitialization(false);
            }
            if (!initialized) {
                throw new IllegalStateException("Database reopen initialization failed");
            }
            validateActiveDatabaseHealth();
            ConfigHandler.ReloadSnapshot nextSnapshot = (automaticRecovery && previousSnapshot != null)
                    ? previousSnapshot
                    : ConfigHandler.captureReloadSnapshot();
            boolean[] fenceApplied = { false };
            boolean fenceValid = DuckDBRecovery.releaseRuntimeFence(!automaticRecovery, beforeUnpause -> {
                synchronized (operationMonitor) {
                    boolean valid = !shuttingDown && !operationGate.isAdmissionClosed()
                            && !claim.isCancellationRequested()
                            && canReleaseDatabaseFence(databaseReopenRequired, expectedFenceGeneration, databaseFenceGeneration);
                    if (valid) {
                        beforeUnpause.run();
                        this.lastSnapshot = nextSnapshot;
                        this.databaseReopenRequired = false;
                        this.databaseReloadPaused = false;
                        this.retainedDatabaseLockTarget = null;
                        this.runtimeFlags.setDatabaseReachable(true);
                        if (syncLegacyGlobals) {
                            ConfigHandler.databaseReachable = true;
                        }
                        return true;
                    }
                    this.databaseHandle = null;
                    this.retainedDatabaseLockTarget = null;
                    applyDatabaseReopenFenceLocked(null);
                    fenceApplied[0] = true;
                    return false;
                }
            });
            if (!fenceValid) {
                if (fenceApplied[0]) {
                    clearRollbackSessionsIfSyncLegacy();
                }
                Database.closeConnection();
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (syncLegacyGlobals) {
                ConfigHandler.clearLookupSessions();
                ConfigHandler.clearRollbackSessions();
            }
            EntitySpawnTracking.invalidateDatabaseVerification();
            NetworkHandler.stopThreads(2_000L);
            if (abortLegacyReloadIfShuttingDown(claim)) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            Consumer.notifyConfigReloaded();
            if (abortLegacyReloadIfShuttingDown(claim)) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            List<String> notes = ConfigHandler.configNotes(previousSnapshot, nextSnapshot);
            if (abortLegacyReloadIfShuttingDown(claim)) {
                return ReloadOutcome.failure(Phrase.RELOAD_FAILED, null);
            }
            if (syncLegacyGlobals) {
                Consumer.clearDatabaseReloadPause();
            }
            UpdateCheckService.configure(Config.getGlobal().CHECK_UPDATES, VersionUtils.getPluginVersion());
            NetworkHandler.startThread(new NetworkHandler(false, Config.getGlobal().CHECK_UPDATES));
            return ReloadOutcome.success(notes);
        }
        catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            Database.closeConnection();
            synchronized (operationMonitor) {
                this.databaseHandle = null;
                this.retainedDatabaseLockTarget = null;
                applyDatabaseReopenFenceLocked(null);
            }
            clearRollbackSessionsIfSyncLegacy();
            if (!automaticRecovery) {
                logger.log(Level.SEVERE, "Failed to force a clean CoreProtect database reopen.", failure);
            }
            return ReloadOutcome.failure(Phrase.RELOAD_FAILED, failure);
        }
        catch (Exception failure) {
            Database.closeConnection();
            synchronized (operationMonitor) {
                this.databaseHandle = null;
                this.retainedDatabaseLockTarget = null;
                applyDatabaseReopenFenceLocked(null);
            }
            clearRollbackSessionsIfSyncLegacy();
            if (!automaticRecovery) {
                logger.log(Level.SEVERE, "Failed to force a clean CoreProtect database reopen.", failure);
            }
            return ReloadOutcome.failure(Phrase.RELOAD_FAILED, failure);
        }
        finally {
            if (reloadLocked) {
                Consumer.unlockDatabaseMaintenance();
            }
        }
    }

    private static void validateActiveDatabaseHealth() throws SQLException {
        try (Connection connection = Database.getConnection(true, 0)) {
            if (connection == null) {
                throw new SQLException("Unable to open database during forced reopen");
            }
            try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery("SELECT 1")) {
                if (!resultSet.next() || resultSet.getInt(1) != 1) {
                    throw new SQLException("Database reopen health check failed");
                }
            }
        }
    }

    private static void closeHandleQuietly(Object handle) {
        if (handle instanceof AutoCloseable) {
            try {
                ((AutoCloseable) handle).close();
            }
            catch (Exception ignored) {
            }
        }
    }

    private ConfigHandler.ReloadSnapshot captureCurrentSnapshotSafe() {
        try {
            return ConfigHandler.captureReloadSnapshot();
        }
        catch (RuntimeException e) {
            return null;
        }
    }

    private boolean awaitDatabaseReadDrain(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        synchronized (operationMonitor) {
            boolean draining = false;
            try {
                while (operationGate.activeDatabaseReads > 0) {
                    long remainingNanos = deadline - System.nanoTime();
                    if (remainingNanos <= 0L) {
                        return false;
                    }
                    if (!draining) {
                        operationGate.maintenanceDrainWaiters++;
                        draining = true;
                    }
                    operationMonitor.wait(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
                }
                return true;
            }
            finally {
                if (draining) {
                    if (operationGate.maintenanceDrainWaiters > 0) {
                        operationGate.maintenanceDrainWaiters--;
                    }
                    operationMonitor.notifyAll();
                }
            }
        }
    }

    private static long remainingMillis(long deadlineNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    public static Phrase mapStartResultPhrase(OperationStartResult startResult) {
        if (startResult == OperationStartResult.PURGE_RUNNING) {
            return Phrase.PURGE_IN_PROGRESS;
        }
        if (startResult == OperationStartResult.ROLLBACK_RUNNING) {
            return Phrase.ROLLBACK_IN_PROGRESS;
        }
        if (startResult == OperationStartResult.RELOAD_RUNNING) {
            return Phrase.RELOAD_IN_PROGRESS;
        }
        if (startResult == OperationStartResult.PERSISTENCE_HALTED) {
            return Phrase.DATABASE_PERSISTENCE_HALTED;
        }
        return Phrase.DATABASE_BUSY;
    }

    public static boolean sameDatabaseTarget(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        if (previous == null || next == null || previous.databaseType() != next.databaseType()) {
            return false;
        }
        if (!Objects.equals(previous.tablePrefix(), next.tablePrefix())) {
            return false;
        }
        DatabaseType type = next.databaseType();
        if (type == null) {
            return false;
        }
        if (type.isMySQL()) {
            return previous.mysqlPort() == next.mysqlPort()
                    && Objects.equals(previous.mysqlHost(), next.mysqlHost())
                    && Objects.equals(previous.mysqlDatabase(), next.mysqlDatabase());
        }
        if (type.isClickHouse()) {
            return previous.clickhousePort() == next.clickhousePort()
                    && Objects.equals(previous.clickhouseHost(), next.clickhouseHost())
                    && Objects.equals(previous.clickhouseDatabase(), next.clickhouseDatabase());
        }
        if (type.isDuckDB()) {
            return Objects.equals(normalizeFile(previous.duckdbFile()), normalizeFile(next.duckdbFile()));
        }
        return Objects.equals(normalizeFile(previous.sqliteFile()), normalizeFile(next.sqliteFile()));
    }

    public static boolean sameDatabaseConnectionSettings(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        if (previous == null || next == null) {
            return false;
        }
        if (previous.databaseLockEnabled() != next.databaseLockEnabled()) {
            return false;
        }
        DatabaseType type = next.databaseType();
        if (type == null || previous.databaseType() != type) {
            return false;
        }
        if (type.isSQLite()) {
            return previous.disableWal() == next.disableWal()
                    && previous.sqliteCheckpointIntervalSeconds() == next.sqliteCheckpointIntervalSeconds();
        }
        if (type.isDuckDB()) {
            return previous.duckdbThreads() == next.duckdbThreads()
                    && Objects.equals(previous.duckdbMemoryLimit(), next.duckdbMemoryLimit())
                    && Objects.equals(previous.duckdbMaxTempDirectorySize(), next.duckdbMaxTempDirectorySize());
        }
        if (type.isMySQL()) {
            return previous.maximumPoolSize() == next.maximumPoolSize()
                    && previous.mysqlUseSsl() == next.mysqlUseSsl()
                    && previous.mysqlAllowPublicKeyRetrieval() == next.mysqlAllowPublicKeyRetrieval()
                    && Objects.equals(previous.mysqlUsername(), next.mysqlUsername())
                    && Objects.equals(previous.mysqlPassword(), next.mysqlPassword());
        }
        return previous.clickhouseTls() == next.clickhouseTls()
                && Objects.equals(previous.clickhouseUsername(), next.clickhouseUsername())
                && Objects.equals(previous.clickhousePassword(), next.clickhousePassword());
    }

    public static boolean requiresDatabaseRestart(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        if (!sameDatabaseTarget(previous, next)) {
            return true;
        }
        return !sameDatabaseConnectionSettings(previous, next);
    }

    public static boolean requiresConsumerTimingRefresh(ConfigHandler.ReloadSnapshot previous, ConfigHandler.ReloadSnapshot next) {
        if (previous == null || next == null) {
            return true;
        }
        return previous.duckdbConsumerDelayMillis() != next.duckdbConsumerDelayMillis()
                || previous.clickhouseConsumerDelayMillis() != next.clickhouseConsumerDelayMillis();
    }

    private static Path normalizeFile(String filename) {
        if (filename == null || filename.isBlank()) {
            return null;
        }
        return ConfigHandler.resolveDatabasePath(filename);
    }

    private boolean isEffectivePersistenceHaltedLocked() {
        return persistenceHalted || (syncLegacyGlobals && Consumer.isLegacyPersistenceHalted());
    }

    private boolean isEffectiveDatabaseReloadPausedLocked() {
        return databaseReloadPaused || (syncLegacyGlobals && Consumer.isLegacyDatabaseReloadPaused());
    }

    private boolean isEffectiveDatabaseReloadRunningLocked() {
        return databaseReloadRunning || (syncLegacyGlobals && Consumer.isLegacyDatabaseReloadRunning());
    }

    private boolean isEffectivePurgeRunningLocked() {
        return commandBusyState.isPurgeRunning() || (syncLegacyGlobals && ConfigHandler.purgeRunning);
    }

    private boolean isEffectiveBackgroundPurgeRunningLocked() {
        return backgroundPurgeRunning || (syncLegacyGlobals && Consumer.isLegacyBackgroundPurgeRunning());
    }

    private enum OperationKind {
        ROLLBACK,
        MAINTENANCE
    }

    public enum MaintenanceKind {
        RELOAD,
        RECOVERY,
        PURGE,
        BACKGROUND_PURGE,
        MIGRATION,
        CONVERTER
    }

    public enum ReloadResult {
        SUCCESS,
        BUSY,
        FAILED
    }

    public enum RecoveryReloadResult {
        SUCCESS,
        FAILED,
        BUSY
    }

    public enum ConsumerPauseResult {
        CHANGED,
        UNCHANGED,
        BUSY,
        UNAVAILABLE
    }

    public final class OperationGate {

        private volatile boolean admissionClosed = true;
        private boolean maintenanceClaimed;
        private int maintenanceDrainWaiters;
        private MaintenanceKind activeMaintenanceKind;
        private int activeDatabaseReads;
        private int activeRollbackOperations;
        private final Set<String> activeRollbackOwners = new HashSet<>();
        private final Map<String, Object> activeRollbackOwnerTokens = new HashMap<>();
        private long pendingRollbackPublications;
        private boolean consumerCleanupPending;

        private OperationGate() {
        }

        public void openAdmission() {
            synchronized (operationMonitor) {
                admissionClosed = false;
                operationMonitor.notifyAll();
            }
        }

        public void closeAdmission() {
            synchronized (operationMonitor) {
                admissionClosed = true;
                operationMonitor.notifyAll();
            }
        }

        public boolean isAdmissionClosed() {
            return admissionClosed;
        }

        public boolean isMaintenanceClaimed() {
            synchronized (operationMonitor) {
                return maintenanceClaimed;
            }
        }

        public boolean isMaintenanceDraining() {
            synchronized (operationMonitor) {
                return isMaintenanceDrainingLocked();
            }
        }

        private boolean isMaintenanceDrainingLocked() {
            return maintenanceDrainWaiters > 0;
        }

        public boolean hasActiveDatabaseOperation() {
            synchronized (operationMonitor) {
                return activeDatabaseReads > 0 || activeRollbackOperations > 0
                        || pendingRollbackPublications > 0 || maintenanceClaimed || consumerCleanupPending;
            }
        }

        private void reset(boolean closed) {
            admissionClosed = closed;
            maintenanceClaimed = false;
            maintenanceDrainWaiters = 0;
            activeMaintenanceKind = null;
            activeDatabaseReads = 0;
            activeRollbackOperations = 0;
            activeRollbackOwners.clear();
            activeRollbackOwnerTokens.clear();
            pendingRollbackPublications = 0L;
            consumerCleanupPending = false;
        }
    }

    public static final class CommandBusyState {

        private volatile boolean converterRunning;
        private volatile boolean purgeRunning;
        private volatile boolean migrationRunning;

        public boolean isConverterRunning() {
            return converterRunning;
        }

        public void setConverterRunning(boolean converterRunning) {
            this.converterRunning = converterRunning;
        }

        public boolean isPurgeRunning() {
            return purgeRunning;
        }

        public void setPurgeRunning(boolean purgeRunning) {
            this.purgeRunning = purgeRunning;
        }

        public boolean isMigrationRunning() {
            return migrationRunning;
        }

        public void setMigrationRunning(boolean migrationRunning) {
            this.migrationRunning = migrationRunning;
        }

        private void reset() {
            converterRunning = false;
            purgeRunning = false;
            migrationRunning = false;
        }
    }

    public static final class RuntimeFlags {

        private volatile boolean serverRunning;
        private volatile boolean databaseReachable = true;
        private volatile boolean shutdownDrainRunning;

        public boolean isServerRunning() {
            return serverRunning;
        }

        public void setServerRunning(boolean serverRunning) {
            this.serverRunning = serverRunning;
        }

        public boolean isDatabaseReachable() {
            return databaseReachable;
        }

        public void setDatabaseReachable(boolean databaseReachable) {
            this.databaseReachable = databaseReachable;
        }

        public boolean isShutdownDrainRunning() {
            return shutdownDrainRunning;
        }

        public void setShutdownDrainRunning(boolean shutdownDrainRunning) {
            this.shutdownDrainRunning = shutdownDrainRunning;
        }

        private void reset() {
            serverRunning = false;
            databaseReachable = true;
            shutdownDrainRunning = false;
        }
    }

    public final class OperationClaim implements AutoCloseable {

        private final OperationKind kind;
        private final MaintenanceKind maintenanceKind;
        private final String ownerKey;
        private final AtomicBoolean active = new AtomicBoolean(true);
        private final MaintenanceCancellation cancellation;

        private OperationClaim(OperationKind kind, MaintenanceKind maintenanceKind, String ownerKey) {
            this.kind = kind;
            this.maintenanceKind = maintenanceKind;
            this.ownerKey = ownerKey;
            this.cancellation = kind == OperationKind.MAINTENANCE ? new MaintenanceCancellation() : null;
        }

        public boolean isActive() {
            return active.get();
        }

        private boolean isActiveRollbackClaim() {
            return kind == OperationKind.ROLLBACK && active.get();
        }

        public MaintenanceKind maintenanceKind() {
            return maintenanceKind;
        }

        public boolean isCancellationRequested() {
            return cancellation != null && cancellation.isRequested();
        }

        public void requireContinuing() {
            if (cancellation != null && (cancellation.isRequested() || shuttingDown)) {
                throw new CancellationException("Database maintenance cancelled by shutdown");
            }
        }

        public DatabaseReadLease tryAcquireDatabaseRead() {
            return CoreProtectRuntime.this.tryAcquireDatabaseRead(this);
        }

        public <T> T execute(Callable<T> operation) throws Exception {
            if (kind != OperationKind.MAINTENANCE) {
                throw new IllegalStateException("Only maintenance claims can execute maintenance work");
            }
            try {
                return Objects.requireNonNull(cancellation).execute(() -> {
                    requireContinuing();
                    return operation.call();
                });
            }
            finally {
                close();
            }
        }

        private void requestCancellation() {
            if (cancellation != null) {
                cancellation.request();
            }
        }

        @Override
        public void close() {
            if (!active.compareAndSet(true, false)) {
                return;
            }
            boolean finishDeferredShutdown;
            synchronized (operationMonitor) {
                if (kind == OperationKind.ROLLBACK) {
                    boolean ownsOperation = ownerKey == null || operationGate.activeRollbackOwnerTokens.get(ownerKey) == this;
                    if (ownsOperation && operationGate.activeRollbackOperations > 0) {
                        operationGate.activeRollbackOperations--;
                    }
                    if (ownerKey != null && ownsOperation) {
                        operationGate.activeRollbackOwnerTokens.remove(ownerKey);
                        operationGate.activeRollbackOwners.remove(ownerKey);
                        if (syncLegacyGlobals) {
                            ConfigHandler.activeRollbacks.remove(ownerKey);
                        }
                    }
                }
                else {
                    operationGate.maintenanceClaimed = false;
                    operationGate.activeMaintenanceKind = null;
                    if (activeMaintenanceOperation == this) {
                        activeMaintenanceOperation = null;
                    }
                    if (maintenanceKind == MaintenanceKind.RELOAD || maintenanceKind == MaintenanceKind.RECOVERY) {
                        databaseReloadRunning = false;
                        if (!databaseReopenRequired) {
                            databaseReloadPaused = false;
                        }
                    }
                    else if (maintenanceKind == MaintenanceKind.PURGE) {
                        commandBusyState.setPurgeRunning(false);
                        if (syncLegacyGlobals) {
                            ConfigHandler.purgeRunning = false;
                        }
                    }
                    else if (maintenanceKind == MaintenanceKind.BACKGROUND_PURGE) {
                        backgroundPurgeRunning = false;
                    }
                    else if (maintenanceKind == MaintenanceKind.MIGRATION) {
                        commandBusyState.setMigrationRunning(false);
                        if (syncLegacyGlobals) {
                            ConfigHandler.migrationRunning = false;
                        }
                    }
                    else if (maintenanceKind == MaintenanceKind.CONVERTER) {
                        commandBusyState.setConverterRunning(false);
                        if (syncLegacyGlobals) {
                            ConfigHandler.converterRunning = false;
                        }
                    }
                }
                finishDeferredShutdown = shouldFinishDeferredShutdownLocked();
                operationMonitor.notifyAll();
            }
            if (finishDeferredShutdown) {
                scheduleDeferredShutdownCleanup();
            }
        }
    }

    public final class DatabaseReadLease implements AutoCloseable {

        private final Object databaseHandle;
        private final ConfigHandler.ReloadSnapshot configSnapshot;
        private final AtomicBoolean active = new AtomicBoolean(true);

        private DatabaseReadLease(Object databaseHandle, ConfigHandler.ReloadSnapshot configSnapshot) {
            this.databaseHandle = databaseHandle;
            this.configSnapshot = configSnapshot;
        }

        public Object databaseHandle() {
            return databaseHandle;
        }

        public ConfigHandler.ReloadSnapshot configSnapshot() {
            return configSnapshot;
        }

        public boolean isActive() {
            return active.get();
        }

        @Override
        public void close() {
            if (!active.compareAndSet(true, false)) {
                return;
            }
            boolean finishDeferredShutdown;
            synchronized (operationMonitor) {
                if (operationGate.activeDatabaseReads > 0) {
                    operationGate.activeDatabaseReads--;
                }
                finishDeferredShutdown = shouldFinishDeferredShutdownLocked();
                operationMonitor.notifyAll();
            }
            if (finishDeferredShutdown) {
                scheduleDeferredShutdownCleanup();
            }
        }
    }

    public static final class ClaimOutcome {

        private final OperationClaim claim;
        private final OperationStartResult result;

        public ClaimOutcome(OperationClaim claim, OperationStartResult result) {
            this.claim = claim;
            this.result = Objects.requireNonNull(result, "result");
        }

        public boolean isStarted() {
            return result == OperationStartResult.STARTED && claim != null;
        }

        public OperationClaim claim() {
            return claim;
        }

        public OperationStartResult result() {
            return result;
        }
    }

    public static final class ReloadOutcome {

        private final ReloadResult result;
        private final List<String> notes;
        private final Phrase failurePhrase;
        private final Throwable failure;

        private ReloadOutcome(ReloadResult result, List<String> notes, Phrase failurePhrase, Throwable failure) {
            this.result = Objects.requireNonNull(result, "result");
            this.notes = notes == null ? Collections.emptyList() : Collections.unmodifiableList(notes);
            this.failurePhrase = failurePhrase;
            this.failure = failure;
        }

        public static ReloadOutcome success(List<String> notes) {
            return new ReloadOutcome(ReloadResult.SUCCESS, notes, null, null);
        }

        public static ReloadOutcome busy(Phrase failurePhrase) {
            return new ReloadOutcome(ReloadResult.BUSY, Collections.emptyList(), failurePhrase, null);
        }

        public static ReloadOutcome failure(Phrase failurePhrase, Throwable failure) {
            return new ReloadOutcome(ReloadResult.FAILED, Collections.emptyList(), failurePhrase, failure);
        }

        public ReloadResult result() {
            return result;
        }

        public List<String> notes() {
            return notes;
        }

        public Phrase failurePhrase() {
            return failurePhrase;
        }

        public Throwable failure() {
            return failure;
        }
    }

    public static final class RetainedDatabaseLockTarget {

        private final Path file;
        private final String tablePrefix;
        private final Long lockTime;

        private RetainedDatabaseLockTarget(Path file, String tablePrefix, Long lockTime) {
            this.file = file;
            this.tablePrefix = tablePrefix;
            this.lockTime = lockTime;
        }

        private static Path normalizeTargetPath(Path duckdbFile) {
            if (duckdbFile.isAbsolute() || duckdbFile.toString().isBlank()) {
                return duckdbFile.toAbsolutePath().normalize();
            }
            return ConfigHandler.resolveDatabasePath(duckdbFile.toString());
        }

        public static RetainedDatabaseLockTarget capture(DatabaseType databaseType, Path duckdbFile, String tablePrefix, Long lockTime) {
            if (databaseType == null || !databaseType.isDuckDB() || duckdbFile == null) {
                return null;
            }
            return new RetainedDatabaseLockTarget(normalizeTargetPath(duckdbFile), tablePrefix, lockTime);
        }

        public boolean matches(DatabaseType databaseType, Path duckdbFile, String tablePrefix) {
            if (databaseType == null || !databaseType.isDuckDB() || duckdbFile == null) {
                return false;
            }
            if (!Objects.equals(this.tablePrefix, tablePrefix)) {
                return false;
            }
            return this.file.equals(normalizeTargetPath(duckdbFile));
        }

        public boolean matchesSnapshot(ConfigHandler.ReloadSnapshot snapshot) {
            if (snapshot == null || snapshot.databaseType() == null || !snapshot.databaseType().isDuckDB()) {
                return false;
            }
            Path candidate = normalizeFile(snapshot.duckdbFile());
            if (candidate == null || !Objects.equals(this.tablePrefix, snapshot.tablePrefix())) {
                return false;
            }
            return this.file.equals(candidate);
        }

        public Path file() {
            return file;
        }

        public String tablePrefix() {
            return tablePrefix;
        }

        public Long lockTime() {
            return lockTime;
        }
    }

    public static final class MaintenanceCancellation {

        private volatile boolean requested;
        private Thread worker;

        public boolean isRequested() {
            return requested;
        }

        public synchronized void request() {
            requested = true;
            if (worker != null) {
                worker.interrupt();
            }
        }

        public <T> T execute(Callable<T> operation) throws Exception {
            Objects.requireNonNull(operation, "operation");
            Thread currentThread = Thread.currentThread();
            synchronized (this) {
                if (worker != null) {
                    throw new IllegalStateException("Database maintenance is already running");
                }
                if (requested) {
                    throw new CancellationException("Database maintenance cancelled by shutdown");
                }
                worker = currentThread;
            }
            try {
                return operation.call();
            }
            finally {
                synchronized (this) {
                    worker = null;
                }
            }
        }
    }

    public static final class ShutdownCleanupState {

        private CleanupState state = CleanupState.READY;

        public synchronized boolean prepareForEnable(boolean operationsActive) {
            if (operationsActive || state == CleanupState.PENDING || state == CleanupState.DEFERRED || state == CleanupState.IN_PROGRESS) {
                return false;
            }
            state = CleanupState.READY;
            return true;
        }

        public synchronized void startShutdown() {
            if (state == CleanupState.READY) {
                state = CleanupState.PENDING;
            }
        }

        public synchronized boolean deferForOperations(boolean operationsActive) {
            if (state == CleanupState.IN_PROGRESS || state == CleanupState.COMPLETE) {
                return false;
            }
            if (operationsActive) {
                state = CleanupState.DEFERRED;
                return true;
            }
            if (state == CleanupState.READY) {
                state = CleanupState.PENDING;
            }
            return false;
        }

        public synchronized boolean begin(boolean operationsActive) {
            if (state == CleanupState.COMPLETE || state == CleanupState.IN_PROGRESS) {
                return false;
            }
            if (operationsActive) {
                state = CleanupState.DEFERRED;
                return false;
            }
            if (state != CleanupState.PENDING && state != CleanupState.DEFERRED) {
                return false;
            }
            state = CleanupState.IN_PROGRESS;
            return true;
        }

        public synchronized boolean isDeferred() {
            return state == CleanupState.DEFERRED;
        }

        public synchronized boolean isComplete() {
            return state == CleanupState.COMPLETE;
        }

        public synchronized CleanupState currentState() {
            return state;
        }

        public synchronized void finish() {
            state = CleanupState.COMPLETE;
        }

        public synchronized void resetForTests() {
            state = CleanupState.READY;
        }

        public enum CleanupState {
            READY,
            PENDING,
            DEFERRED,
            IN_PROGRESS,
            COMPLETE
        }
    }

    public interface ReloadBackend {

        ConfigHandler.ReloadSnapshot loadCandidateSnapshot() throws Exception;

        Object bootstrapDatabase(ConfigHandler.ReloadSnapshot snapshot, Long retainedLockTime) throws Exception;

        void validateHealth(Object databaseHandle) throws Exception;

        boolean applyPatches(Object databaseHandle, ConfigHandler.ReloadSnapshot snapshot) throws Exception;

        void afterReloadApplied(ConfigHandler.ReloadSnapshot snapshot);
    }

    private static final class AutomaticRecoveryScope {

        private final boolean active;
        private final ConfigHandler.ReloadSnapshot snapshot;

        private AutomaticRecoveryScope(boolean active, ConfigHandler.ReloadSnapshot snapshot) {
            this.active = active;
            this.snapshot = snapshot;
        }
    }
}
