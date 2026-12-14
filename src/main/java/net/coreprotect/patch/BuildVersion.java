package net.coreprotect.patch;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class BuildVersion implements Comparable<BuildVersion> {

    private static final Pattern VERSION_FORMAT = Pattern.compile("([0-9]+(?:[.,][0-9]+)*)(?:-([A-Za-z0-9][A-Za-z0-9._-]*))?(?:\\+[A-Za-z0-9][A-Za-z0-9._-]*)?");

    private final String display;
    private final List<Integer> components;
    private final int suffixRank;
    private final int suffixRevision;

    private BuildVersion(String display, List<Integer> components, int suffixRank, int suffixRevision) {
        this.display = display;
        this.components = List.copyOf(components);
        this.suffixRank = suffixRank;
        this.suffixRevision = suffixRevision;
    }

    public static BuildVersion parse(String raw) {
        return parseInternal(raw, false);
    }

    public static BuildVersion parseDatabaseVersion(String raw) {
        return parseInternal(raw, true);
    }

    private static BuildVersion parseInternal(String raw, boolean normalizeLegacyDatabaseFormat) {
        String display = raw == null ? "" : raw.trim();
        Matcher matcher = VERSION_FORMAT.matcher(display);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid CoreProtect version");
        }

        String[] parts = matcher.group(1).split("[.,]");
        List<Integer> components = parseNumericComponents(parts, normalizeLegacyDatabaseFormat);
        if (components.isEmpty() || components.get(0) == 0) {
            throw new IllegalArgumentException("Invalid CoreProtect version");
        }

        String suffix = matcher.group(2) == null ? "" : matcher.group(2).toLowerCase(Locale.ROOT);
        int suffixRank;
        int suffixRevision;
        if (suffix.isEmpty()) {
            suffixRank = 2;
            suffixRevision = 0;
        }
        else if (suffix.startsWith("rc")) {
            suffixRank = 1;
            suffixRevision = parseSuffixRevision(suffix.substring(2));
        }
        else {
            suffixRank = 0;
            suffixRevision = suffix.startsWith("dev") ? parseSuffixRevision(suffix.substring(3)) : 0;
        }
        return new BuildVersion(display, components, suffixRank, suffixRevision);
    }

    private static List<Integer> parseNumericComponents(String[] parts, boolean normalizeLegacyDatabaseFormat) {
        if (normalizeLegacyDatabaseFormat && parts.length == 1) {
            int compactVersion = Integer.parseInt(parts[0]);
            if (compactVersion >= 200 && compactVersion <= 209) {
                return List.of(compactVersion / 100, compactVersion % 10, 0);
            }
            return List.of(compactVersion);
        }

        if (normalizeLegacyDatabaseFormat && parts.length == 2) {
            int major = Integer.parseInt(parts[0]);
            String second = parts[1];
            if (major == 2 && second.length() == 2 && second.charAt(0) == '0') {
                return List.of(2, Integer.parseInt(second), 0);
            }
            return List.of(major, Integer.parseInt(second));
        }

        List<Integer> components = new ArrayList<>(parts.length);
        for (String part : parts) {
            components.add(Integer.parseInt(part));
        }

        if (normalizeLegacyDatabaseFormat && components.size() == 3
                && components.get(0) == 2 && components.get(1) == 0
                && components.get(2) > 0 && components.get(2) <= 9) {
            return List.of(2, components.get(2), 0);
        }

        return components;
    }

    private static int parseSuffixRevision(String value) {
        String digits = value.replaceAll("[^0-9]", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }

    public String display() {
        return display;
    }

    public List<Integer> components() {
        return components;
    }

    public int suffixRank() {
        return suffixRank;
    }

    public int suffixRevision() {
        return suffixRevision;
    }

    public Integer[] toIntegerArray() {
        Integer[] result = new Integer[Math.max(3, components.size())];
        for (int i = 0; i < result.length; i++) {
            result[i] = i < components.size() ? components.get(i) : 0;
        }
        return result;
    }

    @Override
    public int compareTo(BuildVersion other) {
        Objects.requireNonNull(other, "other");
        int length = Math.max(components.size(), other.components.size());
        for (int i = 0; i < length; i++) {
            int left = i < components.size() ? components.get(i) : 0;
            int right = i < other.components.size() ? other.components.get(i) : 0;
            int comparison = Integer.compare(left, right);
            if (comparison != 0) {
                return comparison;
            }
        }
        int rank = Integer.compare(suffixRank, other.suffixRank);
        return rank == 0 ? Integer.compare(suffixRevision, other.suffixRevision) : rank;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof BuildVersion)) {
            return false;
        }
        return compareTo((BuildVersion) obj) == 0;
    }

    @Override
    public int hashCode() {
        int end = components.size();
        while (end > 0 && components.get(end - 1) == 0) {
            end--;
        }
        int result = 1;
        for (int i = 0; i < end; i++) {
            result = 31 * result + components.get(i);
        }
        result = 31 * result + suffixRank;
        result = 31 * result + suffixRevision;
        return result;
    }

    @Override
    public String toString() {
        return display;
    }
}
