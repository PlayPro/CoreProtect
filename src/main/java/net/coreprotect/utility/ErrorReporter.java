package net.coreprotect.utility;

import java.io.DataOutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.json.simple.JSONObject;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigHandler;

public final class ErrorReporter {

    private static final String REPORT_URL = "https://error-reporting.coreprotect.net/";
    private static final int CONNECTION_TIMEOUT = 5000;
    private static final int READ_TIMEOUT = 5000;
    private static final int MAX_QUEUE_SIZE = 100;
    private static final int MAX_FINGERPRINTS = 1024;
    private static final int MAX_FRAMES = 32;
    private static final int MAX_CAUSE_DEPTH = 4;
    private static final int MAX_MESSAGE_LENGTH = 500;
    private static final long DEFAULT_POLL_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(60);

    private static final Pattern URI_PATTERN = Pattern.compile("(?:[a-zA-Z][a-zA-Z0-9+.-]*+:)++//[^\\s\"<>]++");
    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)([\"']?)\\b(password|passwd|pwd|token|secret|(?:api[-_]?|auth[-_]?|access[-_]?|private[-_]?|donation[-_]?)?key)\\1\\s*([=:])\\s*"
                    + "(?:\"(?:\\\\[\\s\\S]?|[^\"\\\\])*+\"?|'(?:\\\\[\\s\\S]?|''|[^'\\\\])*+'?|[^\\s,&;]+)");
    private static final Pattern IDENTITY_HASH_PATTERN = Pattern.compile("@[0-9a-fA-F]{4,16}");
    private static final Pattern UUID_PATTERN = Pattern.compile("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern IP_PATTERN = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");
    private static final Pattern PATH_PATTERN = Pattern.compile("([A-Za-z]:)?[/\\\\][^\\s:;]+");
    private static final Pattern LONG_NUMBER_PATTERN = Pattern.compile("\\b\\d{10,}\\b");

    private static final Map<String, Boolean> SENT_FINGERPRINTS = new LinkedHashMap<String, Boolean>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_FINGERPRINTS;
        }
    };
    private static final JSONObject SHUTDOWN_SENTINEL = new JSONObject();
    private static final Object WORKER_LOCK = new Object();
    private static volatile LinkedBlockingQueue<JSONObject> pendingReports = new LinkedBlockingQueue<>(MAX_QUEUE_SIZE);
    private static volatile boolean acceptingReports = true;
    private static volatile Thread workerThread;
    private static volatile long pollTimeoutMillis = DEFAULT_POLL_TIMEOUT_MILLIS;
    private static volatile ReportSender sender = ErrorReporter::sendHttp;

    private ErrorReporter() {
        throw new IllegalStateException("Utility class");
    }

    public static boolean report(Throwable throwable) {
        return reportInternal(throwable, true);
    }

    public static boolean report(Throwable throwable, boolean printStackTrace) {
        return reportInternal(throwable, printStackTrace);
    }

    public static void enable() {
        synchronized (WORKER_LOCK) {
            if (!acceptingReports) {
                LinkedBlockingQueue<JSONObject> previous = pendingReports;
                pendingReports = new LinkedBlockingQueue<>(MAX_QUEUE_SIZE);
                previous.clear();
                Thread activeWorker = workerThread;
                workerThread = null;
                if (activeWorker != null) {
                    activeWorker.interrupt();
                }
            }
            acceptingReports = true;
        }
    }

    public static void shutdownAndDrain(long timeoutMillis) {
        Thread workerToJoin;
        synchronized (WORKER_LOCK) {
            acceptingReports = false;
            LinkedBlockingQueue<JSONObject> reports = pendingReports;
            if (workerThread == null && !reports.isEmpty()) {
                startWorkerLocked();
            }
            workerToJoin = workerThread;
            if (workerToJoin != null) {
                reports.offer(SHUTDOWN_SENTINEL);
            }
        }
        if (workerToJoin != null && timeoutMillis > 0L) {
            try {
                workerToJoin.join(timeoutMillis);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (workerToJoin != null && (timeoutMillis <= 0L || workerToJoin.isAlive())) {
            synchronized (WORKER_LOCK) {
                if (workerThread == workerToJoin && !acceptingReports) {
                    LinkedBlockingQueue<JSONObject> previous = pendingReports;
                    pendingReports = new LinkedBlockingQueue<>(MAX_QUEUE_SIZE);
                    previous.clear();
                    workerThread = null;
                    workerToJoin.interrupt();
                }
            }
        }
    }

    public static void abortOnStartupFailure() {
        synchronized (WORKER_LOCK) {
            acceptingReports = false;
            LinkedBlockingQueue<JSONObject> previous = pendingReports;
            pendingReports = new LinkedBlockingQueue<>(MAX_QUEUE_SIZE);
            previous.clear();
            Thread activeWorker = workerThread;
            workerThread = null;
            if (activeWorker != null) {
                activeWorker.interrupt();
            }
        }
    }

    static void setSender(ReportSender reportSender) {
        sender = reportSender == null ? ErrorReporter::sendHttp : reportSender;
    }

    static void setPollTimeoutMillis(long timeoutMillis) {
        pollTimeoutMillis = Math.max(1L, timeoutMillis);
    }

    static int fingerprintCount() {
        synchronized (SENT_FINGERPRINTS) {
            return SENT_FINGERPRINTS.size();
        }
    }

    static Thread currentWorkerThread() {
        return workerThread;
    }

    static int pendingReportCount() {
        return pendingReports.size();
    }

    static void reset() {
        abortOnStartupFailure();
        synchronized (SENT_FINGERPRINTS) {
            SENT_FINGERPRINTS.clear();
        }
        synchronized (WORKER_LOCK) {
            acceptingReports = true;
        }
        pollTimeoutMillis = DEFAULT_POLL_TIMEOUT_MILLIS;
        sender = ErrorReporter::sendHttp;
    }

    private static boolean reportInternal(Throwable throwable, boolean printStackTrace) {
        if (throwable == null) {
            return false;
        }

        if (printStackTrace) {
            throwable.printStackTrace();
        }

        if (!acceptingReports || !isEnabled()) {
            return false;
        }

        String fingerprint = fingerprint(throwable);
        synchronized (WORKER_LOCK) {
            if (!acceptingReports || !addFingerprint(fingerprint)) {
                return false;
            }
            JSONObject report = buildReport(throwable, fingerprint);
            if (!pendingReports.offer(report)) {
                removeFingerprint(fingerprint);
                return false;
            }
            startWorkerLocked();
            return true;
        }
    }

    private static boolean addFingerprint(String fingerprint) {
        synchronized (SENT_FINGERPRINTS) {
            if (SENT_FINGERPRINTS.containsKey(fingerprint)) {
                SENT_FINGERPRINTS.get(fingerprint);
                return false;
            }
            SENT_FINGERPRINTS.put(fingerprint, Boolean.TRUE);
            return true;
        }
    }

    private static void removeFingerprint(String fingerprint) {
        synchronized (SENT_FINGERPRINTS) {
            SENT_FINGERPRINTS.remove(fingerprint);
        }
    }

    private static boolean isEnabled() {
        try {
            return Config.getGlobal().ERROR_REPORTING;
        }
        catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static JSONObject buildReport(Throwable throwable, String fingerprint) {
        JSONObject json = new JSONObject();
        json.put("fingerprint", fingerprint);
        json.put("plugin_version", safePluginVersion());
        json.put("branch", ConfigHandler.EDITION_BRANCH);
        json.put("java_version", System.getProperty("java.version", ""));
        json.put("server_version", safeServerVersion());
        json.put("bukkit_version", safeBukkitVersion());
        json.put("spigot", ConfigHandler.isSpigot);
        json.put("paper", ConfigHandler.isPaper);
        json.put("folia", ConfigHandler.isFolia);
        json.put("throwable", throwableJson(throwable, 0, Collections.newSetFromMap(new IdentityHashMap<>())));
        return json;
    }

    @SuppressWarnings("unchecked")
    private static JSONObject throwableJson(Throwable throwable, int depth, Set<Throwable> seen) {
        JSONObject json = new JSONObject();
        if (throwable == null || depth >= MAX_CAUSE_DEPTH || !seen.add(throwable)) {
            return json;
        }

        json.put("type", throwable.getClass().getName());
        json.put("message", normalizeMessage(throwable.getMessage()));
        json.put("stack", filteredStack(throwable.getStackTrace()));

        Throwable cause = throwable.getCause();
        if (cause != null && cause != throwable) {
            json.put("cause", throwableJson(cause, depth + 1, seen));
        }

        return json;
    }

    private static List<String> filteredStack(StackTraceElement[] stackTrace) {
        List<String> frames = new ArrayList<>();
        int firstCoreProtectFrame = -1;
        for (int i = 0; i < stackTrace.length; i++) {
            if (isCoreProtectFrame(stackTrace[i])) {
                firstCoreProtectFrame = i;
                break;
            }
        }

        if (firstCoreProtectFrame >= 0) {
            for (int i = 0; i < firstCoreProtectFrame && frames.size() < 4; i++) {
                if (!isNoiseFrame(stackTrace[i])) {
                    frames.add(stackTrace[i].toString());
                }
            }

            for (int i = firstCoreProtectFrame; i < stackTrace.length && frames.size() < MAX_FRAMES; i++) {
                if (isCoreProtectFrame(stackTrace[i])) {
                    frames.add(stackTrace[i].toString());
                }
            }
        }
        else {
            for (StackTraceElement frame : stackTrace) {
                if (frames.size() >= MAX_FRAMES) {
                    break;
                }
                if (!isNoiseFrame(frame)) {
                    frames.add(frame.toString());
                }
            }
        }

        return frames;
    }

    private static boolean isCoreProtectFrame(StackTraceElement frame) {
        return frame.getClassName().startsWith("net.coreprotect.");
    }

    private static boolean isNoiseFrame(StackTraceElement frame) {
        String className = frame.getClassName();
        return className.startsWith("java.") || className.startsWith("javax.") || className.startsWith("jdk.") || className.startsWith("sun.");
    }

    private static String fingerprint(Throwable throwable) {
        StringBuilder builder = new StringBuilder();
        builder.append(throwable.getClass().getName()).append('|');
        builder.append(normalizeMessage(throwable.getMessage())).append('|');
        appendCoreProtectFrames(builder, throwable.getStackTrace(), 3);

        Throwable cause = throwable.getCause();
        if (cause != null && cause != throwable) {
            builder.append("|cause:").append(cause.getClass().getName()).append('|');
            builder.append(normalizeMessage(cause.getMessage())).append('|');
            appendCoreProtectFrames(builder, cause.getStackTrace(), 2);
        }

        return hash(builder.toString());
    }

    private static void appendCoreProtectFrames(StringBuilder builder, StackTraceElement[] stackTrace, int limit) {
        int added = 0;
        for (StackTraceElement frame : stackTrace) {
            if (!isCoreProtectFrame(frame)) {
                continue;
            }

            if (added > 0) {
                builder.append(',');
            }
            builder.append(frame.getClassName()).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
            added++;
            if (added >= limit) {
                break;
            }
        }
    }

    private static String normalizeMessage(String message) {
        if (message == null) {
            return "";
        }

        String normalized = URI_PATTERN.matcher(message).replaceAll("<uri>");
        normalized = SECRET_PATTERN.matcher(normalized).replaceAll("$1$2$1$3<redacted>");
        normalized = IDENTITY_HASH_PATTERN.matcher(normalized).replaceAll("@");
        normalized = UUID_PATTERN.matcher(normalized).replaceAll("<uuid>");
        normalized = IP_PATTERN.matcher(normalized).replaceAll("<ip>");
        normalized = PATH_PATTERN.matcher(normalized).replaceAll("<path>");
        normalized = LONG_NUMBER_PATTERN.matcher(normalized).replaceAll("<number>");
        if (normalized.length() > MAX_MESSAGE_LENGTH) {
            normalized = normalized.substring(0, MAX_MESSAGE_LENGTH);
        }

        return normalized;
    }

    private static String hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }
        catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    private static void startWorkerLocked() {
        if (workerThread != null) {
            return;
        }

        final LinkedBlockingQueue<JSONObject> reports = pendingReports;
        Thread worker = new Thread(() -> {
            boolean interrupted = false;
            try {
                while (reports == pendingReports && !Thread.currentThread().isInterrupted()
                        && ((acceptingReports && ConfigHandler.serverRunning) || !reports.isEmpty())) {
                    JSONObject report = reports.poll(pollTimeoutMillis, TimeUnit.MILLISECONDS);
                    if (report == null || reports != pendingReports) {
                        break;
                    }
                    if (report == SHUTDOWN_SENTINEL) {
                        continue;
                    }
                    send(report);
                }
            }
            catch (InterruptedException e) {
                interrupted = true;
                Thread.currentThread().interrupt();
            }
            finally {
                synchronized (WORKER_LOCK) {
                    if (workerThread == Thread.currentThread()) {
                        workerThread = null;
                        if (!interrupted && !Thread.currentThread().isInterrupted()
                                && reports == pendingReports
                                && !reports.isEmpty()) {
                            startWorkerLocked();
                        }
                    }
                }
            }
        }, "CoreProtect Error Reporter");
        worker.setDaemon(true);
        workerThread = worker;
        worker.start();
    }

    private static void send(JSONObject report) {
        try {
            sender.send(report);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        catch (Exception e) {
            // Error reporting must never create secondary console noise.
        }
    }

    private static void sendHttp(JSONObject report) throws Exception {
        String postData = "data=" + URLEncoder.encode(report.toJSONString(), StandardCharsets.UTF_8.name());
        byte[] bytes = postData.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = null;

        try {
            URL url = URI.create(REPORT_URL).toURL();
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Accept-Charset", "UTF-8");
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
            connection.setRequestProperty("User-Agent", "CoreProtect/v" + safePluginVersion() + " (by Intelli)");
            connection.setRequestProperty("Content-Length", Integer.toString(bytes.length));
            connection.setDoOutput(true);
            connection.setInstanceFollowRedirects(true);
            connection.setUseCaches(false);
            connection.setConnectTimeout(CONNECTION_TIMEOUT);
            connection.setReadTimeout(READ_TIMEOUT);

            try (DataOutputStream outputStream = new DataOutputStream(connection.getOutputStream())) {
                outputStream.write(bytes);
            }

            connection.getResponseCode();
        }
        finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String safePluginVersion() {
        try {
            return VersionUtils.getPluginVersion() + ConfigHandler.EDITION_BRANCH;
        }
        catch (Exception e) {
            return "";
        }
    }

    private static String safeServerVersion() {
        try {
            Server server = Bukkit.getServer();
            return server != null ? server.getVersion() : "";
        }
        catch (Exception e) {
            return "";
        }
    }

    private static String safeBukkitVersion() {
        try {
            Server server = Bukkit.getServer();
            return server != null ? server.getBukkitVersion() : "";
        }
        catch (Exception e) {
            return "";
        }
    }

    @FunctionalInterface
    interface ReportSender {
        void send(JSONObject report) throws Exception;
    }
}
