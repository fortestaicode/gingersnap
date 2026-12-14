package io.frankheat.gingersnap;

import android.content.Context;
import android.content.Intent;

/** Notifications resume the same task and WebView, including after a background round trip. */
final class AppNavigation {
    private AppNavigation() {}

    static Intent open(Context context) {
        return new Intent(context, MainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }
}
