package net.coreprotect.command.ui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import net.coreprotect.command.LookupCommand;
import net.coreprotect.command.parser.ActionParser;
import net.coreprotect.command.parser.LocationParser;
import net.coreprotect.command.parser.MaterialParser;
import net.coreprotect.command.parser.MessageFilterParser;
import net.coreprotect.command.parser.TimeParser;
import net.coreprotect.command.parser.WorldParser;
import net.coreprotect.config.Config;
import net.coreprotect.language.Phrase;
import net.coreprotect.language.Selector;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.paper.PaperAdapter;
import net.coreprotect.utility.Color;

final class LookupFilterEditors {

    private static final String KEY_USERS = "users";
    private static final String KEY_SINCE = "since";
    private static final String KEY_UNTIL = "until";
    private static final String KEY_RADIUS = "radius";
    private static final String KEY_RADIUS_Y = "radiusY";
    private static final String KEY_CUSTOM_WORLD = "customWorld";
    private static final String KEY_COORDINATES = "coordinates";
    private static final String KEY_INCLUDE = "include";
    private static final String KEY_EXCLUDE = "exclude";
    private static final String KEY_FILTER = "filter";
    private static final String KEY_VIEW_MODE = "viewMode";
    private static final String KEY_ROLLBACK_STATE = "rollbackState";
    private static final String KEY_ROWS = "rows";
    private static final String KEY_SEARCH = "search";

    private static final int PICKER_PAGE_SIZE = 9;
    private static final int SEARCH_PICKER_PAGE_SIZE = 6;
    private static final int WORLD_PICKER_PAGE_SIZE = 6;

    private static volatile List<String> cachedMaterials;
    private static volatile List<String> cachedEntities;

    private static final List<String> COMMON_CAUSES = List.of(
            "#creeper",
            "#tnt",
            "#fire",
            "#water",
            "#lava",
            "#hopper",
            "#piston",
            "#enderman",
            "#wither",
            "#explosion",
            "#dispenser",
            "#gravity");

    enum Mode {
        LOOKUP,
        ROLLBACK,
        RESTORE
    }

    interface Host {
        Mode mode();

        void reopenHub(Player player, UiFilterDraft draft);

        static Host lookup(String label, Runnable onBack) {
            return new Host() {
                @Override
                public Mode mode() {
                    return Mode.LOOKUP;
                }

                @Override
                public void reopenHub(Player player, UiFilterDraft draft) {
                    LookupBuilderUi.open(player, label, draft, null, onBack);
                }
            };
        }

        static Host rollback(String label, boolean restore, Runnable onBack) {
            Mode targetMode = restore ? Mode.RESTORE : Mode.ROLLBACK;
            return new Host() {
                @Override
                public Mode mode() {
                    return targetMode;
                }

                @Override
                public void reopenHub(Player player, UiFilterDraft draft) {
                    RollbackBuilderUi.open(player, label, restore, draft, null, onBack);
                }
            };
        }
    }

    private LookupFilterEditors() {
    }

    static boolean openUsersEditor(Player player, Host host, UiFilterDraft draft, String rawUsers, String errorMessage) {
        String initUsers = rawUsers != null ? rawUsers : draft.users();
        String currentDisplay = initUsers.isEmpty() ? Phrase.build(Phrase.UI_MODE_ALL) : initUsers;

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_USERS))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));
        screen.addInput(UiInput.text(KEY_USERS, Phrase.build(Phrase.UI_FIELD_USERS), initUsers, 220, 256));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String raw = r.getText(KEY_USERS, initUsers);
            String normalized = LookupBuilderUi.normalizeUsers(raw);
            host.reopenHub(p, draft.toBuilder().users(normalized).build());
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().users("").build()))));

        String selfName = player.getName();
        if (selfName != null && !selfName.isEmpty()) {
            boolean selfSelected = containsCsvToken(initUsers, selfName);
            String selfLabel = selfSelected ? Color.DARK_AQUA + selfName : selfName;
            screen.addButton(UiButton.of(selfLabel, UiAction.callback((p, r) -> {
                String live = LookupBuilderUi.normalizeUsers(r.getText(KEY_USERS, initUsers));
                String toggled = toggleCsvToken(live, selfName);
                openUsersEditor(p, host, draft, toggled, null);
            })));
        }

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_ONLINE_PLAYERS) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeUsers(r.getText(KEY_USERS, initUsers));
            openOnlinePlayerPicker(p, live, 0,
                    updated -> openUsersEditor(p, host, draft, updated, null),
                    () -> openUsersEditor(p, host, draft, live, null));
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_COMMON_CAUSES) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeUsers(r.getText(KEY_USERS, initUsers));
            openTokenPicker(p, Phrase.build(Phrase.UI_ACTION_COMMON_CAUSES), COMMON_CAUSES, live, 0,
                    updated -> openUsersEditor(p, host, draft, updated, null),
                    () -> openUsersEditor(p, host, draft, live, null));
        })));

        boolean canContainerHistory = host.mode() != Mode.LOOKUP
                || (player.hasPermission("coreprotect.lookup") && player.hasPermission("coreprotect.lookup.container"));
        if (canContainerHistory && LookupCommand.hasContainerHistory(player.getName())) {
            String containerLabel = "#container".equalsIgnoreCase(initUsers) ? Color.DARK_AQUA + "#container" : "#container";
            screen.addButton(UiButton.of(containerLabel, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().users("#container").build()))));
        }

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    static boolean openTimeEditor(Player player, Host host, UiFilterDraft draft, String rawSince, String rawUntil, String errorMessage) {
        String[] split = splitTimeRange(draft.time());
        String initSince = rawSince != null ? rawSince : split[0];
        String initUntil = rawUntil != null ? rawUntil : split[1];
        String currentDisplay = draft.time().isEmpty() ? Phrase.build(Phrase.UI_ACTION_ANY_TIME) : draft.time();

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_TIME))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));
        screen.addBody(Color.GREY + Phrase.build(Phrase.UI_NOTE_TIME_FORMAT));
        screen.addInput(UiInput.text(KEY_SINCE, Phrase.build(Phrase.UI_FIELD_TIME_SINCE), initSince, 180, 64));
        screen.addInput(UiInput.text(KEY_UNTIL, Phrase.build(Phrase.UI_FIELD_TIME_UNTIL), initUntil, 180, 64));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String since = LookupBuilderUi.normalizeTime(r.getText(KEY_SINCE, initSince));
            String until = LookupBuilderUi.normalizeTime(r.getText(KEY_UNTIL, initUntil));
            if (since.isEmpty() && until.isEmpty()) {
                host.reopenHub(p, draft.toBuilder().time("").build());
                return;
            }
            if (since.isEmpty()) {
                openTimeEditor(p, host, draft, since, until, Phrase.build(Phrase.INVALID_TIME_RANGE, "t:2h-1h"));
                return;
            }
            String combined = until.isEmpty() ? since : (since + "-" + until);
            TimeParser.ParsedTime parsed = TimeParser.parseDurationArguments(new String[] { "lookup", "t:" + combined });
            if (parsed.isInvalidTimeRange()) {
                openTimeEditor(p, host, draft, since, until, Phrase.build(Phrase.INVALID_TIME_RANGE, "t:2h-1h"));
                return;
            }
            if (parsed.invalidArgument() != null || parsed.sortedSeconds()[0] <= 0L) {
                openTimeEditor(p, host, draft, since, until, Phrase.build(Phrase.INVALID_PARAMETER, combined));
                return;
            }
            host.reopenHub(p, draft.toBuilder().time(combined).build());
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_ANY_TIME), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().time("").build()))));

        for (String preset : new String[] { "15m", "1h", "24h", "7d" }) {
            String btnLabel = preset.equalsIgnoreCase(draft.time()) ? Color.DARK_AQUA + preset : preset;
            screen.addButton(UiButton.of(btnLabel, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().time(preset).build()))));
        }

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    static boolean openRadiusEditor(Player player, Host host, UiFilterDraft draft, String rawRadius, String rawY, String errorMessage) {
        String[] split = splitNumericRadius(draft.radius());
        String initRadius = rawRadius != null ? rawRadius : split[0];
        String initY = rawY != null ? rawY : split[1];

        int maxRadius = Config.getGlobal() != null ? Config.getGlobal().MAX_RADIUS : 0;
        int defaultRadius = (host.mode() != Mode.LOOKUP && Config.getGlobal() != null) ? Config.getGlobal().DEFAULT_RADIUS : 0;
        String maxRadiusSelector = host.mode() == Mode.LOOKUP ? Selector.FIRST : (host.mode() == Mode.ROLLBACK ? Selector.SECOND : Selector.THIRD);
        String currentDisplay = !draft.radius().isEmpty()
                ? draft.radius()
                : (defaultRadius > 0 ? "r:" + defaultRadius : "-");

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_RADIUS))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));
        if (defaultRadius > 0) {
            screen.addBody(Color.GREY + Phrase.build(Phrase.UI_NOTE_DEFAULT_RADIUS, Integer.toString(defaultRadius)));
        }
        else if (maxRadius > 0) {
            screen.addBody(Color.GREY + Phrase.build(Phrase.MAXIMUM_RADIUS, Integer.toString(maxRadius), maxRadiusSelector));
        }

        screen.addInput(UiInput.text(KEY_RADIUS, Phrase.build(Phrase.UI_FIELD_RADIUS_NUMERIC), initRadius, 180, 64));
        screen.addInput(UiInput.text(KEY_RADIUS_Y, Phrase.build(Phrase.UI_FIELD_RADIUS_Y), initY, 180, 32));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String radiusSpec = LookupBuilderUi.normalizeRadius(r.getText(KEY_RADIUS, initRadius));
            String ySpec = LookupBuilderUi.normalizeRadius(r.getText(KEY_RADIUS_Y, initY));
            if (radiusSpec.isEmpty() && ySpec.isEmpty()) {
                host.reopenHub(p, draft.toBuilder().radius("").build());
                return;
            }
            if (radiusSpec.isEmpty()) {
                openRadiusEditor(p, host, draft, radiusSpec, ySpec, Phrase.build(Phrase.INVALID_RADIUS));
                return;
            }
            String lower = radiusSpec.toLowerCase(Locale.ROOT);
            if ("default".equals(lower)) {
                host.reopenHub(p, draft.toBuilder().radius("").build());
                return;
            }
            if (WorldParser.isGlobalKeyword(lower)) {
                host.reopenHub(p, draft.toBuilder().radius("#global").build());
                return;
            }
            if ("#worldedit".equals(lower) || "#we".equals(lower)) {
                host.reopenHub(p, draft.toBuilder().radius("#worldedit").build());
                return;
            }
            if (radiusSpec.startsWith("#")) {
                if (radiusSpec.length() == 1 || radiusSpec.indexOf(' ') >= 0) {
                    openRadiusEditor(p, host, draft, radiusSpec, ySpec, Phrase.build(Phrase.INVALID_RADIUS));
                    return;
                }
                host.reopenHub(p, draft.toBuilder().radius(radiusSpec).build());
                return;
            }

            String combined = (!ySpec.isEmpty() && !radiusSpec.contains("x") && !radiusSpec.contains("X"))
                    ? (radiusSpec + "x" + ySpec)
                    : radiusSpec;
            Location probe = p.getLocation() != null ? p.getLocation() : new Location(p.getWorld(), 0, 64, 0);
            Integer[] parsed = LocationParser.parseRadius(new String[] { "lookup", "r:" + combined }, p, probe);
            if (parsed == null || parsed[0] == null || parsed[0] < 0) {
                openRadiusEditor(p, host, draft, radiusSpec, ySpec, Phrase.build(Phrase.INVALID_RADIUS));
                return;
            }
            int limit = Config.getGlobal() != null ? Config.getGlobal().MAX_RADIUS : 0;
            if (limit > 0 && parsed[0] > limit) {
                openRadiusEditor(p, host, draft, radiusSpec, ySpec,
                        Phrase.build(Phrase.MAXIMUM_RADIUS, Integer.toString(limit), maxRadiusSelector));
                return;
            }
            host.reopenHub(p, draft.toBuilder().radius(combined).build());
        })));

        String nearLabel = "5x5".equalsIgnoreCase(draft.radius()) ? Color.DARK_AQUA + "5x5" : "5x5";
        screen.addButton(UiButton.of(nearLabel, Phrase.build(Phrase.UI_ACTION_LOOKUP_NEAR), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().radius("5x5").build()))));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().radius("").build()))));

        boolean isWorldScope = draft.radius().startsWith("#")
                && !"#global".equalsIgnoreCase(draft.radius())
                && !"#worldedit".equalsIgnoreCase(draft.radius())
                && !"#we".equalsIgnoreCase(draft.radius());
        String worldBtnLabel = (isWorldScope ? Color.DARK_AQUA : "") + Phrase.build(Phrase.UI_FIELD_WORLD) + "…";
        screen.addButton(UiButton.of(worldBtnLabel, UiAction.callback((p, r) ->
                openWorldSelector(p, host, draft, 0, null))));

        String globalLabel = "#global".equalsIgnoreCase(draft.radius()) ? Color.DARK_AQUA + "#global" : "#global";
        screen.addButton(UiButton.of(globalLabel, UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().radius("#global").build()))));

        if (isWorldEditAvailable()) {
            String weLabel = ("#worldedit".equalsIgnoreCase(draft.radius()) || "#we".equalsIgnoreCase(draft.radius()))
                    ? Color.DARK_AQUA + "#worldedit"
                    : "#worldedit";
            screen.addButton(UiButton.of(weLabel, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().radius("#worldedit").build()))));
        }
        else {
            int quickPreset = (maxRadius > 0 && maxRadius < 25) ? maxRadius : 25;
            String presetStr = Integer.toString(quickPreset);
            String presetLabel = presetStr.equals(draft.radius()) ? Color.DARK_AQUA + "r:" + presetStr : "r:" + presetStr;
            screen.addButton(UiButton.of(presetLabel, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().radius(presetStr).build()))));
        }

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    static boolean openWorldSelector(Player player, Host host, UiFilterDraft draft, int page, String errorMessage) {
        List<String> worldNames = new ArrayList<>();
        if (Bukkit.getServer() != null) {
            for (World world : Bukkit.getWorlds()) {
                if (world != null && world.getName() != null && !world.getName().isEmpty()) {
                    worldNames.add(world.getName());
                }
            }
        }
        if (worldNames.isEmpty() && player.getWorld() != null && player.getWorld().getName() != null) {
            worldNames.add(player.getWorld().getName());
        }

        int totalPages = Math.max(1, (worldNames.size() + WORLD_PICKER_PAGE_SIZE - 1) / WORLD_PICKER_PAGE_SIZE);
        int safePage = Math.max(0, Math.min(totalPages - 1, page));
        int start = safePage * WORLD_PICKER_PAGE_SIZE;
        int end = Math.min(worldNames.size(), start + WORLD_PICKER_PAGE_SIZE);

        String existingWorld = (draft.radius().startsWith("#")
                && !"#global".equalsIgnoreCase(draft.radius())
                && !"#worldedit".equalsIgnoreCase(draft.radius())
                && !"#we".equalsIgnoreCase(draft.radius()))
                ? draft.radius().substring(1)
                : "";

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_WORLD))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        if (!existingWorld.isEmpty()) {
            screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + "#" + existingWorld));
        }
        if (totalPages > 1) {
            screen.addBody(LookupResultUi.buildPaginationLine(safePage + 1, totalPages, (p, targetPage) ->
                    openWorldSelector(p, host, draft, targetPage - 1, null)));
        }

        screen.addInput(UiInput.text(KEY_CUSTOM_WORLD, Phrase.build(Phrase.UI_FIELD_CUSTOM_WORLD), existingWorld, 200, 64));

        for (int i = start; i < end; i++) {
            String worldName = worldNames.get(i);
            String token = "#" + worldName;
            String display = truncateButton(worldName, 15);
            String btnLabel = token.equalsIgnoreCase(draft.radius()) ? Color.DARK_AQUA + display : display;
            screen.addButton(UiButton.of(btnLabel, "r:" + token, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().radius(token).build()))));
        }

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String raw = r.getText(KEY_CUSTOM_WORLD, existingWorld).trim();
            if (raw.startsWith("r:") || raw.startsWith("R:")) {
                raw = raw.substring(2).trim();
            }
            if (raw.startsWith("#")) {
                raw = raw.substring(1).trim();
            }
            if (raw.isEmpty() || raw.indexOf(' ') >= 0) {
                openWorldSelector(p, host, draft, safePage, Phrase.build(Phrase.WORLD_NOT_FOUND, raw));
                return;
            }
            host.reopenHub(p, draft.toBuilder().radius("#" + raw).build());
        })));

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                openRadiusEditor(p, host, draft, null, null, null))));
        return showScreen(player, screen.build());
    }

    static boolean openCoordinatesEditor(Player player, Host host, UiFilterDraft draft, String rawCoords, String errorMessage) {
        String initCoords = rawCoords != null ? rawCoords : draft.coordinates();
        String currentDisplay = initCoords.isEmpty() ? Phrase.build(Phrase.UI_ACTION_USE_CURRENT_POS) : initCoords;

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_COORDINATES))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));
        screen.addBody(Color.GREY + Phrase.build(Phrase.UI_NOTE_COORDS_FORMAT));
        screen.addInput(UiInput.text(KEY_COORDINATES, Phrase.build(Phrase.UI_FIELD_COORDINATES), initCoords, 200, 64));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String normalized = LookupBuilderUi.normalizeCoordinates(r.getText(KEY_COORDINATES, initCoords));
            if (normalized.isEmpty()) {
                host.reopenHub(p, draft.toBuilder().coordinates("").build());
                return;
            }
            if (!LocationParser.isValidBlockCoordinates(normalized)) {
                openCoordinatesEditor(p, host, draft, normalized, Phrase.build(Phrase.INVALID_PARAMETER, normalized));
                return;
            }
            host.reopenHub(p, draft.toBuilder().coordinates(normalized).build());
        })));

        Location currentLoc = player.getLocation();
        String posTooltip = currentLoc != null
                ? (currentLoc.getBlockX() + "," + currentLoc.getBlockY() + "," + currentLoc.getBlockZ())
                : null;
        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_USE_CURRENT_POS), posTooltip, UiAction.callback((p, r) -> {
            Location loc = p.getLocation();
            if (loc == null) {
                host.reopenHub(p, draft);
                return;
            }
            String pos = loc.getBlockX() + "," + loc.getBlockY() + "," + loc.getBlockZ();
            host.reopenHub(p, draft.toBuilder().coordinates(pos).build());
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().coordinates("").build()))));

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    static boolean openActionEditor(Player player, Host host, UiFilterDraft draft) {
        String currentAction = draft.action().trim();
        String currentDisplay = currentAction.isEmpty() ? Phrase.build(Phrase.UI_MODE_ALL) : currentAction;

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_ACTION))
                .columns(3);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));

        if (host.mode() != Mode.LOOKUP) {
            String allLabel = currentAction.isEmpty() ? Color.DARK_AQUA + Phrase.build(Phrase.UI_MODE_ALL) : Phrase.build(Phrase.UI_MODE_ALL);
            screen.addButton(UiButton.of(allLabel, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action("").build()))));

            boolean blockActive = matchesAny(currentAction, "block", "+block", "-block");
            screen.addButton(UiButton.of((blockActive ? Color.DARK_AQUA : "") + "block…", "block, +block, -block", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "block", List.of("block", "+block", "-block"), null))));

            boolean containerActive = matchesAny(currentAction, "container", "+container", "-container");
            screen.addButton(UiButton.of((containerActive ? Color.DARK_AQUA : "") + "container…", "container, +container, -container", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "container", List.of("container", "+container", "-container"), null))));

            boolean inventoryActive = matchesAny(currentAction, "inventory", "+inventory", "-inventory");
            String invNote = draft.users().isEmpty() ? Phrase.build(Phrase.MISSING_ACTION_USER) : null;
            screen.addButton(UiButton.of((inventoryActive ? Color.DARK_AQUA : "") + "inventory…", "inventory, +inventory, -inventory", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "inventory", List.of("inventory", "+inventory", "-inventory"), invNote))));

            for (String single : new String[] { "kill", "spawn", "sign" }) {
                String singleLabel = single.equalsIgnoreCase(currentAction) ? Color.DARK_AQUA + single : single;
                screen.addButton(UiButton.of(singleLabel, "a:" + single, UiAction.callback((p, r) ->
                        host.reopenHub(p, draft.toBuilder().action(single).build()))));
            }

            screen.exitButton(backToHubButton(host, draft));
            return showScreen(player, screen.build());
        }

        boolean canBlock = player.hasPermission("coreprotect.lookup.block");
        boolean canContainer = player.hasPermission("coreprotect.lookup.container");
        boolean canInventory = player.hasPermission("coreprotect.lookup.inventory");
        boolean canItem = player.hasPermission("coreprotect.lookup.item");
        boolean canClick = player.hasPermission("coreprotect.lookup.click");
        boolean canKill = player.hasPermission("coreprotect.lookup.kill");
        boolean canSpawn = player.hasPermission("coreprotect.lookup.spawn");
        boolean canChat = player.hasPermission("coreprotect.lookup.chat");
        boolean canCommand = player.hasPermission("coreprotect.lookup.command");
        boolean canSession = player.hasPermission("coreprotect.lookup.session");
        boolean canUsername = player.hasPermission("coreprotect.lookup.username");
        boolean canSign = player.hasPermission("coreprotect.lookup.sign");

        if (canBlock || draft.nearMode()) {
            String allLabel = currentAction.isEmpty() ? Color.DARK_AQUA + Phrase.build(Phrase.UI_MODE_ALL) : Phrase.build(Phrase.UI_MODE_ALL);
            screen.addButton(UiButton.of(allLabel, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action("").build()))));
        }

        if (canBlock) {
            boolean active = matchesAny(currentAction, "block", "+block", "-block");
            screen.addButton(UiButton.of((active ? Color.DARK_AQUA : "") + "block…", "block, +block, -block", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "block", List.of("block", "+block", "-block"), null))));
        }

        if (canContainer) {
            boolean active = matchesAny(currentAction, "container", "+container", "-container");
            screen.addButton(UiButton.of((active ? Color.DARK_AQUA : "") + "container…", "container, +container, -container", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "container", List.of("container", "+container", "-container"), null))));
        }

        if (canInventory) {
            boolean active = matchesAny(currentAction, "inventory", "+inventory", "-inventory");
            String note = draft.users().isEmpty() ? Phrase.build(Phrase.MISSING_ACTION_USER) : null;
            screen.addButton(UiButton.of((active ? Color.DARK_AQUA : "") + "inventory…", "inventory, +inventory, -inventory", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "inventory", List.of("inventory", "+inventory", "-inventory"), note))));
        }

        if (canItem) {
            boolean active = matchesAny(currentAction, "item", "+item", "-item");
            screen.addButton(UiButton.of((active ? Color.DARK_AQUA : "") + "item…", "item, +item, -item", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "item", List.of("item", "+item", "-item"), null))));
        }

        if (canClick) {
            String clickLabel = "click".equalsIgnoreCase(currentAction) ? Color.DARK_AQUA + "click" : "click";
            screen.addButton(UiButton.of(clickLabel, "a:click", UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action("click").build()))));
        }

        if (canKill && canSpawn) {
            boolean active = matchesAny(currentAction, "kill", "spawn", "kill,spawn");
            screen.addButton(UiButton.of((active ? Color.DARK_AQUA : "") + "kill / spawn…", "kill, spawn, kill,spawn", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "kill / spawn", List.of("kill", "spawn", "kill,spawn"), null))));
        }
        else if (canKill) {
            String killLabel = "kill".equalsIgnoreCase(currentAction) ? Color.DARK_AQUA + "kill" : "kill";
            screen.addButton(UiButton.of(killLabel, "a:kill", UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action("kill").build()))));
        }
        else if (canSpawn) {
            String spawnLabel = "spawn".equalsIgnoreCase(currentAction) ? Color.DARK_AQUA + "spawn" : "spawn";
            screen.addButton(UiButton.of(spawnLabel, "a:spawn", UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action("spawn").build()))));
        }

        if (canChat && canCommand) {
            boolean active = matchesAny(currentAction, "chat", "command", "chat,command");
            screen.addButton(UiButton.of((active ? Color.DARK_AQUA : "") + "chat / cmd…", "chat, command, chat,command", UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, "chat / command", List.of("chat", "command", "chat,command"), null))));
        }
        else if (canChat) {
            String chatLabel = "chat".equalsIgnoreCase(currentAction) ? Color.DARK_AQUA + "chat" : "chat";
            screen.addButton(UiButton.of(chatLabel, "a:chat", UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action("chat").build()))));
        }
        else if (canCommand) {
            String cmdLabel = "command".equalsIgnoreCase(currentAction) ? Color.DARK_AQUA + "command" : "command";
            screen.addButton(UiButton.of(cmdLabel, "a:command", UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action("command").build()))));
        }

        List<String> otherActions = new ArrayList<>();
        if (canSign) {
            otherActions.add("sign");
        }
        if (canSession) {
            otherActions.add("session");
            otherActions.add("+session");
            otherActions.add("-session");
        }
        if (canUsername) {
            otherActions.add("username");
        }
        if (otherActions.size() == 1) {
            String single = otherActions.get(0);
            String singleLabel = single.equalsIgnoreCase(currentAction) ? Color.DARK_AQUA + single : single;
            screen.addButton(UiButton.of(singleLabel, "a:" + single, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action(single).build()))));
        }
        else if (otherActions.size() > 1) {
            boolean active = false;
            for (String candidate : otherActions) {
                if (candidate.equalsIgnoreCase(currentAction)) {
                    active = true;
                    break;
                }
            }
            String otherTitle = Phrase.build(Phrase.UI_ACTION_OTHER);
            screen.addButton(UiButton.of((active ? Color.DARK_AQUA : "") + otherTitle + "…", String.join(", ", otherActions), UiAction.callback((p, r) ->
                    openSimpleActionSubEditor(p, host, draft, otherTitle, otherActions, null))));
        }

        if (canBlock) {
            List<String> familyTokens = new ArrayList<>();
            familyTokens.add("+block");
            familyTokens.add("-block");
            if (canClick) {
                familyTokens.add("click");
            }
            if (canKill) {
                familyTokens.add("kill");
            }
            if (canSpawn) {
                familyTokens.add("spawn");
            }
            if (familyTokens.size() > 2) {
                String combineCurrent = normalizeWorldFamilyCsv(currentAction, familyTokens);
                boolean multiActive = currentAction.contains(",")
                        && !matchesAny(currentAction, "kill,spawn", "chat,command")
                        && !combineCurrent.isEmpty();
                String multiLabel = (multiActive ? Color.DARK_AQUA : "") + Phrase.build(Phrase.UI_ACTION_MULTI_ACTION) + "…";
                screen.addButton(UiButton.of(multiLabel, "a:" + String.join(",", familyTokens), UiAction.callback((p, r) ->
                        openWorldFamilyCombiner(p, host, draft, familyTokens, combineCurrent))));
            }
        }

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    private static boolean openWorldFamilyCombiner(Player player, Host host, UiFilterDraft draft, List<String> allowedTokens, String currentCsv) {
        UiForm.Builder form = UiForm.builder(Phrase.build(Phrase.UI_FIELD_ACTION) + " - " + Phrase.build(Phrase.UI_ACTION_MULTI_ACTION));
        form.addIntro(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + (currentCsv.isEmpty() ? Phrase.build(Phrase.UI_MODE_ALL) : currentCsv)));
        for (String token : allowedTokens) {
            form.addInput(UiInput.bool(actionInputKey(token), token, containsCsvToken(currentCsv, token)));
        }
        form.submitLabel(Phrase.build(Phrase.UI_ACTION_APPLY));
        form.cancelButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) ->
                openActionEditor(p, host, draft))));
        form.submitHandler((p, response) -> {
            List<String> chosen = new ArrayList<>();
            boolean hasPlace = response.getBoolean(actionInputKey("+block"), false);
            boolean hasBreak = response.getBoolean(actionInputKey("-block"), false);
            if (hasPlace && hasBreak) {
                chosen.add("block");
            }
            else if (hasPlace) {
                chosen.add("+block");
            }
            else if (hasBreak) {
                chosen.add("-block");
            }
            for (String token : allowedTokens) {
                if (!"+block".equals(token) && !"-block".equals(token) && response.getBoolean(actionInputKey(token), false)) {
                    chosen.add(token);
                }
            }
            host.reopenHub(p, draft.toBuilder().action(String.join(",", chosen)).build());
        });
        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiForm(player, form.build());
    }

    private static String actionInputKey(String token) {
        if ("+block".equals(token)) {
            return "block_place";
        }
        if ("-block".equals(token)) {
            return "block_break";
        }
        return token;
    }

    private static boolean openSimpleActionSubEditor(Player player, Host host, UiFilterDraft draft, String subtitle, List<String> actions, String note) {
        String current = draft.action().trim();
        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_ACTION) + " - " + subtitle)
                .columns(3);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + (current.isEmpty() ? Phrase.build(Phrase.UI_MODE_ALL) : current)));
        if (note != null && !note.isEmpty()) {
            screen.addBody(Color.GREY + note);
        }
        for (String opt : actions) {
            String btnLabel = opt.equalsIgnoreCase(current) ? Color.DARK_AQUA + opt : opt;
            screen.addButton(UiButton.of(btnLabel, "a:" + opt, UiAction.callback((p, r) ->
                    host.reopenHub(p, draft.toBuilder().action(opt).build()))));
        }
        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                openActionEditor(p, host, draft))));
        return showScreen(player, screen.build());
    }

    static boolean openIncludeEditor(Player player, Host host, UiFilterDraft draft, String rawInclude, String errorMessage) {
        String initInclude = rawInclude != null ? rawInclude : draft.include();
        String currentDisplay = initInclude.isEmpty() ? Phrase.build(Phrase.UI_MODE_ALL) : initInclude;

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_INCLUDE))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));
        screen.addInput(UiInput.text(KEY_INCLUDE, Phrase.build(Phrase.UI_FIELD_INCLUDE), initInclude, 220, 256));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String normalized = LookupBuilderUi.normalizeInclude(r.getText(KEY_INCLUDE, initInclude));
            if (normalized.isEmpty()) {
                host.reopenHub(p, draft.toBuilder().include("").build());
                return;
            }
            List<Integer> actionList = parseActionList(draft.action(), host.mode() == Mode.LOOKUP);
            List<String> errors = new ArrayList<>();
            List<Object> parsed = MaterialParser.parseRestricted(p, new String[] { "lookup", "i:" + normalized }, actionList, errors::add);
            if (parsed == null) {
                String err = errors.isEmpty() ? Phrase.build(Phrase.INVALID_INCLUDE, normalized) : String.join("\n", errors);
                openIncludeEditor(p, host, draft, normalized, err);
                return;
            }
            host.reopenHub(p, draft.toBuilder().include(normalized).build());
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().include("").build()))));

        String held = heldItemName(player);
        if (held != null) {
            screen.addButton(heldItemButton(held, "i:", initInclude, UiAction.callback((p, r) -> {
                String live = LookupBuilderUi.normalizeInclude(r.getText(KEY_INCLUDE, initInclude));
                String toggled = toggleCsvToken(live, held);
                openIncludeEditor(p, host, draft, toggled, null);
            })));
        }

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_MATERIALS) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeInclude(r.getText(KEY_INCLUDE, initInclude));
            openSearchableTokenPicker(p, Phrase.build(Phrase.UI_ACTION_MATERIALS), availableMaterials(), "", live, 0,
                    updated -> openIncludeEditor(p, host, draft, updated, null),
                    () -> openIncludeEditor(p, host, draft, live, null));
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_ENTITIES) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeInclude(r.getText(KEY_INCLUDE, initInclude));
            openSearchableTokenPicker(p, Phrase.build(Phrase.UI_ACTION_ENTITIES), availableEntities(), "", live, 0,
                    updated -> openIncludeEditor(p, host, draft, updated, null),
                    () -> openIncludeEditor(p, host, draft, live, null));
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BLOCK_TAGS) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeInclude(r.getText(KEY_INCLUDE, initInclude));
            openTokenPicker(p, Phrase.build(Phrase.UI_ACTION_BLOCK_TAGS), availableBlockTags(), live, 0,
                    updated -> openIncludeEditor(p, host, draft, updated, null),
                    () -> openIncludeEditor(p, host, draft, live, null));
        })));

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    static boolean openExcludeEditor(Player player, Host host, UiFilterDraft draft, String rawExclude, String errorMessage) {
        String initExclude = rawExclude != null ? rawExclude : draft.exclude();
        String currentDisplay = initExclude.isEmpty() ? "-" : initExclude;

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_EXCLUDE))
                .columns(3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));
        screen.addInput(UiInput.text(KEY_EXCLUDE, Phrase.build(Phrase.UI_FIELD_EXCLUDE), initExclude, 220, 256));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) -> {
            String normalized = LookupBuilderUi.normalizeExclude(r.getText(KEY_EXCLUDE, initExclude));
            if (normalized.isEmpty()) {
                host.reopenHub(p, draft.toBuilder().exclude("").build());
                return;
            }
            List<Integer> actionList = parseActionList(draft.action(), host.mode() == Mode.LOOKUP);
            List<String> errors = new ArrayList<>();
            Map<Object, Boolean> parsed = MaterialParser.parseExcluded(p, new String[] { "lookup", "e:" + normalized }, actionList, errors::add);
            if (parsed == null) {
                String err = errors.isEmpty() ? Phrase.build(Phrase.INVALID_INCLUDE, normalized) : String.join("\n", errors);
                openExcludeEditor(p, host, draft, normalized, err);
                return;
            }
            host.reopenHub(p, draft.toBuilder().exclude(normalized).build());
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().exclude("").build()))));

        String held = heldItemName(player);
        if (held != null) {
            screen.addButton(heldItemButton(held, "e:", initExclude, UiAction.callback((p, r) -> {
                String live = LookupBuilderUi.normalizeExclude(r.getText(KEY_EXCLUDE, initExclude));
                String toggled = toggleCsvToken(live, held);
                openExcludeEditor(p, host, draft, toggled, null);
            })));
        }

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_MATERIALS) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeExclude(r.getText(KEY_EXCLUDE, initExclude));
            openSearchableTokenPicker(p, Phrase.build(Phrase.UI_ACTION_MATERIALS), availableMaterials(), "", live, 0,
                    updated -> openExcludeEditor(p, host, draft, updated, null),
                    () -> openExcludeEditor(p, host, draft, live, null));
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_ENTITIES) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeExclude(r.getText(KEY_EXCLUDE, initExclude));
            openSearchableTokenPicker(p, Phrase.build(Phrase.UI_ACTION_ENTITIES), availableEntities(), "", live, 0,
                    updated -> openExcludeEditor(p, host, draft, updated, null),
                    () -> openExcludeEditor(p, host, draft, live, null));
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BLOCK_TAGS) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeExclude(r.getText(KEY_EXCLUDE, initExclude));
            openTokenPicker(p, Phrase.build(Phrase.UI_ACTION_BLOCK_TAGS), availableBlockTags(), live, 0,
                    updated -> openExcludeEditor(p, host, draft, updated, null),
                    () -> openExcludeEditor(p, host, draft, live, null));
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_ONLINE_PLAYERS) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeExclude(r.getText(KEY_EXCLUDE, initExclude));
            openOnlinePlayerPicker(p, live, 0,
                    updated -> openExcludeEditor(p, host, draft, updated, null),
                    () -> openExcludeEditor(p, host, draft, live, null));
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_COMMON_CAUSES) + "…", UiAction.callback((p, r) -> {
            String live = LookupBuilderUi.normalizeExclude(r.getText(KEY_EXCLUDE, initExclude));
            openTokenPicker(p, Phrase.build(Phrase.UI_ACTION_COMMON_CAUSES), COMMON_CAUSES, live, 0,
                    updated -> openExcludeEditor(p, host, draft, updated, null),
                    () -> openExcludeEditor(p, host, draft, live, null));
        })));

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    static boolean openTextFilterEditor(Player player, Host host, UiFilterDraft draft, String rawFilter, String errorMessage) {
        String initFilter = rawFilter != null ? rawFilter : draft.filter();
        String currentDisplay = initFilter.isEmpty() ? "-" : initFilter;

        List<String> quickActions = new ArrayList<>(3);
        if (!isTextFilterCompatibleAction(draft.action())) {
            if (player.hasPermission("coreprotect.lookup.chat")) {
                quickActions.add("chat");
            }
            if (player.hasPermission("coreprotect.lookup.command")) {
                quickActions.add("command");
            }
            if (player.hasPermission("coreprotect.lookup.sign")) {
                quickActions.add("sign");
            }
        }

        UiScreen.Builder screen = UiScreen.builder(Phrase.build(Phrase.UI_FIELD_FILTER))
                .columns(quickActions.isEmpty() ? 2 : 3);
        appendErrorLines(screen, errorMessage);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + currentDisplay));
        screen.addBody(Color.GREY + Phrase.build(Phrase.UI_NOTE_FILTER_ACTIONS, Integer.toString(MessageFilterParser.MINIMUM_FILTER_CODE_POINTS)));
        screen.addInput(UiInput.text(KEY_FILTER, Phrase.build(Phrase.UI_FIELD_FILTER), initFilter, 220, 256));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_APPLY), UiAction.callback((p, r) ->
                applyTextFilter(p, host, draft, r.getText(KEY_FILTER, initFilter), null))));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                host.reopenHub(p, draft.toBuilder().filter("").build()))));

        for (String quickAction : quickActions) {
            screen.addButton(UiButton.of("+ a:" + quickAction, "a:" + quickAction, UiAction.callback((p, r) ->
                    applyTextFilter(p, host, draft, r.getText(KEY_FILTER, initFilter), quickAction))));
        }

        screen.exitButton(backToHubButton(host, draft));
        return showScreen(player, screen.build());
    }

    private static void applyTextFilter(Player player, Host host, UiFilterDraft draft, String rawInput, String overrideAction) {
        String normalized = LookupBuilderUi.normalizeFilter(rawInput);
        if (!normalized.isEmpty()) {
            for (String token : normalized.split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty() && trimmed.codePointCount(0, trimmed.length()) < MessageFilterParser.MINIMUM_FILTER_CODE_POINTS) {
                    openTextFilterEditor(player, host, draft, normalized,
                            Phrase.build(Phrase.MESSAGE_FILTER_TOO_SHORT, Integer.toString(MessageFilterParser.MINIMUM_FILTER_CODE_POINTS)));
                    return;
                }
            }
        }
        UiFilterDraft.Builder next = draft.toBuilder().filter(normalized);
        if (overrideAction != null) {
            next.action(overrideAction);
        }
        host.reopenHub(player, next.build());
    }

    private static boolean isTextFilterCompatibleAction(String action) {
        List<Integer> parsed = parseActionList(action, true);
        if (parsed.isEmpty()) {
            return false;
        }
        boolean allMessage = true;
        boolean allSign = true;
        for (Integer code : parsed) {
            if (code == null) {
                return false;
            }
            if (code != LookupActions.CHAT && code != LookupActions.COMMAND) {
                allMessage = false;
            }
            if (code != LookupActions.SIGN) {
                allSign = false;
            }
        }
        return allMessage || allSign;
    }

    static boolean openOutputEditor(Player player, Host host, UiFilterDraft draft, String rawRowsText, String errorMessage) {
        String initRows = rawRowsText != null ? rawRowsText : (draft.rows() > 0 ? Integer.toString(draft.rows()) : "");

        List<UiBodyLine> intro = new ArrayList<>();
        if (errorMessage != null && !errorMessage.trim().isEmpty()) {
            for (String line : errorMessage.split("\n")) {
                String clean = LookupBuilderUi.stripCoreProtectPrefix(line).trim();
                if (!clean.isEmpty()) {
                    intro.add(UiBodyLine.of(Color.RED, clean));
                }
            }
        }

        List<UiInput> inputs = new ArrayList<>(3);
        inputs.add(UiInput.singleOption(KEY_VIEW_MODE, Phrase.build(Phrase.UI_FIELD_VIEW_MODE), LookupBuilderUi.buildViewModeOptions(draft.viewMode())));
        inputs.add(UiInput.singleOption(KEY_ROLLBACK_STATE, Phrase.build(Phrase.UI_FIELD_ROLLBACK_STATE), LookupBuilderUi.buildRollbackStateOptions(draft.rollbackState())));
        inputs.add(UiInput.text(KEY_ROWS, Phrase.build(Phrase.UI_FIELD_ROWS), initRows, 140, 8));

        UiButton backButton = UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), UiAction.callback((p, r) ->
                host.reopenHub(p, draft)));

        UiForm form = UiForm.builder(Phrase.build(Phrase.UI_FILTER_OUTPUT))
                .intro(intro)
                .inputs(inputs)
                .submitLabel(Phrase.build(Phrase.UI_ACTION_APPLY))
                .cancelButton(backButton)
                .submitHandler((p, response) -> {
                    String nextViewMode = response.getText(KEY_VIEW_MODE, draft.viewMode());
                    String nextRollbackState = response.getText(KEY_ROLLBACK_STATE, draft.rollbackState());
                    String rawRows = response.getText(KEY_ROWS, initRows).trim();
                    int parsedRows = 0;
                    if (!rawRows.isEmpty()) {
                        parsedRows = LookupBuilderUi.parseBoundedRows(rawRows);
                        if (parsedRows <= 0) {
                            UiFilterDraft partial = draft.toBuilder()
                                    .viewMode(nextViewMode)
                                    .rollbackState(nextRollbackState)
                                    .build();
                            openOutputEditor(p, host, partial, rawRows, Phrase.build(Phrase.INVALID_PARAMETER, rawRows));
                            return;
                        }
                    }
                    UiFilterDraft updated = draft.toBuilder()
                            .viewMode(nextViewMode)
                            .rollbackState(nextRollbackState)
                            .rows(parsedRows)
                            .build();
                    host.reopenHub(p, updated);
                })
                .build();

        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiForm(player, form);
    }

    private static boolean openOnlinePlayerPicker(Player player, String currentCsv, int page, Consumer<String> onDone, Runnable onCancel) {
        List<String> names = new ArrayList<>();
        if (Bukkit.getServer() != null) {
            Collection<? extends Player> online = Bukkit.getOnlinePlayers();
            if (online != null) {
                for (Player onlinePlayer : online) {
                    if (onlinePlayer != null && onlinePlayer.getName() != null && !onlinePlayer.getName().isEmpty()) {
                        names.add(onlinePlayer.getName());
                    }
                }
            }
        }
        if (names.isEmpty() && player.getName() != null && !player.getName().isEmpty()) {
            names.add(player.getName());
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return openTokenPicker(player, Phrase.build(Phrase.UI_ACTION_ONLINE_PLAYERS), names, currentCsv, page, onDone, onCancel);
    }

    private static boolean openTokenPicker(Player player, String title, List<String> tokens, String currentCsv, int page, Consumer<String> onDone, Runnable onCancel) {
        int totalPages = Math.max(1, (tokens.size() + PICKER_PAGE_SIZE - 1) / PICKER_PAGE_SIZE);
        int safePage = Math.max(0, Math.min(totalPages - 1, page));
        int start = safePage * PICKER_PAGE_SIZE;
        int end = Math.min(tokens.size(), start + PICKER_PAGE_SIZE);

        UiScreen.Builder screen = UiScreen.builder(title)
                .columns(3);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + (currentCsv.isEmpty() ? "-" : currentCsv)));
        if (totalPages > 1) {
            screen.addBody(LookupResultUi.buildPaginationLine(safePage + 1, totalPages, (p, targetPage) ->
                    openTokenPicker(p, title, tokens, currentCsv, targetPage - 1, onDone, onCancel)));
        }

        for (int i = start; i < end; i++) {
            String token = tokens.get(i);
            boolean active = containsCsvToken(currentCsv, token);
            String display = truncateButton(token, 15);
            String btnLabel = active ? Color.DARK_AQUA + display : display;
            String tooltip = display.equals(token) ? null : token;
            screen.addButton(UiButton.of(btnLabel, tooltip, UiAction.callback((p, r) -> {
                String updated = toggleCsvToken(currentCsv, token);
                openTokenPicker(p, title, tokens, updated, safePage, onDone, onCancel);
            })));
        }

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_DONE), UiAction.callback((p, r) ->
                onDone.accept(currentCsv))));

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                onCancel.run())));
        return showScreen(player, screen.build());
    }

    private static boolean openSearchableTokenPicker(
            Player player,
            String title,
            List<String> allTokens,
            String query,
            String currentCsv,
            int page,
            Consumer<String> onDone,
            Runnable onCancel) {
        String safeQuery = query == null ? "" : query.trim();
        List<String> matches = filterTokens(allTokens, safeQuery);
        int totalPages = Math.max(1, (matches.size() + SEARCH_PICKER_PAGE_SIZE - 1) / SEARCH_PICKER_PAGE_SIZE);
        int safePage = Math.max(0, Math.min(totalPages - 1, page));
        int start = safePage * SEARCH_PICKER_PAGE_SIZE;
        int end = Math.min(matches.size(), start + SEARCH_PICKER_PAGE_SIZE);

        UiScreen.Builder screen = UiScreen.builder(title)
                .columns(3);
        screen.addBody(Color.DARK_AQUA + Phrase.build(Phrase.UI_LABEL_CURRENT, Color.WHITE + (currentCsv.isEmpty() ? "-" : currentCsv)));
        if (matches.isEmpty()) {
            screen.addBody(Color.GREY + Phrase.build(Phrase.NO_RESULTS));
        }
        else if (totalPages > 1) {
            screen.addBody(LookupResultUi.buildPaginationLine(safePage + 1, totalPages, (p, targetPage) ->
                    openSearchableTokenPicker(p, title, allTokens, safeQuery, currentCsv, targetPage - 1, onDone, onCancel)));
        }

        screen.addInput(UiInput.text(KEY_SEARCH, Phrase.build(Phrase.UI_ACTION_SEARCH), safeQuery, 180, 64));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_SEARCH), UiAction.callback((p, r) -> {
            String nextQuery = r.getText(KEY_SEARCH, safeQuery);
            openSearchableTokenPicker(p, title, allTokens, nextQuery, currentCsv, 0, onDone, onCancel);
        })));

        screen.addButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_CLEAR), UiAction.callback((p, r) ->
                openSearchableTokenPicker(p, title, allTokens, "", currentCsv, 0, onDone, onCancel))));

        screen.addButton(UiButton.of(Color.GREEN + Phrase.build(Phrase.UI_ACTION_DONE), UiAction.callback((p, r) ->
                onDone.accept(currentCsv))));

        for (int i = start; i < end; i++) {
            String token = matches.get(i);
            boolean active = containsCsvToken(currentCsv, token);
            String display = truncateButton(token, 15);
            String btnLabel = active ? Color.DARK_AQUA + display : display;
            String tooltip = display.equals(token) ? null : token;
            screen.addButton(UiButton.of(btnLabel, tooltip, UiAction.callback((p, r) -> {
                String updated = toggleCsvToken(currentCsv, token);
                openSearchableTokenPicker(p, title, allTokens, safeQuery, updated, safePage, onDone, onCancel);
            })));
        }

        screen.exitButton(UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                onCancel.run())));
        return showScreen(player, screen.build());
    }

    static List<String> filterTokens(List<String> allTokens, String query) {
        if (query == null || query.trim().isEmpty()) {
            return allTokens;
        }
        String needle = query.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
        if (needle.startsWith("minecraft:")) {
            needle = needle.substring("minecraft:".length());
        }
        if (needle.isEmpty()) {
            return allTokens;
        }
        List<String> prefixMatches = new ArrayList<>();
        List<String> substringMatches = new ArrayList<>();
        for (String token : allTokens) {
            if (token.startsWith(needle)) {
                prefixMatches.add(token);
            }
            else if (token.contains(needle)) {
                substringMatches.add(token);
            }
        }
        prefixMatches.addAll(substringMatches);
        return prefixMatches;
    }

    private static UiButton heldItemButton(String held, String prefix, String currentCsv, UiAction action) {
        String fullLabel = Phrase.build(Phrase.UI_ACTION_HELD_ITEM, held);
        String truncated = truncateButton(fullLabel, 16);
        boolean selected = containsCsvToken(currentCsv, held);
        String btnLabel = selected ? Color.DARK_AQUA + truncated : truncated;
        String tooltip = fullLabel + "\n" + prefix + held;
        return UiButton.of(btnLabel, tooltip, action);
    }

    static String[] splitNumericRadius(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new String[] { "", "" };
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("#") || WorldParser.isGlobalKeyword(lower) || "default".equals(lower)) {
            return new String[] { "", "" };
        }
        if (lower.contains("x")) {
            String[] parts = lower.split("x", -1);
            if (parts.length == 2 && isUnsignedNumber(parts[0]) && isUnsignedNumber(parts[1])) {
                return new String[] { parts[0], parts[1] };
            }
            return new String[] { trimmed, "" };
        }
        if (isUnsignedNumber(lower)) {
            return new String[] { trimmed, "" };
        }
        return new String[] { trimmed, "" };
    }

    static String[] splitTimeRange(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new String[] { "", "" };
        }
        String trimmed = raw.trim();
        int dash = trimmed.indexOf('-');
        if (dash > 0 && dash < trimmed.length() - 1) {
            return new String[] { trimmed.substring(0, dash).trim(), trimmed.substring(dash + 1).trim() };
        }
        return new String[] { trimmed, "" };
    }

    static String toggleCsvToken(String csv, String token) {
        if (token == null || token.trim().isEmpty()) {
            return csv == null ? "" : csv.trim();
        }
        String target = token.trim();
        Set<String> tokens = new LinkedHashSet<>();
        boolean removed = false;
        if (csv != null && !csv.trim().isEmpty()) {
            for (String part : csv.split(",")) {
                String existing = part.trim();
                if (existing.isEmpty()) {
                    continue;
                }
                if (existing.equalsIgnoreCase(target)) {
                    removed = true;
                }
                else {
                    tokens.add(existing);
                }
            }
        }
        if (!removed) {
            tokens.add(target);
        }
        return String.join(",", tokens);
    }

    static boolean containsCsvToken(String csv, String token) {
        if (csv == null || csv.trim().isEmpty() || token == null || token.trim().isEmpty()) {
            return false;
        }
        String target = token.trim();
        for (String part : csv.split(",")) {
            if (target.equalsIgnoreCase(part.trim())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> availableBlockTags() {
        List<String> tags = new ArrayList<>(MaterialParser.getTags().keySet());
        Collections.sort(tags);
        return tags;
    }

    private static List<String> availableMaterials() {
        List<String> cached = cachedMaterials;
        if (cached != null) {
            return cached;
        }
        boolean hasServer = Bukkit.getServer() != null;
        Set<String> names = new LinkedHashSet<>();
        for (Material material : Material.values()) {
            if (material == null) {
                continue;
            }
            String name = material.name();
            if (name.startsWith("LEGACY_")) {
                continue;
            }
            if (!hasServer || material.isBlock() || material.isItem()) {
                names.add(name.toLowerCase(Locale.ROOT));
            }
        }
        names.add(Material.ARMOR_STAND.name().toLowerCase(Locale.ROOT));
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        List<String> immutable = List.copyOf(sorted);
        if (hasServer) {
            cachedMaterials = immutable;
        }
        return immutable;
    }

    private static List<String> availableEntities() {
        List<String> cached = cachedEntities;
        if (cached != null) {
            return cached;
        }
        Set<String> names = new LinkedHashSet<>();
        for (EntityType type : EntityType.values()) {
            if (type != null && type != EntityType.UNKNOWN) {
                names.add(type.name().toLowerCase(Locale.ROOT));
            }
        }
        List<String> sorted = new ArrayList<>(names);
        Collections.sort(sorted);
        List<String> immutable = List.copyOf(sorted);
        cachedEntities = immutable;
        return immutable;
    }

    private static List<Integer> parseActionList(String action, boolean allowMultiple) {
        if (action == null || action.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return ActionParser.parseActions(new String[] { "lookup", "a:" + action.trim() }, allowMultiple).getActions();
    }

    private static String normalizeWorldFamilyCsv(String currentAction, List<String> allowedTokens) {
        if (currentAction == null || currentAction.trim().isEmpty()) {
            return "";
        }
        Set<String> expanded = new LinkedHashSet<>();
        for (String part : currentAction.split(",")) {
            String token = part.trim().toLowerCase(Locale.ROOT);
            if ("block".equals(token)) {
                expanded.add("+block");
                expanded.add("-block");
            }
            else if (allowedTokens.contains(token)) {
                expanded.add(token);
            }
        }
        return String.join(",", expanded);
    }

    private static String heldItemName(Player player) {
        if (player == null) {
            return null;
        }
        PlayerInventory inventory = player.getInventory();
        if (inventory == null) {
            return null;
        }
        ItemStack held = inventory.getItemInMainHand();
        if (held == null || held.getType() == null || held.getType() == Material.AIR) {
            return null;
        }
        return held.getType().name().toLowerCase(Locale.ROOT);
    }

    private static boolean isWorldEditAvailable() {
        return Bukkit.getServer() != null
                && Bukkit.getServer().getPluginManager() != null
                && Bukkit.getServer().getPluginManager().getPlugin("WorldEdit") != null;
    }

    private static boolean isUnsignedNumber(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        boolean dotSeen = false;
        boolean digitSeen = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') {
                digitSeen = true;
            }
            else if (c == '.' && !dotSeen) {
                dotSeen = true;
            }
            else {
                return false;
            }
        }
        return digitSeen;
    }

    private static boolean matchesAny(String value, String... candidates) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (String candidate : candidates) {
            if (candidate.equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    static String truncateButton(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxLen - 1) + "…";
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

    private static UiButton backToHubButton(Host host, UiFilterDraft draft) {
        return UiButton.of(Phrase.build(Phrase.UI_ACTION_BACK), null, UiButton.DEFAULT_EXIT_WIDTH, UiAction.callback((p, r) ->
                host.reopenHub(p, draft)));
    }

    private static boolean showScreen(Player player, UiScreen screen) {
        return PaperAdapter.ADAPTER != null && PaperAdapter.ADAPTER.showUiScreen(player, screen);
    }
}
