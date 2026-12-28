package net.coreprotect.model.rollback;

import java.util.Arrays;
import java.util.Objects;

import org.bukkit.Location;

import net.coreprotect.config.Config;
import net.coreprotect.model.lookup.StandardLookupRequest;

public final class RollbackTarget {
    public final StandardLookupRequest.Scope scope;
    public final StandardLookupRequest.Filters filters;
    public final Integer containerEntityId;
    public final boolean rollbackItems;
    private final boolean rollbackEntities;

    public RollbackTarget(Location location, int worldId, Integer[] radius, long start, long end,
            StandardLookupRequest.Filters filters, Integer containerEntityId) {
        this.scope = new StandardLookupRequest.Scope(location, location == null ? 0 : location.getBlockX(),
                location == null ? 0 : location.getBlockY(), location == null ? 0 : location.getBlockZ(),
                0, worldId, null, start, end, radius);
        this.filters = filters;
        this.containerEntityId = containerEntityId;
        this.rollbackItems = Config.getGlobal().ROLLBACK_ITEMS;
        this.rollbackEntities = Config.getGlobal().ROLLBACK_ENTITIES;
    }

    public boolean matches(RollbackTarget other) {
        return scope.explicitWorldId == other.scope.explicitWorldId
                && Objects.equals(scope.location(), other.scope.location())
                && Arrays.equals(scope.radius(), other.scope.radius())
                && scope.startTime == other.scope.startTime && scope.endTime == other.scope.endTime
                && Objects.equals(containerEntityId, other.containerEntityId)
                && filters.users.equals(other.filters.users) && filters.excludedUsers.equals(other.filters.excludedUsers)
                && filters.includedBlocks.equals(other.filters.includedBlocks) && filters.excludedBlocks.equals(other.filters.excludedBlocks)
                && filters.actions.equals(other.filters.actions) && filters.entityActions == other.filters.entityActions
                && rollbackItems == other.rollbackItems && rollbackEntities == other.rollbackEntities;
    }
}
