package io.frankheat.gingersnap;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/** Extends the bottom navigation surface through the system gesture/button inset. */
final class NavigationSurface extends ColorDrawable {
    private final View root;
    private final int surface, navigation;
    private final Paint paint = new Paint();
    private int bottom, color;

    NavigationSurface(View root, int surface, int navigation) {
        super(surface);
        this.root = root;
        this.surface = surface;
        this.navigation = navigation;
    }

    void sync(float visible) {
        var insets = ViewCompat.getRootWindowInsets(root);
        int nextBottom =
                insets == null
                        ? 0
                        : insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
        int nextColor =
                ColorUtils.blendARGB(surface, navigation, Math.max(0, Math.min(1, visible)));
        if (nextBottom != bottom || nextColor != color) {
            bottom = nextBottom;
            color = nextColor;
            invalidateSelf();
        }
    }

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);
        if (bottom > 0) {
            paint.setColor(color);
            var bounds = getBounds();
            canvas.drawRect(
                    bounds.left,
                    Math.max(bounds.top, bounds.bottom - bottom),
                    bounds.right,
                    bounds.bottom,
                    paint);
        }
    }
}
