package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.BrowserConsoleStore.*;

public class BrowserConsoleStoreTest {
    @Test
    public void boundedBuffersKeepNewestMessagesAndSeparateProjectsAndTabs() {
        var store = new BrowserConsoleStore();
        var first = new Key("a", "tab");
        var other = new Key("b", "tab");
        for (int i = 0; i < 800; i++) store.add(first, Level.LOG, "row-" + i, "source", i, false);
        assertEquals(MAX_PER_TAB, store.entries(first).size());
        assertEquals("row-300", store.entries(first).get(0).text());
        assertTrue(store.entries(other).isEmpty());
        for (int tab = 0; tab < 10; tab++)
            for (int i = 0; i < 500; i++)
                store.add(new Key("all", "tab" + tab), Level.LOG, "entry", "", 0, false);
        int total = store.entries(first).size();
        for (int tab = 0; tab < 10; tab++)
            total += store.entries(new Key("all", "tab" + tab)).size();
        assertEquals(MAX_TOTAL, total);
        store.add(other, Level.ERROR, "kept", "", 0, false);
        store.clearProject("a");
        assertEquals("kept", store.entries(other).get(0).text());
    }

    @Test
    public void commandHistoryDraftsAndClearHaveIndependentLifetimes() {
        var store = new BrowserConsoleStore();
        var key = new Key("project", "tab");
        store.draft(key, "var kept = 1");
        for (int i = 0; i < 70; i++) store.command(key, "command-" + i);
        assertEquals(50, store.history(key).size());
        store.command(key, "command-40");
        assertEquals("command-40", store.history(key).get(49));
        store.clear(key);
        assertTrue(store.entries(key).isEmpty());
        assertEquals(50, store.history(key).size());
        assertEquals("var kept = 1", store.draft(key));
        store.clearHistory(key);
        assertTrue(store.history(key).isEmpty());
    }

    @Test
    public void searchMatchesSourceAndEvaluationRemainsVisibleWithLevelFilters() {
        var plain =
                new Entry(1, 0, Level.LOG, "Hello WORLD", "https://example.test/app.js", 12, false);
        assertTrue(matches(plain, "world", Set.of(Level.LOG)));
        assertTrue(matches(plain, "APP.JS", Set.of(Level.LOG)));
        assertFalse(matches(plain, "", Set.of(Level.ERROR)));
        assertTrue(
                matches(
                        new Entry(2, 0, Level.RESULT, "42", "", 0, true),
                        "42",
                        Set.of(Level.ERROR)));
        assertFalse(matches(plain, "absent", Set.of()));
        var store = new BrowserConsoleStore();
        var key = new Key("project", "tab");
        store.add(key, Level.LOG, "x".repeat(20000), "", 0, false);
        assertEquals(MAX_TEXT, store.entries(key).get(0).text().length());
        assertFalse(Character.isHighSurrogate(clip("abc😀z", 5).charAt(3)));
    }
}
