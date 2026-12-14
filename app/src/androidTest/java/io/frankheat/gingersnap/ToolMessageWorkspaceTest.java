package io.frankheat.gingersnap;

import android.view.View;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ToolMessageWorkspaceTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private ToolMessageWorkspace workspace(View raw) {
        View current = raw;
        while (!(current instanceof ToolMessageWorkspace)) current = (View) current.getParent();
        return (ToolMessageWorkspace) current;
    }

    private void click(String label) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null)
                for (var n : root.findAccessibilityNodeInfosByText(label)) {
                    if (!label.contentEquals(n.getText())) continue;
                    android.graphics.Rect bounds = new android.graphics.Rect();
                    n.getBoundsInScreen(bounds);
                    if (bounds.isEmpty()) continue;
                    long now = android.os.SystemClock.uptimeMillis();
                    var down =
                            android.view.MotionEvent.obtain(
                                    now,
                                    now,
                                    android.view.MotionEvent.ACTION_DOWN,
                                    bounds.centerX(),
                                    bounds.centerY(),
                                    0);
                    var up =
                            android.view.MotionEvent.obtain(
                                    now,
                                    now + 60,
                                    android.view.MotionEvent.ACTION_UP,
                                    bounds.centerX(),
                                    bounds.centerY(),
                                    0);
                    down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
                    try {
                        ui.injectInputEvent(down, true);
                        ui.injectInputEvent(up, true);
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    return;
                }
            Thread.sleep(40);
        }
        throw new AssertionError("Missing " + label);
    }

    private void mode(ActivityScenario<MainActivity> scenario, String label) throws Exception {
        RepeaterUi.mode(scenario, label);
    }

    @Test
    public void textIsDirectlyEditableAndModeChangesPreserveEditsWithoutFormattingDuringTyping()
            throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
                        var raw = (EditText) a.findViewById(R.id.repeater_raw);
                        assertTrue(raw.isShown());
                        assertTrue(raw.onCheckIsTextEditor() && raw.isEnabled());
                        raw.setText(
                                "POST / HTTP/1.1\nHost: example.com\nContent-Type: application/json\n\n{\"name\":\"before\",\"items\":[1,2]}");
                    });
            mode(scenario, "Raw");
            mode(scenario, "Pretty");
            scenario.onActivity(
                    a -> {
                        var raw = (EditText) a.findViewById(R.id.repeater_raw);
                        String value = raw.getText().toString();
                        assertTrue(value, value.contains("\n  \"name\": \"before\""));
                        raw.setText(value.replace("before", "after"));
                        assertEquals(value.replace("before", "after"), raw.getText().toString());
                        assertTrue(
                                "Editor height=" + raw.getHeight(),
                                raw.getHeight()
                                        > a.getResources().getDisplayMetrics().density * 200);
                    });
            mode(scenario, "Raw");
            scenario.onActivity(
                    a -> {
                        assertTrue(
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .contains("after"));
                    });
            mode(scenario, "Hex");
            scenario.onActivity(
                    a -> {
                        assertFalse(a.findViewById(R.id.repeater_raw).isShown());
                        assertTrue(
                                workspace(a.findViewById(R.id.repeater_raw)).requestView.isShown());
                    });
            mode(scenario, "Pretty");
            scenario.onActivity(
                    a -> {
                        assertTrue(a.findViewById(R.id.repeater_raw).isShown());
                        assertTrue(
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .contains("after"));
                        ((EditText) a.findViewById(R.id.repeater_raw)).setText("invalid draft");
                    });
            mode(scenario, "Hex");
            scenario.onActivity(
                    a -> {
                        assertTrue(a.findViewById(R.id.repeater_raw).isShown());
                        assertEquals(
                                "invalid draft",
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString());
                    });
            scenario.recreate();
            scenario.onActivity(
                    a ->
                            assertEquals(
                                    "invalid draft",
                                    ((EditText) a.findViewById(R.id.repeater_raw))
                                            .getText()
                                            .toString()));
        }
    }

    @Test
    public void binaryBodyRemainsVirtualizedWhileHeadersAreDirectlyEditable() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        byte[] bytes = {0, 1, (byte) 255, 2};
        session.repeaterTabs()
                .add(
                        new HttpCodec.Request(
                                "POST",
                                HttpCodec.uri("https://example.com/"),
                                java.util.List.of(
                                        new HttpCodec.Header(
                                                "Content-Type", "application/octet-stream")),
                                bytes));
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
                    });
            long until = System.currentTimeMillis() + 5000;
            boolean[] ready = {false};
            while (System.currentTimeMillis() < until) {
                scenario.onActivity(
                        a -> {
                            View raw = a.findViewById(R.id.repeater_raw);
                            ready[0] = raw != null && raw.isShown();
                        });
                if (ready[0]) break;
                Thread.sleep(30);
            }
            assertTrue("Inline header must be attached by RecyclerView", ready[0]);
            scenario.onActivity(
                    a -> {
                        var raw = (EditText) a.findViewById(R.id.repeater_raw);
                        assertTrue(raw.isShown());
                        assertTrue(raw.onCheckIsTextEditor() && raw.isEnabled());
                        assertTrue(workspace(raw).requestView.isShown());
                        assertTrue(raw.getText().toString().endsWith("\n\n"));
                        raw.setText(raw.getText().toString().replace("POST", "PUT"));
                    });
            mode(scenario, "Raw");
            scenario.recreate();
            scenario.onActivity(
                    a -> {
                        assertArrayEquals(bytes, session.repeaterTabs().selected().original.body());
                        assertEquals("PUT", session.repeaterTabs().selected().original.method());
                        assertTrue(
                                workspace(a.findViewById(R.id.repeater_raw)).requestView.isShown());
                    });
        }
    }

    @Test
    public void interceptHasNoResponseTabsAndNoEditableRequestWhenIdle() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(1).select();
                        var w = workspace(a.findViewById(R.id.intercept_raw));
                        assertNull(w.responseView);
                        assertFalse(a.findViewById(R.id.destination_edit).isShown());
                        assertFalse(a.findViewById(R.id.intercept_raw).isShown());
                        assertFalse(w.requestView.isShown());
                        assertTrue(a.findViewById(R.id.intercept_editor_options).isShown());
                    });
        }
    }
}
