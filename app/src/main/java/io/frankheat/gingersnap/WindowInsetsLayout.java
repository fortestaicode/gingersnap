package io.frankheat.gingersnap;

import android.view.View;
import android.view.Window;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/** The window root owns safe-area/IME padding; Material children must not apply it again. */
final class WindowInsetsLayout {
    static void install(Window window, View root) {
        WindowCompat.setDecorFitsSystemWindows(window, false);
        ViewCompat.setOnApplyWindowInsetsListener(
                root,
                (view, insets) -> {
                    var bars =
                            insets.getInsets(
                                    WindowInsetsCompat.Type.systemBars()
                                            | WindowInsetsCompat.Type.displayCutout());
                    int keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                    view.setPadding(
                            bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard));
                    return WindowInsetsCompat.CONSUMED;
                });
    }

    private WindowInsetsLayout() {}
}
