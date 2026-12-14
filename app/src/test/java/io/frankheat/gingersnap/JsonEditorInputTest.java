package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class JsonEditorInputTest {
    private static final String HEADER = "POST / HTTP/1.1\nContent-Type: application/json\n\n";

    private String type(String marked, String input) {
        int caret = marked.indexOf('|');
        String source = marked.replace("|", "");
        var edit = JsonEditorInput.type(source, caret, caret, input);
        assertNotNull(edit);
        String result =
                source.substring(0, edit.start()) + edit.text() + source.substring(edit.end());
        return result.substring(0, edit.caret()) + "|" + result.substring(edit.caret());
    }

    @Test
    public void enterAfterCommaKeepsThePropertyIndent() {
        assertEquals(
                HEADER + "{\n  \"x\": \"y\",\n  |\n}",
                type(HEADER + "{\n  \"x\": \"y\",|\n}", "\n"));
    }

    @Test
    public void enterInMinifiedJsonUsesTheNestingDepth() {
        assertEquals(HEADER + "{\"x\":1,\n  |}", type(HEADER + "{\"x\":1,|}", "\n"));
    }

    @Test
    public void openingAnObjectCreatesItsIndentedClosingBrace() {
        assertEquals(HEADER + "{\n  |\n}", type(HEADER + "|", "{"));
    }

    @Test
    public void nestedArraysAndObjectsUseTheExistingIndent() {
        assertEquals(
                HEADER + "{\n    \"items\": [\n        |\n    ]\n}",
                type(HEADER + "{\n    \"items\": |\n}", "["));
    }

    @Test
    public void enterExpandsAnExistingPairWithoutDuplicatingTheCloser() {
        assertEquals(HEADER + "{\n  |\n}", type(HEADER + "{|}", "\n"));
        assertEquals(HEADER + "[\n  |\n]", type(HEADER + "[|]", "\n"));
    }

    @Test
    public void anEmptyIndentedLineDoesNotKeepIncreasingIndent() {
        assertEquals(HEADER + "{\n  \n  |\n}", type(HEADER + "{\n  |\n}", "\n"));
    }

    @Test
    public void quotesArePairedAndTheExistingQuoteIsSkipped() {
        assertEquals(HEADER + "{\n  \"|\"\n}", type(HEADER + "{\n  |\n}", "\""));
        assertEquals(HEADER + "{\"x\"|}", type(HEADER + "{\"x|\"}", "\""));
    }

    @Test
    public void closingBracesReuseAndAlignTheAutomaticallyInsertedCloser() {
        assertEquals(HEADER + "{\n}|", type(HEADER + "{\n  |\n}", "}"));
    }

    @Test
    public void colonAddsOneSpace() {
        assertEquals(HEADER + "{\"x\": |}", type(HEADER + "{\"x\"|}", ":"));
        assertEquals(HEADER + "{\"x\":| }", type(HEADER + "{\"x\"| }", ":"));
    }

    @Test
    public void stringsAndEscapesAreNotTreatedAsStructure() {
        String text = HEADER + "{\"x\":\"hello|\"}";
        int at = text.indexOf('|');
        assertNull(JsonEditorInput.type(text.replace("|", ""), at, at, "{"));
        assertNull(JsonEditorInput.type(text.replace("|", ""), at, at, "\n"));
        String escaped = HEADER + "{\"x\":\"hello\\";
        assertNull(JsonEditorInput.type(escaped, escaped.length(), escaped.length(), "\""));
    }

    @Test
    public void headersAndOtherContentTypesStayNative() {
        for (String text :
                new String[] {
                    "POST / HTTP/1.1\nX-Example: ",
                    "POST / HTTP/1.1\nContent-Type: text/plain\n\n{",
                    "ordinary text"
                }) assertNull(JsonEditorInput.type(text, text.length(), text.length(), "{"));
    }

    @Test
    public void vendorJsonAndMissingContentTypeWithJsonBodyAreRecognized() {
        assertEquals(
                "POST / HTTP/1.1\nContent-Type: application/problem+json\n\n{\n  |\n}",
                type("POST / HTTP/1.1\nContent-Type: application/problem+json\n\n|", "{"));
        assertEquals("POST / HTTP/1.1\n\n{\n  |\n}", type("POST / HTTP/1.1\n\n{|}", "\n"));
    }

    @Test
    public void tabsAndCrLfArePreserved() {
        assertEquals(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\r\n\t\"x\": 1,\r\n\t|\r\n}",
                type(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\r\n\t\"x\": 1,|\r\n}",
                        "\n"));
    }

    @Test
    public void pastesSelectionsAndInvalidOffsetsAreNotRewritten() {
        String text = HEADER + "{}";
        assertNull(JsonEditorInput.type(text, text.length(), text.length(), "{\"x\":1}"));
        assertNull(JsonEditorInput.type(text, text.length() - 1, text.length(), "{"));
        assertNull(JsonEditorInput.type(text, -1, -1, "{"));
    }

    @Test
    public void backspaceRemovesAnAdjacentEmptyPair() {
        String text = HEADER + "{\"\"}";
        int caret = text.indexOf("\"\"") + 1;
        var edit = JsonEditorInput.backspace(text, caret, caret);
        assertNotNull(edit);
        assertEquals(
                HEADER + "{}",
                text.substring(0, edit.start()) + edit.text() + text.substring(edit.end()));
        assertNull(
                JsonEditorInput.backspace(
                        HEADER + "{\"hello\"}", HEADER.length() + 4, HEADER.length() + 4));
    }
}
