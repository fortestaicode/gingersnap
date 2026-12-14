package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class MessageLinesTest {
    @Test
    public void crlfAndEmptyLinesHaveOneNumberEachAndContentOffsetsDoNot() {
        var lines = new MessageLines();
        String text =
                "GET / HTTP/1.1\r\nHost: example.test\r\n\r\n{\n  \"name\": \"long value\"\n}";
        lines.update(text);
        assertEquals(6, lines.count());
        assertEquals(1, lines.numberAtStart(0));
        assertEquals(0, lines.numberAtStart(5));
        assertEquals(2, lines.numberAtStart(text.indexOf("Host:")));
        assertEquals(4, lines.numberAtStart(text.indexOf('{')));
        assertEquals(6, lines.numberAtStart(text.indexOf('}')));
    }

    @Test
    public void editingNewlinesUpdatesOffsetsIncludingTrailingEmptyLine() {
        var lines = new MessageLines();
        lines.update("one\ntwo\n");
        assertEquals(3, lines.count());
        assertEquals(3, lines.numberAtStart(8));
        lines.update("onetwo\n");
        assertEquals(2, lines.count());
        assertEquals(0, lines.numberAtStart(4));
        assertEquals(2, lines.numberAtStart(7));
        lines.update("");
        assertEquals(1, lines.count());
        assertEquals(1, lines.numberAtStart(0));
    }
}
