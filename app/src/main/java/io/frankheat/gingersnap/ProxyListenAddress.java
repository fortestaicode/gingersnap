package io.frankheat.gingersnap;

import java.net.*;
import java.util.*;

/** Numeric IPv4 bind addresses; hostnames are never resolved. */
final class ProxyListenAddress {
    static final String LOCAL = "127.0.0.1", ALL = "0.0.0.0";

    record Option(String address, String network) {}

    static List<Option> available() {
        List<Option> result = new ArrayList<>();
        try {
            var interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null)
                while (interfaces.hasMoreElements()) {
                    var network = interfaces.nextElement();
                    if (!network.isUp() || network.isLoopback()) continue;
                    var addresses = network.getInetAddresses();
                    while (addresses.hasMoreElements()) {
                        var address = addresses.nextElement();
                        if (address instanceof Inet4Address
                                && !address.isLoopbackAddress()
                                && !address.isLinkLocalAddress()
                                && !address.isAnyLocalAddress())
                            result.add(new Option(address.getHostAddress(), network.getName()));
                    }
                }
        } catch (SocketException | SecurityException ignored) {
        }
        result.sort(Comparator.comparing(Option::network).thenComparing(Option::address));
        return List.copyOf(result);
    }

    static String validate(String raw) {
        if (raw == null) throw new IllegalArgumentException("Choose a listen address.");
        String value = raw.trim();
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) throw new IllegalArgumentException("Choose a local IPv4 address.");
        for (String part : parts)
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255)
                throw new IllegalArgumentException("Choose a local IPv4 address.");
        int first = Integer.parseInt(parts[0]);
        if (!value.equals(LOCAL)
                && !value.equals(ALL)
                && (first == 0 || first == 127 || first >= 224 || value.startsWith("169.254.")))
            throw new IllegalArgumentException(
                    "Use 127.0.0.1, 0.0.0.0 or an address assigned to this device.");
        return value;
    }

    static void requireAvailable(String address) throws SocketException {
        validate(address);
        if (address.equals(LOCAL) || address.equals(ALL)) return;
        if (available().stream().noneMatch(option -> option.address().equals(address)))
            throw new SocketException(
                    "This address is no longer assigned to the device. Choose another address or 127.0.0.1.");
    }
}
