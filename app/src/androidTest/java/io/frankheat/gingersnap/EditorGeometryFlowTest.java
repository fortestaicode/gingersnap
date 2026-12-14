package io.frankheat.gingersnap;

import android.graphics.*;
import android.view.*;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EditorGeometryFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private ExchangeDetailsDialog details;

    private <T> T read(Function<MainActivity, T> action) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Editor geometry did not settle", condition.getAsBoolean());
    }

    private Rect rect(View view) {
        var result = new Rect();
        assertTrue(view.getGlobalVisibleRect(result));
        return result;
    }

    private void capture(String name) throws Exception {
        Thread.sleep(500);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            bitmap.recycle();
        }
    }

    private int gutterPixel(View view) {
        var bitmap =
                Bitmap.createBitmap(
                        view.getWidth(), Math.min(view.getHeight(), 60), Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            return bitmap.getPixel(3, 3);
        } finally {
            bitmap.recycle();
        }
    }

    private void shadowClearance(View dock, View button) {
        Rect surface = rect(dock), visible = rect(button);
        assertEquals("Button is clipped horizontally", button.getWidth(), visible.width());
        assertEquals("Button is clipped vertically", button.getHeight(), visible.height());
        int edge = Math.round(16 * button.getResources().getDisplayMetrics().density);
        assertTrue("No space for the right shadow", surface.right - visible.right >= edge - 1);
        assertTrue("No space for the bottom shadow", surface.bottom - visible.bottom >= edge - 1);
        assertFalse(((ViewGroup) button.getParent()).getClipChildren());
    }

    @Test
    public void nativeAndCapturedGuttersShareTheirEdgeAndFloatingActionsHaveShadowSpace()
            throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        var settings =
                new AppSettings(InstrumentationRegistry.getInstrumentation().getTargetContext());
        int original = settings.themeMode();
        try {
            for (int theme :
                    new int[] {AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES}) {
                settings.setThemeMode(theme);
                InstrumentationRegistry.getInstrumentation()
                        .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(theme));
                var request =
                        new HttpCodec.Request(
                                "POST",
                                java.net.URI.create("https://example.test/"),
                                List.of(new HttpCodec.Header("Content-Type", "text/plain")),
                                "sample line\n".repeat(500).getBytes(StandardCharsets.UTF_8));
                session.repeaterTabs().add(request);
                scenario = ActivityScenario.launch(MainActivity.class);
                scenario.onActivity(
                        a -> {
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .setSelectedItemId(R.id.nav_tools);
                            TabLayout tabs = a.findViewById(R.id.tool_tabs);
                            for (int i = 0; i < tabs.getTabCount(); i++)
                                if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                                    tabs.getTabAt(i).select();
                        });
                await(() -> read(a -> a.findViewById(R.id.repeater_raw).getWidth() > 100));
                Thread.sleep(500);
                int nativeColor =
                        read(
                                a -> {
                                    var raw =
                                            (NumberedMessageEditText)
                                                    a.findViewById(R.id.repeater_raw);
                                    assertEquals(
                                            rect(a.findViewById(R.id.tool_request_pane)).left,
                                            rect(raw).left);
                                    assertEquals(
                                            "Leading history action and tool selector need a common inset",
                                            rect(a.findViewById(R.id.tool_tabs)).left,
                                            rect(a.findViewById(R.id.repeater_history_back)).left);
                                    View selector = a.findViewById(R.id.repeater_tabs);
                                    View response = a.findViewById(R.id.tool_response_pane);
                                    if (response.isShown()) {
                                        assertFalse(selector.isShown());
                                        assertTrue(rect(raw).right <= rect(response).left);
                                    } else {
                                        assertEquals(
                                                "Message and tool selectors need a common inset",
                                                rect(a.findViewById(R.id.tool_tabs)).left,
                                                rect(selector).left);
                                    }
                                    shadowClearance(
                                            a.findViewById(R.id.repeater_editor_surface),
                                            a.findViewById(R.id.replay_send));
                                    shadowClearance(
                                            a.findViewById(R.id.repeater_editor_surface),
                                            a.findViewById(R.id.repeater_tab_options));
                                    return gutterPixel(raw);
                                });
                capture("editor-geometry-native-" + theme + ".png");
                scenario.onActivity(
                        a -> {
                            details =
                                    new ExchangeDetailsDialog(
                                            a,
                                            new ProxyEngine.Exchange(
                                                    "geometry",
                                                    1,
                                                    "Browser",
                                                    request,
                                                    new HttpCodec.Response(
                                                            200, "OK", List.of(), new byte[0]),
                                                    "Completed",
                                                    1,
                                                    ""),
                                            Map.of(RequestSendMenu.Target.REPEATER, value -> {}));
                            details.show();
                        });
                await(
                        () ->
                                read(
                                        a -> {
                                            RecyclerView list =
                                                    details.findViewById(
                                                            R.id.exchange_message_list);
                                            return list.getChildCount() > 0
                                                    && list.getChildAt(0)
                                                            instanceof NumberedMessageTextView;
                                        }));
                scenario.onActivity(
                        a -> {
                            RecyclerView list = details.findViewById(R.id.exchange_message_list);
                            View text = list.getChildAt(0);
                            assertEquals(
                                    rect(details.findViewById(R.id.exchange_request_pane)).left,
                                    rect(text).left);
                            assertEquals(
                                    "Gutter surface differs between editing and History",
                                    nativeColor,
                                    gutterPixel(text));
                            shadowClearance(
                                    details.findViewById(R.id.exchange_editor_surface),
                                    details.findViewById(R.id.exchange_send_repeater));
                        });
                capture("editor-geometry-history-" + theme + ".png");
                scenario.onActivity(a -> details.dismiss());
                details = null;
                scenario.close();
                scenario = null;
            }
        } finally {
            if (scenario != null) {
                scenario.onActivity(
                        a -> {
                            if (details != null) details.dismiss();
                        });
                scenario.close();
            }
            settings.setThemeMode(original);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(original));
        }
    }
}
