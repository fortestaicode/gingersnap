package io.frankheat.gingersnap;

import java.io.IOException;
import java.net.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Transfer-local cookies. Each origin has its own jar, preserving cross-origin credential isolation. */
final class DownloadCookies {
    private final Map<String, CookieManager> jars = new HashMap<>();

    DownloadCookies(URI initial, String header) throws IOException {
        // Browser cookie headers do not expose attributes. Root-path seeding preserves the
        // existing same-origin forwarding behavior; received Set-Cookie attributes remain scoped.
        if (header != null && !header.isBlank())
            receive(
                    initial,
                    Arrays.stream(header.split(";"))
                            .map(String::trim)
                            .filter(pair -> pair.indexOf('=') > 0 && !pair.startsWith("$"))
                            .map(pair -> new Header("Set-Cookie", pair + "; Path=/"))
                            .toList());
    }

    void receive(URI uri, List<Header> headers) throws IOException {
        List<String> values =
                headers.stream()
                        .filter(h -> h.name().equalsIgnoreCase("Set-Cookie"))
                        .map(Header::value)
                        .toList();
        if (values.isEmpty()) return;
        CookieManager jar =
                jars.computeIfAbsent(
                        origin(uri),
                        key -> new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER));
        jar.put(uri, Map.of("Set-Cookie", values));
        // HTTP browser requests use name=value pairs, without obsolete $Version/$Path metadata.
        for (HttpCookie cookie : jar.getCookieStore().getCookies()) cookie.setVersion(0);
    }

    String header(URI uri) throws IOException {
        CookieManager jar = jars.get(origin(uri));
        if (jar == null) return "";
        // Some CookieManager implementations accept /private-other for Path=/private.
        // Enforce the RFC path boundary explicitly and serialize only cookies valid here.
        String path =
                uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        List<HttpCookie> cookies = new ArrayList<>();
        for (HttpCookie cookie : jar.getCookieStore().get(uri))
            if (!cookie.hasExpired()
                    && (!cookie.getSecure() || uri.getScheme().equalsIgnoreCase("https"))
                    && pathMatches(path, cookie.getPath())) cookies.add(cookie);
        cookies.sort(
                Comparator.comparingInt(
                                (HttpCookie cookie) ->
                                        Objects.toString(cookie.getPath(), "/").length())
                        .reversed());
        return String.join("; ", cookies.stream().map(HttpCookie::toString).toList());
    }

    private static boolean pathMatches(String path, String cookiePath) {
        if (cookiePath == null || cookiePath.isEmpty()) cookiePath = "/";
        return path.equals(cookiePath)
                || path.startsWith(cookiePath)
                        && (cookiePath.endsWith("/")
                                || path.length() > cookiePath.length()
                                        && path.charAt(cookiePath.length()) == '/');
    }

    private static String origin(URI uri) {
        return uri.getScheme().toLowerCase(Locale.ROOT)
                + "://"
                + uri.getHost().toLowerCase(Locale.ROOT)
                + ":"
                + RequestEndpoint.port(uri);
    }
}
