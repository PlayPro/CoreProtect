package net.coreprotect.command.ui;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.entity.Player;

import net.coreprotect.config.ConfigHandler;
import net.coreprotect.utility.Util;

public final class UiTokenStore {

    public static final long TOKEN_TTL_MILLIS = 60_000L;
    private static final int MAX_TOKENS = 4096;

    private static final ConcurrentHashMap<String, TokenEntry> TOKENS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, AtomicLong> LATEST_REQUEST_SEQ = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, UUID> NAME_TO_UUID = new ConcurrentHashMap<>();

    private UiTokenStore() {
    }

    public static String issueToken(Player player) {
        return issueToken(player, "");
    }

    public static String issueToken(Player player, String scope) {
        if (player == null) {
            return null;
        }
        UUID uuid = player.getUniqueId();
        if (uuid == null) {
            return null;
        }
        Util.SenderConnection connection = Util.captureSenderConnection(player);
        if (!connection.isConnected()) {
            return null;
        }
        long now = System.currentTimeMillis();
        pruneExpired(now);
        enforceCapacity();

        String name = player.getName();
        if (name != null && !name.isEmpty()) {
            NAME_TO_UUID.put(name.toLowerCase(Locale.ROOT), uuid);
        }

        String token = UUID.randomUUID().toString();
        long generation = ConfigHandler.savedRollbackStore().generation();
        String safeScope = scope == null ? "" : scope;
        TOKENS.put(token, new TokenEntry(uuid, connection, generation, safeScope, now + TOKEN_TTL_MILLIS));
        return token;
    }

    public static boolean consumeToken(Player player, String token) {
        return consumeToken(player, token, null);
    }

    public static boolean consumeToken(Player player, String token, String expectedScope) {
        if (player == null || token == null || token.isEmpty()) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        if (uuid == null) {
            return false;
        }
        TokenEntry entry = TOKENS.get(token);
        if (entry == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (entry.isExpired(now)) {
            TOKENS.remove(token, entry);
            return false;
        }
        if (!entry.playerUuid.equals(uuid)) {
            return false;
        }
        if (expectedScope != null && !expectedScope.equals(entry.scope)) {
            return false;
        }
        if (!TOKENS.remove(token, entry)) {
            return false;
        }
        if (!entry.connection.isConnected()) {
            return false;
        }
        return entry.rollbackGeneration == ConfigHandler.savedRollbackStore().generation();
    }

    public static long nextRequestSeq(Player player) {
        if (player == null || player.getUniqueId() == null) {
            return 0L;
        }
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        if (name != null && !name.isEmpty()) {
            NAME_TO_UUID.put(name.toLowerCase(Locale.ROOT), uuid);
        }
        AtomicLong counter = LATEST_REQUEST_SEQ.computeIfAbsent(uuid, ignored -> new AtomicLong(0L));
        return counter.incrementAndGet();
    }

    public static long currentRequestSeq(Player player) {
        if (player == null || player.getUniqueId() == null) {
            return 0L;
        }
        AtomicLong counter = LATEST_REQUEST_SEQ.get(player.getUniqueId());
        return counter == null ? 0L : counter.get();
    }

    public static boolean isLatestRequest(Player player, long requestSeq) {
        if (player == null || player.getUniqueId() == null || requestSeq <= 0L) {
            return false;
        }
        AtomicLong counter = LATEST_REQUEST_SEQ.get(player.getUniqueId());
        return counter != null && counter.get() == requestSeq;
    }

    public static void clearPlayer(Player player) {
        if (player == null) {
            return;
        }
        String name = player.getName();
        if (name != null && !name.isEmpty()) {
            NAME_TO_UUID.remove(name.toLowerCase(Locale.ROOT));
        }
        clearUuid(player.getUniqueId());
    }

    public static void clearPlayer(String playerName) {
        if (playerName == null || playerName.isEmpty()) {
            return;
        }
        UUID uuid = NAME_TO_UUID.remove(playerName.toLowerCase(Locale.ROOT));
        clearUuid(uuid);
    }

    public static void clearAll() {
        TOKENS.clear();
        LATEST_REQUEST_SEQ.clear();
        NAME_TO_UUID.clear();
    }

    private static void clearUuid(UUID uuid) {
        if (uuid == null) {
            return;
        }
        LATEST_REQUEST_SEQ.remove(uuid);
        Iterator<Map.Entry<String, TokenEntry>> it = TOKENS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, TokenEntry> entry = it.next();
            if (uuid.equals(entry.getValue().playerUuid)) {
                it.remove();
            }
        }
    }

    private static void pruneExpired(long now) {
        Iterator<Map.Entry<String, TokenEntry>> it = TOKENS.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().isExpired(now)) {
                it.remove();
            }
        }
    }

    private static void enforceCapacity() {
        int excess = TOKENS.size() - MAX_TOKENS + 1;
        if (excess <= 0) {
            return;
        }
        Iterator<String> keys = TOKENS.keySet().iterator();
        while (excess > 0 && keys.hasNext()) {
            keys.next();
            keys.remove();
            excess--;
        }
    }

    private static final class TokenEntry {

        private final UUID playerUuid;
        private final Util.SenderConnection connection;
        private final long rollbackGeneration;
        private final String scope;
        private final long expiresAtMillis;

        private TokenEntry(UUID playerUuid, Util.SenderConnection connection, long rollbackGeneration, String scope, long expiresAtMillis) {
            this.playerUuid = playerUuid;
            this.connection = connection;
            this.rollbackGeneration = rollbackGeneration;
            this.scope = scope;
            this.expiresAtMillis = expiresAtMillis;
        }

        private boolean isExpired(long now) {
            return now >= expiresAtMillis;
        }
    }
}
