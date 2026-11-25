package net.coreprotect.utility;

import java.util.Locale;
import java.util.Objects;

public final class MinecraftVersion implements Comparable<MinecraftVersion> {

    public static final MinecraftVersion UNKNOWN = new MinecraftVersion("unknown", 0, 0, 0);

    private final String raw;
    private final int major;
    private final int minor;
    private final int patch;

    private MinecraftVersion(String raw, int major, int minor, int patch) {
        this.raw = raw;
        this.major = major;
        this.minor = minor;
        this.patch = patch;
    }

    public static MinecraftVersion of(int major, int minor) {
        return of(major, minor, 0);
    }

    public static MinecraftVersion of(int major, int minor, int patch) {
        if (major < 0 || minor < 0 || patch < 0) {
            throw new IllegalArgumentException("Version components must be non-negative");
        }
        if (major == 0 && minor == 0 && patch == 0) {
            return UNKNOWN;
        }
        String formatted = patch == 0 ? major + "." + minor : major + "." + minor + "." + patch;
        return new MinecraftVersion(formatted, major, minor, patch);
    }

    public static MinecraftVersion parse(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return UNKNOWN;
        }
        String numeric = value.toLowerCase(Locale.ROOT).split("[+-]", 2)[0];
        String[] parts = numeric.split("\\.");
        int major = parsePart(parts, 0);
        int minor = parsePart(parts, 1);
        int patch = parsePart(parts, 2);
        if (major == 0 && minor == 0 && patch == 0) {
            return UNKNOWN;
        }
        return new MinecraftVersion(value, major, minor, patch);
    }

    public static MinecraftVersion fromAdapterVersion(int adapterVersion) {
        if (adapterVersion <= 0) {
            return UNKNOWN;
        }
        if (adapterVersion < 1000) {
            return of(1, adapterVersion, 0);
        }
        if (adapterVersion < 100000) {
            int minor = adapterVersion / 1000;
            int patch = adapterVersion % 1000;
            return of(1, minor, patch);
        }
        int major = adapterVersion / 10000;
        int minor = (adapterVersion % 10000) / 100;
        int patch = adapterVersion % 100;
        return of(major, minor, patch);
    }

    public static int toAdapterVersion(int major, int minor, int patch) {
        if (major <= 0 || minor < 0 || patch < 0) {
            return 0;
        }
        if (major == 1) {
            return minor == 21 && patch >= 5 ? (minor * 1000) + patch : minor;
        }
        return (major * 10000) + (minor * 100) + patch;
    }

    public String raw() {
        return raw;
    }

    public int major() {
        return major;
    }

    public int minor() {
        return minor;
    }

    public int patch() {
        return patch;
    }

    public boolean isUnknown() {
        return major == 0 && minor == 0 && patch == 0;
    }

    public int toAdapterVersion() {
        return toAdapterVersion(major, minor, patch);
    }

    public boolean atLeast(int major, int minor, int patch) {
        return compareTo(of(major, minor, patch)) >= 0;
    }

    public boolean atLeast(MinecraftVersion other) {
        Objects.requireNonNull(other, "other");
        return compareTo(other) >= 0;
    }

    @Override
    public int compareTo(MinecraftVersion other) {
        Objects.requireNonNull(other, "other");
        int majorCompare = Integer.compare(major, other.major);
        if (majorCompare != 0) {
            return majorCompare;
        }
        int minorCompare = Integer.compare(minor, other.minor);
        if (minorCompare != 0) {
            return minorCompare;
        }
        return Integer.compare(patch, other.patch);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof MinecraftVersion)) {
            return false;
        }
        MinecraftVersion other = (MinecraftVersion) obj;
        return major == other.major && minor == other.minor && patch == other.patch;
    }

    @Override
    public int hashCode() {
        return Objects.hash(major, minor, patch);
    }

    @Override
    public String toString() {
        return raw;
    }

    private static int parsePart(String[] parts, int index) {
        if (index >= parts.length) {
            return 0;
        }
        String digits = parts[index].replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(digits);
        }
        catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
