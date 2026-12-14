package net.coreprotect.model.lookup;

import java.util.List;
import java.util.Map;

import org.bukkit.Location;

import net.coreprotect.model.action.EntityActionFilter;

public final class StandardLookupRequest {
    public enum Origin {
        LOOKUP, NEAR, INSPECT
    }

    public final Filters filters;
    public final Scope scope;
    public final int page;
    public final int pageSize;
    public final LookupOutputMode outputMode;
    public final LookupRollbackState rollbackState;
    public final Origin origin;
    public final boolean requiresLookupPermission;

    public StandardLookupRequest(Filters filters, Scope scope, int page, int pageSize, LookupOutputMode outputMode, LookupRollbackState rollbackState) {
        this(filters, scope, page, pageSize, outputMode, rollbackState, Origin.LOOKUP);
    }

    public StandardLookupRequest(Filters filters, Scope scope, int page, int pageSize, LookupOutputMode outputMode, LookupRollbackState rollbackState, Origin origin) {
        this(filters, scope, page, pageSize, outputMode, rollbackState, origin, origin == Origin.LOOKUP);
    }

    public StandardLookupRequest(Filters filters, Scope scope, int page, int pageSize, LookupOutputMode outputMode, LookupRollbackState rollbackState, Origin origin, boolean requiresLookupPermission) {
        this.filters = filters;
        this.scope = scope;
        this.page = page;
        this.pageSize = pageSize;
        this.outputMode = outputMode;
        this.rollbackState = rollbackState;
        this.origin = origin;
        this.requiresLookupPermission = requiresLookupPermission;
    }

    public StandardLookupRequest forPage(int page, int pageSize) {
        return new StandardLookupRequest(filters, scope, page, pageSize, outputMode, rollbackState, origin, requiresLookupPermission);
    }

    public StandardLookupRequest forSession(int resolvedWorldId) {
        Scope resolvedScope = new Scope(scope.location, scope.x, scope.y, scope.z, scope.worldId, resolvedWorldId, null,
                scope.startTime, scope.endTime, scope.radius);
        LookupOutputMode savedMode = outputMode == LookupOutputMode.COUNT ? LookupOutputMode.DETAIL : outputMode;
        return new StandardLookupRequest(filters, resolvedScope, page, pageSize, savedMode, rollbackState, origin, requiresLookupPermission);
    }

    public static final class Filters {
        public final List<String> users;
        public final List<Object> includedBlocks;
        public final Map<Object, Boolean> excludedBlocks;
        public final List<String> excludedUsers;
        public final List<Integer> actions;
        public final EntityActionFilter entityActions;
        public final List<String> messages;
        public final boolean implicitNearBlocks;
        public final String slimefunId;

        public Filters(List<String> users, List<Object> includedBlocks, Map<Object, Boolean> excludedBlocks, List<String> excludedUsers,
                List<Integer> actions, EntityActionFilter entityActions, List<String> messages) {
            this(users, includedBlocks, excludedBlocks, excludedUsers, actions, entityActions, messages, false);
        }

        public Filters(List<String> users, List<Object> includedBlocks, Map<Object, Boolean> excludedBlocks, List<String> excludedUsers,
                List<Integer> actions, EntityActionFilter entityActions, List<String> messages, boolean implicitNearBlocks) {
            this(users, includedBlocks, excludedBlocks, excludedUsers, actions, entityActions, messages, implicitNearBlocks, null);
        }

        public Filters(List<String> users, List<Object> includedBlocks, Map<Object, Boolean> excludedBlocks, List<String> excludedUsers,
                List<Integer> actions, EntityActionFilter entityActions, List<String> messages, boolean implicitNearBlocks, String slimefunId) {
            this.users = List.copyOf(users);
            this.includedBlocks = List.copyOf(includedBlocks);
            this.excludedBlocks = Map.copyOf(excludedBlocks);
            this.excludedUsers = List.copyOf(excludedUsers);
            this.actions = List.copyOf(actions);
            this.entityActions = entityActions;
            this.messages = List.copyOf(messages);
            this.implicitNearBlocks = implicitNearBlocks;
            this.slimefunId = slimefunId;
        }
    }

    public static final class Scope {
        private final Location location;
        public final int x;
        public final int y;
        public final int z;
        public final int worldId;
        public final int explicitWorldId;
        public final String pendingWorldName;
        public final long startTime;
        public final long endTime;
        private final Integer[] radius;
        public Scope(Location location, int x, int y, int z, int worldId, int explicitWorldId, String pendingWorldName,
                long startTime, long endTime, Integer[] radius) {
            this.location = location == null ? null : location.clone();
            this.x = x;
            this.y = y;
            this.z = z;
            this.worldId = worldId;
            this.explicitWorldId = explicitWorldId;
            this.pendingWorldName = pendingWorldName;
            this.startTime = startTime;
            this.endTime = endTime;
            this.radius = radius == null ? null : radius.clone();
        }

        public Location location() {
            return location == null ? null : location.clone();
        }

        public Integer[] radius() {
            return radius == null ? null : radius.clone();
        }
    }
}
