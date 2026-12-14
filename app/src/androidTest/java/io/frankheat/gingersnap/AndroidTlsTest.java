package io.frankheat.gingersnap;

import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.List;
import javax.net.ssl.TrustManagerFactory;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Exercise the actual Android TLS provider without changing the device trust store. */
public class AndroidTlsTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void trustedOriginNegotiatesHttp2() throws Exception {
        check("localhost", true);
    }

    @Test
    public void unknownIssuerIsRejectedBeforeHttp() throws Exception {
        check("localhost", false);
    }

    @Test
    public void trustedIssuerWithWrongHostIsRejectedBeforeHttp() throws Exception {
        check("127.0.0.1", true);
    }

    private void check(String host, boolean trustOrigin) throws Exception {
        CertificateAuthority ca = new CertificateAuthority(temporary.newFolder());
        KeyStore keys = null;
        if (trustOrigin) {
            keys = KeyStore.getInstance(KeyStore.getDefaultType());
            keys.load(null);
            keys.setCertificateEntry(
                    "origin",
                    CertificateFactory.getInstance("X.509")
                            .generateCertificate(new ByteArrayInputStream(ca.encoded())));
        }
        TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(keys);
        byte[] body = {1, 2, 3};
        try (Http2Fixture origin =
                        new Http2Fixture(
                                ca.context("localhost"),
                                (ctx, request) -> Http2Fixture.reply(ctx, body));
                HttpTransport client =
                        new HttpTransport(
                                TlsSupport.context(null, factory.getTrustManagers()),
                                ignored ->
                                        new InetAddress[] {InetAddress.getByName("127.0.0.1")})) {
            Request request =
                    new Request(
                            "GET",
                            uri("https://" + host + ":" + origin.port() + "/"),
                            List.of(),
                            new byte[0],
                            Protocol.HTTP_2);
            if (trustOrigin && host.equals("localhost")) {
                assertArrayEquals(body, client.execute(request).body());
                assertEquals(1, origin.requests.size());
                return;
            }
            IOException error = assertThrows(IOException.class, () -> client.execute(request));
            Throwable cause = error;
            while (cause.getCause() != null && !(cause instanceof CertificateException))
                cause = cause.getCause();
            assertTrue(error.toString(), cause instanceof CertificateException);
            assertTrue(origin.requests.isEmpty());
        }
    }
}
