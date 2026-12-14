package io.frankheat.gingersnap;

/** Navigate through the public settings categories before exercising an option. */
final class SettingsTestNavigation {
    static void ensure(MainActivity activity, int option) {
        if (activity.findViewById(option) != null) return;
        SettingsView settings = activity.findViewById(R.id.settings_screen);
        while (settings.goBack()) {}
        if (activity.findViewById(option) != null) return;
        if (option == R.id.settings_proxy_port
                || option == R.id.settings_proxy_address
                || option == R.id.settings_proxy_entry
                || option == R.id.settings_proxy_auto_start_entry
                || option == R.id.settings_proxy_auto_start
                || option == R.id.settings_proxy_enabled) settings.showProxySettings();
        else if (option == R.id.settings_app_lock_timeout
                || option == R.id.settings_app_lock_enabled)
            activity.findViewById(R.id.settings_app_lock_entry).performClick();
        else throw new AssertionError("Missing settings destination: " + option);
    }

    static boolean click(MainActivity activity, int option) {
        ensure(activity, option);
        return activity.findViewById(option).performClick();
    }
}
