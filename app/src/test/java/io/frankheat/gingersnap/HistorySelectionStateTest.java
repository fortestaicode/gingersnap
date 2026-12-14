package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class HistorySelectionStateTest {
    @Test
    public void selectionCannotCarryAcrossProjects() {
        var state = new HistorySelectionState();
        state.toggle("a", "1");
        state.toggle("a", "2");
        assertTrue(state.sync("b"));
        assertTrue(state.isEmpty());
        state.toggle("b", "3");
        assertEquals(Set.of("3"), state.ids());
        assertEquals("b", state.owner());
    }

    @Test
    public void restoreRequiresTheSameNonemptyProject() {
        var state = new HistorySelectionState();
        state.restore("a", "a", List.of("1", "2"));
        assertEquals(Set.of("1", "2"), state.ids());
        state.restore("b", "a", List.of("1"));
        assertTrue(state.isEmpty());
        state.restore("", "", List.of("1"));
        assertTrue(state.isEmpty());
    }

    @Test
    public void snapshotsAreImmutableAndIndependentOfLaterSelection() {
        var state = new HistorySelectionState();
        state.toggle("a", "1");
        var snapshot = state.ids();
        state.toggle("a", "2");
        assertEquals(Set.of("1"), snapshot);
        try {
            snapshot.add("3");
            fail();
        } catch (UnsupportedOperationException expected) {
        }
        state.toggle("a", "1");
        assertEquals(Set.of("2"), state.ids());
        state.clear();
        assertEquals("", state.owner());
    }
}
