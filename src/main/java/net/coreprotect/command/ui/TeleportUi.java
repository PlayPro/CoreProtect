package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;

import net.coreprotect.command.TeleportCommand;
import net.coreprotect.command.parser.ParserUtils;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.lookup.InspectSessionStore;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.WorldUtils;

public final class TeleportUi {

    private static final String KEY_WORLD = "world";
    private static final String KEY_COORDS = "coordinates";
    private static final String KEY_SEARCH = "search";

    private static final int WORLD_PAGE_SIZE = 6;
    private static final int PLAYER_SIMPLE_PAGE_SIZE = 9;
    private static final int PLAYER_SEARCH_PAGE_SIZE = 6;

    private TeleportUi() {
    }

    public static boolean open(Player player, String label) {
        if (player == null) {
            return false;
        }
        Location location = player.getLocation();
        String defaultWorld = location != null && location.getWorld() != null ? location.getWorld().getName() : "";
        return open(player, label, defaultWorld, "", null);
    }

    static boolean open(Player player, String label, String worldName, String coords, String errorMessage) {
        if (player == null) {
            return false;
        }
        String safeLabel = safeLabel(label);
        if (!requirePermission(player)) {
            return false;
        }
        if (PaperAdapter.ADAPTER == null || !PaperAdapter.ADAPTER.supportsCommandUi(player)) {
            return false;
        }

        String safeWorld = worldName == null ? "" : worldName.trim();
        String safeCoords = coords == null ? "" : coords.trim();
        String[] coordTokens = parseCoordinateTokens(safeCoords);
        String commandPreview = coordTokens != null ? formatCommandPreview(safeLabel, safeWorld, coordTokens) : "";

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_TELEPORT))
                .columns(3);

        if (!commandPreview.isEmpty()) {
            screen.addBody(LookupBuilderUi.buildPreviewLine(Phrase.build(Phrase.UI_LABEL_TELEPORT, "\0"), commandPreview));
        }
        else {
            screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + formatPlayerPosition(player, safeWorld)));
        }
        appendErrorLines(screen, errorMessage);

        screen.addButton(UiButton.of(
                LookupBuilderUi.formatFilterButtonLabel(Phrase.build(Phrase.UI_FIELD_WORLD), safeWorld),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FIELD_WORLD), safeWorld, "-"),
                UiAction.callback((p, r) -> openWorldPicker(p, safeLabel, safeWorld, safeCoords, 0, null))));

        String compactCoords = coordTokens != null ? String.join(",", coordTokens) : safeCoords;
        screen.addButton(UiButton.of(
                LookupBuilderUi.formatFilterButtonLabel(Phrase.build(Phrase.UI_FILTER_COORDINATES), compactCoords),
                LookupBuilderUi.filterTooltip(Phrase.build(Phrase.UI_FILTER_COORDINATES), safeCoords, "-"),
                UiAction.callback((p, r) -> openCoordinatesEditor(p, safeLabel, safeWorld, safeCoords, null))));

        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_ONLINE_PLAYERS) + "…",
                UiAction.callback((p, r) -> openPlayerPicker(p, safeLabel, safeWorld, safeCoords, "", 0, null))));

        World resolvedTargetWorld = resolveWorld(safeWorld);
        String spawnTooltip = formatWorldSpawnTooltip(safeWorld, resolvedTargetWorld);
        screen.addButton(UiButton.of(
                Phrase.build(Phrase.UI_ACTION_WORLD_SPAWN),
                spawnTooltip,
                UiAction.callback((p, r) -> teleportToWorldSpawn(p, safeLabel, safeWorld, safeCoords))));

        InspectTarget inspectTarget = resolveLastInspectTarget(player);
        if (inspectTarget != null) {
            String inspectTooltip = inspectTarget.world.getName() + " (" + inspectTarget.x + ", " + inspectTarget.y + ", " + inspectTarget.z + ")";
            screen.addButton(UiButton.of(
                    Phrase.build(Phrase.UI_ACTION_LAST_INSPECT),
                    inspectTooltip,
                    UiAction.callback((p, r) -> teleportToLocation(p, safeLabel, safeWorld, safeCoords,
                            new Location(inspectTarget.world, inspectTarget.x, inspectTarget.y, inspectTarget.z)))));
        }

        String teleportTooltip = !commandPreview.isEmpty()
                ? Color.GREY + commandPreview
                : Color.GREY + Phrase.build(Phrase.UI_NOTE_TELEPORT_COORDS);
        screen.addButton(UiButton.of(
                Color.GREEN + Phrase.build(Phrase.UI_ACTION_TELEPORT),
                teleportTooltip,
                UiAction.callback((p, r) -> {
                    if (safeCoords.isEmpty()) {
                        openCoordinatesEditor(p, safeLabel, safeWorld, safeCoords, null);
                        return;
                    }
                    teleportToCoordinates(p, safeLabel, safeWorld, safeCoords, false);
                })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) -> {
            if (!UiNavigation.openMenu(p, safeLabel) && PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(p);
            }
        })));

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLOSE), null, UiButton.DEFAULT_EXIT_WIDTH, null));
        return PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
    }

    private static boolean openWorldPicker(Player player, String label, String worldName, String coords, int page, String errorMessage) {
        if (!requirePermission(player)) {
            return false;
        }
        List<World> worlds = availableWorlds(player);
        int totalPages = Math.max(1, (worlds.size() + WORLD_PAGE_SIZE - 1) / WORLD_PAGE_SIZE);
        int safePage = Math.max(0, Math.min(totalPages - 1, page));
        int start = safePage * WORLD_PAGE_SIZE;
        int end = Math.min(worlds.size(), start + WORLD_PAGE_SIZE);

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_WORLD))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        if (!worldName.isEmpty()) {
            screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + worldName));
        }
        if (totalPages > 1) {
            screen.addBody(LookupResultUi.buildPaginationLine(safePage + 1, totalPages, (p, targetPage) ->
                    openWorldPicker(p, label, worldName, coords, targetPage - 1, null)));
        }

        screen.addInput(UiInput.text(KEY_WORLD, Phrase.build(Phrase.UI_FIELD_WORLD), worldName, 200, 64));

        for (int i = start; i < end; i++) {
            World world = worlds.get(i);
            String name = world.getName();
            String display = LookupFilterEditors.truncateButton(name, 15);
            String btnLabel = name.equalsIgnoreCase(worldName) ? Color.DARK_AQUA + display : display;
            screen.addButton(UiButton.of(btnLabel, formatWorldSpawnTooltip(name, world), UiAction.callback((p, r) ->
                    open(p, label, name, coords, null))));
        }

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String raw = r.getText(KEY_WORLD, worldName).trim();
            if (raw.startsWith("#")) {
                raw = raw.substring(1).trim();
            }
            if (raw.isEmpty()) {
                Location loc = p.getLocation();
                String fallback = loc != null && loc.getWorld() != null ? loc.getWorld().getName() : "";
                open(p, label, fallback, coords, null);
                return;
            }
            if (raw.indexOf(' ') >= 0) {
                openWorldPicker(p, label, raw, coords, safePage, Phrase.build(Phrase.WORLD_NOT_FOUND, raw));
                return;
            }
            open(p, label, raw, coords, null);
        })));

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                open(p, label, worldName, coords, null))));
        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
    }

    private static boolean openCoordinatesEditor(Player player, String label, String worldName, String coords, String errorMessage) {
        if (!requirePermission(player)) {
            return false;
        }
        String safeCoords = coords == null ? "" : coords.trim();
        String currentTarget = worldName.isEmpty()
                ? (safeCoords.isEmpty() ? "-" : safeCoords)
                : (worldName + (safeCoords.isEmpty() ? "" : " (" + safeCoords + ")"));

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FILTER_COORDINATES))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentTarget));
        screen.addBody(Color.GREY + Phrase.build(Phrase.UI_NOTE_TELEPORT_COORDS));
        screen.addInput(UiInput.text(KEY_COORDS, Phrase.build(Phrase.UI_FILTER_COORDINATES), safeCoords, 200, 64));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_TELEPORT), UiAction.callback((p, r) -> {
            String live = r.getText(KEY_COORDS, safeCoords).trim();
            teleportToCoordinates(p, label, worldName, live, true);
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String live = r.getText(KEY_COORDS, safeCoords).trim();
            if (live.isEmpty()) {
                open(p, label, worldName, "", null);
                return;
            }
            String[] tokens = parseCoordinateTokens(live);
            if (tokens == null) {
                openCoordinatesEditor(p, label, worldName, live, Phrase.build(Phrase.INVALID_PARAMETER, live));
                return;
            }
            open(p, label, worldName, String.join(" ", tokens), null);
        })));

        Location currentLoc = player.getLocation();
        String posText = currentLoc != null
                ? (currentLoc.getBlockX() + " " + currentLoc.getBlockY() + " " + currentLoc.getBlockZ())
                : null;
        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_USE_CURRENT_POS), posText, UiAction.callback((p, r) -> {
            Location loc = p.getLocation();
            if (loc == null) {
                openCoordinatesEditor(p, label, worldName, safeCoords, null);
                return;
            }
            String pos = loc.getBlockX() + " " + loc.getBlockY() + " " + loc.getBlockZ();
            openCoordinatesEditor(p, label, worldName, pos, null);
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                open(p, label, worldName, "", null))));

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                open(p, label, worldName, safeCoords, null))));
        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
    }

    private static boolean openPlayerPicker(Player player, String label, String worldName, String coords, String query, int page, String errorMessage) {
        if (!requirePermission(player)) {
            return false;
        }
        String safeQuery = query == null ? "" : query.trim();
        List<Player> allOthers = otherOnlinePlayers(player);
        boolean searchable = allOthers.size() > PLAYER_SIMPLE_PAGE_SIZE || !safeQuery.isEmpty();
        List<Player> matches = searchable ? filterPlayers(allOthers, safeQuery) : allOthers;
        int pageSize = searchable ? PLAYER_SEARCH_PAGE_SIZE : PLAYER_SIMPLE_PAGE_SIZE;
        int totalPages = Math.max(1, (matches.size() + pageSize - 1) / pageSize);
        int safePage = Math.max(0, Math.min(totalPages - 1, page));
        int start = safePage * pageSize;
        int end = Math.min(matches.size(), start + pageSize);

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_TITLE_TELEPORT) + " - " + Phrase.build(Phrase.UI_ACTION_ONLINE_PLAYERS))
                .columns(3);
        appendErrorLines(screen, errorMessage);

        if (allOthers.isEmpty()) {
            screen.addBody(Color.GREY + Phrase.build(Phrase.UI_NOTE_NO_OTHER_PLAYERS));
        }
        else if (matches.isEmpty()) {
            screen.addBody(Color.GREY + Phrase.build(Phrase.NO_RESULTS));
        }
        else if (totalPages > 1) {
            screen.addBody(LookupResultUi.buildPaginationLine(safePage + 1, totalPages, (p, targetPage) ->
                    openPlayerPicker(p, label, worldName, coords, safeQuery, targetPage - 1, null)));
        }

        if (searchable) {
            screen.addInput(UiInput.text(KEY_SEARCH, Phrase.build(Phrase.UI_ACTION_SEARCH), safeQuery, 180, 64));
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_SEARCH), UiAction.callback((p, r) -> {
                String nextQuery = r.getText(KEY_SEARCH, safeQuery);
                openPlayerPicker(p, label, worldName, coords, nextQuery, 0, null);
            })));
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                    openPlayerPicker(p, label, worldName, coords, "", 0, null))));
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_REFRESH), UiAction.callback((p, r) ->
                    openPlayerPicker(p, label, worldName, coords, safeQuery, safePage, null))));
        }

        for (int i = start; i < end; i++) {
            Player target = matches.get(i);
            String targetName = target.getName();
            UUID targetUuid = target.getUniqueId();
            String display = LookupFilterEditors.truncateButton(targetName, 15);
            String tooltip = formatPlayerPosition(target, "");
            screen.addButton(UiButton.of(display, tooltip, UiAction.callback((p, r) ->
                    teleportToPlayer(p, label, worldName, coords, safeQuery, safePage, targetUuid, targetName))));
        }

        if (!searchable) {
            screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_REFRESH), UiAction.callback((p, r) ->
                    openPlayerPicker(p, label, worldName, coords, safeQuery, safePage, null))));
        }

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                open(p, label, worldName, coords, null))));
        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiScreen(player, screen.build());
    }

    private static void teleportToCoordinates(Player player, String label, String worldName, String rawCoords, boolean returnToCoordsOnError) {
        if (!requirePermission(player)) {
            return;
        }
        String[] tokens = parseCoordinateTokens(rawCoords);
        if (tokens == null) {
            String err = rawCoords.isEmpty()
                    ? Phrase.build(Phrase.MISSING_PARAMETERS, "/" + label + " teleport <world> <x> <y> <z>")
                    : Phrase.build(Phrase.INVALID_PARAMETER, rawCoords);
            if (returnToCoordsOnError) {
                openCoordinatesEditor(player, label, worldName, rawCoords, err);
            }
            else {
                open(player, label, worldName, rawCoords, err);
            }
            return;
        }
        String normalizedCoords = String.join(" ", tokens);
        String[] args = buildTeleportArgs(worldName, tokens);
        String error = TeleportCommand.executeUiTeleportArgs(player, label, args);
        if (error != null) {
            if (returnToCoordsOnError) {
                openCoordinatesEditor(player, label, worldName, normalizedCoords, error);
            }
            else {
                open(player, label, worldName, normalizedCoords, error);
            }
            return;
        }
        if (PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
    }

    private static void teleportToWorldSpawn(Player player, String label, String worldName, String coords) {
        if (!requirePermission(player)) {
            return;
        }
        World target = resolveWorld(worldName);
        if (target == null && worldName.isEmpty() && player.getWorld() != null) {
            target = player.getWorld();
        }
        if (target == null || target.getSpawnLocation() == null) {
            open(player, label, worldName, coords, Phrase.build(Phrase.WORLD_NOT_FOUND, worldName));
            return;
        }
        teleportToLocation(player, label, worldName, coords, target.getSpawnLocation());
    }

    private static void teleportToLocation(Player player, String label, String worldName, String coords, Location destination) {
        if (!requirePermission(player)) {
            return;
        }
        String error = TeleportCommand.executeUiTeleportLocation(player, destination);
        if (error != null) {
            open(player, label, worldName, coords, error);
            return;
        }
        if (PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
    }

    private static void teleportToPlayer(Player player, String label, String worldName, String coords, String query, int page, UUID targetUuid, String targetName) {
        if (!requirePermission(player)) {
            return;
        }
        Player liveTarget = resolveOnlinePlayer(targetUuid, targetName);
        if (liveTarget == null || !liveTarget.isOnline() || liveTarget.getLocation() == null || liveTarget.getLocation().getWorld() == null) {
            openPlayerPicker(player, label, worldName, coords, query, page, Phrase.build(Phrase.USER_OFFLINE, targetName));
            return;
        }
        String error = TeleportCommand.executeUiTeleportLocation(player, liveTarget.getLocation());
        if (error != null) {
            openPlayerPicker(player, label, worldName, coords, query, page, error);
            return;
        }
        if (PaperAdapter.ADAPTER != null) {
            PaperAdapter.ADAPTER.closeUi(player);
        }
    }

    static String[] parseCoordinateTokens(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] parts = trimmed.split("[\\s,]+");
        if (parts.length != 2 && parts.length != 3) {
            return null;
        }
        for (String part : parts) {
            if (!ParserUtils.isSignedDecimal(part)) {
                return null;
            }
            double val = Double.parseDouble(part);
            if (val < Integer.MIN_VALUE || val >= (double) Integer.MAX_VALUE + 1.0) {
                return null;
            }
        }
        return parts;
    }

    private static String[] buildTeleportArgs(String worldName, String[] coordTokens) {
        List<String> args = new ArrayList<>(5);
        args.add("teleport");
        if (worldName != null && !worldName.isEmpty()) {
            args.add(worldName);
        }
        for (String token : coordTokens) {
            args.add(token);
        }
        return args.toArray(new String[0]);
    }

    private static String formatCommandPreview(String label, String worldName, String[] coordTokens) {
        return "/" + label + " " + String.join(" ", buildTeleportArgs(worldName, coordTokens));
    }

    private static List<World> availableWorlds(Player player) {
        List<World> worlds = new ArrayList<>();
        if (Bukkit.getServer() != null) {
            List<World> serverWorlds = Bukkit.getWorlds();
            if (serverWorlds != null) {
                for (World world : serverWorlds) {
                    if (world != null && world.getName() != null && !world.getName().isEmpty()) {
                        worlds.add(world);
                    }
                }
            }
        }
        if (worlds.isEmpty() && player.getWorld() != null && player.getWorld().getName() != null) {
            worlds.add(player.getWorld());
        }
        return worlds;
    }

    private static World resolveWorld(String worldName) {
        if (worldName == null || worldName.trim().isEmpty()) {
            return null;
        }
        Server server = Bukkit.getServer();
        if (server == null) {
            return null;
        }
        String trimmed = worldName.trim();
        World exact = server.getWorld(trimmed);
        if (exact != null) {
            return exact;
        }
        int wid = WorldUtils.matchWorld(trimmed);
        if (wid == -1) {
            return null;
        }
        String matched = WorldUtils.getWorldName(wid);
        return (matched == null || matched.isEmpty()) ? null : server.getWorld(matched);
    }

    private static List<Player> otherOnlinePlayers(Player self) {
        List<Player> others = new ArrayList<>();
        if (Bukkit.getServer() == null) {
            return others;
        }
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        if (online == null) {
            return others;
        }
        UUID selfUuid = self.getUniqueId();
        String selfName = self.getName();
        for (Player candidate : online) {
            if (candidate == null || candidate.getName() == null || candidate.getName().isEmpty()) {
                continue;
            }
            if (selfUuid != null && selfUuid.equals(candidate.getUniqueId())) {
                continue;
            }
            if (selfUuid == null && selfName != null && selfName.equalsIgnoreCase(candidate.getName())) {
                continue;
            }
            others.add(candidate);
        }
        others.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
        return others;
    }

    private static List<Player> filterPlayers(List<Player> players, String query) {
        if (query == null || query.trim().isEmpty()) {
            return players;
        }
        String needle = query.trim().toLowerCase(Locale.ROOT);
        List<Player> prefix = new ArrayList<>();
        List<Player> contains = new ArrayList<>();
        for (Player candidate : players) {
            String lower = candidate.getName().toLowerCase(Locale.ROOT);
            if (lower.startsWith(needle)) {
                prefix.add(candidate);
            }
            else if (lower.contains(needle)) {
                contains.add(candidate);
            }
        }
        prefix.addAll(contains);
        return prefix;
    }

    private static Player resolveOnlinePlayer(UUID uuid, String name) {
        Server server = Bukkit.getServer();
        if (server == null) {
            return null;
        }
        if (uuid != null) {
            Player byUuid = server.getPlayer(uuid);
            if (byUuid != null) {
                return byUuid;
            }
        }
        if (name != null && !name.isEmpty()) {
            return server.getPlayerExact(name);
        }
        return null;
    }

    private static InspectTarget resolveLastInspectTarget(Player player) {
        if (player == null || Bukkit.getServer() == null) {
            return null;
        }
        InspectSessionStore.InspectSession session = ConfigHandler.resolveInspectSession(ConfigHandler.sessionIdentity(player));
        if (session == null || session.worldId() <= 0) {
            return null;
        }
        String worldName = WorldUtils.getWorldName(session.worldId());
        if (worldName == null || worldName.isEmpty()) {
            return null;
        }
        World world = Bukkit.getServer().getWorld(worldName);
        if (world == null) {
            return null;
        }
        return new InspectTarget(world, session.x(), session.y(), session.z());
    }

    private static String formatWorldSpawnTooltip(String worldName, World world) {
        if (world != null && world.getSpawnLocation() != null) {
            Location spawn = world.getSpawnLocation();
            return world.getName() + " (" + spawn.getBlockX() + ", " + spawn.getBlockY() + ", " + spawn.getBlockZ() + ")";
        }
        return worldName == null || worldName.isEmpty() ? null : worldName;
    }

    private static String formatPlayerPosition(Player player, String fallbackWorld) {
        Location loc = player != null ? player.getLocation() : null;
        if (loc == null) {
            return fallbackWorld == null || fallbackWorld.isEmpty() ? "-" : fallbackWorld;
        }
        String w = loc.getWorld() != null && loc.getWorld().getName() != null
                ? loc.getWorld().getName()
                : (fallbackWorld == null ? "" : fallbackWorld);
        String coords = "(" + loc.getBlockX() + ", " + loc.getBlockY() + ", " + loc.getBlockZ() + ")";
        return w.isEmpty() ? coords : (w + " " + coords);
    }

    private static boolean requirePermission(Player player) {
        if (!player.hasPermission("coreprotect.teleport")) {
            Chat.sendMessage(player, Color.DARK_AQUA + "CoreProtect " + Color.WHITE + "- " + Phrase.build(Phrase.NO_PERMISSION));
            if (PaperAdapter.ADAPTER != null) {
                PaperAdapter.ADAPTER.closeUi(player);
            }
            return false;
        }
        return true;
    }

    private static void appendErrorLines(UiScreen.Builder screen, String errorMessage) {
        if (errorMessage == null || errorMessage.trim().isEmpty()) {
            return;
        }
        for (String line : errorMessage.split("\n")) {
            String clean = LookupBuilderUi.stripCoreProtectPrefix(line).trim();
            if (!clean.isEmpty()) {
                screen.addBody(UiBodyLine.of(Color.RED, clean));
            }
        }
    }

    private static String safeLabel(String label) {
        return (label == null || label.trim().isEmpty()) ? "co" : label.trim();
    }

    private static final class InspectTarget {
        final World world;
        final int x;
        final int y;
        final int z;

        InspectTarget(World world, int x, int y, int z) {
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }
}
