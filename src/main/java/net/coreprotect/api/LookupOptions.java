package net.coreprotect.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;

/**
 * Shared options for typed lookup API methods.
 */
public final class LookupOptions {
    private final String user;
    private final long time;
    private final long endTime;
    private final RollbackState rollbackState;
    private final int radius;
    private final Location location;
    private final World world;
    private final boolean invalidLocation;
    private final int limitOffset;
    private final int limitCount;
    private final List<Material> includeMaterials;
    private final List<Material> excludeMaterials;
    private final List<String> users;
    private final List<String> excludeUsers;
    private final List<String> victims;
    private final List<String> excludeVictims;
    private final List<String> textStartsWithAny;
    private final List<String> textStartsWithNone;
    private final List<ContainerAction> containerActions;
    private final List<ItemAction> itemActions;
    private final List<InventoryAction> inventoryActions;
    private final List<BlockAction> blockActions;
    private final List<SessionAction> sessionActions;
    private final List<EntityAction> entityActions;
    private final List<EntityType> includeEntities;
    private final List<EntityType> excludeEntities;

    private LookupOptions(Builder builder) {
        this.user = builder.user;
        this.time = builder.time;
        this.endTime = builder.endTime;
        this.rollbackState = builder.rollbackState;
        this.radius = builder.radius;
        this.location = builder.location;
        this.world = builder.world;
        this.invalidLocation = builder.invalidLocation;
        this.limitOffset = builder.limitOffset;
        this.limitCount = builder.limitCount;
        this.includeMaterials = builder.includeMaterials;
        this.excludeMaterials = builder.excludeMaterials;
        this.users = builder.users;
        this.excludeUsers = builder.excludeUsers;
        this.victims = builder.victims;
        this.excludeVictims = builder.excludeVictims;
        this.textStartsWithAny = builder.textStartsWithAny;
        this.textStartsWithNone = builder.textStartsWithNone;
        this.containerActions = builder.containerActions;
        this.itemActions = builder.itemActions;
        this.inventoryActions = builder.inventoryActions;
        this.blockActions = builder.blockActions;
        this.sessionActions = builder.sessionActions;
        this.entityActions = builder.entityActions;
        this.includeEntities = builder.includeEntities;
        this.excludeEntities = builder.excludeEntities;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getUser() {
        return user;
    }

    public int getTime() {
        return LookupFilter.clampToInt(time);
    }

    long getTimeSeconds() {
        return time;
    }

    public long getEndTime() {
        return endTime;
    }

    public RollbackState getRollbackState() {
        return rollbackState;
    }

    public int getRadius() {
        return radius;
    }

    public Location getLocation() {
        return location == null ? null : location.clone();
    }

    public World getWorld() {
        return world;
    }

    boolean hasInvalidLocation() {
        return invalidLocation;
    }

    public int getLimitOffset() {
        return limitOffset;
    }

    public int getLimitCount() {
        return limitCount;
    }

    public boolean hasLimit() {
        return limitOffset >= 0 && limitCount >= 0;
    }

    public List<Material> getIncludeMaterials() {
        return includeMaterials;
    }

    public List<Material> getExcludeMaterials() {
        return excludeMaterials;
    }

    public List<String> getUsers() {
        return users;
    }

    public List<String> getExcludeUsers() {
        return excludeUsers;
    }

    public List<String> getVictims() {
        return victims;
    }

    public List<String> getExcludeVictims() {
        return excludeVictims;
    }

    public List<String> getTextStartsWithAny() {
        return textStartsWithAny;
    }

    public List<String> getTextStartsWithNone() {
        return textStartsWithNone;
    }

    public List<ContainerAction> getContainerActions() {
        return containerActions;
    }

    public List<ItemAction> getItemActions() {
        return itemActions;
    }

    public List<InventoryAction> getInventoryActions() {
        return inventoryActions;
    }

    public List<BlockAction> getBlockActions() {
        return blockActions;
    }

    public List<SessionAction> getSessionActions() {
        return sessionActions;
    }

    public List<EntityAction> getEntityActions() {
        return entityActions;
    }

    public List<EntityType> getIncludeEntities() {
        return includeEntities;
    }

    public List<EntityType> getExcludeEntities() {
        return excludeEntities;
    }

    public static final class Builder {
        private String user;
        private long time;
        private long endTime;
        private RollbackState rollbackState = RollbackState.ANY;
        private int radius = -1;
        private Location location;
        private World world;
        private boolean invalidLocation;
        private int limitOffset = -1;
        private int limitCount = -1;
        private List<Material> includeMaterials = List.of();
        private List<Material> excludeMaterials = List.of();
        private List<String> users = List.of();
        private List<String> excludeUsers = List.of();
        private List<String> victims = List.of();
        private List<String> excludeVictims = List.of();
        private List<String> textStartsWithAny = List.of();
        private List<String> textStartsWithNone = List.of();
        private List<ContainerAction> containerActions = List.of();
        private List<ItemAction> itemActions = List.of();
        private List<InventoryAction> inventoryActions = List.of();
        private List<BlockAction> blockActions = List.of();
        private List<SessionAction> sessionActions = List.of();
        private List<EntityAction> entityActions = List.of();
        private List<EntityType> includeEntities = List.of();
        private List<EntityType> excludeEntities = List.of();

        private Builder() {
        }

        public Builder user(String user) {
            this.user = user;
            return this;
        }

        public Builder time(int time) {
            return timeRange(time, 0L);
        }

        public Builder time(long seconds) {
            return timeRange(seconds, 0L);
        }

        public Builder timeRange(long olderSeconds, long newerSeconds) {
            if (olderSeconds < 0L || newerSeconds < 0L) {
                throw new IllegalArgumentException("Lookup time bounds must be non-negative");
            }
            if (newerSeconds > 0L && newerSeconds >= olderSeconds) {
                throw new IllegalArgumentException("Older time bound must be greater than newer time bound");
            }
            Math.multiplyExact(olderSeconds, 1000L);
            this.time = olderSeconds;
            this.endTime = newerSeconds;
            return this;
        }

        public Builder rollbackState(RollbackState rollbackState) {
            this.rollbackState = Objects.requireNonNull(rollbackState, "rollbackState");
            return this;
        }

        public Builder location(Location location) {
            return radius(location, 0);
        }

        public Builder radius(Location location, int radius) {
            if (radius < 0) {
                throw new IllegalArgumentException("Radius must be non-negative");
            }
            this.location = location == null ? null : location.clone();
            this.world = null;
            this.radius = radius;
            this.invalidLocation = location == null;
            return this;
        }

        public Builder world(World world) {
            this.world = world;
            this.location = null;
            this.radius = -1;
            this.invalidLocation = false;
            return this;
        }

        public Builder limit(int offset, int count) {
            if ((offset < 0 || count < 0) && (offset != -1 || count != -1)) {
                throw new IllegalArgumentException("Limit requires a non-negative offset and count or (-1, -1)");
            }
            this.limitOffset = offset;
            this.limitCount = count;
            return this;
        }

        public Builder includeMaterials(List<Material> materials) {
            this.includeMaterials = List.copyOf(materials);
            return this;
        }

        public Builder excludeMaterials(List<Material> materials) {
            this.excludeMaterials = List.copyOf(materials);
            return this;
        }

        public Builder users(List<String> users) {
            this.users = List.copyOf(users);
            return this;
        }

        public Builder excludeUsers(List<String> users) {
            this.excludeUsers = List.copyOf(users);
            return this;
        }

        /**
         * Includes kills of any named player in entityLookup only, before pagination.
         * Empty means no victim restriction; unknown names never match.
         * @throws IllegalArgumentException for blank names or special users beginning with '#'
         */
        public Builder victims(List<String> victims) {
            this.victims = victimNames(victims);
            return this;
        }

        /**
         * Excludes kills of named players in entityLookup only, before pagination.
         * Other entity events and kills with an unknown victim are retained.
         * @throws IllegalArgumentException for blank names or special users beginning with '#'
         */
        public Builder excludeVictims(List<String> victims) {
            this.excludeVictims = victimNames(victims);
            return this;
        }

        private static List<String> victimNames(List<String> victims) {
            List<String> copy = List.copyOf(victims);
            for (String victim : copy) {
                if (victim.isBlank() || victim.strip().startsWith("#")) {
                    throw new IllegalArgumentException("Victim filters require player names");
                }
            }
            return copy;
        }

        /**
         * Includes chat, command and sign text matching any literal prefix.
         * Empty means no inclusion restriction. Other lookup types ignore this option.
         * @throws IllegalArgumentException if a prefix has fewer than three Unicode code points
         */
        public Builder textStartsWithAny(List<String> prefixes) {
            this.textStartsWithAny = textPrefixes(prefixes);
            return this;
        }

        /**
         * Excludes chat, command and sign text matching any literal prefix.
         * Exclusions take precedence over inclusions. A leading '-' is literal.
         * @throws IllegalArgumentException if a prefix has fewer than three Unicode code points
         */
        public Builder textStartsWithNone(List<String> prefixes) {
            this.textStartsWithNone = textPrefixes(prefixes);
            return this;
        }

        private static List<String> textPrefixes(List<String> prefixes) {
            List<String> copy = List.copyOf(prefixes);
            List<String> stripped = new ArrayList<>(copy.size());
            for (String prefix : copy) {
                String value = prefix.strip();
                if (value.codePointCount(0, value.length()) < 3) {
                    throw new IllegalArgumentException("Text filter prefixes must contain at least three code points");
                }
                stripped.add(value);
            }
            return List.copyOf(stripped);
        }

        public Builder containerActions(List<ContainerAction> actions) {
            this.containerActions = List.copyOf(actions);
            return this;
        }

        public Builder itemActions(List<ItemAction> actions) {
            this.itemActions = List.copyOf(actions);
            return this;
        }

        public Builder inventoryActions(List<InventoryAction> actions) {
            this.inventoryActions = List.copyOf(actions);
            return this;
        }

        public Builder blockActions(List<BlockAction> actions) {
            this.blockActions = List.copyOf(actions);
            return this;
        }

        public Builder sessionActions(List<SessionAction> actions) {
            this.sessionActions = List.copyOf(actions);
            return this;
        }

        public Builder entityActions(List<EntityAction> actions) {
            this.entityActions = List.copyOf(actions);
            return this;
        }

        public Builder includeEntities(List<EntityType> entities) {
            this.includeEntities = List.copyOf(entities);
            return this;
        }

        public Builder excludeEntities(List<EntityType> entities) {
            this.excludeEntities = List.copyOf(entities);
            return this;
        }

        public LookupOptions build() {
            return new LookupOptions(this);
        }
    }
}
