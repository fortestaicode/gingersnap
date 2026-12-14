package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.List;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

public class SitemapNodeTest {
    private Exchange request(String url) {
        return new Exchange(
                "fixture",
                1,
                "Browser",
                new Request("GET", URI.create(url), List.of(), new byte[0]),
                null,
                "Pending",
                0,
                "");
    }

    @Test
    public void originsNormalizeDefaultsButKeepProtocolAndNonDefaultPorts() {
        assertEquals(
                "https://example.com",
                SitemapNode.origin(URI.create("https://EXAMPLE.com:443/path?q=a")));
        assertEquals(
                "http://example.com", SitemapNode.origin(URI.create("http://example.com:80/")));
        assertEquals(
                "https://example.com:8443",
                SitemapNode.origin(URI.create("https://example.com:8443/")));
        assertEquals("", SitemapNode.origin(URI.create("//example.test/path")));
        assertEquals("http://[::1]:8080", SitemapNode.origin(URI.create("http://[::1]:8080/")));
    }

    @Test
    public void leafQueriesIncludeAllMethodsAndQueriesButNeverDescendantsOrOtherOrigins() {
        var query = new SitemapNode("https://example.com", "/api", false, 2).query();
        assertTrue(query.matches(request("https://example.com/api?a=1")));
        assertTrue(query.matches(request("https://example.com:443/api?a=2")));
        for (String url :
                List.of(
                        "http://example.com/api",
                        "https://example.com:8443/api",
                        "https://other.example/api",
                        "https://example.com/api/",
                        "https://example.com/API")) assertFalse(url, query.matches(request(url)));
        assertFalse(query.unfiltered());
        assertEquals(query, new HistoryQuery.Builder(query).build());
        assertNotEquals(query, HistoryQuery.all());
        assertTrue(query.sql("project", null).where().contains("path=?"));
    }

    @Test
    public void subtreeQueriesRespectEncodedSlashBoundariesAndSqlParameters() {
        var query = new SitemapNode("https://example.com", "/api/", true, 2).query();
        assertTrue(query.matches(request("https://example.com/api/")));
        assertTrue(query.matches(request("https://example.com/api/nested?a=1")));
        assertFalse(query.matches(request("https://example.com/api2/")));
        assertFalse(query.matches(request("https://example.com/api%2Fsecret")));
        var sql = query.sql("owner", null);
        assertTrue(sql.where().contains("path>=? AND path<?"));
        assertEquals(List.of("owner", "https://example.com", "/api/", "/api0"), sql.arguments());
        var wild = new SitemapNode("https://example.com", "/a%25_*/", true, 1).query();
        assertTrue(wild.matches(request("https://example.com/a%25_*/b")));
        assertFalse(wild.matches(request("https://example.com/anything/b")));
    }

    @Test
    public void rootDocumentAndOriginHaveDifferentScopes() {
        assertTrue(
                new SitemapNode("https://example.com", "", true, 1)
                        .query()
                        .matches(request("https://example.com/nested")));
        var root = new SitemapNode("https://example.com", "/", false, 1);
        assertTrue(root.query().matches(request("https://example.com")));
        assertFalse(root.query().matches(request("https://example.com/nested")));
        assertEquals("/", root.label());
        assertEquals("v1/", new SitemapNode(root.origin(), "/api/v1/", true, 1).label());
        assertEquals("a%2Fb", new SitemapNode(root.origin(), "/a%2Fb", false, 1).label());
    }
}
