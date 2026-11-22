package net.coreprotect.database.clickhouse;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import net.coreprotect.database.PurgePolicy;

public enum ClickHouseFamily {

    ART_MAP("art_map", false),
    BLOCK("block", true),
    CHAT("chat", true),
    COMMAND("command", true),
    CONTAINER("container", true),
    ENTITY_CONTAINER("entity_container", true),
    ENTITY_INTERACTION("entity_interaction", true),
    ITEM("item", true),
    DATABASE_LOCK("database_lock", false),
    ENTITY("entity", false),
    ENTITY_SPAWN("entity_spawn", false),
    ENTITY_MAP("entity_map", false),
    MATERIAL_MAP("material_map", false),
    BLOCKDATA_MAP("blockdata_map", false),
    SESSION("session", true),
    SIGN("sign", true),
    SKULL("skull", false),
    USER("user", false),
    USERNAME_LOG("username_log", true),
    VERSION("version", false),
    WORLD("world", false);

    private static final Map<String, ClickHouseFamily> BY_TABLE_NAME;

    static {
        Map<String, ClickHouseFamily> families = new LinkedHashMap<>();
        for (ClickHouseFamily family : values()) {
            families.put(family.tableName, family);
        }
        BY_TABLE_NAME = Collections.unmodifiableMap(families);
    }

    private final String tableName;
    private final boolean longIds;

    ClickHouseFamily(String tableName, boolean longIds) {
        this.tableName = tableName;
        this.longIds = longIds;
    }

    public String getTableName() {
        return tableName;
    }

    public boolean hasLongIds() {
        return longIds;
    }

    boolean isPurgeable() {
        return PurgePolicy.isPurgeable(tableName);
    }

    boolean isWorldScoped() {
        return PurgePolicy.isWorldScoped(tableName);
    }

    public static ClickHouseFamily fromTableName(String tableName) {
        ClickHouseFamily family = BY_TABLE_NAME.get(tableName);
        if (family == null) {
            throw new IllegalArgumentException("Unknown ClickHouse event family: " + tableName);
        }
        return family;
    }

}
