package io.frankheat.gingersnap;

import java.util.*;

/** Small, immutable project snapshot. Never contains a WebView, bitmap, DOM, or live connection. */
public record BrowserState(List<Tab> tabs, String selected) {
    public static final int MAX_TABS = 32;

    public record Tab(String id, String url, String title, boolean hasPage, boolean desktop) {
        public Tab(String id, String url, String title, boolean hasPage) {
            this(id, url, title, hasPage, false);
        }
    }

    public BrowserState {
        LinkedHashMap<String, Tab> unique = new LinkedHashMap<>();
        if (tabs != null)
            for (Tab tab : tabs) {
                if (tab == null
                        || tab.id() == null
                        || tab.id().isEmpty()
                        || unique.size() >= MAX_TABS) continue;
                String url = tab.url() == null ? "" : tab.url();
                if (url.length() > 8192
                        || !(url.isEmpty()
                                || url.equals("about:blank")
                                || url.matches("(?i)^https?://.*"))) url = "";
                String title = tab.title() == null ? "" : tab.title();
                if (title.length() > 160) title = title.substring(0, 160);
                unique.putIfAbsent(
                        tab.id(),
                        new Tab(
                                tab.id(),
                                url,
                                title,
                                tab.hasPage() && !url.isEmpty(),
                                tab.desktop()));
            }
        if (unique.isEmpty()) {
            Tab tab = new Tab(UUID.randomUUID().toString(), "", "", false);
            unique.put(tab.id(), tab);
        }
        tabs = List.copyOf(unique.values());
        if (!unique.containsKey(selected)) selected = tabs.get(0).id();
    }

    public static BrowserState blank() {
        return new BrowserState(List.of(), "");
    }

    public static BrowserState legacy(String address) {
        String id = UUID.randomUUID().toString();
        return new BrowserState(List.of(new Tab(id, address, "", false)), id);
    }
}
