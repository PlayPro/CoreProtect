package net.coreprotect.command.ui;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.bukkit.Location;

import net.coreprotect.database.rollback.Rollback;
import net.coreprotect.language.Phrase;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.StandardLookupRequest;
import net.coreprotect.model.rollback.RollbackTarget;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.Color;
import net.coreprotect.utility.WorldUtils;

public final class UiScope {
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    private UiScope() {
    }

    static void addDraft(UiScreen.Builder screen, UiFilterDraft draft, LookupFilterEditors.Host host) {
        if (draft.area() != null && draft.area().radius() != null) {
            screen.addBody(Color.GREY + Chat.escapeComponentTags(area(worldName(draft.area()), draft.area().radius())));
        }
        if (draft.suggestedTime()) {
            screen.addBody(Color.GOLD + Phrase.build(Phrase.UI_NOTE_SUGGESTED_TIME) + " · " + draft.time());
        }
        if (draft.startTime() > 0 || draft.endTime() > 0) {
            screen.addBody(Color.GREY + window(draft.startTime(), draft.endTime(), false));
        }
        if (draft.area() != null && draft.area().radius() != null && !draft.nearMode() && !isContainer(draft)) {
            screen.addBody(UiBodyLine.of("", null, List.of(UiInlineAction.of(Color.DARK_AQUA + "[" + Phrase.build(Phrase.UI_ACTION_CENTER) + "]", null,
                    UiAction.callback((p, r) -> host.reopenHub(p, recentered(draft)))))));
        }
    }

    private static boolean isContainer(UiFilterDraft draft) {
        return draft.users().toLowerCase(Locale.ROOT).contains("#container");
    }

    static UiFilterDraft recentered(UiFilterDraft draft) {
        UiFilterDraft.Builder updated = draft.toBuilder().coordinates("").area(null);
        if ("#worldedit".equalsIgnoreCase(draft.radius()) || "#we".equalsIgnoreCase(draft.radius())) {
            updated.radius(LookupBuilderUi.formatDimensions(draft.area().radius()));
        }
        return updated.build();
    }

    public static String area(String world, Integer[] bounds) {
        String name = world == null || world.isEmpty() ? "#global" : world;
        if (bounds == null || bounds.length < 7) {
            return name;
        }
        String height = bounds[3] == null || bounds[4] == null ? "Y *" : "Y " + bounds[3] + "…" + bounds[4];
        return name + " · X " + bounds[1] + "…" + bounds[2] + " · " + height + " · Z " + bounds[5] + "…" + bounds[6];
    }

    public static String window(long start, long end, boolean purge) {
        String from = start > 0 ? DATE_TIME.format(Instant.ofEpochSecond(start)) : "…";
        String until = end > 0 ? DATE_TIME.format(Instant.ofEpochSecond(end)) : "…";
        return (purge ? "[" : "(") + from + " – " + until + (purge ? ")" : "]") + " UTC";
    }

    public static String worldName(StandardLookupRequest.Scope scope) {
        if (scope.explicitWorldId > 0) {
            return WorldUtils.getWorldName(scope.explicitWorldId);
        }
        Location location = scope.location();
        return location == null || location.getWorld() == null ? "#global" : location.getWorld().getName();
    }

    public static String targetWorld(RollbackTarget target) {
        StandardLookupRequest.Scope scope = target.scope;
        boolean global = scope.radius() == null && scope.explicitWorldId == 0 && !target.filters.actions.contains(LookupActions.INSPECT_CONTAINER);
        return global ? "#global" : worldName(scope);
    }

    public static void addTarget(UiScreen.Builder screen, RollbackTarget target, boolean preview) {
        if (target == null) {
            return;
        }
        addTarget(screen, target);
        StandardLookupRequest.Filters filters = target.filters;
        if (filters.actions.contains(LookupActions.INSPECT_CONTAINER)
                || Rollback.includesItems(filters.users, filters.actions, filters.includedBlocks, filters.excludedBlocks, target.rollbackItems)) {
            screen.addBody(Color.GOLD + Phrase.build(preview ? Phrase.UI_NOTE_ITEMS : Phrase.UI_NOTE_LIVE_ITEMS));
        }
    }

    static void addTarget(UiScreen.Builder screen, RollbackTarget target) {
        if (target == null) {
            return;
        }
        StandardLookupRequest.Scope scope = target.scope;
        StandardLookupRequest.Filters filters = target.filters;
        Integer[] radius = scope.radius();
        boolean container = filters.actions.contains(LookupActions.INSPECT_CONTAINER);
        add(screen, targetWorld(target), radius, scope.startTime, scope.endTime, false);
        if (container) {
            String id = target.containerEntityId == null ? "" : " · #" + target.containerEntityId;
            screen.addRow(Color.GREY + "#container", Color.WHITE + scope.x + ", " + scope.y + ", " + scope.z + id);
        }
    }

    public static void add(UiScreen.Builder screen, String world, Integer[] bounds, long start, long end, boolean purge) {
        screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_WORLD) + ":", Color.WHITE + Chat.escapeComponentTags(area(world, bounds)));
        screen.addRow(Color.GREY + Phrase.build(Phrase.UI_FIELD_TIME) + ":", Color.WHITE + window(start, end, purge));
    }
}
