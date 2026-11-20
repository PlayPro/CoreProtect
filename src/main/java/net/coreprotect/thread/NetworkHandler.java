package net.coreprotect.thread;

import java.net.URLEncoder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.LanguageService;
import net.coreprotect.language.Phrase;
import net.coreprotect.services.CoreProtectRuntime;
import net.coreprotect.services.DonationKeyService;
import net.coreprotect.services.HttpRequestClient;
import net.coreprotect.services.UpdateCheckService;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.VersionUtils;

public class NetworkHandler implements Runnable {

    private static final long LOCAL_IO_GRACE_MILLIS = 250L;
    private static final String DEFAULT_TRANSLATE_URL = "https://coreprotect.net/translate/";
    private static final String DEFAULT_STATS_URL = "https://stats.coreprotect.net/u/?data=";
    private static final Object LOCK = new Object();
    private static final Map<Thread, NetworkHandler> ACTIVE_HANDLERS = new IdentityHashMap<>();

    private static volatile String translateUrl = DEFAULT_TRANSLATE_URL;
    private static volatile String statsBaseUrl = DEFAULT_STATS_URL;
    private static volatile int serverPort = 0;

    private boolean startup = true;
    private boolean background = false;
    private boolean translate = true;
    private volatile boolean cancelled = false;
    private volatile boolean sleeping = false;

    public NetworkHandler(boolean startup, boolean background) {
        this.startup = startup;
        this.background = background;
    }

    public static Thread startThread(NetworkHandler handler) {
        if (handler == null) {
            return null;
        }
        Thread thread = new Thread(() -> {
            try {
                handler.run();
            }
            finally {
                synchronized (LOCK) {
                    ACTIVE_HANDLERS.remove(Thread.currentThread());
                }
            }
        }, "CoreProtect-Network");
        thread.setDaemon(true);
        synchronized (LOCK) {
            if (handler.cancelled) {
                return null;
            }
            ACTIVE_HANDLERS.put(thread, handler);
            thread.start();
        }
        return thread;
    }

    public static void stopThreads(long timeoutMillis) {
        List<Map.Entry<Thread, NetworkHandler>> snapshot;
        synchronized (LOCK) {
            if (ACTIVE_HANDLERS.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(ACTIVE_HANDLERS.entrySet());
        }

        for (Map.Entry<Thread, NetworkHandler> entry : snapshot) {
            entry.getValue().cancelled = true;
            if (entry.getValue().sleeping) {
                entry.getKey().interrupt();
            }
        }

        long boundedTimeout = Math.max(0L, timeoutMillis);
        if (boundedTimeout == 0L) {
            interruptAlive(snapshot);
            return;
        }

        boolean callerInterrupted = Thread.interrupted();
        try {
            long startNanos = System.nanoTime();
            long totalDeadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(boundedTimeout);
            if (!callerInterrupted) {
                long graceDeadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(Math.min(LOCAL_IO_GRACE_MILLIS, boundedTimeout));
                try {
                    joinUntil(snapshot, graceDeadlineNanos);
                }
                catch (InterruptedException e) {
                    callerInterrupted = true;
                }
            }
            interruptAlive(snapshot);
            while (System.nanoTime() < totalDeadlineNanos) {
                try {
                    joinUntil(snapshot, totalDeadlineNanos);
                    break;
                }
                catch (InterruptedException e) {
                    callerInterrupted = true;
                    interruptAlive(snapshot);
                }
            }
        }
        finally {
            if (callerInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean isAborted() {
        return cancelled || Thread.currentThread().isInterrupted();
    }

    private boolean isTranslationAborted() {
        return isAborted()
                || !ConfigHandler.serverRunning
                || (CoreProtectRuntime.hasBoundActiveRuntime() && CoreProtectRuntime.active().isShuttingDown());
    }

    private boolean sleepInterruptibly(long millis) {
        if (isAborted()) {
            return false;
        }
        sleeping = true;
        try {
            if (isAborted()) {
                return false;
            }
            Thread.sleep(millis);
            return !isAborted();
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        finally {
            sleeping = false;
        }
    }

    private static void interruptAlive(List<Map.Entry<Thread, NetworkHandler>> snapshot) {
        for (Map.Entry<Thread, NetworkHandler> entry : snapshot) {
            Thread thread = entry.getKey();
            if (thread.isAlive()) {
                thread.interrupt();
            }
        }
    }

    private static void joinUntil(List<Map.Entry<Thread, NetworkHandler>> snapshot, long deadlineNanos) throws InterruptedException {
        for (Map.Entry<Thread, NetworkHandler> entry : snapshot) {
            Thread thread = entry.getKey();
            if (!thread.isAlive()) {
                continue;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                break;
            }
            long millis = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
            int nanos = (int) (remainingNanos - TimeUnit.MILLISECONDS.toNanos(millis));
            if (millis > 0L || nanos > 0) {
                thread.join(millis, nanos);
            }
        }
    }

    public static String latestVersion() {
        return UpdateCheckService.latestVersion();
    }

    public static String latestEdgeVersion() {
        return UpdateCheckService.latestEdgeVersion();
    }

    public static String donationKey() {
        return DonationKeyService.verifiedSupportId();
    }

    public static void setServerPort(int port) {
        serverPort = port;
    }

    public static void loadCachedLicense() {
        DonationKeyService.loadCachedLicense(resolveDataDirectory(), Config.getGlobal().DONATION_KEY);
    }

    public static void refreshUpdatesIfStale() {
        UpdateCheckService.refreshIfStale();
    }

    static void setEndpointsForTesting(String licenseBase, String translate, String updateVersion, String updateEdgeVersion, String statsBase) {
        DonationKeyService.setLicenseBaseUrlForTesting(licenseBase);
        translateUrl = translate == null ? DEFAULT_TRANSLATE_URL : translate;
        UpdateCheckService.setEndpointsForTesting(updateVersion, updateEdgeVersion);
        statsBaseUrl = statsBase == null ? DEFAULT_STATS_URL : statsBase;
    }

    static void resetEndpoints() {
        DonationKeyService.resetBaseUrlForTesting();
        translateUrl = DEFAULT_TRANSLATE_URL;
        UpdateCheckService.resetEndpoints();
        statsBaseUrl = DEFAULT_STATS_URL;
    }

    static void resetStateForTesting() {
        UpdateCheckService.resetForTesting();
        DonationKeyService.reset();
        serverPort = 0;
        resetEndpoints();
    }

    static String parseRemoteVersion(String response) {
        return UpdateCheckService.parseRemoteVersion(response);
    }

    private static Path resolveDataDirectory() {
        if (ConfigHandler.path != null && !ConfigHandler.path.trim().isEmpty()) {
            return Paths.get(ConfigHandler.path).toAbsolutePath().normalize();
        }
        CoreProtect instance = CoreProtect.getInstance();
        if (instance != null && instance.getDataFolder() != null) {
            return instance.getDataFolder().toPath().toAbsolutePath().normalize();
        }
        return Paths.get(".").toAbsolutePath().normalize();
    }

    @Override
    public void run() {
        try {
            if (isAborted() || !ConfigHandler.serverRunning) {
                return;
            }

            Path dataDirectory = resolveDataDirectory();
            DonationKeyService.refreshBlocking(
                    dataDirectory,
                    Config.getGlobal().DONATION_KEY,
                    () -> isAborted() || !ConfigHandler.serverRunning);

            if (isAborted() || !ConfigHandler.serverRunning) {
                return;
            }

            if (translate) {
                try {
                    LanguageService.translateIfNeeded(
                            dataDirectory,
                            Config.getGlobal().LANGUAGE,
                            null,
                            this::isTranslationAborted,
                            translateUrl);
                    translate = false;
                }
                catch (Exception e) {
                    if (isAborted()) {
                        return;
                    }
                    ErrorReporter.report(e);
                }
            }

            if (isAborted() || !ConfigHandler.serverRunning) {
                return;
            }

            boolean checkUpdates = Config.getGlobal().CHECK_UPDATES;
            String initialVersion = VersionUtils.getPluginVersion();
            UpdateCheckService.ensureConfigured(checkUpdates, initialVersion);
            if (!checkUpdates) {
                return;
            }

            if (startup && !sleepInterruptibly(1000L)) {
                return;
            }

            while (!isAborted() && ConfigHandler.serverRunning) {
                if (!Config.getGlobal().CHECK_UPDATES) {
                    UpdateCheckService.configure(false, VersionUtils.getPluginVersion());
                    return;
                }

                String version = VersionUtils.getPluginVersion();
                UpdateCheckService.ensureConfigured(true, version);
                boolean startupBanner = startup;
                startup = false;
                UpdateCheckService.runPeriodicCheck(
                        startupBanner,
                        () -> isAborted() || !ConfigHandler.serverRunning || !Config.getGlobal().CHECK_UPDATES);

                if (isAborted() || !ConfigHandler.serverRunning) {
                    return;
                }

                try {
                    /* Stat gathering */
                    int port = serverPort;
                    String currentKey = donationKey();
                    String stats = port + ":" + (currentKey != null ? currentKey : "") + ":" + version + ConfigHandler.EDITION_BRANCH;
                    String encodedStats = URLEncoder.encode(stats, StandardCharsets.UTF_8);
                    HttpRequestClient.execute(
                            statsBaseUrl + encodedStats,
                            "GET",
                            "CoreProtect",
                            null,
                            null,
                            false,
                            () -> isAborted() || !ConfigHandler.serverRunning);
                }
                catch (Exception e) {
                    // Unable to connect to stats.coreprotect.net
                }

                if (background && !isAborted() && ConfigHandler.serverRunning) {
                    long time = System.currentTimeMillis();
                    long sleepTime = time + 3600000; // 1 hour

                    while (!isAborted() && ConfigHandler.serverRunning && (time < sleepTime)) {
                        time = System.currentTimeMillis();
                        if (!sleepInterruptibly(1000L)) {
                            return;
                        }
                    }
                }
                else {
                    break;
                }
            }
        }
        catch (Exception e) {
            if (e instanceof ClosedByInterruptException || e instanceof InterruptedException || isAborted()) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            Chat.console(Phrase.build(Phrase.UPDATE_ERROR));
            ErrorReporter.report(e);
        }
    }
}
