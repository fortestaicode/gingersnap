package io.frankheat.gingersnap;

import android.view.*;
import androidx.appcompat.widget.PopupMenu;
import java.util.function.Consumer;

/** Identical reading commands across captured messages, Intercept and Repeater. */
final class EditorMenu {
    private EditorMenu() {}

    /** Align to the inset action's end edge rather than overflowing toward the screen edge. */
    static PopupMenu popup(View anchor) {
        return new PopupMenu(anchor.getContext(), anchor, Gravity.END);
    }

    static void afterPopup(View view, Runnable action) {
        view.post(
                () -> {
                    if (view.hasWindowFocus()) {
                        if (view.isShown()) action.run();
                    } else
                        view.getViewTreeObserver()
                                .addOnWindowFocusChangeListener(
                                        new android.view.ViewTreeObserver
                                                .OnWindowFocusChangeListener() {
                                            public void onWindowFocusChanged(boolean focused) {
                                                if (focused) {
                                                    view.getViewTreeObserver()
                                                            .removeOnWindowFocusChangeListener(
                                                                    this);
                                                    if (view.isShown()) action.run();
                                                }
                                            }
                                        });
                });
    }

    static void reading(
            android.content.Context context,
            PopupMenu popup,
            HttpMessageDocument.Mode selected,
            Consumer<HttpMessageDocument.Mode> choose,
            Runnable find,
            boolean available) {
        var menu = popup.getMenu();
        androidx.core.view.MenuCompat.setGroupDividerEnabled(menu, true);
        menu.add(0, R.id.message_find_button, 0, R.string.message_find)
                .setEnabled(available)
                .setOnMenuItemClickListener(
                        item -> {
                            find.run();
                            return true;
                        });
        var modes =
                menu.addSubMenu(
                        0,
                        View.generateViewId(),
                        1,
                        context.getString(R.string.repeater_view_mode, selected.label));
        modes.getItem().setEnabled(available);
        for (var mode : HttpMessageDocument.Mode.values())
            modes.add(0, View.generateViewId(), mode.ordinal(), mode.label)
                    .setCheckable(true)
                    .setChecked(mode == selected)
                    .setOnMenuItemClickListener(
                            item -> {
                                choose.accept(mode);
                                return true;
                            });
        modes.setGroupCheckable(0, true, true);
    }
}
