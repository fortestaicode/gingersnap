package io.frankheat.gingersnap;

import android.app.Activity;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import java.util.function.Consumer;
import java.util.function.Supplier;
import static io.frankheat.gingersnap.ToolLayout.Tool;

/** Coordinates the continuous touch shortcut and its native accessibility menu. */
final class QuickToolsController {
    private final Activity activity;
    private final Session session;
    private final AppSettings preferences;
    private final Supplier<Tool> selected;
    private final Consumer<Tool> open;
    private QuickToolsListView overlay;
    private PopupMenu popup;
    private View held, bottomItem, railItem;
    private boolean consuming, multiTouch, disposed;
    private long ownerVersion;

    QuickToolsController(
            Activity activity,
            Session session,
            AppSettings preferences,
            Supplier<Tool> selected,
            Consumer<Tool> open) {
        this.activity = activity;
        this.session = session;
        this.preferences = preferences;
        this.selected = selected;
        this.open = open;
    }

    void install(View navigation, int id) {
        navigation.post(() -> bind(navigation, id));
    }

    void bind(View navigation, int id) {
        if (disposed || navigation == null) return;
        boolean rail = id == R.id.rail_tools;
        View item = navigation.findViewById(id);
        if (item == null || item == (rail ? railItem : bottomItem)) return;
        if (rail) railItem = item;
        else bottomItem = item;
        item.setOnTouchListener(
                (v, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                            && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) held = v;
                    else if (finished(event) && overlay == null) held = null;
                    return false;
                });
        item.setOnLongClickListener(
                v -> {
                    if (multiTouch || disposed || session.projectId().isEmpty()) return false;
                    var accessibility = activity.getSystemService(AccessibilityManager.class);
                    if (held == v && !accessibility.isTouchExplorationEnabled())
                        showGesture(v, rail);
                    else showMenu(v);
                    return true;
                });
        ViewCompat.replaceAccessibilityAction(
                item,
                AccessibilityActionCompat.ACTION_LONG_CLICK,
                activity.getString(R.string.shortcut_choose_tool),
                (v, args) -> {
                    if (disposed || session.projectId().isEmpty()) return false;
                    showMenu(v);
                    return true;
                });
    }

    private void showGesture(View anchor, boolean rail) {
        dismiss();
        long version = session.projectVersion();
        ownerVersion = version;
        consuming = true;
        overlay =
                new QuickToolsListView(
                        activity,
                        anchor,
                        rail,
                        preferences.toolLayout().shown(),
                        selected.get(),
                        tool -> {
                            overlay = null;
                            held = null;
                            if (tool != null && canOpen(version)) open.accept(tool);
                        });
        ((ViewGroup) activity.getWindow().getDecorView())
                .addView(overlay, new ViewGroup.LayoutParams(-1, -1));
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        try {
            anchor.dispatchTouchEvent(cancel);
        } finally {
            cancel.recycle();
        }
        anchor.setPressed(false);
        overlay.open();
    }

    private void showMenu(View anchor) {
        dismiss();
        long version = session.projectVersion();
        ownerVersion = version;
        PopupMenu menu = new PopupMenu(activity, anchor);
        Tool active = selected.get();
        for (Tool tool : preferences.toolLayout().shown())
            menu.getMenu()
                    .add(0, tool.ordinal() + 1, menu.getMenu().size(), tool.label)
                    .setCheckable(true)
                    .setChecked(tool == active);
        menu.getMenu().setGroupCheckable(0, true, true);
        menu.setOnMenuItemClickListener(
                item -> {
                    if (popup == menu && canOpen(version))
                        open.accept(Tool.values()[item.getItemId() - 1]);
                    return true;
                });
        menu.setOnDismissListener(
                dismissed -> {
                    if (popup == dismissed) popup = null;
                });
        popup = menu;
        menu.show();
    }

    private boolean canOpen(long version) {
        return !disposed
                && !activity.isFinishing()
                && !session.changingProject
                && !session.projectId().isEmpty()
                && version == session.projectVersion();
    }

    void projectChanged() {
        if (!canOpen(ownerVersion)) dismiss();
    }

    boolean dismissGesture() {
        if (overlay == null) return false;
        overlay.dismiss();
        return true;
    }

    void dismiss() {
        dismissGesture();
        if (popup != null) popup.dismiss();
    }

    void dispose() {
        disposed = true;
        dismiss();
    }

    boolean beforeTouch(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            dismissGesture();
            held = null;
            consuming = multiTouch = false;
        }
        if (event.getPointerCount() > 1) multiTouch = true;
        if (!consuming) return false;
        if (overlay != null) overlay.gesture(event);
        if (finished(event)) consuming = false;
        afterTouch(event);
        return true;
    }

    void afterTouch(MotionEvent event) {
        if (finished(event)) {
            held = null;
            multiTouch = false;
        }
    }

    private static boolean finished(MotionEvent event) {
        return event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL;
    }
}
