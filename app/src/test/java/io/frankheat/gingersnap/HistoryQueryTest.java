package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

public class HistoryQueryTest {
    private Exchange row(long sequence, Integer status, String path, long length, long duration) {
        return new Exchange(
                "row-" + sequence,
                100,
                "Browser",
                new Request(
                        "GET",
                        java.net.URI.create("https://Example.com/" + path),
                        List.of(),
                        new byte[0]),
                status == null ? null : new Response(status, "OK", List.of(), new byte[0]),
                status == null ? "Pending" : "Completed",
                duration,
                "",
                length,
                length,
                sequence);
    }

    @Test
    public void valuesAreBoundAndLiteralSearchCharactersAreEscaped() {
        var q =
                HistoryQuery.builder()
                        .text("%_\\' OR 1=1")
                        .host(" Example.COM ")
                        .method("get")
                        .status(200, 299)
                        .build();
        var sql = q.sql("project' OR 1=1", null);
        assertFalse(sql.where().contains("OR 1=1"));
        assertTrue(sql.arguments().contains("example.com"));
        assertTrue(sql.arguments().contains("GET"));
        assertEquals("%_\\' or 1=1", sql.arguments().get(1));
        assertTrue(sql.where().contains("instr("));
    }

    @Test
    public void cursorUsesTheOrderedValueAndSequenceInsteadOfOffsets() {
        Exchange a = row(4, 200, "x", 25, 10), b = row(5, 200, "x", 25, 10);
        for (var sort : HistoryQuery.Sort.values())
            for (boolean ascending : new boolean[] {false, true}) {
                var q = HistoryQuery.builder().order(sort, ascending).build();
                assertEquals(ascending ? -1 : 1, Integer.signum(q.compare(a, b)));
                var sql = q.sql("p", q.position(a));
                assertFalse(sql.where().contains("OFFSET"));
                assertEquals(
                        ascending ? "sequence ASC" : "sequence DESC",
                        HistoryQuery.builder()
                                .order(HistoryQuery.Sort.ID, ascending)
                                .build()
                                .sql("p", null)
                                .order());
            }
        assertTrue(
                HistoryQuery.builder()
                        .order(HistoryQuery.Sort.STATUS, false)
                        .build()
                        .sql("p", new HistoryQuery.Position("200", 4))
                        .where()
                        .contains("CAST(? AS INTEGER)"));
    }

    @Test
    public void liveMatchingCoversStructuredFiltersAndLiteralUnicodeSearch() {
        Exchange x = row(1, 201, "cafè.JSON?literal=%25_", 80, 20);
        var q =
                HistoryQuery.builder()
                        .host("example.com")
                        .method("get")
                        .source("Browser")
                        .extension(".JSON")
                        .status(200, 299)
                        .responseLength(50L, 100L)
                        .duration(10L, 30L)
                        .text("CAFÈ")
                        .build();
        assertTrue(q.matches(x));
        assertFalse(q.withText("absent").matches(x));
        assertFalse(
                HistoryQuery.builder().status(null, 299).build().matches(row(2, null, "p", 0, 0)));
        assertFalse(
                HistoryQuery.builder()
                        .responseLength(null, 0L)
                        .build()
                        .matches(row(2, null, "p", 0, 0)));
    }

    @Test
    public void invalidRangesAreRejectedAndTextChangesKeepTheOrder() {
        assertThrows(
                IllegalArgumentException.class,
                () -> HistoryQuery.builder().duration(10L, 2L).build());
        assertThrows(
                IllegalArgumentException.class,
                () -> HistoryQuery.builder().status(-1, 200).build());
        var q =
                HistoryQuery.builder()
                        .host("EXAMPLE.COM")
                        .order(HistoryQuery.Sort.RESPONSE_TIME, true)
                        .build()
                        .withText("JSON");
        assertEquals(HistoryQuery.Sort.RESPONSE_TIME, q.sort);
        assertTrue(q.ascending);
        assertEquals("example.com", q.host);
    }

    @Test
    public void wildcardMatchingIsUnicodeAwareAndTreatsBracketsLiterally() {
        assertTrue(HistorySearch.glob("*a long\nneedle", "**n?edle*"));
        assertTrue(HistorySearch.glob("東京", "??"));
        assertTrue(HistorySearch.glob("😀", "?"));
        assertFalse(HistorySearch.glob("😀", "??"));
        assertTrue(HistorySearch.glob("[a]", "*[a]*"));
        assertFalse(HistorySearch.glob("b", "[ab]"));
        var q = HistoryQuery.builder().text("[a]*?").searchOptions(true, true, Set.of(3)).build();
        var sql = q.sql("p", null);
        assertTrue(sql.where().contains("NOT EXISTS"));
        assertTrue(sql.where().contains("hs.part IN (3)"));
        assertEquals("*[[]a]*?*", sql.arguments().get(1));
        assertFalse(sql.where().contains("[a]"));
    }
}
