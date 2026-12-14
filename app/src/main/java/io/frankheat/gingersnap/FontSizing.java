package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.Configuration;
import android.util.TypedValue;
import android.widget.TextView;

/** Per-Activity UI scaling; HTTP text uses the system's sp conversion independently of UI scale. */
final class FontSizing {
    private FontSizing() {}

    static Context uiContext(Context base) {
        int percent = new AppSettings(base).uiFontPercent();
        if (percent == AppSettings.DEFAULT_UI_FONT_PERCENT) return base;
        // Override only fontScale; copying screen dimensions pins them across rotation.
        Configuration configuration = new Configuration();
        configuration.fontScale = base.getResources().getConfiguration().fontScale * percent / 100f;
        return base.createConfigurationContext(configuration);
    }

    static float editorPixels(Context context, int size) {
        // applyDimension also supports Android 14+'s nonlinear font scaling.
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                size,
                context.getApplicationContext().getResources().getDisplayMetrics());
    }

    static void applyEditor(TextView view) {
        // HTTP code uses advance widths. Android 15 bounds-based layout can rescan an
        // entire minified paragraph for every wrapped line, causing quadratic work.
        if (android.os.Build.VERSION.SDK_INT >= 35) view.setUseBoundsForWidth(false);
        view.setTypeface(AppFonts.editor(view.getContext()));
        view.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                editorPixels(
                        view.getContext(), new AppSettings(view.getContext()).editorFontSize()));
    }

    static float uiPreviewPixels(Context context, int percent) {
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.fontScale =
                context.getApplicationContext().getResources().getConfiguration().fontScale
                        * percent
                        / 100f;
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                16,
                context.createConfigurationContext(configuration)
                        .getResources()
                        .getDisplayMetrics());
    }
}
