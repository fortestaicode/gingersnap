package io.frankheat.gingersnap;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class RequestEndpointTest {
    @Test
    public void authorityShowsDefaultAndCustomPortsIncludingIpv6() throws Exception {
        assertEquals(
                "example.com:443", RequestEndpoint.authority(uri("https://example.com/old?q=1")));
        assertEquals("example.com:80", RequestEndpoint.authority(uri("http://example.com/")));
        assertEquals("[::1]:8443", RequestEndpoint.authority(uri("https://[::1]:8443/")));
    }

    @Test
    public void destinationAcceptsOnlyHostPortAndTransport() throws Exception {
        assertEquals(
                "https://example.com:8443/", RequestEndpoint.parse(" example.com:8443 ", true));
        assertEquals("http://[::1]:8080/", RequestEndpoint.parse("[::1]:8080", false));
        for (String invalid :
                new String[] {
                    "",
                    "example.com/path",
                    "example.com?x=1",
                    "example.com#x",
                    "user@example.com",
                    "https://example.com",
                    "example.com:0",
                    "example.com:65536",
                    "example.com:"
                }) {
            try {
                RequestEndpoint.parse(invalid, true);
                fail("Accepted invalid destination: " + invalid);
            } catch (IOException expected) {
            }
        }
    }

    @Test
    public void editedRequestUsesItsPathAndQueryInsteadOfStoredUrl() throws Exception {
        for (String protocol : new String[] {"HTTP/1.1", "HTTP/2"}) {
            var result =
                    edit(
                            "https://example.com:8443/old?stale=1",
                            "GET /a%2Fb?q=a%20b&x=%2B " + protocol + "\nHost: old.example\n\n");
            assertEquals("https://example.com:8443/a%2Fb?q=a%20b&x=%2B", result.uri().toString());
            assertEquals("example.com:8443", header(result.headers(), "Host"));
        }
    }

    @Test
    public void requestTargetCannotOverrideSelectedConnectionHost() throws Exception {
        assertEquals(
                "https://chosen.example:8443/path?q=1",
                edit(
                                "https://chosen.example:8443/",
                                "GET http://other.example/path?q=1 HTTP/1.1\n\n")
                        .uri()
                        .toString());
        assertEquals(
                "https://chosen.example//other.example/path",
                edit("https://chosen.example/", "GET //other.example/path HTTP/1.1\n\n")
                        .uri()
                        .toString());
    }

    @Test
    public void retargetingBinaryDraftKeepsBodyAndNewRequestPath() throws Exception {
        var original =
                new Request(
                        "POST",
                        uri("https://old.example/old"),
                        java.util.List.of(new Header("Content-Type", "application/octet-stream")),
                        new byte[] {0, (byte) 255, 1});
        var moved =
                RequestDraft.resolve(
                        original,
                        "http://new.example:8080/",
                        RequestDraft.display(original, HttpMessageDocument.Mode.RAW)
                                .replace("/old HTTP/", "/new?x=%2B HTTP/"),
                        HttpMessageDocument.Mode.RAW);
        assertEquals("http://new.example:8080/new?x=%2B", moved.uri().toString());
        assertArrayEquals(original.body(), moved.body());
    }

    @Test
    public void separateHostAndPortValidateIpv4DnsAndIpv6() throws Exception {
        assertEquals(
                "https://example.com:8443/", RequestEndpoint.parse(" example.com ", "8443", true));
        assertEquals("http://[::1]:8080/", RequestEndpoint.parse("::1", "8080", false));
        assertEquals("https://[::1]:443/", RequestEndpoint.parse("[::1]", "443", true));
        for (String host :
                new String[] {
                    "",
                    "example.com:443",
                    "[::1]:8080",
                    "https://example.com",
                    "a/path",
                    "a?query",
                    "user@example.com",
                    "example.com:"
                }) assertThrows(IOException.class, () -> RequestEndpoint.parse(host, "443", true));
        for (String port :
                new String[] {"", "0", "65536", "-1", "+80", "8.0", "abc", "123456", "8 0"})
            assertThrows(IOException.class, () -> RequestEndpoint.parse("example.com", port, true));
        assertEquals(443, RequestEndpoint.port(uri("https://example.com/")));
        assertEquals(80, RequestEndpoint.port(uri("http://example.com/")));
        assertEquals(8443, RequestEndpoint.port(uri("https://example.com:8443/")));
    }
}
