package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class DownloadCookiesTest {
    private URI uri(String value) {
        return URI.create(value);
    }

    private List<Header> cookie(String value) {
        return List.of(new Header("Set-Cookie", value));
    }

    @Test
    public void redirectsUseNewCookiesAndRetainInitialCookies() throws Exception {
        var url = uri("https://example.test/download/start");
        var jar = new DownloadCookies(url, "session=old; preference=blue");
        jar.receive(url, cookie("nonce=abc; Path=/download; Secure; HttpOnly"));
        String value = jar.header(uri("https://example.test/download/final"));
        assertTrue(value, value.contains("session=old"));
        assertTrue(value, value.contains("preference=blue"));
        assertTrue(value, value.contains("nonce=abc"));
        assertFalse(value.contains("$Version"));
        assertFalse(jar.header(uri("https://example.test/other")).contains("nonce"));
    }

    @Test
    public void replacementDeletionAndInvalidDomainsAreHandled() throws Exception {
        var url = uri("https://example.test/start");
        var jar = new DownloadCookies(url, "session=old");
        jar.receive(url, cookie("session=new; Path=/"));
        assertEquals("session=new", jar.header(url));
        jar.receive(url, cookie("session=gone; Path=/; Max-Age=0"));
        assertEquals("", jar.header(url));
        jar.receive(url, cookie("foreign=value; Domain=other.test; Path=/"));
        assertEquals("", jar.header(url));
    }

    @Test
    public void cookiesNeverCrossOriginsIncludingPortsOrTlsDowngrades() throws Exception {
        var url = uri("https://example.test/start");
        var jar = new DownloadCookies(url, "initial=private");
        jar.receive(url, cookie("shared=private; Domain=example.test; Path=/; Secure"));
        for (String target :
                List.of(
                        "https://sub.example.test/final",
                        "https://example.test:8443/final",
                        "http://example.test/final",
                        "https://other.test/final"))
            assertEquals(target, "", jar.header(uri(target)));
        var second = uri("https://other.test/start");
        jar.receive(second, cookie("second=allowed; Path=/"));
        assertEquals("second=allowed", jar.header(uri("https://other.test/final")));
    }

    @Test
    public void receivedCookiePathsAndSecureAttributeAreHonored() throws Exception {
        var url = uri("http://example.test/download/start");
        var jar = new DownloadCookies(url, "");
        jar.receive(url, cookie("secure=hidden; Secure; Path=/"));
        assertEquals("", jar.header(url));
        jar.receive(url, cookie("scoped=one"));
        assertTrue(jar.header(uri("http://example.test/download/final")).contains("scoped=one"));
        assertFalse(jar.header(uri("http://example.test/downloaded/final")).contains("scoped=one"));
        jar.receive(url, cookie("explicit=two; Path=/download"));
        assertTrue(jar.header(uri("http://example.test/download")).contains("explicit=two"));
        assertFalse(
                jar.header(uri("http://example.test/downloaded/final")).contains("explicit=two"));
    }
}
