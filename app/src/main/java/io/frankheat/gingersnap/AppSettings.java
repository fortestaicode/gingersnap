package io.frankheat.gingersnap;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.appcompat.app.AppCompatDelegate;

/** Central, typed preference store. Add future app settings here, independently of the UI. */
public final class AppSettings {
    public enum UiFont {
        ROBOTO("Roboto", R.font.roboto_family, R.style.ThemeOverlay_Gingersnap_Font_Roboto),
        INTER("Inter", R.font.inter_family, R.style.ThemeOverlay_Gingersnap_Font_Inter),
        MANROPE("Manrope", R.font.manrope_family, R.style.ThemeOverlay_Gingersnap_Font_Manrope);
        public final String label;
        public final int resource, overlay;

        UiFont(String label, int resource, int overlay) {
            this.label = label;
            this.resource = resource;
            this.overlay = overlay;
        }
    }

    public enum EditorFont {
        ROBOTO_MONO("Roboto Mono", R.font.robotomono_family),
        JETBRAINS_MONO("JetBrains Mono", R.font.jetbrainsmono_family),
        IBM_PLEX_MONO("IBM Plex Mono", R.font.ibmplexmono);
        public final String label;
        public final int resource;

        EditorFont(String label, int resource) {
            this.label = label;
            this.resource = resource;
        }
    }

    public enum EditorWeight {
        REGULAR(R.string.settings_weight_regular, 400),
        MEDIUM(R.string.settings_weight_medium, 500),
        BOLD(R.string.settings_weight_bold, 700);
        public final int label, weight;

        EditorWeight(int label, int weight) {
            this.label = label;
            this.weight = weight;
        }
    }

    public EditorWeight editorWeight() {
        try {
            return EditorWeight.valueOf(
                    preferences.getString("editor_font_weight", EditorWeight.REGULAR.name()));
        } catch (IllegalArgumentException | ClassCastException | NullPointerException e) {
            return EditorWeight.REGULAR;
        }
    }

    public void setEditorWeight(EditorWeight weight) {
        preferences
                .edit()
                .putString("editor_font_weight", java.util.Objects.requireNonNull(weight).name())
                .apply();
    }

    public UiFont uiFont() {
        try {
            return UiFont.valueOf(preferences.getString("ui_font", UiFont.ROBOTO.name()));
        } catch (IllegalArgumentException | NullPointerException e) {
            return UiFont.ROBOTO;
        }
    }

    public EditorFont editorFont() {
        try {
            return EditorFont.valueOf(
                    preferences.getString("editor_font", EditorFont.ROBOTO_MONO.name()));
        } catch (IllegalArgumentException | NullPointerException e) {
            return EditorFont.ROBOTO_MONO;
        }
    }

    public void setUiFont(UiFont font) {
        preferences
                .edit()
                .putString("ui_font", java.util.Objects.requireNonNull(font).name())
                .apply();
    }

    public void setEditorFont(EditorFont font) {
        preferences
                .edit()
                .putString("editor_font", java.util.Objects.requireNonNull(font).name())
                .apply();
    }

    public enum MessageTheme {
        GITHUB(R.string.settings_syntax_github),
        PLAIN(R.string.settings_syntax_plain);
        public final int label;

        MessageTheme(int label) {
            this.label = label;
        }
    }

    public static final int DEFAULT_UI_FONT_PERCENT = 100,
            MIN_UI_FONT_PERCENT = 80,
            MAX_UI_FONT_PERCENT = 150;
    public static final int DEFAULT_EDITOR_FONT_SIZE = 13,
            MIN_EDITOR_FONT_SIZE = 8,
            MAX_EDITOR_FONT_SIZE = 24;
    public static final int DEFAULT_PROXY_PORT = BuildConfig.PROXY_PORT;
    private final SharedPreferences preferences;

    public int uiFontPercent() {
        return normalizeUiFont(preferences.getInt("ui_font_percent", DEFAULT_UI_FONT_PERCENT));
    }

    public int editorFontSize() {
        return normalizeEditorFont(
                preferences.getInt("editor_font_size", DEFAULT_EDITOR_FONT_SIZE));
    }

    private static int normalizeUiFont(int value) {
        int bounded = Math.max(MIN_UI_FONT_PERCENT, Math.min(MAX_UI_FONT_PERCENT, value));
        return Math.round(bounded / 5f) * 5;
    }

    private static int normalizeEditorFont(int value) {
        return Math.max(MIN_EDITOR_FONT_SIZE, Math.min(MAX_EDITOR_FONT_SIZE, value));
    }

    public void setFontSizes(int uiPercent, int editorSize) {
        preferences
                .edit()
                .putInt("ui_font_percent", normalizeUiFont(uiPercent))
                .putInt("editor_font_size", normalizeEditorFont(editorSize))
                .apply();
    }

    public InterceptPolicy interceptPolicy() {
        return new InterceptPolicy(
                preferences.getBoolean("intercept_requests", true),
                preferences.getBoolean("intercept_responses", false),
                "");
    }

    public void setInterceptPolicy(InterceptPolicy policy) {
        preferences
                .edit()
                .putBoolean("intercept_requests", policy.requests())
                .putBoolean("intercept_responses", policy.responses())
                .apply();
    }

    NetworkTimeouts networkTimeouts(boolean tool) {
        if (tool && !preferences.getBoolean("network_tools_override", false))
            return networkTimeouts(false);
        String prefix = tool ? "network_tools_" : "network_proxy_";
        try {
            return new NetworkTimeouts(
                    preferences.getInt(prefix + "connect", NetworkTimeouts.DEFAULT.connect()),
                    preferences.getInt(prefix + "read", NetworkTimeouts.DEFAULT.read()));
        } catch (IllegalArgumentException | ClassCastException invalid) {
            return NetworkTimeouts.DEFAULT;
        }
    }

    boolean networkToolsOverride() {
        return preferences.getBoolean("network_tools_override", false);
    }

    void applyNetworkTimeouts() {
        NetworkTimeouts.proxy = networkTimeouts(false);
        NetworkTimeouts.tools = networkTimeouts(true);
    }

    void saveNetworkTimeouts(NetworkTimeouts proxy, boolean override, NetworkTimeouts tools) {
        if (!preferences
                .edit()
                .putInt("network_proxy_connect", proxy.connect())
                .putInt("network_proxy_read", proxy.read())
                .putBoolean("network_tools_override", override)
                .putInt("network_tools_connect", tools.connect())
                .putInt("network_tools_read", tools.read())
                .commit()) throw new IllegalStateException("Cannot save network settings");
        applyNetworkTimeouts();
    }

    public boolean proxyAutoStart() {
        return preferences.getBoolean("proxy_auto_start", true);
    }

    public void setProxyAutoStart(boolean enabled) {
        preferences.edit().putBoolean("proxy_auto_start", enabled).apply();
    }

    public boolean proxyEnabled() {
        return preferences.getBoolean("proxy_enabled", true);
    }

    public void setProxyEnabled(boolean enabled) {
        preferences.edit().putBoolean("proxy_enabled", enabled).apply();
    }

    public int proxyPort() {
        int port = preferences.getInt("proxy_port", DEFAULT_PROXY_PORT);
        return port >= 1 && port <= 65535 ? port : DEFAULT_PROXY_PORT;
    }

    public String proxyListenAddress() {
        try {
            return ProxyListenAddress.validate(
                    preferences.getString("proxy_listen_address", ProxyListenAddress.LOCAL));
        } catch (IllegalArgumentException | ClassCastException e) {
            return ProxyListenAddress.LOCAL;
        }
    }

    public void setProxyListenAddress(String address) {
        preferences
                .edit()
                .putString("proxy_listen_address", ProxyListenAddress.validate(address))
                .apply();
    }

    public void setProxyPort(int port) {
        if (port < 1 || port > 65535)
            throw new IllegalArgumentException("Use a port between 1 and 65535");
        preferences.edit().putInt("proxy_port", port).apply();
    }

    public AppSettings(Context context) {
        this(context, "settings");
    }

    AppSettings(Context context, String storeName) {
        preferences =
                context.getApplicationContext()
                        .getSharedPreferences(storeName, Context.MODE_PRIVATE);
    }

    HistoryQuery historyQuery() {
        return HistoryPreferences.decode(preferences.getString("history_query_options", ""));
    }

    void setHistoryQuery(HistoryQuery query) {
        preferences
                .edit()
                .putString("history_query_options", HistoryPreferences.encode(query))
                .apply();
    }

    public ToolLayout toolLayout() {
        java.util.List<ToolLayout.Tool> order = new java.util.ArrayList<>();
        java.util.Set<ToolLayout.Tool> visible = java.util.EnumSet.noneOf(ToolLayout.Tool.class);
        try {
            String saved = preferences.getString("tools_order", "");
            for (String name : saved.split(","))
                try {
                    order.add(ToolLayout.Tool.valueOf(name));
                } catch (IllegalArgumentException ignored) {
                }
            java.util.Set<String> selected = preferences.getStringSet("tools_visible", null);
            if (selected == null) visible.addAll(java.util.List.of(ToolLayout.Tool.values()));
            else
                for (String name : selected)
                    try {
                        visible.add(ToolLayout.Tool.valueOf(name));
                    } catch (IllegalArgumentException ignored) {
                    }
        } catch (ClassCastException | NullPointerException invalid) {
            return ToolLayout.defaults();
        }
        for (var tool : ToolLayout.Tool.values()) if (!order.contains(tool)) visible.add(tool);
        return new ToolLayout(order, visible);
    }

    public void setToolLayout(ToolLayout layout) {
        preferences
                .edit()
                .putString(
                        "tools_order",
                        String.join(",", layout.order().stream().map(Enum::name).toList()))
                .putStringSet(
                        "tools_visible",
                        layout.visible().stream()
                                .map(Enum::name)
                                .collect(java.util.stream.Collectors.toSet()))
                .apply();
    }

    public int themeMode() {
        int value = preferences.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        return value == AppCompatDelegate.MODE_NIGHT_NO || value == AppCompatDelegate.MODE_NIGHT_YES
                ? value
                : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    }

    public void setThemeMode(int value) {
        preferences.edit().putInt("theme_mode", value).apply();
    }

    public MessageTheme messageTheme() {
        try {
            String stored = preferences.getString("message_theme", MessageTheme.GITHUB.name());
            if ("ADAPTIVE".equals(stored) || "MONOKAI".equals(stored)) return MessageTheme.GITHUB;
            return MessageTheme.valueOf(stored);
        } catch (IllegalArgumentException e) {
            return MessageTheme.GITHUB;
        }
    }

    public void setMessageTheme(MessageTheme value) {
        preferences.edit().putString("message_theme", value.name()).apply();
    }

    public java.util.Set<HistoryCardLayout.Field> historyFields() {
        java.util.Set<String> saved = preferences.getStringSet("history_card_fields", null);
        if (saved == null) return HistoryCardLayout.defaults();
        java.util.EnumSet<HistoryCardLayout.Field> fields =
                java.util.EnumSet.noneOf(HistoryCardLayout.Field.class);
        for (String name : saved)
            try {
                fields.add(HistoryCardLayout.Field.valueOf(name));
            } catch (IllegalArgumentException ignored) {
            }
        // Date was always visible before it became configurable.
        if (!preferences.getBoolean("history_card_date_configured", false) || fields.isEmpty())
            fields.add(HistoryCardLayout.Field.DATE);
        return fields;
    }

    public void setHistoryFields(java.util.Set<HistoryCardLayout.Field> fields) {
        if (fields.isEmpty()) throw new IllegalArgumentException("Select at least one field");
        java.util.Set<String> names = new java.util.HashSet<>();
        for (var field : fields) names.add(field.name());
        preferences
                .edit()
                .putStringSet("history_card_fields", names)
                .putBoolean("history_card_date_configured", true)
                .apply();
    }

    public void resetHistoryFields() {
        preferences
                .edit()
                .remove("history_card_fields")
                .remove("history_card_date_configured")
                .apply();
    }
}
