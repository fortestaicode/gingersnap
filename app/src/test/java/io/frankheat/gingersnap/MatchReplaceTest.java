package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.MatchReplace.*;

public class MatchReplaceTest {
    static Rule rule(
            Operation op,
            Location location,
            Field field,
            String header,
            String match,
            String replacement) {
        return new Rule(
                UUID.randomUUID().toString(),
                "Rule",
                true,
                Set.of(Tool.PROXY, Tool.REPEATER, Tool.INTRUDER),
                Direction.BOTH,
                location,
                field,
                op,
                header,
                match,
                replacement,
                true,
                false);
    }

    static MatchReplace rules(Rule... rules) {
        return new MatchReplace(List.of(rules), ScopeRules.EMPTY);
    }

    static Request request(List<Header> headers, String body) {
        return new Request(
                "POST",
                URI.create("https://example.com/api"),
                headers,
                body.getBytes(StandardCharsets.UTF_8));
    }

    static Response response(String body) {
        return new Response(
                200,
                "OK",
                List.of(new Header("Content-Type", "application/json")),
                body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void removeHeaderIsCaseInsensitiveAndRemovesEveryDuplicate() {
        Request r =
                request(
                        List.of(
                                new Header("X-Requested-With", "app"),
                                new Header("x-requested-with", "app2"),
                                new Header("Cookie", "a=1")),
                        "");
        var result =
                rules(
                                rule(
                                        Operation.REMOVE_HEADER,
                                        Location.HEADERS,
                                        Field.BOTH,
                                        "X-Requested-With",
                                        "",
                                        ""))
                        .request(Tool.PROXY, r);
        assertEquals(List.of(new Header("Cookie", "a=1")), result.value().headers());
        assertEquals(3, r.headers().size());
        assertTrue(result.note().isEmpty());
    }

    @Test
    public void setHeaderAddsOrCollapsesDuplicatesWithoutTouchingOtherHeaders() {
        var rules =
                rules(
                        rule(
                                Operation.SET_HEADER,
                                Location.HEADERS,
                                Field.VALUE,
                                "User-Agent",
                                "",
                                "custom"));
        Request r =
                request(
                        List.of(
                                new Header("User-Agent", "one"),
                                new Header("User-Agent", "two"),
                                new Header("Set-Cookie", "a=1"),
                                new Header("Set-Cookie", "b=2")),
                        "");
        assertEquals(3, rules.request(Tool.REPEATER, r).value().headers().size());
        assertEquals(
                "custom", header(rules.request(Tool.REPEATER, r).value().headers(), "User-Agent"));
        assertEquals(
                "custom",
                header(
                        rules.request(Tool.REPEATER, request(List.of(), "")).value().headers(),
                        "User-Agent"));
    }

    @Test
    public void literalReplacementHandlesDollarBackslashAndDoesNotMatchAcrossFields() {
        var rule = rule(Operation.REPLACE, Location.HEADERS, Field.BOTH, "", "a:b", "$1\\");
        Request r = request(List.of(new Header("a", "b"), new Header("Other", "a:b a:b")), "");
        var result = rules(rule).request(Tool.PROXY, r).value();
        assertEquals("b", header(result.headers(), "a"));
        assertEquals("$1\\ $1\\", header(result.headers(), "Other"));
    }

    @Test
    public void headerFieldAndNameSelectorRestrictMatching() {
        Request r = request(List.of(new Header("X-Foo", "foo"), new Header("Other", "foo")), "foo");
        var changed =
                rules(rule(Operation.REPLACE, Location.HEADERS, Field.VALUE, "x-foo", "foo", "bar"))
                        .request(Tool.PROXY, r)
                        .value();
        assertEquals("bar", header(changed.headers(), "X-Foo"));
        assertEquals("foo", header(changed.headers(), "Other"));
        assertArrayEquals(r.body(), changed.body());
    }

    @Test
    public void orderingAndNoopPreserveIdentity() {
        Request r = request(List.of(), "a");
        var first = rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "a", "b");
        var second = rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "b", "c");
        assertEquals(
                "c",
                new String(
                        rules(first, second).request(Tool.INTRUDER, r).value().body(),
                        StandardCharsets.UTF_8));
        assertSame(r, rules(second).request(Tool.PROXY, r).value());
        assertSame(r, rules(first.enabled(false)).request(Tool.PROXY, r).value());
    }

    @Test
    public void scopeToolDirectionAndCaseApplyTogether() {
        Rule r =
                new Rule(
                        "id",
                        "Scoped",
                        true,
                        Set.of(Tool.REPEATER),
                        Direction.REQUEST,
                        Location.BODY,
                        Field.VALUE,
                        Operation.REPLACE,
                        "",
                        "ABC",
                        "yes",
                        false,
                        true);
        var rules =
                new MatchReplace(List.of(r), new ScopeRules(List.of("example.com/api"), List.of()));
        Request message = request(List.of(), "abc ABC");
        assertEquals(
                "yes yes",
                new String(
                        rules.request(Tool.REPEATER, message).value().body(),
                        StandardCharsets.UTF_8));
        assertSame(message, rules.request(Tool.PROXY, message).value());
        Response response = response("ABC");
        assertSame(response, rules.response(Tool.REPEATER, message.uri(), response, true).value());
        assertSame(
                message,
                new MatchReplace(List.of(r), new ScopeRules(List.of("other.test"), List.of()))
                        .request(Tool.REPEATER, message)
                        .value());
    }

    @Test
    public void gzipBodyIsDecodedAndFramingUpdatedOnlyOnChange() throws Exception {
        byte[] data;
        try (var bytes = new ByteArrayOutputStream()) {
            try (var gzip = new GZIPOutputStream(bytes)) {
                gzip.write("{\"a\":1}".getBytes(StandardCharsets.UTF_8));
            }
            data = bytes.toByteArray();
        }
        Response r =
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("Content-Encoding", "gzip"),
                                new Header("Content-Length", "999"),
                                new Header("Digest", "old")),
                        data);
        var rules = rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "1", "123"));
        var result = rules.response(Tool.PROXY, URI.create("https://example.com"), r, true).value();
        assertEquals("{\"a\":123}", new String(result.body(), StandardCharsets.UTF_8));
        assertEquals("", header(result.headers(), "Content-Encoding"));
        assertEquals("9", header(result.headers(), "Content-Length"));
        assertEquals("", header(result.headers(), "Digest"));
        assertSame(
                r,
                rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "missing", "x"))
                        .response(Tool.PROXY, URI.create("https://example.com"), r, true)
                        .value());
    }

    @Test
    public void binaryOversizedInvalidAndUnbufferedBodiesAreReportedWithoutChanges() {
        var rules = rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "a", "x"));
        for (Response r :
                List.of(
                        new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Type", "image/png")),
                                new byte[] {0, 1}),
                        response("a".repeat(LIMIT + 1)),
                        new Response(200, "OK", List.of(), new byte[] {(byte) 0xff}))) {
            var result = rules.response(Tool.PROXY, URI.create("https://example.com"), r, true);
            assertSame(r, result.value());
            assertTrue(result.note(), result.note().contains("skipped"));
        }
        Response r = response("a");
        assertSame(
                r, rules.response(Tool.PROXY, URI.create("https://example.com"), r, false).value());
    }

    @Test
    public void bodyReplacementCanRemoveEverything() {
        var result =
                rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "abc", ""))
                        .response(
                                Tool.PROXY,
                                URI.create("http://example.com"),
                                response("abc"),
                                true);
        assertEquals(0, result.value().body().length);
        assertEquals("0", header(result.value().headers(), "Content-Length"));
    }

    @Test
    public void invalidHeaderResultDoesNotBreakRequest() {
        Request r = request(List.of(new Header("X-Test", "a")), "");
        var result =
                rules(
                                rule(
                                        Operation.REPLACE,
                                        Location.HEADERS,
                                        Field.NAME,
                                        "",
                                        "X-Test",
                                        "bad name"))
                        .request(Tool.PROXY, r);
        assertSame(r, result.value());
        assertTrue(result.note().contains("invalid header"));
    }

    @Test
    public void emptyMatchAndHeaderInjectionAreRejected() {
        try {
            rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "", "x");
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            rule(Operation.SET_HEADER, Location.HEADERS, Field.VALUE, "X-Test", "", "a\r\nb");
            fail();
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void compressedExpansionIsBoundedAndKeepsOriginalOnSkip() throws Exception {
        byte[] compressed;
        try (var bytes = new ByteArrayOutputStream()) {
            try (var gzip = new GZIPOutputStream(bytes)) {
                gzip.write("a".repeat(LIMIT + 1).getBytes(StandardCharsets.UTF_8));
            }
            compressed = bytes.toByteArray();
        }
        Response original =
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("Content-Type", "text/plain"),
                                new Header("Content-Encoding", "gzip")),
                        compressed);
        var edit =
                rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "a", "b"))
                        .response(Tool.PROXY, URI.create("https://example.com"), original, true);
        assertSame(original, edit.value());
        assertTrue(edit.note().contains("skipped"));
    }

    @Test
    public void framingRulesCannotCorruptTheStream() {
        Request original = request(List.of(new Header("Content-Length", "3")), "abc");
        var edit =
                rules(
                                rule(
                                        Operation.SET_HEADER,
                                        Location.HEADERS,
                                        Field.VALUE,
                                        "Content-Length",
                                        "",
                                        "999"))
                        .request(Tool.PROXY, original);
        assertSame(original, edit.value());
        assertTrue(edit.note().contains("managed automatically"));
    }

    @Test(timeout = 3000)
    public void insensitiveLiteralMatchingIsBoundedForRepeatedPrefixes() {
        String value = "a".repeat(LIMIT);
        Rule rule =
                new Rule(
                        "long",
                        "Literal",
                        true,
                        Set.of(Tool.PROXY),
                        Direction.BOTH,
                        Location.BODY,
                        Field.VALUE,
                        Operation.REPLACE,
                        "",
                        "a".repeat(8190) + "b",
                        "x",
                        false,
                        false);
        assertEquals(value, MatchReplace.replace(value, rule));
    }

    @Test
    public void headerMutationCannotChangeDestination() {
        Request r = request(List.of(new Header("Host", "example.com")), "");
        Request result =
                rules(
                                rule(
                                        Operation.SET_HEADER,
                                        Location.HEADERS,
                                        Field.VALUE,
                                        "Host",
                                        "",
                                        "other.test"))
                        .request(Tool.PROXY, r)
                        .value();
        assertEquals(r.uri(), result.uri());
        assertEquals("other.test", header(result.headers(), "Host"));
    }

    @Test
    public void privacyPresetRemovesOnlyAppIdentifierAcrossProtocols() {
        var preset = new MatchReplace(List.of(privacyHeaderRule()), ScopeRules.EMPTY);
        for (Protocol protocol : Protocol.values()) {
            Request original =
                    new Request(
                            "GET",
                            URI.create("https://example.com/"),
                            List.of(
                                    new Header("x-requested-with", "io.frankheat.gingersnap"),
                                    new Header("X-Requested-With", " XMLHttpRequest "),
                                    new Header("X-Requested-With", "io.frankheat.gingersnap.other"),
                                    new Header("X-Requested-With", " io.frankheat.gingersnap "),
                                    new Header("Cookie", "a=1")),
                            new byte[0],
                            protocol);
            Request changed = preset.request(Tool.PROXY, original).value();
            assertEquals(
                    List.of(
                            new Header("X-Requested-With", " XMLHttpRequest "),
                            new Header("X-Requested-With", "io.frankheat.gingersnap.other"),
                            new Header("Cookie", "a=1")),
                    changed.headers());
            assertSame(original, preset.request(Tool.REPEATER, original).value());
            assertSame(original, preset.request(Tool.INTRUDER, original).value());
            assertSame(
                    original,
                    new MatchReplace(List.of(privacyHeaderRule().enabled(false)), ScopeRules.EMPTY)
                            .request(Tool.PROXY, original)
                            .value());
            Response response = new Response(200, "OK", original.headers(), new byte[0]);
            assertSame(
                    response, preset.response(Tool.PROXY, original.uri(), response, true).value());
            assertEquals(5, original.headers().size());
            assertEquals(protocol, changed.protocol());
        }
    }

    @Test
    public void defaultMigrationKeepsRulesAndDoesNotDuplicateOrReenablePreset() {
        Rule custom =
                rule(Operation.SET_HEADER, Location.HEADERS, Field.VALUE, "X-Test", "", "value");
        assertEquals(List.of(custom, privacyHeaderRule()), withPrivacyDefault(List.of(custom)));
        var disabled = List.of(privacyHeaderRule().enabled(false), custom);
        assertEquals(disabled, withPrivacyDefault(disabled));
    }
}
