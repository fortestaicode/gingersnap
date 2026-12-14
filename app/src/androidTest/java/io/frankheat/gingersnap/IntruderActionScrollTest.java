package io.frankheat.gingersnap;

import android.view.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class IntruderActionScrollTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void open() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String raw = "POST / HTTP/1.1\nHost: example.test\nContent-Type: text/plain\n\n";
        for (int i = 0; i < 200; i++) raw += "X-Line-" + i + ": value\n";
        raw += "\n";
        var request = HttpCodec.edit("https://example.test/", raw);
        session.intruder.create(session.projectId(), request).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tools = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tools.getTabCount(); i++)
                        if (tools.getTabAt(i).getTag() == ToolLayout.Tool.INTRUDER)
                            tools.getTabAt(i).select();
                });
        await(
                () ->
                        read(
                                a ->
                                        editor(a).length() > 2000
                                                && button(a).isShown()
                                                && button(a).getWidth() > 0
                                                && editor(a).canScrollVertically(1)));
        Thread.sleep(350);
    }

    @After
    public void close() {
        if (scenario != null) scenario.close();
    }

    private NumberedMessageEditText editor(MainActivity a) {
        return a.findViewById(R.id.intruder_raw);
    }

    private ExtendedFloatingActionButton button(MainActivity a) {
        return a.findViewById(R.id.intruder_add_position);
    }

    private <T> T read(Function<MainActivity, T> action) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(25);
        }
        assertTrue("Intruder action did not settle", ready.getAsBoolean());
    }

    @Test
    public void downScrollShrinksAndUpScrollRestoresTheNativeMaterialButton() throws Exception {
        int width = read(a -> button(a).getWidth()),
                right =
                        read(
                                a -> {
                                    int[] xy = new int[2];
                                    button(a).getLocationOnScreen(xy);
                                    return xy[0] + button(a).getWidth();
                                });
        scenario.onActivity(a -> editor(a).scrollTo(0, 200));
        await(
                () ->
                        read(
                                a ->
                                        !button(a).isExtended()
                                                && Math.abs(
                                                                button(a).getWidth()
                                                                        - button(a)
                                                                                .getCollapsedSize())
                                                        <= 1));
        scenario.onActivity(
                a -> {
                    assertEquals(
                            a.getString(R.string.editor_add_position),
                            button(a).getContentDescription());
                    assertTrue(button(a).getWidth() < width);
                    int[] xy = new int[2];
                    button(a).getLocationOnScreen(xy);
                    assertEquals(right, xy[0] + button(a).getWidth());
                });
        scenario.onActivity(a -> editor(a).scrollTo(0, 140));
        await(() -> read(a -> button(a).isExtended() && button(a).getWidth() == width));
        scenario.onActivity(a -> editor(a).scrollTo(0, 141));
        Thread.sleep(250);
        assertTrue(read(a -> button(a).isExtended()));
        scenario.onActivity(a -> editor(a).scrollTo(0, 300));
        await(() -> read(a -> !button(a).isExtended()));
        scenario.onActivity(
                a -> ((IntruderView) a.findViewById(R.id.intruder_screen)).scrollToTop());
        await(() -> read(a -> button(a).isExtended() && editor(a).getScrollY() == 0));
    }

    @Test
    public void theCompactIconStillAddsAPosition() throws Exception {
        scenario.onActivity(a -> editor(a).scrollTo(0, 200));
        await(() -> read(a -> !button(a).isExtended()));
        scenario.onActivity(
                a -> {
                    var raw = editor(a);
                    int start = raw.getText().toString().indexOf("X-Line-10");
                    raw.setSelection(start, start + 9);
                    button(a).performClick();
                    assertTrue(raw.getText().toString().contains("§X-Line-10§"));
                });
    }
}
