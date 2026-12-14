package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class RepeaterTabsTest {
    private RepeaterTabs tabs() {
        return new RepeaterTabs(new RepeaterTabs.State(List.of(), "", 1));
    }

    @Test
    public void movingTabsKeepsTheirIdentityDraftResponseSelectionAndNumbers() {
        var t = tabs();
        var one = t.selected();
        one.raw = "unfinished request";
        one.response = "retained response";
        one.responseId = "capture";
        one.busy = true;
        t.rename(one.id, "Login");
        var two = t.add(null);
        var three = t.add(null);
        t.select(two.id);
        assertTrue(t.move(one.id, 2));
        assertEquals(List.of(two, three, one), t.entries());
        assertSame(two, t.selected());
        assertSame(one, t.find(one.id));
        assertTrue(one.busy);
        assertEquals("Login", one.label());
        assertEquals("unfinished request", one.raw);
        assertEquals("retained response", one.response);
        assertEquals("capture", one.responseId);
        assertEquals(1, one.number);
        assertTrue(t.move(one.id, 0));
        assertEquals(List.of(one, two, three), t.entries());
        assertEquals(4, t.add(null).number);
    }

    @Test
    public void reorderedSnapshotPersistsAndRelativeCloseUsesTheNewOrder() {
        var t = tabs();
        var one = t.selected();
        var two = t.add(null);
        var three = t.add(null);
        t.move(one.id, 2);
        var restored = new RepeaterTabs(t.snapshot());
        assertEquals(
                List.of(two.id, three.id, one.id),
                restored.entries().stream().map(e -> e.id).toList());
        assertEquals(three.id, restored.selected().id);
        restored.close(three.id, RepeaterTabs.Close.RIGHT);
        assertEquals(
                List.of(two.id, three.id), restored.entries().stream().map(e -> e.id).toList());
        assertFalse(restored.move("closed", 0));
        assertFalse(restored.move(three.id, 100));
        assertTrue(restored.move(three.id, -1));
        assertEquals(three.id, restored.entries().get(0).id);
    }

    @Test
    public void closingDoesNotReuseNumbersOrLoseSurvivingDrafts() {
        var t = tabs();
        var first = t.selected();
        first.raw = "unfinished draft";
        var second = t.add(null);
        t.close(second.id, RepeaterTabs.Close.CURRENT);
        assertSame(first, t.selected());
        assertEquals("unfinished draft", t.selected().raw);
        assertEquals(3, t.add(null).number);
    }

    @Test
    public void relativeClosuresKeepOrderAndCurrentEntry() {
        var t = tabs();
        var one = t.selected();
        var two = t.add(null);
        var three = t.add(null);
        var four = t.add(null);
        t.select(three.id);
        t.close(three.id, RepeaterTabs.Close.LEFT);
        assertEquals(List.of(three, four), t.entries());
        assertSame(three, t.selected());
        t.close(three.id, RepeaterTabs.Close.RIGHT);
        assertEquals(List.of(three), t.entries());
        assertEquals(5, t.add(null).number);
    }

    @Test
    public void closingOthersAndLastTabAlwaysLeavesAnEditableTab() {
        var t = tabs();
        var one = t.selected();
        t.add(null);
        t.add(null);
        t.select(one.id);
        t.close(one.id, RepeaterTabs.Close.OTHERS);
        assertEquals(List.of(one), t.entries());
        t.close(one.id, RepeaterTabs.Close.CURRENT);
        assertEquals(1, t.entries().size());
        assertEquals(4, t.selected().number);
        assertEquals(RepeaterTabs.DEFAULT_RAW, t.selected().raw);
    }

    @Test
    public void snapshotsKeepNamesSelectionNumbersAndIndependentInvalidDrafts() {
        var t = tabs();
        var first = t.selected();
        first.raw = "invalid raw";
        var second = t.add(null);
        second.raw = "other draft";
        t.rename(second.id, "  Login check  ");
        var saved = t.snapshot();
        t.rename(second.id, "Changed later");
        var restored = new RepeaterTabs(saved);
        assertEquals("Login check", restored.selected().label());
        assertEquals("other draft", restored.selected().raw);
        assertEquals("invalid raw", restored.find(first.id).raw);
        assertEquals(3, restored.add(null).number);
    }

    @Test
    public void duplicatingPreservesIncompleteDraftAndModeWithoutCopyingResponseOrBusyState() {
        var t = tabs();
        var source = t.selected();
        source.url = "https://example.test/edit";
        source.raw = "unfinished draft";
        source.draftMode = HttpMessageDocument.Mode.RAW;
        source.name = "Custom";
        source.response = "Old response";
        source.responseId = "old-id";
        source.busy = true;
        var copy = t.duplicate(source.id);
        assertNotEquals(source.id, copy.id);
        assertEquals(2, copy.number);
        assertEquals("2", copy.label());
        assertSame(copy, t.selected());
        assertEquals(source.url, copy.url);
        assertEquals(source.raw, copy.raw);
        assertEquals(source.draftMode, copy.draftMode);
        assertFalse(copy.busy);
        assertEquals("", copy.response);
        assertEquals("", copy.responseId);
        assertFalse(copy.responseSelected);
        copy.raw = "changed copy";
        assertEquals("unfinished draft", source.raw);
        assertTrue(source.busy);
        assertEquals("old-id", source.responseId);
    }

    @Test
    public void binaryCopiesKeepProtocolTrailersAndIndependentBodyBytes() throws Exception {
        var t = tabs();
        var source = t.selected();
        byte[] body = {0, 1, (byte) 255};
        source.original =
                new HttpCodec.Request(
                        "POST",
                        HttpCodec.uri("https://example.test/"),
                        List.of(new HttpCodec.Header("Content-Type", "application/octet-stream")),
                        body,
                        HttpCodec.Protocol.HTTP_2,
                        List.of(new HttpCodec.Header("x-end", "yes")));
        var copy = t.duplicate(source.id);
        assertArrayEquals(body, copy.original.body());
        assertNotSame(body, copy.original.body());
        assertEquals(HttpCodec.Protocol.HTTP_2, copy.original.protocol());
        assertEquals(source.original.trailers(), copy.original.trailers());
        var restored = new RepeaterTabs(t.snapshot());
        assertArrayEquals(body, restored.selected().original.body());
    }

    private void send(RepeaterTabs.Entry entry, String path, String response) {
        entry.raw = "GET /" + path + " HTTP/1.1\nHost: example.com\n\n";
        entry.startingSend();
        entry.response = response;
        entry.responseId = path;
        entry.completedSend();
    }

    @Test
    public void historyNavigatesSentPairsAndReturnsToTheUnsentDraft() {
        var t = tabs();
        var e = t.selected();
        assertFalse(e.canBack());
        assertFalse(e.canForward());
        send(e, "one", "first response");
        assertFalse(e.canBack());
        send(e, "two", "second response");
        assertTrue(e.canBack());
        e.raw = "unfinished third request";
        assertTrue(e.navigate(-1));
        assertEquals("two", e.responseId);
        assertTrue(e.navigate(-1));
        assertEquals("one", e.responseId);
        assertEquals("first response", e.response);
        assertFalse(e.canBack());
        assertTrue(e.navigate(1));
        assertEquals("two", e.responseId);
        assertTrue(e.navigate(1));
        assertEquals("unfinished third request", e.raw);
        assertEquals("second response", e.response);
        assertFalse(e.canForward());
    }

    @Test
    public void historySkipsDuplicateCurrentSendAndKeepsForwardVersionsWhenResending() {
        var e = tabs().selected();
        send(e, "one", "first");
        send(e, "two", "second");
        assertTrue(e.navigate(-1));
        assertEquals("one", e.responseId);
        assertTrue(e.navigate(1));
        assertEquals("two", e.responseId);
        assertFalse(e.canForward());
        e.navigate(-1);
        send(e, "three", "third");
        assertEquals(3, e.history.size());
        assertTrue(e.navigate(-1));
        assertEquals("two", e.responseId);
        assertTrue(e.navigate(-1));
        assertEquals("one", e.responseId);
    }

    @Test
    public void historyAndDraftAreIsolatedPerTabAndRestoredWhileBrowsing() {
        var t = tabs();
        var e = t.selected();
        send(e, "one", "first");
        send(e, "two", "second");
        e.raw = "working draft";
        e.navigate(-1);
        e.navigate(-1);
        var other = t.add(null);
        assertFalse(other.canBack());
        var restored = new RepeaterTabs(t.snapshot());
        var saved = restored.find(e.id);
        assertEquals("one", saved.responseId);
        assertEquals(2, saved.history.size());
        saved.navigate(1);
        saved.navigate(1);
        assertEquals("working draft", saved.raw);
        assertTrue(restored.duplicate(e.id).history.isEmpty());
        e.busy = true;
        assertFalse(e.navigate(-1));
        assertFalse(e.canForward());
    }

    @Test
    public void completionRecordsTheSentRequestEvenIfEditorChangesDuringTheSend() {
        var e = tabs().selected();
        e.raw = "sent request";
        e.startingSend();
        e.raw = "edited during send";
        e.response = "response";
        e.responseId = "exchange";
        e.completedSend();
        assertEquals("sent request", e.history.get(0).raw());
        assertTrue(e.navigate(-1));
        assertEquals("sent request", e.raw);
        assertTrue(e.navigate(1));
        assertEquals("edited during send", e.raw);
    }
}
