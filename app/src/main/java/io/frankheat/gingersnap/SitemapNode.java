package io.frankheat.gingersnap;

import java.net.URI;
import java.util.Locale;

/** Encoded path identity preserves slash boundaries, case, and percent-encoded separators. */
record SitemapNode(String origin, String path, boolean branch, long requests) {
    String key() {
        return origin + "\n" + path;
    }

    String label() {
        if (path.isEmpty()) return origin;
        if (path.equals("/")) return "/";
        String trimmed = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        return trimmed.substring(trimmed.lastIndexOf('/') + 1) + (branch ? "/" : "");
    }

    HistoryQuery query() {
        return HistoryQuery.builder().node(origin, path, branch).sitemapOnly().build();
    }

    static String origin(URI uri) {
        String host = uri.getHost();
        if (host == null || uri.getScheme() == null) return "";
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        host = host.toLowerCase(Locale.ROOT);
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
        int port = uri.getPort();
        return scheme
                + "://"
                + host
                + (port < 0
                                || port == 80 && scheme.equals("http")
                                || port == 443 && scheme.equals("https")
                        ? ""
                        : ":" + port);
    }

    // Paths passed as prefixes always end with '/'. A strict range avoids LIKE wildcard semantics.
    static String afterPrefix(String prefix) {
        if (!prefix.endsWith("/"))
            throw new IllegalArgumentException("A directory prefix must end with /");
        return prefix.substring(0, prefix.length() - 1) + "0";
    }
}
