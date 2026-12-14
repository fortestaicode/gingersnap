package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.ToolLayout.Tool.*;

public class ToolLayoutTest {
    @Test
    public void requiredToolsCannotBeHiddenAndMissingToolsAreAppended() {
        var layout = new ToolLayout(List.of(REPEATER, HISTORY, REPEATER), Set.of());
        assertEquals(
                List.of(REPEATER, HISTORY, INTERCEPT, INTRUDER, SITEMAP, RULES, NOTES),
                layout.order());
        assertEquals(Set.of(HISTORY, INTERCEPT), layout.visible());
        assertEquals(List.of(HISTORY, INTERCEPT), layout.shown());
        assertTrue(layout.visibility(HISTORY, false).visible().contains(HISTORY));
        assertTrue(layout.visibility(INTERCEPT, false).visible().contains(INTERCEPT));
    }

    @Test
    public void movePreservesIdentityVisibilityAndTheOriginalConfiguration() {
        var defaults = ToolLayout.defaults();
        var changed = defaults.visibility(REPEATER, false).move(HISTORY, 2);
        assertEquals(
                List.of(INTERCEPT, REPEATER, HISTORY, INTRUDER, SITEMAP, RULES, NOTES),
                changed.order());
        assertEquals(List.of(INTERCEPT, HISTORY, INTRUDER, SITEMAP, RULES, NOTES), changed.shown());
        assertEquals(
                List.of(HISTORY, INTERCEPT, REPEATER, INTRUDER, SITEMAP, RULES, NOTES),
                defaults.order());
        assertTrue(defaults.visible().contains(REPEATER));
        assertSame(changed, changed.move(HISTORY, -1));
    }

    @Test
    public void configurationsAreImmutableCopies() {
        var order = new ArrayList<>(List.of(REPEATER, INTERCEPT, HISTORY));
        var shown = EnumSet.of(REPEATER);
        var layout = new ToolLayout(order, shown);
        order.clear();
        shown.clear();
        assertEquals(
                List.of(REPEATER, INTERCEPT, HISTORY, INTRUDER, SITEMAP, RULES, NOTES),
                layout.order());
        assertEquals(3, layout.visible().size());
        assertThrows(UnsupportedOperationException.class, () -> layout.order().clear());
        assertThrows(UnsupportedOperationException.class, () -> layout.visible().clear());
    }
}
