package net.coreprotect.config;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

import net.coreprotect.CoreProtect;
import net.coreprotect.language.Language;
import net.coreprotect.language.Phrase;
import net.coreprotect.utility.ErrorReporter;

public class ConfigFile {

    public static final String CONFIG = "config.yml";
    public static final String LANGUAGE = "language.yml";
    public static final String LANGUAGE_CACHE = ".language";

    public static final Object LANGUAGE_LOCK = new Object();
    private static final AtomicLong LANGUAGE_EPOCH = new AtomicLong();
    private static final TreeMap<String, String> DEFAULT_VALUES = new TreeMap<>();
    private static final TreeMap<String, String> USER_VALUES = new TreeMap<>();
    private static final String DEFAULT_FILE_HEADER = "# CoreProtect Language File (en)";
    private final HashMap<String, String> lang;

    public static long getLanguageEpoch() {
        return LANGUAGE_EPOCH.get();
    }

    public static long incrementLanguageEpoch() {
        return LANGUAGE_EPOCH.incrementAndGet();
    }

    public static void init(String fileName) throws IOException {
        init(resolveDataDirectory(), fileName);
    }

    public static void init(Path dataDirectory, String fileName) throws IOException {
        Path resolvedDirectory = dataDirectory != null ? dataDirectory : resolveDataDirectory();
        synchronized (LANGUAGE_LOCK) {
            boolean isCache = fileName.startsWith(".");
            if (!isCache) {
                LANGUAGE_EPOCH.incrementAndGet();
            }
            for (Phrase phrase : Phrase.values()) {
                DEFAULT_VALUES.put(phrase.name(), phrase.getPhrase());
                USER_VALUES.put(phrase.name(), phrase.getUserPhrase());
            }

            loadFiles(resolvedDirectory, fileName, isCache);
        }
    }

    public ConfigFile() {
        this.lang = new LinkedHashMap<>();
    }

    public void load(final InputStream in, String fileName, boolean isCache) throws IOException {
        // if we fail reading, we will not corrupt our current config.
        final Map<String, String> newConfig = new LinkedHashMap<>(this.lang.size());
        ConfigFile.load(in, newConfig, true, isCache);

        this.lang.clear();
        this.lang.putAll(newConfig);

        synchronized (LANGUAGE_LOCK) {
            for (final Entry<String, String> entry : this.lang.entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                if (DEFAULT_VALUES.containsKey(key) && value.length() > 0 && (!isCache || Objects.equals(DEFAULT_VALUES.get(key), USER_VALUES.get(key)))) {
                    Phrase phrase = Phrase.valueOf(key);
                    if (!isCache) {
                        Language.setUserPhrase(phrase, value);
                    }

                    Language.setTranslatedPhrase(phrase, value);
                }
            }
        }
    }

    // this function will close in
    public static void load(final InputStream in, final Map<String, String> config, boolean forceCase) throws IOException {
        load(in, config, forceCase, false);
    }

    private static void load(final InputStream in, final Map<String, String> config, boolean forceCase, boolean strictUtf8) throws IOException {
        try (final InputStream in0 = in) {
            BufferedReader reader = new BufferedReader(strictUtf8
                    ? new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder())
                    : new InputStreamReader(in, StandardCharsets.UTF_8));
            boolean firstLine = true;
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (firstLine) {
                    firstLine = false;
                    if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                        line = line.substring(1);
                    }
                }
                String trimmedLine = line.strip();
                if (trimmedLine.isEmpty() || trimmedLine.startsWith("#")) {
                    continue;
                }

                final int split = line.indexOf(':');

                if (split == -1) {
                    continue;
                }

                String key = line.substring(0, split).strip();
                if (key.isEmpty()) {
                    continue;
                }
                String rawValue = line.substring(split + 1);
                int valueStart = 0;
                while (valueStart < rawValue.length() && Character.isWhitespace(rawValue.charAt(valueStart))) {
                    valueStart++;
                }
                char firstChar = valueStart < rawValue.length() ? rawValue.charAt(valueStart) : '\0';
                if (!forceCase || firstChar == '\'' || firstChar == '"') {
                    int commentIndex = DatabaseConfigWriter.findComment(rawValue, valueStart);
                    if (commentIndex >= 0) {
                        rawValue = rawValue.substring(0, commentIndex);
                    }
                }
                String value = unescapeValue(rawValue.strip(), forceCase);

                key = forceCase ? key.toUpperCase(Locale.ROOT) : key.toLowerCase(Locale.ROOT);
                config.put(key, value);
            }

            reader.close();
        }
    }

    private static String unescapeValue(String value, boolean unescapeLineBreaks) {
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            String inner = value.substring(1, value.length() - 1);
            StringBuilder sb = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\'' && i + 1 < inner.length() && inner.charAt(i + 1) == '\'') {
                    sb.append('\'');
                    i++;
                }
                else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            String inner = value.substring(1, value.length() - 1);
            StringBuilder sb = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(i + 1);
                    if (next == '"' || next == '\\') {
                        sb.append(next);
                        i++;
                    }
                    else if (unescapeLineBreaks && next == 'n') {
                        sb.append('\n');
                        i++;
                    }
                    else if (unescapeLineBreaks && next == 'r') {
                        sb.append('\r');
                        i++;
                    }
                    else {
                        sb.append(c);
                    }
                }
                else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }
        return value;
    }

    private static Path resolveDataDirectory() {
        final CoreProtect plugin = CoreProtect.getInstance();
        if (plugin != null && plugin.getDataFolder() != null) {
            return plugin.getDataFolder().toPath();
        }
        if (ConfigHandler.path != null && !ConfigHandler.path.isBlank()) {
            return Paths.get(ConfigHandler.path);
        }
        return Paths.get(".");
    }

    private static Map<String, byte[]> loadFiles(Path dataDirectory, String fileName, boolean isCache) throws IOException {
        final File configFolder = dataDirectory.toFile();
        if (!configFolder.exists()) {
            configFolder.mkdirs();
        }

        final Map<String, byte[]> map = new HashMap<>();
        final File globalFile = new File(configFolder, fileName);

        if (globalFile.exists()) {
            // we always add options to the global config
            final byte[] data = Files.readAllBytes(globalFile.toPath());
            map.put("config", data);

            final ConfigFile temp = new ConfigFile();
            temp.load(new ByteArrayInputStream(data), fileName, isCache);
            temp.addMissingOptions(globalFile);
        }
        else {
            final ConfigFile temp = new ConfigFile();
            temp.addMissingOptions(globalFile);
        }

        return map;
    }

    public static String escapeQuotedValue(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n");
    }

    public void addMissingOptions(final File file) throws IOException {
        if (file.getName().startsWith(".")) {
            return;
        }

        final boolean writeHeader = !file.exists() || file.length() == 0;
        final StringBuilder additions = new StringBuilder();
        if (writeHeader) {
            additions.append(DEFAULT_FILE_HEADER);
            additions.append(Config.LINE_SEPARATOR);
        }

        for (final Entry<String, String> entry : DEFAULT_VALUES.entrySet()) {
            final String key = entry.getKey();
            final String configuredValue = this.lang.get(key);
            if (configuredValue != null) {
                continue;
            }

            final String defaultValue = escapeQuotedValue(entry.getValue());
            additions.append(Config.LINE_SEPARATOR);
            additions.append(key);
            additions.append(": ");
            additions.append('"').append(defaultValue).append('"');
        }

        if (additions.length() > 0) {
            Files.writeString(file.toPath(), additions, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }

    public static void modifyLine(String fileName, String oldLine, String newLine) {
        try {
            Path path = Paths.get(ConfigHandler.path).resolve(fileName);
            if (!Files.isRegularFile(path)) {
                return;
            }
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);

            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).equalsIgnoreCase(oldLine)) {
                    if (newLine != null && newLine.length() > 0) {
                        lines.set(i, newLine);
                    }
                    else {
                        lines.remove(i);
                    }

                    break;
                }
            }

            String content = String.join(Config.LINE_SEPARATOR, lines);
            DatabaseConfigWriter.writeAtomically(path, content.getBytes(StandardCharsets.UTF_8));
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    public static void sortFile(String fileName) {
        try {
            Path path = Paths.get(ConfigHandler.path).resolve(fileName);
            if (!Files.isRegularFile(path)) {
                return;
            }
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            if (lines.size() > 2) {
                Collections.sort(lines.subList(2, lines.size()));
            }

            String content = String.join(Config.LINE_SEPARATOR, lines);
            DatabaseConfigWriter.writeAtomically(path, content.getBytes(StandardCharsets.UTF_8));
        }
        catch (Exception e) {
            ErrorReporter.report(e);
        }
    }

    public static void resetCache(String cacheName, String fileName) throws IOException {
        resetCache(resolveDataDirectory(), cacheName, fileName);
    }

    public static void resetCache(Path dataDirectory, String cacheName, String fileName) throws IOException {
        Path resolvedDirectory = dataDirectory != null ? dataDirectory : resolveDataDirectory();
        synchronized (LANGUAGE_LOCK) {
            LANGUAGE_EPOCH.incrementAndGet();
            Path file = resolvedDirectory.resolve(cacheName);
            if (Files.isDirectory(file)) {
                return;
            }
            boolean hadNonEmptyCache = Files.isRegularFile(file) && Files.size(file) > 0;
            if (Files.deleteIfExists(file) && hadNonEmptyCache && fileName != null) {
                Language.loadPhrases();
                init(resolvedDirectory, fileName);
            }
        }
    }
}
