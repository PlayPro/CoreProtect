package net.coreprotect.utility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

public final class AdapterRegistry<T> {

    private final List<Entry<T>> entries;
    private final Supplier<? extends T> fallback;

    private AdapterRegistry(List<Entry<T>> entries, Supplier<? extends T> fallback) {
        this.entries = entries;
        this.fallback = fallback;
    }

    public static <T> Builder<T> builder(Supplier<? extends T> fallback) {
        return new Builder<T>(Objects.requireNonNull(fallback, "fallback"));
    }

    public T resolve(int adapterVersion) {
        return resolve(MinecraftVersion.fromAdapterVersion(adapterVersion));
    }

    public T resolve(MinecraftVersion version) {
        MinecraftVersion resolved = version == null ? MinecraftVersion.UNKNOWN : version;
        for (Entry<T> entry : entries) {
            if (resolved.compareTo(entry.minimumVersion) >= 0) {
                return entry.factory.get();
            }
        }
        return fallback.get();
    }

    public static final class Builder<T> {

        private final Supplier<? extends T> fallback;
        private final List<Entry<T>> entries = new ArrayList<Entry<T>>();
        private final Set<MinecraftVersion> registeredVersions = new HashSet<MinecraftVersion>();

        private Builder(Supplier<? extends T> fallback) {
            this.fallback = fallback;
        }

        public Builder<T> register(MinecraftVersion minimumVersion, Supplier<? extends T> factory) {
            Objects.requireNonNull(minimumVersion, "minimumVersion");
            Objects.requireNonNull(factory, "factory");
            if (minimumVersion.isUnknown()) {
                throw new IllegalArgumentException("minimumVersion must not be UNKNOWN");
            }
            if (!registeredVersions.add(minimumVersion)) {
                throw new IllegalArgumentException("Duplicate minimumVersion: " + minimumVersion);
            }
            entries.add(new Entry<T>(minimumVersion, factory));
            return this;
        }

        public AdapterRegistry<T> build() {
            List<Entry<T>> sorted = new ArrayList<Entry<T>>(entries);
            sorted.sort((left, right) -> right.minimumVersion.compareTo(left.minimumVersion));
            return new AdapterRegistry<T>(Collections.unmodifiableList(sorted), fallback);
        }
    }

    private static final class Entry<T> {

        private final MinecraftVersion minimumVersion;
        private final Supplier<? extends T> factory;

        private Entry(MinecraftVersion minimumVersion, Supplier<? extends T> factory) {
            this.minimumVersion = minimumVersion;
            this.factory = factory;
        }
    }
}
