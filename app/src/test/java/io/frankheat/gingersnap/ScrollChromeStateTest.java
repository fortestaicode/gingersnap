package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class ScrollChromeStateTest {
    @Test
    public void travelIsProgressiveAndReversesFromItsCurrentPosition() {
        var state = new ScrollChromeState();
        state.scroll(20, 80);
        assertEquals(.25f, state.hidden(), .0001f);
        state.scroll(20, 80);
        assertEquals(.5f, state.hidden(), .0001f);
        state.scroll(-10, 80);
        assertEquals(.375f, state.hidden(), .0001f);
    }

    @Test
    public void largeFlingsAndInvalidMeasurementsCannotOvershoot() {
        var state = new ScrollChromeState();
        state.scroll(5000, 80);
        assertEquals(1, state.hidden(), 0);
        state.scroll(-5000, 80);
        assertEquals(0, state.hidden(), 0);
        state.scroll(10, 0);
        state.scroll(Float.NaN, 80);
        state.hidden(Float.POSITIVE_INFINITY);
        assertEquals(0, state.hidden(), 0);
    }
}
