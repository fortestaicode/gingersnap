package io.frankheat.gingersnap;

import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Bundle;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class RepeaterTabsFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    @Before
    public void accessibilityIds() {
        var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        var info = ui.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
    }

    private Session session() {
        return Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
    }

    private void touch(long down, int action, float x, float y) {
        var event =
                android.view.MotionEvent.obtain(
                        down, android.os.SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        try {
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    private void dragTab(
            ActivityScenario<MainActivity> scenario,
            String id,
            String target,
            boolean edge,
            boolean dropInside)
            throws Exception {
        RepeaterUi.openSessions(scenario);
        RepeaterUi.row(scenario, id);
        Thread.sleep(250);
        float[] points = new float[4];
        scenario.onActivity(
                a -> {
                    androidx.recyclerview.widget.RecyclerView list = RepeaterUi.list();
                    View source = list.findViewWithTag(id).findViewById(R.id.repeater_request_drag);
                    android.graphics.Rect bounds = new android.graphics.Rect();
                    assertTrue(source.getGlobalVisibleRect(bounds));
                    points[0] = bounds.exactCenterX();
                    points[1] = bounds.exactCenterY();
                    assertTrue(list.getGlobalVisibleRect(bounds));
                    points[2] = points[0];
                    points[3] = bounds.bottom - 4;
                    if (!edge) {
                        assertTrue(list.findViewWithTag(target).getGlobalVisibleRect(bounds));
                        points[3] =
                                bounds.exactCenterY()
                                        + Math.signum(bounds.exactCenterY() - points[1])
                                                * bounds.height()
                                                * .3f;
                    }
                });
        long down = android.os.SystemClock.uptimeMillis();
        touch(down, android.view.MotionEvent.ACTION_DOWN, points[0], points[1]);
        Thread.sleep(250);
        for (int i = 1; i <= 15; i++) {
            touch(
                    down,
                    android.view.MotionEvent.ACTION_MOVE,
                    points[0],
                    points[1] + (points[3] - points[1]) * i / 15);
            Thread.sleep(50);
        }
        if (edge) Thread.sleep(3000);
        touch(
                down,
                dropInside
                        ? android.view.MotionEvent.ACTION_UP
                        : android.view.MotionEvent.ACTION_CANCEL,
                points[2],
                points[3]);
        Thread.sleep(500);
        RepeaterUi.closeSessions(scenario);
    }

    @Test
    public void longPressDragReordersAndPersistsWithoutChangingSelectionOrDraft() throws Exception {
        String[] ids = new String[3];
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        tool(a);
                        ids[0] = session().repeaterTabs().selected().id;
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("GET /first HTTP/1.1\n\n");
                    });
            newTab(scenario);
            scenario.onActivity(a -> ids[1] = session().repeaterTabs().selected().id);
            newTab(scenario);
            scenario.onActivity(
                    a -> {
                        ids[2] = session().repeaterTabs().selected().id;
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("POST /third HTTP/1.1\n\nthird draft");
                    });
            RepeaterUi.openSessions(scenario);
            RepeaterUi.row(scenario, ids[0]);
            Thread.sleep(250);
            float[] handleCenter = new float[2];
            scenario.onActivity(
                    a -> {
                        View handle =
                                RepeaterUi.list()
                                        .findViewWithTag(ids[0])
                                        .findViewById(R.id.repeater_request_drag);
                        var bounds = new android.graphics.Rect();
                        assertTrue(handle.getGlobalVisibleRect(bounds));
                        handleCenter[0] = bounds.exactCenterX();
                        handleCenter[1] = bounds.exactCenterY();
                    });
            long tapped = android.os.SystemClock.uptimeMillis();
            touch(tapped, android.view.MotionEvent.ACTION_DOWN, handleCenter[0], handleCenter[1]);
            touch(tapped, android.view.MotionEvent.ACTION_UP, handleCenter[0], handleCenter[1]);
            Thread.sleep(400);
            var active =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            assertNotNull(active);
            assertFalse(
                    "A handle tap opened a menu instead of keeping the picker active",
                    active.findAccessibilityNodeInfosByViewId(
                                    "io.frankheat.gingersnap:id/repeater_sessions_sheet")
                            .isEmpty());
            scenario.onActivity(
                    a -> {
                        assertTrue(RepeaterUi.list().isShown());
                        assertEquals(
                                List.of(ids[0], ids[1], ids[2]),
                                session().repeaterTabs().entries().stream()
                                        .map(e -> e.id)
                                        .toList());
                        assertEquals(ids[2], session().repeaterTabs().selected().id);
                    });
            RepeaterUi.closeSessions(scenario);
            dragTab(scenario, ids[0], ids[2], false, true);
            scenario.onActivity(
                    a -> {
                        assertEquals(
                                List.of(ids[1], ids[2], ids[0]),
                                session().repeaterTabs().entries().stream()
                                        .map(e -> e.id)
                                        .toList());
                        assertEquals(ids[2], session().repeaterTabs().selected().id);
                        assertTrue(
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .endsWith("third draft"));
                    });
            dragTab(scenario, ids[0], ids[1], false, true);
            scenario.onActivity(
                    a ->
                            assertEquals(
                                    List.of(ids[0], ids[1], ids[2]),
                                    session().repeaterTabs().entries().stream()
                                            .map(e -> e.id)
                                            .toList()));
            dragTab(scenario, ids[0], ids[2], false, true);
            scenario.recreate();
            scenario.onActivity(
                    a -> {
                        tool(a);
                        assertEquals(
                                List.of(ids[1], ids[2], ids[0]),
                                session().repeaterTabs().entries().stream()
                                        .map(e -> e.id)
                                        .toList());
                    });
        }
        String owner = session().projectId();
        session().flush().get(10, TimeUnit.SECONDS);
        session().closeProject().get(10, TimeUnit.SECONDS);
        session().openProject(owner).get(10, TimeUnit.SECONDS);
        assertEquals(
                List.of(ids[1], ids[2], ids[0]),
                session().repeaterTabs().entries().stream().map(e -> e.id).toList());
        assertEquals(ids[2], session().repeaterTabs().selected().id);
    }

    @Test
    public void edgeDragScrollsAndCancelledDropLeavesTheOriginalOrder() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(this::tool);
            for (int i = 0; i < 8; i++) newTab(scenario);
            List<String> order =
                    session().repeaterTabs().entries().stream().map(e -> e.id).toList();
            String selected = session().repeaterTabs().selected().id;
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Thread.sleep(350);

            int[] editorState = new int[3];
            scenario.onActivity(
                    a -> {
                        var editor = (EditText) a.findViewById(R.id.repeater_raw);
                        editorState[0] = editor.hasFocus() ? 1 : 0;
                        editorState[1] = editor.getSelectionStart();
                        editorState[2] = editor.getSelectionEnd();
                    });
            dragTab(scenario, order.get(0), null, true, false);
            scenario.onActivity(
                    a -> {
                        assertEquals(
                                order,
                                session().repeaterTabs().entries().stream()
                                        .map(e -> e.id)
                                        .toList());
                        var editor = (EditText) a.findViewById(R.id.repeater_raw);
                        assertEquals(editorState[0], editor.hasFocus() ? 1 : 0);
                        assertEquals(editorState[1], editor.getSelectionStart());
                        assertEquals(editorState[2], editor.getSelectionEnd());
                    });
            dragTab(scenario, order.get(0), null, true, true);
            scenario.onActivity(
                    a -> {
                        assertEquals(
                                order.get(0),
                                session().repeaterTabs().entries().get(order.size() - 1).id);
                        assertEquals(selected, session().repeaterTabs().selected().id);
                    });
        }
    }

    @Test
    public void compactDestinationDialogFocusesValidatesAndSavesWithoutChangingPath()
            throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        tool(a);
                        var destination =
                                (RequestDestinationView) a.findViewById(R.id.repeater_url);
                        destination.setText("https://example.test/old");
                        assertEquals(
                                "example.test",
                                ((android.widget.TextView) destination.getChildAt(0))
                                        .getText()
                                        .toString());
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("GET /edited?q=%2B HTTP/2\nHost: example.test\n\n");
                        destination.findViewById(R.id.destination_edit).performClick();
                    });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a -> {
                        var destination =
                                (RequestDestinationView) a.findViewById(R.id.repeater_url);
                        try {
                            var member = RequestDestinationView.class.getDeclaredField("dialog");
                            member.setAccessible(true);
                            var dialog =
                                    (androidx.appcompat.app.AlertDialog) member.get(destination);
                            EditText field = dialog.findViewById(R.id.destination_host);
                            assertTrue(field.hasFocus());
                            assertEquals("example.test", field.getText().toString());
                            assertEquals(
                                    "443",
                                    ((EditText) dialog.findViewById(R.id.destination_port))
                                            .getText()
                                            .toString());
                            assertEquals(0, field.getSelectionStart());
                            assertEquals(field.length(), field.getSelectionEnd());
                            field.setText("example.test/path");
                            dialog.getButton(-1).performClick();
                            assertTrue(dialog.isShowing());
                            assertEquals("https://example.test/old", destination.getText());
                            field.setText("127.0.0.1");
                            ((EditText) dialog.findViewById(R.id.destination_port)).setText("0");
                            dialog.getButton(-1).performClick();
                            assertTrue(dialog.isShowing());
                            assertEquals("https://example.test/old", destination.getText());
                            ((EditText) dialog.findViewById(R.id.destination_port)).setText("8080");
                            ((com.google.android.material.materialswitch.MaterialSwitch)
                                            dialog.findViewById(R.id.destination_tls))
                                    .setChecked(false);
                            dialog.getButton(-1).performClick();
                            assertEquals("http://127.0.0.1:8080/", destination.getText());
                            assertEquals(
                                    "127.0.0.1",
                                    ((android.widget.TextView) destination.getChildAt(0))
                                            .getText()
                                            .toString());
                            assertTrue(
                                    ((EditText) a.findViewById(R.id.repeater_raw))
                                            .getText()
                                            .toString()
                                            .contains("/edited?q=%2B"));
                        } catch (ReflectiveOperationException e) {
                            throw new RuntimeException(e);
                        }
                    });
            scenario.recreate();
            scenario.onActivity(
                    a -> {
                        tool(a);
                        assertEquals(
                                "http://127.0.0.1:8080/",
                                ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                        .getText());
                        assertTrue(
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .contains("/edited?q=%2B"));
                    });
        }
    }

    private void tool(MainActivity a) {
        ((BottomNavigationView) a.findViewById(R.id.navigation)).setSelectedItemId(R.id.nav_tools);
        ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
    }

    private void click(String text) throws Exception {
        RepeaterUi.click(text);
    }

    private void newTab(ActivityScenario<MainActivity> scenario) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(a -> assertNull(a.findViewById(R.id.repeater_tab_new)));
        scenario.onActivity(
                a -> {
                    View options = a.findViewById(R.id.repeater_tab_options);
                    assertTrue("Repeater options are not visible", options.isShown());
                    assertTrue(
                            "Repeater options are outside the viewport",
                            options.getGlobalVisibleRect(new android.graphics.Rect()));
                    options.performClick();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        click(
                InstrumentationRegistry.getInstrumentation()
                        .getTargetContext()
                        .getString(R.string.repeater_new_tab));
    }

    private AccessibilityNodeInfo node(String id) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null) {
                var found =
                        root.findAccessibilityNodeInfosByViewId(
                                BuildConfig.APPLICATION_ID + ":id/" + id);
                if (!found.isEmpty()) return found.get(0);
            }
            Thread.sleep(40);
        }
        throw new AssertionError("Missing " + id);
    }

    private void screenshot(String name) throws Exception {
        Thread.sleep(350);
        var b = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            b.recycle();
        }
    }

    @Test
    public void renameImmediatelyResizesTabsForLongerAndShorterLabels() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            String draft = "GET /kept HTTP/1.1\nHost: example.com\n\n";
            String[] id = new String[1];
            int[] widths = new int[4];
            scenario.onActivity(
                    a -> {
                        tool(a);
                        id[0] = session().repeaterTabs().selected().id;
                        ((EditText) a.findViewById(R.id.repeater_raw)).setText(draft);
                    });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Thread.sleep(350);
            scenario.onActivity(
                    a -> widths[0] = a.findViewById(R.id.repeater_session_picker).getWidth());
            String[] labels = {"Authentication checks", "X", "Repeated request check"};
            for (int i = 0; i < labels.length; i++) {
                scenario.onActivity(a -> a.findViewById(R.id.repeater_tab_options).performClick());
                click("Rename tab");
                Bundle args = new Bundle();
                args.putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, labels[i]);
                assertTrue(
                        node("repeater_tab_name")
                                .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
                click("Save");
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                Thread.sleep(350);
                final int index = i;
                scenario.onActivity(
                        a -> {
                            var button =
                                    (com.google.android.material.button.MaterialButton)
                                            a.findViewById(R.id.repeater_session_picker);
                            widths[index + 1] = button.getWidth();
                            assertEquals(labels[index], button.getText().toString());
                            assertEquals(id[0], session().repeaterTabs().selected().id);
                            assertEquals(
                                    draft,
                                    ((EditText) a.findViewById(R.id.repeater_raw))
                                            .getText()
                                            .toString());
                        });
            }
            assertTrue("A longer name expands the tab immediately", widths[1] > widths[0]);
            assertTrue("A shorter name shrinks the tab immediately", widths[2] < widths[1]);
            assertTrue("The same tab can expand again", widths[3] > widths[2]);
        }
    }

    @Test
    public void requestPickerCanRenameAnInactiveRequestWithoutChangingTheCurrentDraft()
            throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            String[] ids = new String[2];
            String draft = "GET /kept HTTP/1.1\nHost: example.com\n\n";
            scenario.onActivity(
                    a -> {
                        tool(a);
                        ids[0] = session().repeaterTabs().selected().id;
                        ((EditText) a.findViewById(R.id.repeater_raw)).setText(draft);
                    });
            newTab(scenario);
            scenario.onActivity(a -> ids[1] = session().repeaterTabs().selected().id);
            RepeaterUi.openSessions(scenario);
            View row = RepeaterUi.row(scenario, ids[0]);
            scenario.onActivity(
                    a -> {
                        ViewGroup group = (ViewGroup) row;
                        group.getChildAt(2).performClick();
                    });
            click("Rename tab");
            var field = node("repeater_tab_name");
            assertTrue(field.isFocused());
            Bundle args = new Bundle();
            args.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Saved request");
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
            click("Save");
            RepeaterUi.closeSessions(scenario);
            scenario.onActivity(a -> assertEquals(ids[1], session().repeaterTabs().selected().id));
            RepeaterUi.select(scenario, ids[0]);
            scenario.onActivity(
                    a -> {
                        assertEquals("Saved request", session().repeaterTabs().selected().label());
                        assertEquals(
                                draft,
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString());
                    });
        }
    }

    @Test
    public void sendActionsTransferCurrentEditsWithoutSending() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            String[] source = {""};
            String draft =
                    "POST /copy HTTP/2\nHost: example.test\nContent-Type: application/json\n\n{\"edited\":true}";
            scenario.onActivity(
                    a -> {
                        tool(a);
                        source[0] = session().repeaterTabs().selected().id;
                        ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                .setText("https://example.test/copy");
                        ((EditText) a.findViewById(R.id.repeater_raw)).setText(draft);
                    });
            long history = session().historyCount;
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(
                    node("repeater_tab_options").performAction(AccessibilityNodeInfo.ACTION_CLICK));
            click("Send to Repeater");
            scenario.onActivity(
                    a -> {
                        var tabs = session().repeaterTabs();
                        assertEquals(2, tabs.entries().size());
                        assertNotEquals(source[0], tabs.selected().id);
                        assertEquals(
                                draft,
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString());
                        assertEquals(draft, tabs.find(source[0]).raw);
                        assertEquals("https://example.test/copy", tabs.selected().url);
                        assertTrue(tabs.selected().responseId.isEmpty());
                        assertFalse(tabs.selected().busy);
                        assertEquals(history, session().historyCount);
                    });
            scenario.recreate();
            scenario.onActivity(
                    a -> {
                        tool(a);
                        assertEquals(2, session().repeaterTabs().entries().size());
                        assertEquals(
                                draft,
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString());
                    });
            scenario.onActivity(
                    a -> {
                        View options = a.findViewById(R.id.repeater_tab_options);
                        assertTrue("Repeater options are not visible", options.isShown());
                        assertTrue(
                                "Repeater options are outside the viewport",
                                options.getGlobalVisibleRect(new android.graphics.Rect()));
                        options.performClick();
                    });
            click("Send to Intruder");
            String owner = session().projectId();
            IntruderStore.Workspace workspace = null;
            for (int i = 0; i < 100; i++) {
                workspace = session().intruder.workspace(owner).get(5, TimeUnit.SECONDS);
                if (!workspace.tabs().isEmpty()) break;
                Thread.sleep(50);
            }
            assertNotNull(workspace);
            assertEquals(1, workspace.tabs().size());
            var sent =
                    session()
                            .intruder
                            .draft(owner, workspace.tabs().get(0).id())
                            .get(5, TimeUnit.SECONDS);
            assertEquals("POST", sent.original().method());
            assertEquals(Protocol.HTTP_2, sent.original().protocol());
            assertEquals("https://example.test/copy", sent.url());
            assertArrayEquals(
                    "{\"edited\":true}".getBytes(StandardCharsets.UTF_8), sent.original().body());
            assertEquals(history, session().historyCount);
        }
    }

    @Test
    public void tabsScrollRenameCloseAndPersistIndependentDrafts() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        tool(a);
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("POST /draft HTTP/1.1\n\nfirst");
                    });
            for (int i = 0; i < 7; i++) newTab(scenario);
            scenario.onActivity(a -> assertEquals(8, session().repeaterTabs().entries().size()));
            screenshot("repeater-tabs-many.png");
            scenario.onActivity(a -> a.findViewById(R.id.repeater_tab_options).performClick());
            click("Rename tab");
            var name = node("repeater_tab_name");
            Bundle args = new Bundle();
            args.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Login check");
            assertTrue(name.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
            click("Save");
            screenshot("repeater-tabs-renamed.png");
            RepeaterUi.select(scenario, session().repeaterTabs().entries().get(0).id);
            scenario.onActivity(
                    a ->
                            assertTrue(
                                    ((EditText) a.findViewById(R.id.repeater_raw))
                                            .getText()
                                            .toString()
                                            .contains("first")));
            RepeaterUi.select(scenario, session().repeaterTabs().entries().get(3).id);
            scenario.onActivity(
                    a -> {
                        assertEquals(
                                "Picker selected a different request",
                                4,
                                session().repeaterTabs().selected().number);
                        assertEquals(
                                List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L),
                                session().repeaterTabs().entries().stream()
                                        .map(e -> e.number)
                                        .toList());
                        a.findViewById(R.id.repeater_tab_options).performClick();
                    });
            screenshot("repeater-tabs-menu.png");
            click("Close tabs above");
            scenario.onActivity(
                    a -> {
                        assertEquals(5, session().repeaterTabs().entries().size());
                        assertEquals(4, session().repeaterTabs().entries().get(0).number);
                        a.findViewById(R.id.repeater_tab_options).performClick();
                    });
            click("Close tabs below");
            scenario.onActivity(a -> assertEquals(1, session().repeaterTabs().entries().size()));
            newTab(scenario);
            scenario.onActivity(
                    a -> {
                        assertEquals(9, session().repeaterTabs().selected().number);
                        a.findViewById(R.id.repeater_tab_options).performClick();
                    });
            click("Close other tabs");
            scenario.recreate();
            scenario.onActivity(
                    a -> {
                        tool(a);
                        assertEquals(1, session().repeaterTabs().entries().size());
                        assertEquals(9, session().repeaterTabs().selected().number);
                        a.findViewById(R.id.repeater_tab_options).performClick();
                    });
            click("Close tab");
            scenario.onActivity(a -> assertEquals(10, session().repeaterTabs().selected().number));
        }
        session().flush().get(10, TimeUnit.SECONDS);
        String owner = session().projectId();
        session().closeProject().get(10, TimeUnit.SECONDS);
        session().openProject(owner).get(10, TimeUnit.SECONDS);
        assertEquals(10, session().repeaterTabs().selected().number);
    }

    @Test
    public void responseReturnsToItsOwnTabAfterSwitchAndRecreation() throws Exception {
        CountDownLatch received = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService io = Executors.newSingleThreadExecutor();
        String[] first = {""};
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
                var scenario = ActivityScenario.launch(MainActivity.class)) {
            Future<?> upstream =
                    io.submit(
                            () -> {
                                try (Socket client = server.accept()) {
                                    readHead(client.getInputStream());
                                    received.countDown();
                                    release.await(10, TimeUnit.SECONDS);
                                    writeResponse(
                                            client.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    "only-first-tab"
                                                            .getBytes(StandardCharsets.UTF_8)),
                                            false);
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                }
                            });
            scenario.onActivity(
                    a -> {
                        tool(a);
                        first[0] = session().repeaterTabs().selected().id;
                        ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                .setText("http://127.0.0.1:" + server.getLocalPort() + "/slow");
                        a.findViewById(R.id.replay_send).performClick();
                    });
            assertTrue(received.await(5, TimeUnit.SECONDS));
            newTab(scenario);
            scenario.onActivity(
                    a -> {
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("GET /second HTTP/1.1\n\n");
                    });
            scenario.recreate();
            release.countDown();
            upstream.get(10, TimeUnit.SECONDS);
            long end = System.currentTimeMillis() + 8000;
            while (session().repeaterTabs().find(first[0]).busy && System.currentTimeMillis() < end)
                Thread.sleep(50);
            scenario.onActivity(
                    a -> {
                        assertFalse(session().repeaterTabs().find(first[0]).busy);
                        assertTrue(
                                session()
                                        .repeaterTabs()
                                        .find(first[0])
                                        .response
                                        .contains("only-first-tab"));
                        assertTrue(session().repeaterTabs().selected().responseId.isEmpty());
                        assertTrue(
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .contains("/second"));
                    });
            RepeaterUi.select(scenario, first[0]);
            Thread.sleep(350);
            screenshot("repeater-tabs-response.png");
            scenario.onActivity(
                    a -> {
                        var value =
                                (android.widget.TextView) a.findViewById(R.id.repeater_response);
                        assertNotNull(value);
                        assertTrue(value.getText().toString().contains("only-first-tab"));
                    });
        } finally {
            release.countDown();
            io.shutdownNow();
        }
    }

    @Test
    public void tabResponseSurvivesHistoryClearAndIsDeletedWhenTabCloses() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "repeater-storage-" + UUID.randomUUID() + ".db";
        var store = new HistoryStore(context, name);
        try {
            var tabs = new RepeaterTabs(Workspace.empty().repeater());
            var entry = tabs.selected();
            entry.responseId = "saved";
            byte[] binary = {0, (byte) 255, 1, 2};
            var response =
                    new Response(
                            200,
                            "OK",
                            List.of(new Header("Content-Type", "application/octet-stream")),
                            binary,
                            Protocol.HTTP_2,
                            List.of(new Header("x-end", "yes")));
            store.saveRepeaterResponse("default", entry.id, response);
            store.saveWorkspace("default", Workspace.empty().withRepeater(tabs.snapshot()));
            store.clear("default");
            store.close();
            store = new HistoryStore(context, name);
            var restored = store.repeaterResponse("default", entry.id);
            assertArrayEquals(binary, restored.body());
            assertEquals(response.trailers(), restored.trailers());
            assertEquals(Protocol.HTTP_2, restored.protocol());
            tabs.close(entry.id, RepeaterTabs.Close.CURRENT);
            store.saveWorkspace("default", Workspace.empty().withRepeater(tabs.snapshot()));
            assertNull(store.repeaterResponse("default", entry.id));
        } finally {
            store.close();
            context.deleteDatabase(name);
            File dir = new File(context.getNoBackupFilesDir(), name + "-bodies");
            if (dir.exists())
                try (var paths = java.nio.file.Files.walk(dir.toPath())) {
                    for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                        java.nio.file.Files.deleteIfExists(path);
                }
        }
    }

    @Test
    public void workspaceRoundTripKeepsBinaryDraftsAndMigratesLegacyWorkspace() throws Exception {
        byte[] binary = {0, 1, 2, (byte) 255};
        var request =
                new Request(
                        "POST",
                        uri("https://example.com/file"),
                        List.of(new Header("Content-Type", "application/octet-stream")),
                        binary,
                        Protocol.HTTP_2,
                        List.of(new Header("x-end", "yes")));
        var tabs = new RepeaterTabs(Workspace.empty().repeater());
        var added = tabs.add(request);
        tabs.rename(added.id, "Binary");
        added.responseId = "saved-response";
        added.responseSelected = true;
        var decoded = Workspace.decode(Workspace.empty().withRepeater(tabs.snapshot()).encode());
        assertEquals(2, decoded.repeater().tabs().size());
        var restored = new RepeaterTabs(decoded.repeater());
        assertEquals("Binary", restored.selected().label());
        assertArrayEquals(binary, restored.selected().original.body());
        assertEquals(request.trailers(), restored.selected().original.trailers());
        assertEquals(Protocol.HTTP_2, restored.selected().original.protocol());
        assertEquals("saved-response", restored.selected().responseId);
        var legacy =
                new org.json.JSONObject(
                        new String(Workspace.empty().encode(), StandardCharsets.UTF_8));
        legacy.remove("repeater");
        legacy.put("raw", "invalid legacy draft");
        var migrated = Workspace.decode(legacy.toString().getBytes(StandardCharsets.UTF_8));
        assertEquals(1, migrated.repeater().tabs().size());
        assertEquals("invalid legacy draft", migrated.repeater().tabs().get(0).raw());
    }

    @Test
    public void separateDestinationFieldsRemainUsableInLandscapeWithTheKeyboard() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        tool(a);
                        a.setRequestedOrientation(
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                    });
            Thread.sleep(700);
            scenario.onActivity(
                    a -> {
                        tool(a);
                        var destination =
                                (RequestDestinationView) a.findViewById(R.id.repeater_url);
                        destination.setText("https://[::1]:8443/old");
                        assertEquals(
                                "[::1]",
                                ((android.widget.TextView) destination.getChildAt(0))
                                        .getText()
                                        .toString());
                        destination.findViewById(R.id.destination_edit).performClick();
                    });
            Thread.sleep(500);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a -> {
                        try {
                            var destination =
                                    (RequestDestinationView) a.findViewById(R.id.repeater_url);
                            var member = RequestDestinationView.class.getDeclaredField("dialog");
                            member.setAccessible(true);
                            var dialog =
                                    (androidx.appcompat.app.AlertDialog) member.get(destination);
                            EditText host = dialog.findViewById(R.id.destination_host),
                                    port = dialog.findViewById(R.id.destination_port);
                            assertEquals("[::1]", host.getText().toString());
                            assertEquals("8443", port.getText().toString());
                            var visible = new android.graphics.Rect();
                            assertTrue(dialog.getButton(-1).getGlobalVisibleRect(visible));
                            assertEquals(dialog.getButton(-1).getHeight(), visible.height());
                            port.setText("8080");
                            port.onEditorAction(
                                    android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                            assertFalse(dialog.isShowing());
                            assertEquals("https://[::1]:8080/", destination.getText());
                            a.setRequestedOrientation(
                                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                        } catch (ReflectiveOperationException e) {
                            throw new RuntimeException(e);
                        }
                    });
        }
    }
}
