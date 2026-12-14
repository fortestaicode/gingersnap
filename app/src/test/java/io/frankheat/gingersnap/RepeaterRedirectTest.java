package io.frankheat.gingersnap;

import java.net.URI;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class RepeaterRedirectTest {
    private Request request(String method, String url) {
        return new Request(
                method,
                URI.create(url),
                List.of(
                        new Header("Host", "original.test"),
                        new Header("Authorization", "Bearer secret"),
                        new Header("Cookie", "session=secret"),
                        new Header("Content-Type", "text/plain"),
                        new Header("Content-Length", "3")),
                new byte[] {1, 2, 3});
    }

    private Response redirect(int status, String location) {
        return new Response(status, "", List.of(new Header("Location", location)), new byte[0]);
    }

    @Test
    public void relativeQueryAndFragmentsResolveWithoutLosingEscaping() {
        Request r = request("GET", "https://original.test/a/page?old=1");
        assertEquals(
                "https://original.test/login%2Fname?q=a%2Fb",
                RepeaterRedirect.follow(r, redirect(302, "../login%2Fname?q=a%2Fb#part"))
                        .uri()
                        .toString());
        assertEquals(
                "https://original.test/a/page?new=2",
                RepeaterRedirect.follow(r, redirect(302, "?new=2")).uri().toString());
        assertEquals(r.uri(), RepeaterRedirect.follow(r, redirect(302, "#part")).uri());
    }

    @Test
    public void post301302And303BecomeGetWithoutEntityHeadersOrBody() {
        for (int status : List.of(301, 302, 303)) {
            Request next =
                    RepeaterRedirect.follow(
                            request("POST", "https://original.test/start"),
                            redirect(status, "/next"));
            assertEquals("GET", next.method());
            assertEquals(0, next.content().length());
            assertEquals("", header(next.headers(), "Content-Type"));
            assertEquals("", header(next.headers(), "Content-Length"));
            assertEquals("Bearer secret", header(next.headers(), "Authorization"));
        }
    }

    @Test
    public void permanentAndTemporaryRedirectsPreserveMethodsBodiesAndProtocol() {
        for (int status : List.of(307, 308)) {
            Request before =
                    request("POST", "https://original.test/start").withProtocol(Protocol.HTTP_2);
            Request next = RepeaterRedirect.follow(before, redirect(status, "/next"));
            assertEquals("POST", next.method());
            assertSame(before.content(), next.content());
            assertEquals(Protocol.HTTP_2, next.protocol());
            assertEquals("3", header(next.headers(), "Content-Length"));
        }
        assertEquals(
                "PUT",
                RepeaterRedirect.follow(
                                request("PUT", "https://original.test/start"),
                                redirect(302, "/next"))
                        .method());
        assertEquals(
                "HEAD",
                RepeaterRedirect.follow(
                                request("HEAD", "https://original.test/start"),
                                redirect(303, "/next"))
                        .method());
    }

    @Test
    public void originChangeRemovesCredentialsIncludingPortAndSchemeChanges() {
        for (String url :
                List.of(
                        "https://other.test/path",
                        "https://original.test:8443/path",
                        "http://original.test/path")) {
            Request next =
                    RepeaterRedirect.follow(
                            request("GET", "https://original.test/start"), redirect(302, url));
            assertEquals("", header(next.headers(), "Authorization"));
            assertEquals("", header(next.headers(), "Cookie"));
            assertEquals(host(next.uri()), header(next.headers(), "Host"));
        }
        assertEquals(
                "session=secret",
                header(
                        RepeaterRedirect.follow(
                                        request("GET", "https://original.test/start"),
                                        redirect(302, "https://ORIGINAL.test:443/next"))
                                .headers(),
                        "Cookie"));
    }

    @Test
    public void unsupportedMissingAmbiguousAndUnsafeLocationsDoNotProduceARequest() {
        var r = request("GET", "https://original.test/");
        for (String value :
                List.of(
                        "",
                        "javascript:alert(1)",
                        "https://user:pass@other.test/",
                        "https://other.test:0/",
                        "/bad\r\nInjected: yes"))
            assertNull(RepeaterRedirect.follow(r, redirect(302, value)));
        for (int code : List.of(200, 300, 304, 305))
            assertNull(RepeaterRedirect.follow(r, redirect(code, "/next")));
        assertNull(
                RepeaterRedirect.follow(
                        r,
                        new Response(
                                302,
                                "",
                                List.of(new Header("Location", "/a"), new Header("location", "/b")),
                                new byte[0])));
        assertNull(RepeaterRedirect.follow(r, new Response(302, "", List.of(), new byte[0])));
    }

    @Test
    public void incompleteBodiesCannotBeReplayedButCanBeDiscardedForGet() {
        var original = request("POST", "https://original.test/");
        var partial =
                new Request(
                        original.method(),
                        original.uri(),
                        original.headers(),
                        original.content().prefix(1, "Partial capture"),
                        original.protocol(),
                        List.of());
        assertNull(RepeaterRedirect.follow(partial, redirect(307, "/next")));
        assertNotNull(RepeaterRedirect.follow(partial, redirect(303, "/next")));
    }

    @Test
    public void actualSentRequestRemainsAssociatedWithResponseDespiteDraftEdits() {
        var tabs =
                new RepeaterTabs(
                        RepeaterTabs.legacy(
                                "https://original.test/",
                                "GET / HTTP/1.1\nHost: original.test\n\n",
                                null,
                                "",
                                ""));
        var e = tabs.selected();
        Request actual = request("GET", "https://original.test/sent");
        e.startingSend();
        e.responseId = "response";
        e.completedSend(actual);
        e.raw = "unfinished draft";
        assertSame(actual, e.sentRequest());
        assertSame(actual, new RepeaterTabs(tabs.snapshot()).selected().sentRequest());
    }
}
