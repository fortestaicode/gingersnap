package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class ScopeRulesTest {
    private ScopeRules scope(String... in) {
        return new ScopeRules(List.of(in), List.of());
    }

    private boolean matches(ScopeRules rules, String url) {
        return rules.contains(URI.create(url));
    }

    @Test
    public void emptyIncludesAllAndExclusionsAlwaysWin() {
        assertTrue(matches(ScopeRules.EMPTY, "https://example.com/"));
        var rules =
                new ScopeRules(
                        List.of("*.example.com"),
                        List.of("admin.example.com", "api.example.com/private"));
        assertTrue(matches(rules, "https://api.example.com/public"));
        assertFalse(matches(rules, "https://admin.example.com/"));
        assertFalse(matches(rules, "http://api.example.com/private/token"));
        assertTrue(
                matches(new ScopeRules(List.of(), List.of("example.com")), "https://other.test/"));
        assertFalse(
                matches(new ScopeRules(List.of(), List.of("example.com")), "https://example.com/"));
    }

    @Test
    public void domainsAreAnchoredAndWildcardsMatchDomainsOnly() {
        assertTrue(matches(scope("EXAMPLE.COM"), "http://example.com/api"));
        assertFalse(matches(scope("example.com"), "https://badexample.com/"));
        assertFalse(matches(scope("example.com"), "https://example.com.evil.test/"));
        assertFalse(matches(scope("example.com"), "https://sub.example.com/"));
        assertTrue(matches(scope("*.example.?om"), "https://a.b.example.com/"));
        assertFalse(matches(scope("*.example.com"), "https://example.com/"));
        assertFalse(matches(scope("?.example.com"), "https://ab.example.com/"));
        assertTrue(matches(scope("?.example.com"), "https://a.example.com/"));
    }

    @Test
    public void pathsAreLiteralCaseSensitivePrefixesAndQueriesAreNotWildcards() {
        var rules = scope("example.com/api");
        assertTrue(matches(rules, "https://example.com/api/v2?a=b"));
        assertTrue(matches(rules, "http://example.com/apiary"));
        assertFalse(matches(rules, "https://example.com/API"));
        assertTrue(matches(scope("example.com/a%2Fb"), "https://example.com/a%2Fb/c"));
        assertFalse(matches(scope("example.com/a%2Fb"), "https://example.com/a/b"));
        assertTrue(matches(scope("example.com/api?q=*"), "https://example.com/api?q=*literal"));
        assertFalse(matches(scope("example.com/api?q=*"), "https://example.com/api?q=other"));
    }

    @Test
    public void schemePortIpv6AndInternationalDomainsAreNormalized() {
        assertTrue(matches(scope("https://example.com"), "https://example.com:8443/"));
        assertFalse(matches(scope("https://example.com"), "http://example.com/"));
        assertTrue(matches(scope("example.com:443"), "https://example.com/"));
        assertFalse(matches(scope("example.com:443"), "http://example.com/"));
        assertTrue(matches(scope("http://[::1]:8080/api"), "http://[::1]:8080/api/v1"));
        assertTrue(matches(scope("bücher.de"), "https://xn--bcher-kva.de/"));
    }

    @Test
    public void invalidTargetsAreRejectedAndListsAreBounded() {
        for (String bad :
                List.of(
                        "",
                        " ",
                        "https://",
                        "ftp://example.com",
                        "example.com:0",
                        "example.com:65536",
                        "user@example.com",
                        "example.com/path#fragment",
                        "example.com/a b",
                        "example.com/%xx"))
            assertThrows(bad, IllegalArgumentException.class, () -> scope(bad));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ScopeRules(Collections.nCopies(101, "example.com"), List.of()));
        assertEquals(1, scope("EXAMPLE.COM", "example.com").included.size());
    }

    @Test
    public void historySqlIsBoundAndLiveMatchingUsesTheSameScope() {
        var rules = scope("*.example.com/api");
        var query = HistoryQuery.builder().inScope(true).scope(rules).build();
        var request =
                new Request(
                        "GET",
                        URI.create("https://a.example.com/api/test"),
                        List.of(),
                        new byte[0]);
        var exchange =
                new ProxyEngine.Exchange("id", 1, "Browser", request, null, "Pending", 0, "");
        assertTrue(query.matches(exchange));
        assertFalse(query.unfiltered());
        assertFalse(
                new HistoryQuery.Builder(query)
                        .scope(scope("other.test"))
                        .build()
                        .matches(exchange));
        var sql = query.sql("p", null);
        assertTrue(sql.arguments().contains("*.example.com"));
        assertFalse(sql.where().contains("example.com"));
        assertEquals(rules, new HistoryQuery.Builder(query).text("x").build().scope);
        var policy = new InterceptPolicy(true, true, "", true, rules);
        assertTrue(policy.matches(InterceptPolicy.Stage.REQUEST, request, null));
        assertFalse(
                new InterceptPolicy(true, true, "", true, scope("other.test"))
                        .matches(InterceptPolicy.Stage.RESPONSE, request, null));
    }
}
