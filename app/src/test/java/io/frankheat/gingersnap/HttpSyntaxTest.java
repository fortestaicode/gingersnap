package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpSyntax.*;

public class HttpSyntaxTest {
    private boolean has(String raw, String value, Kind kind) {
        return tokenize(raw).stream()
                .anyMatch(t -> t.kind() == kind && raw.substring(t.start(), t.end()).equals(value));
    }

    @Test
    public void requestHeadersQueryAndJsonAreRecognizedIndependently() {
        String raw =
                "POST /a%2Fb?q=%2B&limit=10 HTTP/1.1\r\nHost: example.com\r\nContent-Type: application/problem+json; charset=utf-8\r\n\r\n{\"name\":\"Gingersnap\",\"count\":-12.5e+2,\"active\":true,\"empty\":null}";
        assertTrue(has(raw, "POST", Kind.METHOD));
        assertTrue(has(raw, "/a%2Fb?q=%2B&limit=10", Kind.TARGET));
        assertTrue(has(raw, "Host", Kind.HEADER));
        assertTrue(has(raw, "\"name\"", Kind.KEY));
        assertTrue(has(raw, "\"Gingersnap\"", Kind.STRING));
        assertTrue(has(raw, "-12.5e+2", Kind.NUMBER));
        assertTrue(has(raw, "true", Kind.LITERAL));
        assertTrue(has(raw, "null", Kind.LITERAL));
    }

    @Test
    public void responseWithRepeaterMetadataAndLfIsSupported() {
        String raw =
                "404 · 20 ms · 22 B\n\nHTTP/1.1 404 Not Found\nContent-Type: text/plain\n\nHeader: this is body";
        assertTrue(has(raw, "404", Kind.CLIENT_ERROR));
        assertFalse(has(raw, "Header", Kind.HEADER));
    }

    @Test
    public void allHeaderValuesRemainOpaqueRegardlessOfContentType() {
        String raw =
                "POST /?x=1 HTTP/1.1\r\nHost: example.com\r\nContent-Type: application/json\r\nContent-Length: 42\r\nCookie: sid=abc; n=2\r\nLocation: /other?q=3\r\nX-Custom: true\r\n\r\n{\"ok\":true}";
        for (String value :
                List.of(
                        "example.com",
                        "application/json",
                        "42",
                        "sid=abc; n=2",
                        "/other?q=3",
                        "true")) assertTrue(has(raw, value, Kind.HEADER_VALUE));
        int body = raw.indexOf("\r\n\r\n");
        assertTrue(
                tokenize(raw).stream()
                        .filter(t -> t.start() > raw.indexOf('\n') && t.end() <= body)
                        .allMatch(
                                t ->
                                        t.kind() == Kind.HEADER
                                                || t.kind() == Kind.HEADER_VALUE
                                                || t.kind() == Kind.PUNCTUATION));
        assertTrue(has(raw, "\"ok\"", Kind.KEY));
    }

    @Test
    public void standardHttpThemeUsesUniformHeaderAndStatusScopes() {
        for (boolean dark : List.of(false, true)) {
            HttpTheme theme = new HttpTheme(dark);
            assertEquals(theme.foreground, theme.color(Kind.HEADER_VALUE));
            assertEquals(theme.foreground, theme.color(Kind.PUNCTUATION));
            assertEquals(theme.color(Kind.SUCCESS), theme.color(Kind.CLIENT_ERROR));
            assertEquals(theme.color(Kind.SUCCESS), theme.color(Kind.SERVER_ERROR));
            assertNotEquals(theme.color(Kind.HEADER), theme.foreground);
            assertNotEquals(theme.background, theme.foreground);
        }
    }

    @Test
    public void allStatusClassesHaveDifferentSemanticKinds() {
        assertEquals(Kind.INFORMATIONAL, status(101));
        assertEquals(Kind.SUCCESS, status(204));
        assertEquals(Kind.REDIRECT, status(302));
        assertEquals(Kind.CLIENT_ERROR, status(403));
        assertEquals(Kind.SERVER_ERROR, status(502));
    }

    @Test
    public void escapedQuotesAndEmojiKeepValidUtf16Offsets() {
        String raw =
                "POST / HTTP/1.1\nContent-Type: application/json\n\n{\"emoji\":\"🚀\\\"ok\",\"last\":false}";
        assertTrue(has(raw, "\"🚀\\\"ok\"", Kind.STRING));
        assertTrue(has(raw, "\"last\"", Kind.KEY));
        assertTrue(has(raw, "false", Kind.LITERAL));
        for (Token t : tokenize(raw))
            assertTrue(t.start() >= 0 && t.end() <= raw.length() && t.start() < t.end());
    }

    @Test
    public void formValuesStayEncodedAndAreNotDecoded() {
        String raw =
                "POST / HTTP/1.1\nContent-Type: application/x-www-form-urlencoded\n\nuser=a%26b&token=%3D%2B";
        assertTrue(has(raw, "user", Kind.KEY));
        assertTrue(has(raw, "a%26b", Kind.STRING));
        assertTrue(has(raw, "%3D%2B", Kind.STRING));
    }

    @Test
    public void cookiesAreSplitWithoutChangingTheirContent() {
        String raw = "GET / HTTP/1.1\nCookie: sid=abc; lang=en\n\n";
        assertTrue(has(raw, "sid=abc; lang=en", Kind.HEADER_VALUE));
        assertFalse(has(raw, "sid", Kind.KEY));
    }

    @Test
    public void markupHandlesTagsAttributesCommentsAndEmbeddedLanguages() {
        String raw =
                "HTTP/1.1 200 OK\nContent-Type: text/html\n\n<!-- note --><div id=\"hello\">Hi</div><script>const ok = true; // comment\n</script><style>body { color: #abcdef; }</style>";
        assertTrue(has(raw, "<!-- note -->", Kind.COMMENT));
        assertTrue(has(raw, "div", Kind.TAG));
        assertTrue(has(raw, "id", Kind.ATTRIBUTE));
        assertTrue(has(raw, "\"hello\"", Kind.STRING));
        assertTrue(has(raw, "const", Kind.KEYWORD));
        assertTrue(has(raw, "// comment", Kind.COMMENT));
        assertTrue(has(raw, "color", Kind.KEY));
    }

    @Test
    public void jsonCanBeInferredWhenContentTypeIsMissing() {
        String raw = "HTTP/1.1 200 OK\n\n{\"ok\":true}";
        assertTrue(has(raw, "\"ok\"", Kind.KEY));
    }

    @Test
    public void explicitlyPlainTextDoesNotBecomeJson() {
        String raw = "HTTP/1.1 200 OK\nContent-Type: text/plain\n\n{\"ok\":true}";
        assertFalse(has(raw, "\"ok\"", Kind.KEY));
    }

    @Test
    public void malformedEditingStatesAndShortPlaceholdersDoNotThrow() {
        for (String raw :
                List.of(
                        "",
                        "Waiting for response…",
                        "GET ",
                        "HTTP/1.1 x",
                        "POST / HTTP/1.1\nContent-Type: application/json\n\n{\"unfinished",
                        "HTTP/1.1 200 OK\nContent-Type: text/html\n\n<div x=\"",
                        "GET / HTTP/1.1\nHost")) tokenize(raw);
    }

    @Test
    public void limitsKeepLargeResponsesBounded() {
        String raw =
                "HTTP/1.1 200 OK\nContent-Type: application/json\n\n["
                        + "{\"x\":42},".repeat(50000)
                        + "]";
        List<Token> tokens = tokenize(raw);
        assertTrue(tokens.size() <= MAX_TOKENS);
        assertTrue(tokens.stream().allMatch(t -> t.end() <= MAX_CHARS));
    }

    @Test
    public void lexerDoesNotRewriteWhitespaceOrLineEndings() {
        String raw = "POST /?a=%2b HTTP/1.1\r\nX-Test:  two spaces\r\n\r\n{ \"x\" : 1 }\r\n";
        String before = new String(raw);
        tokenize(raw);
        assertEquals(before, raw);
    }
}
