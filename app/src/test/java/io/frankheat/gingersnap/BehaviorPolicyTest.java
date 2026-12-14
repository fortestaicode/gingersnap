package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.net.URI;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

public class BehaviorPolicyTest {
    private Exchange exchange() {
        byte[] bytes = new byte[70 * 1024];
        Arrays.fill(bytes, (byte) 'a');
        Request request =
                new Request(
                        "POST",
                        URI.create("https://example.com/a"),
                        List.of(new Header("Content-Length", Integer.toString(bytes.length))),
                        bytes);
        Response response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Length", Integer.toString(bytes.length))),
                        bytes);
        return new Exchange("id", 1, "Browser", request, response, "Completed", 10, "")
                .originals(request, response);
    }

    @Test
    public void captureKeepsLiveDataAndTrafficSizesAndLimitsBothVersions() throws Exception {
        var original = exchange();
        var saved = new CapturePolicy(CapturePolicy.Bodies.BOTH, 64 * 1024).apply(original);
        assertEquals(70 * 1024, original.request().content().length());
        assertEquals(64 * 1024, saved.request().content().length());
        assertEquals(64 * 1024, saved.response().content().length());
        assertEquals(64 * 1024, saved.originalRequest().content().length());
        assertEquals(64 * 1024, saved.originalResponse().content().length());
        assertEquals(original.bytes(), saved.bytes());
        assertEquals(original.responseBytes(), saved.responseBytes());
        assertTrue(saved.response().content().omission().contains("Partial"));
        assertEquals(64 * 1024, saved.request().body().length);
        assertEquals(64 * 1024, saved.request().content().open().readAllBytes().length);
        try {
            CapturePolicy.requireComplete(saved.request());
            fail();
        } catch (IOException expected) {
        }
        assertFalse(RequestDraft.bodyEditable(saved.request()));
        assertFalse(saved.request().editable());
        try {
            new RepeaterTabs(Workspace.empty().repeater()).add(saved.request());
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            IntruderSpec.from(saved.request());
            fail();
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void disabledDirectionsKeepHeadersAndNoSearchableBodyBytes() {
        for (var mode : CapturePolicy.Bodies.values()) {
            var saved = new CapturePolicy(mode, 0).apply(exchange());
            assertEquals(
                    mode == CapturePolicy.Bodies.BOTH || mode == CapturePolicy.Bodies.REQUEST
                            ? 70 * 1024
                            : 0,
                    saved.request().content().length());
            assertEquals(
                    mode == CapturePolicy.Bodies.BOTH || mode == CapturePolicy.Bodies.RESPONSE
                            ? 70 * 1024
                            : 0,
                    saved.response().content().length());
            assertEquals("71680", header(saved.request().headers(), "Content-Length"));
        }
    }

    @Test
    public void defaultIsUnlimitedAndPartialMessagesAreClearlyRepresented() {
        var original = exchange();
        assertSame(
                original.response().content(),
                CapturePolicy.DEFAULT.apply(original).response().content());
        var saved = new CapturePolicy(CapturePolicy.Bodies.NONE, 0).apply(original);
        assertTrue(saved.response().content().omission().contains("Body not saved"));
        for (var mode : List.of(HttpMessageDocument.Mode.PRETTY, HttpMessageDocument.Mode.RAW))
            assertFalse(
                    HttpMessageDocument.response(saved.response(), mode)
                            .allText()
                            .contains("Body not saved")); // UI notice stays outside the HTTP bytes
        // and line numbers.
        assertFalse(DownloadController.complete(saved.response()));
    }

    @Test
    public void invalidLimitsAndTimeoutsCannotDisableSafetyBounds() {
        for (long value : new long[] {-1, 1, Long.MAX_VALUE})
            try {
                new CapturePolicy(CapturePolicy.Bodies.BOTH, value);
                fail();
            } catch (IllegalArgumentException expected) {
            }
        for (int[] value : new int[][] {{0, 30}, {121, 30}, {20, 0}, {20, 301}})
            try {
                new NetworkTimeouts(value[0], value[1]);
                fail();
            } catch (IllegalArgumentException expected) {
            }
    }

    @Test
    public void jsonIndentationIsConfigurableAndNeverChangesTheExistingPrefix() {
        String text = "POST / HTTP/1.1\nContent-Type: application/json\n\n";
        var edit = JsonEditorInput.type(text, text.length(), text.length(), "{", 4);
        assertNotNull(edit);
        assertEquals("{\n    \n}", edit.text());
        assertEquals(text.length() + 6, edit.caret());
        assertEquals(text, text.substring(0, edit.start()));
    }
}
