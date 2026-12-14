package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HistoryCardLayout.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

public class HistoryCardLayoutTest {
    @Test
    public void defaultFieldsKeepCurrentLayoutAndAllowSeparatePathAndQuery() {
        var fields = defaults();
        assertEquals(10, fields.size());
        assertTrue(fields.contains(Field.DATE));
        assertTrue(fields.contains(Field.ID));
        assertFalse(fields.contains(Field.EXTENSION));
        URI uri = URI.create("https://example.org/assets/file.JSON?q=one%20two&empty=");
        assertEquals("/assets/file.JSON?q=one%20two&empty=", path(uri, fields));
        assertEquals("/assets/file.JSON", path(uri, EnumSet.of(Field.PATH)));
        assertEquals("?q=one%20two&empty=", path(uri, EnumSet.of(Field.QUERY)));
        assertEquals("", path(uri, EnumSet.noneOf(Field.class)));
        assertEquals("json", extension(uri));
        assertEquals("/", path(URI.create("https://example.org"), fields));
        assertEquals("/file", path(URI.create("https://example.org/file?"), fields));
        assertEquals("", path(URI.create("https://example.org/file?"), EnumSet.of(Field.QUERY)));
        assertEquals("", extension(URI.create("https://example.org/file")));
        assertEquals("", extension(URI.create("https://example.org/.hidden?q=.png")));
        assertEquals("", extension(URI.create("https://example.org/image.png/")));
    }

    @Test
    public void summaryKeepsResponseLengthSeparateFromRequestAndHandlesUnknownBodies() {
        Request request =
                new Request("POST", URI.create("https://example.org/"), List.of(), new byte[7]);
        Response response = new Response(200, "OK", List.of(), new byte[3]);
        Exchange full = new Exchange("id", 1, "Repeater", request, response, "Completed", 5, "");
        assertEquals(10, full.bytes());
        assertEquals(3, full.responseBytes());
        Exchange summary = full.withSequenceNumber(42).summary();
        assertEquals(42, summary.sequenceNumber());
        assertEquals(42, summary.summary().sequenceNumber());
        assertEquals(0, summary.response().body().length);
        assertEquals(10, summary.bytes());
        assertEquals(3, summary.responseBytes());
        assertEquals(3, summary.summary().responseBytes());
        Exchange unknown =
                new Exchange("id", 1, "Browser", request, response, "Completed", 5, "", 10, -2);
        assertEquals(-1, unknown.responseBytes());
        assertEquals(-1, unknown.summary().responseBytes());
        assertEquals(
                -1,
                new Exchange("id", 1, "Browser", request, null, "Pending", 0, "")
                        .summary()
                        .responseBytes());
    }
}
