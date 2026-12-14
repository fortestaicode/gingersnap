package io.frankheat.gingersnap;

import android.view.WindowManager;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/** Single-field dialogs are immediately ready for typing. */
final class InputDialogs {
    private InputDialogs() {}

    static void dismiss(AlertDialog dialog, EditText input) {
        new WindowInsetsControllerCompat(dialog.getWindow(), input)
                .hide(WindowInsetsCompat.Type.ime());
        input.clearFocus();
        dialog.dismiss();
    }

    static void show(AlertDialog dialog, EditText input) {
        input.requestFocus();
        dialog.getWindow()
                .setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        input.requestFocus();
        input.selectAll();
        input.post(
                () -> {
                    if (dialog.isShowing() && input.hasFocus()) {
                        new WindowInsetsControllerCompat(dialog.getWindow(), input)
                                .show(WindowInsetsCompat.Type.ime());
                    }
                });
    }
}
