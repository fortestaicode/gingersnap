package io.frankheat.gingersnap;

import java.net.URI;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** One explicit redirect hop, based on the request that produced the selected response. */
final class RepeaterRedirect {
    static Request follow(Request sent, Response response) {
        if (sent == null
                || response == null
                || !Set.of(301, 302, 303, 307, 308).contains(response.status())) return null;
        List<Header> locations =
                response.headers().stream()
                        .filter(h -> h.name().equalsIgnoreCase("Location"))
                        .toList();
        if (locations.size() != 1 || locations.get(0).value().isBlank()) return null;
        try {
            URI target = HttpRedirect.resolve(sent.uri(), locations.get(0).value());
            boolean cross =
                    !sent.uri().getScheme().equalsIgnoreCase(target.getScheme())
                            || !sent.uri().getHost().equalsIgnoreCase(target.getHost())
                            || port(sent.uri()) != port(target);
            boolean get =
                    response.status() == 303 && !sent.method().equals("HEAD")
                            || Set.of(301, 302).contains(response.status())
                                    && sent.method().equals("POST");
            if (!get) CapturePolicy.requireComplete(sent);
            List<Header> headers = new ArrayList<>();
            headers.add(new Header("Host", host(target)));
            for (Header h : sent.headers()) {
                String name = h.name().toLowerCase(Locale.ROOT);
                if (name.equals("host") || name.equals("proxy-authorization")) continue;
                if (cross
                        && Set.of("authorization", "cookie", "cookie2", "origin", "referer")
                                .contains(name)) continue;
                if (get
                        && (name.startsWith("content-")
                                || Set.of("transfer-encoding", "trailer", "digest", "expect")
                                        .contains(name))) continue;
                headers.add(h);
            }
            return NettyMessages.normalized(
                    new Request(
                            get ? "GET" : sent.method(),
                            target,
                            List.copyOf(headers),
                            get ? MessageBody.of(new byte[0]) : sent.content(),
                            sent.protocol(),
                            get ? List.of() : sent.trailers()),
                    sent.protocol());
        } catch (Exception invalid) {
            return null;
        }
    }

    private static int port(URI uri) {
        return uri.getPort() < 0
                ? (uri.getScheme().equalsIgnoreCase("https") ? 443 : 80)
                : uri.getPort();
    }

    private RepeaterRedirect() {}
}
