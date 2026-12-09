package net.coreprotect.api.result;

import java.util.UUID;

import org.bukkit.entity.EntityType;

import net.coreprotect.model.action.LookupActions;
import net.coreprotect.utility.EntityUtils;

/**
 * Represents a logged entity spawn or kill at its original event location.
 */
public class EntityResult implements CoreProtectResult {
    private final long time;
    private final String username;
    private final String victim;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final int type;
    private final int actionId;
    private final int rolledBack;
    private final UUID entityId;

    public EntityResult(long time, String username, String world, int x, int y, int z, int type, int actionId, int rolledBack) {
        this(time, username, world, x, y, z, type, actionId, rolledBack, null, null);
    }

    public EntityResult(long time, String username, String world, int x, int y, int z, int type, int actionId, int rolledBack, UUID entityId) {
        this(time, username, world, x, y, z, type, actionId, rolledBack, entityId, null);
    }

    public EntityResult(long time, String username, String world, int x, int y, int z, int type, int actionId, int rolledBack, UUID entityId, String victim) {
        this.time = time;
        this.username = username == null ? "" : username;
        this.victim = actionId == LookupActions.ENTITY_KILL && type == 0 && victim != null && !victim.isEmpty() ? victim : null;
        this.world = world == null ? "" : world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.actionId = actionId;
        this.rolledBack = rolledBack;
        this.entityId = entityId;
    }

    public int getActionId() {
        return actionId;
    }

    public String getActionString() {
        return LookupActions.getActionString(actionId);
    }

    public String getPlayer() {
        return username;
    }

    /**
     * Returns the recorded name of the killed player, or null for other events
     * and player kills whose victim cannot be resolved.
     */
    public String getVictim() {
        return victim;
    }

    public long getTimestamp() {
        return time * 1000L;
    }

    public EntityType getEntityType() {
        if (actionId == LookupActions.ENTITY_KILL && type == 0) {
            return EntityType.PLAYER;
        }
        return EntityUtils.getEntityType(type);
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    public int getZ() {
        return z;
    }

    public UUID getEntityId() {
        return entityId;
    }

    public boolean isRolledBack() {
        return rolledBack == 1 || rolledBack == 3;
    }

    public String worldName() {
        return world;
    }
}
