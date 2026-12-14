package io.frankheat.gingersnap;

import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Exercise the request picker and floating menu rather than hidden message controls. */
@android.annotation.TargetApi(29)
final class RepeaterUi {
    static void options(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(a -> a.findViewById(R.id.repeater_tab_options).performClick());
    }

    static void options(ActivityScenario<MainActivity> scenario, int id) {
        scenario.onActivity(
                a -> {
                    for (View root :
                            android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        View target = root.findViewById(id);
                        if (target != null && target.isShown()) {
                            target.performClick();
                            return;
                        }
                    }
                    fail("No visible options: " + id);
                });
    }

    static void clickPrefix(String prefix) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null)
                for (var node : root.findAccessibilityNodeInfosByText(prefix)) {
                    String label = Objects.toString(node.getText(), "");
                    if (label.startsWith(prefix)) {
                        click(label);
                        return;
                    }
                }
            Thread.sleep(40);
        }
        fail("No menu entry: " + prefix);
    }

    static void mode(ActivityScenario<MainActivity> scenario, int id, String label)
            throws Exception {
        options(scenario, id);
        clickPrefix("View mode: ");
        click(label);
    }

    static void pending(ActivityScenario<MainActivity> scenario, int index) throws Exception {
        options(scenario, R.id.intercept_queue_picker);
        clickPrefix(index + " · ");
    }

    static void click(String label) throws Exception {
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null) {
                for (var node : root.findAccessibilityNodeInfosByText(label)) {
                    if (!label.contentEquals(Objects.toString(node.getText(), ""))) continue;
                    if (clickPopupRow(label)) return;
                    for (var parent = node; parent != null; parent = parent.getParent())
                        if (parent.isClickable()
                                && parent.isEnabled()
                                && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                            return;
                        }
                }
                scroll(root);
            }
            Thread.sleep(160);
        }
        throw new AssertionError("Missing action: " + label);
    }

    private static boolean clickPopupRow(String label) {
        if (android.os.Build.VERSION.SDK_INT < 29) return false;
        var clicked = new java.util.concurrent.atomic.AtomicBoolean();
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            for (View root :
                                    android.view.inspector.WindowInspector.getGlobalWindowViews())
                                if (root.hasWindowFocus() && clickPopupRow(root, label)) {
                                    clicked.set(true);
                                    break;
                                }
                        });
        return clicked.get();
    }

    private static boolean clickPopupRow(View view, String label) {
        if (view instanceof TextView text
                && text.isShown()
                && label.contentEquals(text.getText())) {
            for (var parent = view.getParent(); parent instanceof View; parent = parent.getParent())
                if (parent instanceof ListView list) {
                    int position = list.getPositionForView(view);
                    if (position != android.widget.AdapterView.INVALID_POSITION
                            && list.getAdapter().isEnabled(position)) {
                        View row = list.getChildAt(position - list.getFirstVisiblePosition());
                        return list.performItemClick(
                                row, position, list.getAdapter().getItemId(position));
                    }
                    return false;
                }
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                if (clickPopupRow(group.getChildAt(i), label)) return true;
        return false;
    }

    private static boolean scroll(AccessibilityNodeInfo node) {
        if (Objects.toString(node.getClassName(), "").contains("ListView")
                && node.isScrollable()
                && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child != null && scroll(child)) return true;
        }
        return false;
    }

    static void mode(ActivityScenario<MainActivity> scenario, String mode) throws Exception {
        AtomicReference<String> label = new AtomicReference<>();
        scenario.onActivity(
                a ->
                        label.set(
                                a.getString(
                                        R.string.repeater_view_mode,
                                        workspace(a).currentMode().label)));
        options(scenario);
        click(label.get());
        click(mode);
    }

    static ToolMessageWorkspace workspace(MainActivity a) {
        View view = a.findViewById(R.id.repeater_raw);
        while (!(view instanceof ToolMessageWorkspace)) view = (View) view.getParent();
        return (ToolMessageWorkspace) view;
    }

    static RecyclerView list() {
        for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            RecyclerView list = root.findViewById(R.id.repeater_sessions_list);
            if (list != null && list.isShown() && root.hasWindowFocus()) return list;
        }
        return null;
    }

    static void openSessions(ActivityScenario<MainActivity> scenario) throws Exception {
        scenario.onActivity(a -> a.findViewById(R.id.repeater_session_picker).performClick());
        long end = System.currentTimeMillis() + 5000;
        AtomicReference<Boolean> ready = new AtomicReference<>(false);
        do {
            scenario.onActivity(a -> ready.set(list() != null && list().getChildCount() > 0));
            if (ready.get()) return;
            Thread.sleep(40);
        } while (System.currentTimeMillis() < end);
        fail("No request picker");
    }

    static View row(ActivityScenario<MainActivity> scenario, String id) throws Exception {
        var value = new AtomicReference<View>();
        scenario.onActivity(
                a -> {
                    int index =
                            Session.get(a)
                                    .repeaterTabs()
                                    .entries()
                                    .indexOf(Session.get(a).repeaterTabs().find(id));
                    list().scrollToPosition(index);
                });
        long end = System.currentTimeMillis() + 5000;
        do {
            scenario.onActivity(
                    a -> {
                        RecyclerView list = list();
                        for (int i = 0; i < list.getChildCount(); i++)
                            if (id.equals(list.getChildAt(i).getTag()))
                                value.set(list.getChildAt(i));
                    });
            if (value.get() != null) return value.get();
            Thread.sleep(40);
        } while (System.currentTimeMillis() < end);
        throw new AssertionError("Missing request: " + id);
    }

    static void select(ActivityScenario<MainActivity> scenario, String id) throws Exception {
        openSessions(scenario);
        var clicked = new java.util.concurrent.atomic.AtomicBoolean();
        long end = System.currentTimeMillis() + 5000;
        while (!clicked.get() && System.currentTimeMillis() < end) {
            row(scenario, id);
            scenario.onActivity(
                    a -> {
                        View target = list().findViewWithTag(id);
                        if (target != null && target.isShown()) {
                            target.performClick();
                            clicked.set(true);
                        }
                    });
        }
        assertTrue("Request disappeared before selection: " + id, clicked.get());
    }

    static void closeSessions(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(
                a -> {
                    for (View root :
                            android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        View sheet = root.findViewById(R.id.repeater_sessions_sheet);
                        if (sheet != null && sheet.isShown()) {
                            ViewGroup group = (ViewGroup) sheet;
                            ViewGroup toolbar = (ViewGroup) group.getChildAt(0);
                            for (int i = 0; i < toolbar.getChildCount(); i++)
                                if ("Close"
                                        .contentEquals(
                                                Objects.toString(
                                                        toolbar.getChildAt(i)
                                                                .getContentDescription(),
                                                        ""))) {
                                    toolbar.getChildAt(i).performClick();
                                    return;
                                }
                        }
                    }
                });
    }
}
