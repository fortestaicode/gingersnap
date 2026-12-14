package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class HistoryQueryPresentationTest {
    @Test
    public void defaultViewNeedsNoCriteriaButSearchModifiersAreVisibleEvenBeforeTyping() {
        assertTrue(HistoryQueryPresentation.active(HistoryQuery.all()).isEmpty());
        var q = HistoryQuery.builder().searchOptions(true, true, Set.of(3)).build();
        assertEquals(
                List.of(
                        HistoryQueryPresentation.Filter.CASE,
                        HistoryQueryPresentation.Filter.NEGATIVE,
                        HistoryQueryPresentation.Filter.LOCATION),
                HistoryQueryPresentation.active(q));
    }

    @Test
    public void removingOneCriterionPreservesTheSearchSortAndOtherFilters() {
        var q =
                HistoryQuery.builder()
                        .text("token")
                        .order(HistoryQuery.Sort.HOST, true)
                        .statusClasses(Set.of(2, 3))
                        .sources(Set.of("Browser"))
                        .extensions(Set.of("json"), Set.of("png"))
                        .inScope(true)
                        .build();
        var removed = HistoryQueryPresentation.remove(q, HistoryQueryPresentation.Filter.STATUS);
        assertTrue(removed.statusClasses.isEmpty());
        assertEquals(q.sources, removed.sources);
        assertEquals(q.showExtensions, removed.showExtensions);
        assertEquals(q.hideExtensions, removed.hideExtensions);
        assertEquals(q.text, removed.text);
        assertEquals(q.sort, removed.sort);
        assertEquals(q.ascending, removed.ascending);
        assertTrue(removed.inScope);
        removed = HistoryQueryPresentation.remove(q, HistoryQueryPresentation.Filter.SHOW);
        assertTrue(removed.showExtensions.isEmpty());
        assertEquals(Set.of("png"), removed.hideExtensions);
    }

    @Test
    public void clearingFiltersKeepsSearchAndOrderWithoutChangingScopeDefinitions() {
        var q =
                HistoryQuery.builder()
                        .text("token")
                        .order(HistoryQuery.Sort.RESPONSE_LENGTH, true)
                        .searchOptions(true, true, Set.of(3))
                        .inScope(true)
                        .host("example.test")
                        .duration(10L, 100L)
                        .build();
        var cleared = HistoryQueryPresentation.clear(q);
        assertTrue(HistoryQueryPresentation.active(cleared).isEmpty());
        assertEquals(q.text, cleared.text);
        assertEquals(q.sort, cleared.sort);
        assertEquals(q.ascending, cleared.ascending);
        assertEquals(q.scope, cleared.scope);
        assertEquals(Set.of(0, 1, 2, 3), cleared.parts);
    }

    @Test
    public void everyLegacyCriterionCanBeIndividuallyRemoved() {
        var q =
                HistoryQuery.builder()
                        .host("example.test")
                        .method("POST")
                        .source("Repeater")
                        .extension("json")
                        .status(200, 299)
                        .responseLength(10L, 100L)
                        .duration(1L, 50L)
                        .node("https://example.test", "/api", true)
                        .sitemapOnly()
                        .build();
        for (var filter : HistoryQueryPresentation.active(q)) {
            var next = HistoryQueryPresentation.remove(q, filter);
            assertFalse(HistoryQueryPresentation.active(next).contains(filter));
            assertEquals(
                    HistoryQueryPresentation.active(q).size() - 1,
                    HistoryQueryPresentation.active(next).size());
        }
    }
}
