package net.coreprotect.language;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import net.coreprotect.config.Config;
import net.coreprotect.config.ConfigFile;
import net.coreprotect.config.DatabaseConfigWriter;
import net.coreprotect.services.HttpRequestClient;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.VersionUtils;

public final class LanguageService {

    static final String TRANSLATE_URL = "https://coreprotect.net/translate/";
    private static final Gson GSON = new Gson();
    private static final Object LOCK = ConfigFile.LANGUAGE_LOCK;
    private static final Set<TranslationRequest> IN_FLIGHT = new HashSet<>();

    private LanguageService() {
        throw new IllegalStateException("Utility class");
    }

    public static void loadLocal(Path dataDirectory, String language, Logger logger) {
        synchronized (LOCK) {
            ConfigFile.incrementLanguageEpoch();
            Language.loadPhrases();
            if (dataDirectory == null) {
                return;
            }
            try {
                ConfigFile.init(dataDirectory, ConfigFile.LANGUAGE);
                String languageCode = normalizeLanguage(language);
                if (languageCode.startsWith("en") || languageCode.length() < 2) {
                    ConfigFile.resetCache(dataDirectory, ConfigFile.LANGUAGE_CACHE, ConfigFile.LANGUAGE);
                    return;
                }
                String pluginVersion = VersionUtils.getPluginVersion();
                if (isValidCache(dataDirectory, pluginVersion, languageCode)) {
                    try {
                        ConfigFile.init(dataDirectory, ConfigFile.LANGUAGE_CACHE);
                    }
                    catch (IOException e) {
                        ErrorReporter.report(e);
                        if (logger != null) {
                            logger.log(Level.WARNING, "Unable to load CoreProtect language cache.", e);
                        }
                    }
                }
            }
            catch (Exception e) {
                ErrorReporter.report(e);
                if (logger != null) {
                    logger.log(Level.WARNING, "Unable to load CoreProtect language phrases.", e);
                }
            }
        }
    }

    public static void translateIfNeeded(Path dataDirectory, String language, Logger logger) {
        translateIfNeeded(dataDirectory, language, logger, null, TRANSLATE_URL);
    }

    public static void translateIfNeeded(Path dataDirectory, String language, Logger logger, BooleanSupplier aborted) {
        translateIfNeeded(dataDirectory, language, logger, aborted, TRANSLATE_URL);
    }

    public static void translateIfNeeded(Path dataDirectory, String language, Logger logger, BooleanSupplier aborted, String translateUrl) {
        BooleanSupplier abortCheck = aborted != null ? aborted : () -> false;
        if (dataDirectory == null || isAborted(abortCheck)) {
            return;
        }
        String endpointUrl = translateUrl != null ? translateUrl : TRANSLATE_URL;
        Path normalizedDir = dataDirectory.toAbsolutePath().normalize();
        String languageCode = normalizeLanguage(language);
        String pluginVersion = VersionUtils.getPluginVersion();
        TranslationRequest currentRequest = null;

        try {
            Set<String> phraseNames;
            Map<String, String> requestPhrases;
            synchronized (LOCK) {
                if (isAborted(abortCheck)) {
                    return;
                }
                if (languageCode.startsWith("en") || languageCode.length() < 2) {
                    ConfigFile.resetCache(normalizedDir, ConfigFile.LANGUAGE_CACHE, ConfigFile.LANGUAGE);
                    return;
                }
                if (isValidCache(normalizedDir, pluginVersion, languageCode)) {
                    return;
                }
                if (isAborted(abortCheck)) {
                    return;
                }
                TranslationRequest request = new TranslationRequest(normalizedDir, languageCode, ConfigFile.getLanguageEpoch());
                if (!IN_FLIGHT.add(request)) {
                    return;
                }
                currentRequest = request;

                phraseNames = new HashSet<>();
                requestPhrases = new LinkedHashMap<>();
                for (Phrase phrase : Phrase.values()) {
                    phraseNames.add(phrase.name());
                    String userPhrase = phrase.getUserPhrase();
                    requestPhrases.put(phrase.name(), userPhrase == null ? "" : userPhrase);
                }
                requestPhrases.put("DATA_VERSION", pluginVersion == null ? "" : pluginVersion);
                requestPhrases.put("DATA_LANGUAGE", languageCode);
            }

            if (isAborted(abortCheck)) {
                return;
            }

            Map<Phrase, String> translated = requestTranslation(endpointUrl, requestPhrases, phraseNames, abortCheck);
            if (!translated.isEmpty() && !isAborted(abortCheck)) {
                synchronized (LOCK) {
                    if (isAborted(abortCheck) || ConfigFile.getLanguageEpoch() != currentRequest.generation) {
                        return;
                    }
                    for (Map.Entry<Phrase, String> entry : translated.entrySet()) {
                        Phrase phrase = entry.getKey();
                        if (Objects.equals(phrase.getPhrase(), phrase.getUserPhrase())) {
                            Language.setTranslatedPhrase(phrase, entry.getValue());
                        }
                    }
                    writeCache(normalizedDir.resolve(ConfigFile.LANGUAGE_CACHE), pluginVersion, languageCode, translated);
                }
            }
        }
        catch (ClosedByInterruptException e) {
            return;
        }
        catch (Exception e) {
            if (isAborted(abortCheck) || Thread.currentThread().isInterrupted()) {
                return;
            }
            ErrorReporter.report(e);
            if (logger != null) {
                logger.log(Level.WARNING, "Unable to translate CoreProtect language phrases.", e);
            }
        }
        finally {
            if (currentRequest != null) {
                synchronized (LOCK) {
                    IN_FLIGHT.remove(currentRequest);
                }
            }
        }
    }

    static boolean isValidCache(Path dataDirectory, String pluginVersion, String languageCode) throws IOException {
        if (dataDirectory == null || pluginVersion == null || pluginVersion.isEmpty() || languageCode == null || languageCode.isEmpty()) {
            return false;
        }
        Path languagePath = dataDirectory.resolve(ConfigFile.LANGUAGE);
        Path languageCachePath = dataDirectory.resolve(ConfigFile.LANGUAGE_CACHE);
        if (!Files.isRegularFile(languagePath) || !Files.isReadable(languagePath)
                || !Files.isRegularFile(languageCachePath) || !Files.isReadable(languageCachePath)) {
            return false;
        }
        try {
            String headerString;
            try (BufferedReader reader = Files.newBufferedReader(languageCachePath, StandardCharsets.UTF_8)) {
                headerString = reader.readLine();
            }
            if (headerString == null) {
                return false;
            }
            if (!headerString.isEmpty() && headerString.charAt(0) == '\uFEFF') {
                headerString = headerString.substring(1);
            }
            String expectedHeader = "# CoreProtect v" + pluginVersion + " Language Cache (" + languageCode + ")";
            if (!expectedHeader.equals(headerString)) {
                return false;
            }
            return Files.getLastModifiedTime(languagePath).toMillis() < Files.getLastModifiedTime(languageCachePath).toMillis();
        }
        catch (IOException e) {
            return false;
        }
    }

    private static void writeCache(Path cachePath, String pluginVersion, String languageCode, Map<Phrase, String> translated) throws IOException {
        StringBuilder cacheContent = new StringBuilder();
        cacheContent.append("# CoreProtect v").append(pluginVersion).append(" Language Cache (").append(languageCode).append(")");
        cacheContent.append(Config.LINE_SEPARATOR);
        for (Map.Entry<Phrase, String> entry : translated.entrySet()) {
            String key = entry.getKey().name();
            String value = ConfigFile.escapeQuotedValue(entry.getValue());
            cacheContent.append(Config.LINE_SEPARATOR);
            cacheContent.append(key);
            cacheContent.append(": ");
            cacheContent.append('"').append(value).append('"');
        }
        DatabaseConfigWriter.writeAtomically(cachePath, cacheContent.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Map<Phrase, String> requestTranslation(String translateUrl, Map<String, String> phrases, Set<String> phraseNames, BooleanSupplier abortCheck) {
        try {
            byte[] postData = buildFormPayload(phrases).getBytes(StandardCharsets.UTF_8);
            HttpRequestClient.HttpResult result = HttpRequestClient.execute(
                    translateUrl,
                    "POST",
                    "CoreProtect",
                    "application/x-www-form-urlencoded; charset=utf-8",
                    postData,
                    true,
                    abortCheck);
            if (result.status() == HttpURLConnection.HTTP_OK && result.body() != null && !isAborted(abortCheck)) {
                return parseTranslationResponse(result.body(), phraseNames);
            }
        }
        catch (Exception ignored) {
            // Preserve existing cache and suppress noisy errors on failed or aborted HTTP fetches
        }
        return Collections.emptyMap();
    }

    static String buildFormPayload(Map<String, String> phrases) {
        String json = GSON.toJson(phrases);
        return "data=" + URLEncoder.encode(json, StandardCharsets.UTF_8);
    }

    static Map<Phrase, String> parseTranslationResponse(String rawResponse, Set<String> phraseNames) {
        String response = rawResponse == null ? "" : rawResponse.trim();
        if (response.isEmpty() || !response.startsWith("{") || !response.endsWith("}")) {
            return Collections.emptyMap();
        }

        JsonElement root;
        try {
            root = new JsonParser().parse(response);
        }
        catch (JsonParseException ignored) {
            return Collections.emptyMap();
        }
        if (root == null || !root.isJsonObject()) {
            return Collections.emptyMap();
        }

        JsonObject jsonObject = root.getAsJsonObject();
        Map<Phrase, String> translated = new TreeMap<>();
        for (Map.Entry<String, JsonElement> entry : jsonObject.entrySet()) {
            if (!phraseNames.contains(entry.getKey())) {
                continue;
            }
            JsonElement element = entry.getValue();
            if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                continue;
            }
            String value = element.getAsString().trim();
            if (value.isEmpty()) {
                continue;
            }
            try {
                translated.put(Phrase.valueOf(entry.getKey()), value);
            }
            catch (IllegalArgumentException ignored) {
            }
        }
        return translated;
    }

    private static String normalizeLanguage(String language) {
        return language == null ? "en" : language.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isAborted(BooleanSupplier abortCheck) {
        return abortCheck.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    private static final class TranslationRequest {
        private final Path dataDirectory;
        private final String language;
        private final long generation;

        private TranslationRequest(Path dataDirectory, String language, long generation) {
            this.dataDirectory = dataDirectory;
            this.language = language;
            this.generation = generation;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof TranslationRequest)) {
                return false;
            }
            TranslationRequest other = (TranslationRequest) obj;
            return generation == other.generation
                    && Objects.equals(dataDirectory, other.dataDirectory)
                    && Objects.equals(language, other.language);
        }

        @Override
        public int hashCode() {
            return Objects.hash(dataDirectory, language, generation);
        }
    }
}
