package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class BrowserStateTest {
    @Test
    public void emptyOrInvalidSelectionAlwaysHasOneUsableTab() {
        BrowserState state = new BrowserState(List.of(), "missing");
        assertEquals(1, state.tabs().size());
        assertEquals(state.tabs().get(0).id(), state.selected());
        assertFalse(state.tabs().get(0).hasPage());
    }

    @Test
    public void duplicateIdsAndExternalSchemesAreRejectedWithoutRunningContent() {
        BrowserState state =
                new BrowserState(
                        List.of(
                                new BrowserState.Tab("a", "javascript:alert(1)", "Unsafe", true),
                                new BrowserState.Tab(
                                        "a", "https://other.example/", "Duplicate", true),
                                new BrowserState.Tab("b", "https://example.com/", "Good", true)),
                        "b");
        assertEquals(2, state.tabs().size());
        assertEquals("", state.tabs().get(0).url());
        assertFalse(state.tabs().get(0).hasPage());
        assertEquals("b", state.selected());
        assertTrue(state.tabs().get(1).hasPage());
    }

    @Test
    public void snapshotIsImmutableAndBoundsRestoreSize() {
        List<BrowserState.Tab> list = new ArrayList<>();
        for (int i = 0; i < 50; i++)
            list.add(
                    new BrowserState.Tab(
                            "tab-" + i, "https://example.com/" + i, "t".repeat(200), true));
        BrowserState state = new BrowserState(list, "tab-49");
        list.clear();
        assertEquals(32, state.tabs().size());
        assertEquals(160, state.tabs().get(0).title().length());
        assertEquals("tab-0", state.selected());
        try {
            state.tabs().clear();
            fail();
        } catch (UnsupportedOperationException expected) {
        }
    }

    @Test
    public void desktopChoiceIsPerTabAndPreservedBySnapshotValidation() {
        BrowserState state =
                new BrowserState(
                        List.of(
                                new BrowserState.Tab(
                                        "desktop", "https://example.com/", "Desktop", true, true),
                                new BrowserState.Tab(
                                        "mobile", "https://example.com/", "Mobile", true)),
                        "desktop");
        assertTrue(state.tabs().get(0).desktop());
        assertFalse(state.tabs().get(1).desktop());
        assertFalse(BrowserState.legacy("https://example.com/").tabs().get(0).desktop());
    }

    @Test
    public void legacyAddressRemainsAvailableWithoutAutomaticNavigation() {
        BrowserState state = BrowserState.legacy("https://example.com/old");
        assertEquals("https://example.com/old", state.tabs().get(0).url());
        assertFalse(state.tabs().get(0).hasPage());
    }
}
