package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.List;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class MessageVersionsTest {
    private Request request(byte[] body) {
        return new Request(
                "POST",
                URI.create("https://example.test/api"),
                List.of(new Header("X-Test", "one")),
                body);
    }

    @Test
    public void equivalentBodiesDoNotCreateFalseVersions() {
        assertTrue(MessageVersions.same(request(new byte[] {1, 2}), request(new byte[] {1, 2})));
    }

    @Test
    public void changedBodyIsDetectedEvenWithTheSameLength() {
        assertFalse(MessageVersions.same(request(new byte[] {1, 2}), request(new byte[] {1, 3})));
    }

    @Test
    public void changedRequestTargetIsDetected() {
        Request before = request(new byte[0]);
        assertFalse(
                MessageVersions.same(
                        before,
                        new Request(
                                before.method(),
                                URI.create("https://other.test/api"),
                                before.headers(),
                                before.content(),
                                before.protocol(),
                                List.of())));
    }

    @Test
    public void statusHeadersProtocolAndTrailersParticipate() {
        Response before =
                new Response(200, "OK", List.of(new Header("X-Test", "one")), new byte[] {1, 2});
        assertTrue(
                MessageVersions.same(
                        before, new Response(200, "OK", before.headers(), new byte[] {1, 2})));
        assertFalse(
                MessageVersions.same(
                        before,
                        new Response(
                                201,
                                "Created",
                                before.headers(),
                                before.content(),
                                before.protocol(),
                                List.of())));
        assertFalse(
                MessageVersions.same(
                        before,
                        new Response(
                                200,
                                "OK",
                                List.of(new Header("X-Test", "two")),
                                before.content(),
                                before.protocol(),
                                List.of())));
        assertFalse(
                MessageVersions.same(
                        before,
                        new Response(
                                200,
                                "OK",
                                before.headers(),
                                before.content(),
                                Protocol.HTTP_2,
                                List.of())));
        assertFalse(
                MessageVersions.same(
                        before,
                        new Response(
                                200,
                                "OK",
                                before.headers(),
                                before.content(),
                                before.protocol(),
                                List.of(new Header("X-Trailer", "one")))));
    }
}
