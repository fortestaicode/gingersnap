package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class QuickToolsListGeometryTest {
    private QuickToolsListGeometry phone(int count) {
        return new QuickToolsListGeometry(393, 24, 800, 196.5f, 750, false, count, 1, 56);
    }

    @Test
    public void everyRowCanBeSelectedForAllSupportedToolCounts() {
        for (int count = 2; count <= 5; count++) {
            var g = phone(count);
            for (int i = 0; i < count; i++) assertEquals(i, g.pick(g.centerX(), g.centerY(i), 16));
        }
    }

    @Test
    public void returningToToolsAndLeavingThePanelCancel() {
        var g = phone(5);
        assertEquals(-1, g.pick(196.5f, 750, 16));
        assertEquals(-1, g.pick(g.centerX(), g.top - 1, 16));
        assertEquals(-1, g.pick(g.centerX(), g.top + g.height + 1, 16));
    }

    @Test
    public void horizontalToleranceIsBounded() {
        var g = phone(5);
        assertEquals(2, g.pick(g.left - 15, g.centerY(2), 16));
        assertEquals(-1, g.pick(g.left - 17, g.centerY(2), 16));
    }

    @Test
    public void phonePanelFitsTheWindowAndStaysAboveTools() {
        var g = phone(5);
        assertTrue(g.left >= 12);
        assertTrue(g.left + g.width <= 381);
        assertTrue(g.top >= 36);
        assertTrue(g.top + g.height < 750);
    }

    @Test
    public void railPanelFitsShortLandscapeWindows() {
        var g = new QuickToolsListGeometry(800, 24, 320, 48, 120, true, 5, 1, 56);
        assertTrue(g.top >= 36);
        assertTrue(g.top + g.height <= 308);
        assertTrue(g.row >= 44);
        assertTrue(g.left > 48);
        assertEquals(-1, g.pick(48, 120, 16));
    }

    @Test
    public void boundaryHysteresisRetainsOnlyTheAdjacentEdge() {
        var g = phone(5);
        assertTrue(g.retains(0, g.centerX(), g.centerY(0) + g.row / 2 + 2, 3));
        assertFalse(g.retains(0, g.centerX(), g.centerY(1), 3));
    }

    @Test
    public void largeFontsAndNarrowWindowsRemainBounded() {
        var g = new QuickToolsListGeometry(280, 24, 800, 260, 750, false, 5, 1, 88);
        assertTrue(g.left >= 12);
        assertTrue(g.left + g.width <= 268);
        assertEquals(88, g.row, 0);
        assertTrue(g.top >= 36);
    }

    @Test
    public void shortWindowsKeepFullRowsAndScrollToBothEnds() {
        var g = new QuickToolsListGeometry(800, 24, 280, 48, 120, true, 7, 1, 56);
        assertEquals(56, g.row, 0);
        assertTrue(g.maxScroll() > 0);
        assertEquals(0, g.pick(g.centerX(), g.centerY(0), 16));
        assertEquals(-1, g.pick(g.centerX(), g.centerY(6), 16));
        assertTrue(g.scrollBy(10000));
        assertEquals(g.maxScroll(), g.scrollOffset(), 0);
        assertEquals(6, g.pick(g.centerX(), g.centerY(6), 16));
        assertEquals(-1, g.pick(g.centerX(), g.centerY(0), 16));
        assertFalse(g.scrollBy(1));
        assertTrue(g.scrollBy(-10000));
        assertEquals(0, g.scrollOffset(), 0);
    }
}
