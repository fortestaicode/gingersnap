package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProxyListenAddressTest {
    @Test
    public void explicitUnicastAndWildcardIpv4AddressesAreAccepted() {
        for (String valid :
                new String[] {"0.0.0.0", "127.0.0.1", "192.168.1.10", "10.0.2.15", "172.16.0.2"})
            assertEquals(valid, ProxyListenAddress.validate(valid));
        for (String invalid :
                new String[] {
                    "0.0.0.1",
                    "localhost",
                    "example.com",
                    "::1",
                    "192.168.1.1:8080",
                    "127.0.0.2",
                    "224.0.0.1",
                    "255.255.255.255",
                    "169.254.0.1",
                    "192.168.01.1",
                    "256.0.0.1",
                    "1.2.3",
                    null
                })
            try {
                ProxyListenAddress.validate(invalid);
                fail("Invalid listen address accepted");
            } catch (IllegalArgumentException expected) {
            }
    }
}
