package net.coreprotect.services;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import java.util.regex.Pattern;

public final class BuildMetadata {

    private static final String BUILD_PROPERTIES = "coreprotect-build.properties";
    private static final String PLUGIN_VERSION_KEY = "coreprotect.version";
    private static final String EDITION_BRANCH_KEY = "coreprotect.branch";
    private static final Pattern PLUGIN_VERSION_PATTERN = Pattern.compile("^\\d+(?:\\.\\d+)*(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?$");
    private static final BuildMetadata DEFAULT = fromClassLoader(BuildMetadata.class.getClassLoader());

    private final String pluginVersion;
    private final String editionBranch;
    private final String validationError;

    private BuildMetadata(String pluginVersion, String editionBranch, String validationError) {
        this.pluginVersion = pluginVersion;
        this.editionBranch = editionBranch;
        this.validationError = validationError;
    }

    public static String pluginVersion() {
        return DEFAULT.pluginVersion;
    }

    public static String editionBranch() {
        return DEFAULT.editionBranch;
    }

    public static String validationError() {
        return DEFAULT.validationError;
    }

    public static boolean isValid() {
        return DEFAULT.validationError == null;
    }

    String getPluginVersion() {
        return pluginVersion;
    }

    String getEditionBranch() {
        return editionBranch;
    }

    String getValidationError() {
        return validationError;
    }

    boolean isMetadataValid() {
        return validationError == null;
    }

    static BuildMetadata fromClassLoader(ClassLoader classLoader) {
        if (classLoader == null) {
            return new BuildMetadata("", "", "Missing build metadata resource: " + BUILD_PROPERTIES);
        }
        try (InputStream stream = classLoader.getResourceAsStream(BUILD_PROPERTIES)) {
            return fromStream(stream);
        }
        catch (IOException | IllegalArgumentException e) {
            return new BuildMetadata("", "", "Failed to load build metadata resource: " + BUILD_PROPERTIES);
        }
    }

    static BuildMetadata fromStream(InputStream stream) {
        if (stream == null) {
            return new BuildMetadata("", "", "Missing build metadata resource: " + BUILD_PROPERTIES);
        }
        try {
            Properties properties = new Properties();
            properties.load(stream);
            return fromProperties(properties);
        }
        catch (IOException | IllegalArgumentException e) {
            return new BuildMetadata("", "", "Failed to load build metadata resource: " + BUILD_PROPERTIES);
        }
    }

    static BuildMetadata fromProperties(Properties properties) {
        if (properties == null) {
            return new BuildMetadata("", "", "Missing build metadata properties");
        }
        String rawBranch = trimToNull(properties.getProperty(EDITION_BRANCH_KEY));
        String branch = normalizeBranch(rawBranch);

        String version = trimToNull(properties.getProperty(PLUGIN_VERSION_KEY));
        if (version == null) {
            return new BuildMetadata("", branch, "Missing build metadata property: " + PLUGIN_VERSION_KEY);
        }
        if (isUnfilteredPlaceholder(version)) {
            return new BuildMetadata("", branch, "Unfiltered build metadata property: " + PLUGIN_VERSION_KEY);
        }
        if (!PLUGIN_VERSION_PATTERN.matcher(version).matches()) {
            return new BuildMetadata("", branch, "Invalid CoreProtect version format: " + version);
        }
        if (!hasPositiveNumericComponent(version)) {
            return new BuildMetadata("", branch, "CoreProtect version must be greater than 0: " + version);
        }
        return new BuildMetadata(version, branch, null);
    }

    private static String normalizeBranch(String branch) {
        if (branch == null) {
            return "";
        }
        String trimmed = branch.trim();
        while (trimmed.startsWith("-")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty() || isUnfilteredPlaceholder(trimmed)) {
            return "";
        }
        return "-" + trimmed;
    }

    private static boolean isUnfilteredPlaceholder(String value) {
        return value.startsWith("${") && value.endsWith("}");
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean hasPositiveNumericComponent(String version) {
        String numeric = version;
        int dash = numeric.indexOf('-');
        int plus = numeric.indexOf('+');
        int cut = -1;
        if (dash >= 0 && plus >= 0) {
            cut = Math.min(dash, plus);
        }
        else if (dash >= 0) {
            cut = dash;
        }
        else if (plus >= 0) {
            cut = plus;
        }
        if (cut >= 0) {
            numeric = numeric.substring(0, cut);
        }
        for (String part : numeric.split("\\.")) {
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) != '0') {
                    return true;
                }
            }
        }
        return false;
    }
}
