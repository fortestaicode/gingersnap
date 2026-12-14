package io.frankheat.gingersnap;

import android.content.Context;
import android.content.SharedPreferences;

/** Browser preferences are installation-wide, separate from proxy projects and appearance. */
public final class BrowserPreferences {
    private final SharedPreferences prefs;

    public BrowserPreferences(Context context) {
        prefs =
                context.getApplicationContext()
                        .getSharedPreferences("browser_settings", Context.MODE_PRIVATE);
    }

    public BrowserAddress.Engine searchEngine() {
        try {
            return BrowserAddress.Engine.valueOf(prefs.getString("search_engine", "GOOGLE"));
        } catch (IllegalArgumentException e) {
            return BrowserAddress.Engine.GOOGLE;
        }
    }

    public void setSearchEngine(BrowserAddress.Engine value) {
        prefs.edit().putString("search_engine", value.name()).apply();
    }

    public boolean consolePreserveLog() {
        return prefs.getBoolean("console_preserve_log", false);
    }

    public void setConsolePreserveLog(boolean value) {
        prefs.edit().putBoolean("console_preserve_log", value).apply();
    }

    public boolean consoleAutocomplete() {
        return prefs.getBoolean("console_autocomplete", true);
    }

    public void setConsoleAutocomplete(boolean value) {
        prefs.edit().putBoolean("console_autocomplete", value).apply();
    }

    public boolean disableCache() {
        return prefs.getBoolean("disable_http_cache", false);
    }

    public void setDisableCache(boolean value) {
        prefs.edit().putBoolean("disable_http_cache", value).apply();
    }

    public boolean saveHistory() {
        return prefs.getBoolean("save_history", true);
    }

    public void setSaveHistory(boolean value) {
        prefs.edit().putBoolean("save_history", value).apply();
    }

    public String userAgent() {
        return prefs.getString("user_agent", "");
    }

    public void setUserAgent(String value) {
        if (value == null) value = "";
        value = value.trim();
        if (value.length() > 512 || value.chars().anyMatch(c -> c < 32 || c > 126))
            throw new IllegalArgumentException("Use up to 512 printable ASCII characters.");
        prefs.edit().putString("user_agent", value).apply();
    }
}
