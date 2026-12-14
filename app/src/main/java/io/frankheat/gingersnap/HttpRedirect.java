package io.frankheat.gingersnap;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;

/** Shared HTTP redirect resolution, preserving query-only paths and encoded URL components. */
final class HttpRedirect {
    private HttpRedirect() {}

    static URI resolve(URI source, String location) throws IOException {
        try {
            URI ref = new URI(location.trim()), target;
            if (!ref.isAbsolute()
                    && ref.getRawAuthority() == null
                    && (ref.getRawPath() == null || ref.getRawPath().isEmpty())) {
                String query = ref.getRawQuery() != null ? ref.getRawQuery() : source.getRawQuery();
                target =
                        new URI(
                                source.getScheme()
                                        + "://"
                                        + source.getRawAuthority()
                                        + source.getRawPath()
                                        + (query == null ? "" : "?" + query));
            } else target = source.resolve(ref);
            String raw = target.toString();
            int hash = raw.indexOf('#');
            return HttpCodec.uri(hash < 0 ? raw : raw.substring(0, hash));
        } catch (URISyntaxException invalid) {
            throw new IOException("Invalid redirect URL", invalid);
        }
    }
}
