package io.frankheat.gingersnap;

import android.content.Context;
import android.content.SharedPreferences;

/** Installation-wide editor behavior, independent of browser and project state. */
final class EditorPreferences {
    private final SharedPreferences prefs;

    EditorPreferences(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("settings", 0);
    }

    boolean wrap() {
        return prefs.getBoolean("editor_wrap", true);
    }

    boolean numbers() {
        return prefs.getBoolean("editor_numbers", true);
    }

    boolean json() {
        return prefs.getBoolean("editor_json", true);
    }

    int indent() {
        return prefs.getInt("editor_indent", 2) == 4 ? 4 : 2;
    }

    void save(boolean wrap, boolean numbers, boolean json, int indent) {
        if (indent != 2 && indent != 4) throw new IllegalArgumentException("Choose 2 or 4 spaces");
        if (!prefs.edit()
                .putBoolean("editor_wrap", wrap)
                .putBoolean("editor_numbers", numbers)
                .putBoolean("editor_json", json)
                .putInt("editor_indent", indent)
                .commit()) throw new IllegalStateException("Cannot save editor settings");
    }
}
