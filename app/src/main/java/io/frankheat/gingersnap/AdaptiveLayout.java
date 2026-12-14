package io.frankheat.gingersnap;

import android.content.Context;

/** Window-based breakpoints for message panes, navigation and readable forms. */
final class AdaptiveLayout {
    private AdaptiveLayout() {}

    static boolean expanded(Context context) {
        var config = context.getResources().getConfiguration();
        return config.screenWidthDp >= 840 && config.screenHeightDp >= 480;
    }

    static boolean useRail(Context context) {
        var c = context.getResources().getConfiguration();
        return expanded(context)
                || c.screenWidthDp >= 600
                        && c.screenWidthDp > c.screenHeightDp
                        && c.screenHeightDp >= 280;
    }

    /** Keep forms and reading lists comfortable without constraining message editors. */
    static void readable(android.widget.LinearLayout parent, android.view.View child) {
        parent.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    int width =
                            Math.min(
                                    r - l - parent.getPaddingLeft() - parent.getPaddingRight(),
                                    Math.round(
                                            840
                                                    * parent.getResources()
                                                            .getDisplayMetrics()
                                                            .density));
                    var params = (android.widget.LinearLayout.LayoutParams) child.getLayoutParams();
                    if (width > 0 && params.width != width) {
                        params.width = width;
                        params.gravity = android.view.Gravity.CENTER_HORIZONTAL;
                        child.setLayoutParams(params);
                    }
                });
    }
}
