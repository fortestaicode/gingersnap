package io.frankheat.gingersnap;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.Locale;

/** Resolves a user submission; never fetches suggestions or opens external URL schemes. */
public final class BrowserAddress {
    public enum Engine {
        DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q="),
        GOOGLE("Google", "https://www.google.com/search?q="),
        BING("Bing", "https://www.bing.com/search?q=");
        public final String label;
        private final String prefix;

        Engine(String label, String prefix) {
            this.label = label;
            this.prefix = prefix;
        }

        public String search(String query) {
            try {
                return prefix + URLEncoder.encode(query, "UTF-8");
            } catch (java.io.UnsupportedEncodingException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }

    private BrowserAddress() {}

    public static String resolve(String input, Engine engine) throws IOException {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty()) throw new IOException("Enter a web address or search terms.");
        if (value.matches("(?is)^https?://.*")) {
            HttpCodec.uri(withoutFragment(value));
            return value;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (value.contains("://")
                || lower.matches("^(javascript|data|file|content|intent|about|mailto|tel):.*"))
            throw new IOException("This browser supports HTTP and HTTPS URLs.");
        boolean spaces = value.codePoints().anyMatch(Character::isWhitespace);
        String authority = value.split("[/?#]", 2)[0];
        // Domains, IP addresses and localhost can omit the scheme. Ordinary words become a search.
        boolean host =
                authority.equalsIgnoreCase("localhost")
                        || authority.toLowerCase(Locale.ROOT).startsWith("localhost:")
                        || authority.startsWith("[")
                        || authority.matches("[^@\\s:]+\\.[^@\\s:]+(?::[0-9]+)?")
                        || authority.matches("[^@\\s:]+:[0-9]+");
        if (!spaces && host) {
            String url = "https://" + value;
            HttpCodec.uri(withoutFragment(url));
            return url;
        }
        return engine.search(value);
    }

    static String withoutFragment(String url) {
        int hash = url.indexOf('#');
        return hash < 0 ? url : url.substring(0, hash);
    }

    static boolean valid(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            HttpCodec.uri(withoutFragment(url));
            return true;
        } catch (IOException invalid) {
            return false;
        }
    }

    static boolean sameDocument(String current, String target) {
        if (current == null || target == null) return false;
        String page = withoutFragment(current);
        String resource = withoutFragment(target);
        if (page.equals(resource)) return true;

        // WebView can report a canonical URL before onPageStarted updates the typed address.
        try {
            var a = HttpCodec.uri(page);
            var b = HttpCodec.uri(resource);
            return a.getScheme().equalsIgnoreCase(b.getScheme())
                    && a.getHost().equalsIgnoreCase(b.getHost())
                    && effectivePort(a) == effectivePort(b)
                    && HttpCodec.target(a).equals(HttpCodec.target(b));
        } catch (IOException invalid) {
            return false;
        }
    }

    private static int effectivePort(java.net.URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
