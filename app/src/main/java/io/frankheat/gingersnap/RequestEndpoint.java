package io.frankheat.gingersnap;

import java.io.IOException;
import java.net.URI;

final class RequestEndpoint {
    private RequestEndpoint() {}

    static String authority(URI uri) {
        return uri.getHost()
                + (uri.getPort() == -1
                        ? ":" + ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80)
                        : ":" + uri.getPort());
    }

    static int port(URI uri) {
        return uri.getPort() < 0
                ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80)
                : uri.getPort();
    }

    static String host(String value) throws IOException {
        String host = value.trim();
        if (host.isEmpty()
                || host.contains("/")
                || host.contains("?")
                || host.contains("#")
                || host.contains("@")) throw new IOException("Enter a host without a port or path");
        if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
        URI parsed = HttpCodec.uri("https://" + host + "/");
        if (parsed.getPort() != -1 || !parsed.getRawAuthority().equals(parsed.getHost()))
            throw new IOException("Enter a host without a port or path");
        return parsed.getHost();
    }

    static int port(String value) throws IOException {
        String port = value.trim();
        if (!port.matches("[0-9]{1,5}")) throw new IOException("Enter a port from 1 to 65535");
        int number = Integer.parseInt(port);
        if (number < 1 || number > 65535) throw new IOException("Enter a port from 1 to 65535");
        return number;
    }

    static String parse(String host, String port, boolean tls) throws IOException {
        return parse(host(host) + ":" + port(port), tls);
    }

    static String parse(String authority, boolean tls) throws IOException {
        String value = authority.trim();
        if (value.isEmpty()
                || value.contains("/")
                || value.contains("?")
                || value.contains("#")
                || value.contains("@")) throw new IOException("Invalid host and port");
        URI endpoint = HttpCodec.uri((tls ? "https" : "http") + "://" + value + "/");
        if (endpoint.getRawAuthority().endsWith(":")) throw new IOException("Missing port");
        return endpoint.toString();
    }
}
