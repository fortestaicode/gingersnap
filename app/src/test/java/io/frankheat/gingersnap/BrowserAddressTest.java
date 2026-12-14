package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.BrowserAddress.*;

public class BrowserAddressTest {
    @Test
    public void validatesOnlyTheNetworkPartOfBrowserAddresses() {
        assertTrue(valid("https://example.org/a#two words#more"));
        assertFalse(valid(null));
        assertFalse(valid("file:///example"));
        assertFalse(valid("https://user@example.org/"));
        assertFalse(valid("https://example.org:65536/#anchor"));
    }

    @Test
    public void preservesExplicitHttpAndHttpsUrls() throws Exception {
        assertEquals(
                "http://localhost:8081/p?q=a#one",
                resolve(" http://localhost:8081/p?q=a#one ", Engine.GOOGLE));
        assertEquals("https://example.org/", resolve("https://example.org/", Engine.BING));
    }

    @Test
    public void domainsAndPortsCanOmitTheScheme() throws Exception {
        assertEquals("https://example.org/path", resolve("example.org/path", Engine.GOOGLE));
        assertEquals("https://localhost:8080/a", resolve("localhost:8080/a", Engine.GOOGLE));
        assertEquals("https://[::1]:8080/", resolve("[::1]:8080/", Engine.GOOGLE));
    }

    @Test
    public void wordsBecomeEncodedSearches() throws Exception {
        assertEquals(
                "https://duckduckgo.com/?q=android+proxy",
                resolve("android proxy", Engine.DUCKDUCKGO));
        assertEquals("https://www.google.com/search?q=ciao", resolve("ciao", Engine.GOOGLE));
        assertEquals("https://www.bing.com/search?q=a%26b+%23c", resolve("a&b #c", Engine.BING));
    }

    @Test
    public void searchOperatorsAndUnicodeAreEncoded() throws Exception {
        assertEquals(
                Engine.GOOGLE.search("site:example.org café"),
                resolve("site:example.org café", Engine.GOOGLE));
        assertEquals(Engine.BING.search("你好"), resolve("你好", Engine.BING));
    }

    @Test
    public void dangerousAndExternalSchemesNeverBecomeNavigation() throws Exception {
        for (String value :
                new String[] {
                    "javascript:alert(1)",
                    "file:///etc/a",
                    "data:text/html,x",
                    "content://x",
                    "intent://a",
                    "mailto:a@b"
                })
            try {
                resolve(value, Engine.GOOGLE);
                fail(value);
            } catch (java.io.IOException expected) {
            }
    }

    @Test
    public void emptyInputDoesNotSearch() throws Exception {
        try {
            resolve(" \n ", Engine.GOOGLE);
            fail();
        } catch (java.io.IOException expected) {
        }
    }

    @Test
    public void webViewCanCanonicalizeTheAddressBeforeReportingATlsError() {
        assertTrue(sameDocument("https://example.com", "https://example.com/"));
        assertTrue(sameDocument("https://example.com/?a=1", "https://EXAMPLE.com:443?a=1#x"));
        assertTrue(sameDocument("http://example.com:80", "http://example.com/"));
        assertFalse(sameDocument("https://example.com", "https://example.com:444/"));
        assertFalse(sameDocument("https://example.com", "http://example.com/"));
        assertFalse(sameDocument("https://example.com", "https://example.com/favicon.ico"));
        assertFalse(sameDocument("https://example.com/a", "https://example.com/a/"));
        assertFalse(sameDocument("https://example.com/a%2Fb", "https://example.com/a/b"));
        assertFalse(sameDocument("https://example.com", "invalid"));
    }

    @Test
    public void documentIdentityKeepsThePathAndQueryButIgnoresTheFragment() {
        String page = "https://example.test/a?x=1#heading";
        assertTrue(sameDocument(page, "https://example.test/a?x=1"));
        assertTrue(sameDocument(page, "https://example.test/a?x=1#next"));
        assertFalse(sameDocument(page, "https://example.test/favicon.ico"));
        assertFalse(sameDocument(page, "https://example.test/a?x=2"));
        assertFalse(sameDocument(page, "https://other.test/a?x=1"));
        assertFalse(sameDocument(page, null));
    }
}
