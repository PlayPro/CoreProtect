package net.coreprotect.utility;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Reads the identifier stored on Slimefun item metadata, without modifying it. */
public final class SlimefunItemId {
    private static final NamespacedKey ITEM_KEY = new NamespacedKey("slimefun", "slimefun_item");
    private static final int MAX_DISPLAY_LENGTH = 128;

    private SlimefunItemId() {
    }

    public static String fromMeta(ItemMeta meta) {
        if (meta == null) {
            return null;
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        try {
            String id = data.get(ITEM_KEY, PersistentDataType.STRING);
            return safeForDisplay(id) ? id : null;
        }
        catch (IllegalArgumentException ignored) {
            // A malformed or differently typed key should not break a lookup.
            return null;
        }
    }

    public static boolean matches(ItemMeta meta, String expectedId) {
        String actualId = fromMeta(meta);
        return actualId != null && expectedId != null && actualId.equalsIgnoreCase(expectedId);
    }

    // Item metadata is user-controlled and lookup tooltips contain interactive markup.
    // Only expose simple identifiers, not formatting codes or markup delimiters.
    public static boolean safeForDisplay(String id) {
        if (id == null || id.isEmpty() || id.length() > MAX_DISPLAY_LENGTH) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        return true;
    }
}
