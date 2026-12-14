package net.coreprotect.command.lookup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import net.coreprotect.command.ui.LookupResultUi;
import net.coreprotect.model.action.EntityActionFilter;
import net.coreprotect.model.action.LookupActions;
import net.coreprotect.model.lookup.LookupOutputMode;
import net.coreprotect.model.lookup.LookupRollbackState;
import net.coreprotect.model.lookup.StandardLookupRequest;

class SlimefunLookupTest {
    @Test
    void filterSurvivesPaginationAndDisablesRollbackShortcut() {
        StandardLookupRequest.Filters filters = new StandardLookupRequest.Filters(List.of("Steve"), List.of(), Map.of(), List.of(),
                List.of(LookupActions.CONTAINER), EntityActionFilter.DEFAULT, List.of(), false, "ELECTRIC_MOTOR");
        StandardLookupRequest.Scope scope = new StandardLookupRequest.Scope(null, 0, 0, 0, 0, 0, null, 1, 100, null);
        StandardLookupRequest request = new StandardLookupRequest(filters, scope, 1, 7, LookupOutputMode.DETAIL, LookupRollbackState.ANY);
        assertEquals("ELECTRIC_MOTOR", request.forPage(2, 7).filters.slimefunId);
        assertEquals("ELECTRIC_MOTOR", request.forSession(0).filters.slimefunId);
        assertEquals(1, request.forPage(2, 7).scope.startTime);
        assertEquals(100, request.forPage(2, 7).scope.endTime);
        assertEquals(100, request.forSession(0).scope.endTime);
        assertFalse(LookupResultUi.isRollbackEligible(request));
    }

    @Test
    void doesNotMatchAbsentMetadata() {
        assertFalse(StandardLookupThread.matchesSlimefunId(null, "ID"));
        assertFalse(StandardLookupThread.matchesSlimefunId(new String[12], "ID"));
        assertNull(new StandardLookupRequest.Filters(List.of(), List.of(), Map.of(), List.of(), List.of(),
                EntityActionFilter.DEFAULT, List.of()).slimefunId);
    }
}
