package io.frankheat.gingersnap;

import java.security.*;
import javax.net.ssl.*;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.jsse.*;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;

/** Platform TLS where public engine ALPN exists; pure-Java fallback on Android 8/9. */
final class TlsSupport {
    private static final boolean PLATFORM_ALPN = hasPlatformAlpn();

    private static boolean hasPlatformAlpn() {
        try {
            SSLParameters.class.getMethod("setApplicationProtocols", String[].class);
            SSLEngine.class.getMethod("getApplicationProtocol");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static SSLContext context(KeyManager[] keys, TrustManager[] trust)
            throws GeneralSecurityException {
        if (trust == null) {
            TrustManagerFactory factory =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((KeyStore) null);
            trust = factory.getTrustManagers();
        }
        SSLContext context =
                PLATFORM_ALPN
                        ? SSLContext.getInstance("TLS")
                        : SSLContext.getInstance(
                                "TLS", new BouncyCastleJsseProvider(new BouncyCastleProvider()));
        context.init(keys, trust, new SecureRandom());
        return context;
    }

    static void configure(SSLEngine engine, boolean client, String... protocols) throws Exception {
        engine.setUseClientMode(client);
        if (engine instanceof BCSSLEngine bc) {
            BCSSLParameters p = bc.getParameters();
            p.setApplicationProtocols(protocols);
            if (client) p.setEndpointIdentificationAlgorithm("HTTPS");
            bc.setParameters(p);
        } else {
            SSLParameters p = engine.getSSLParameters();
            SSLParameters.class
                    .getMethod("setApplicationProtocols", String[].class)
                    .invoke(p, (Object) protocols);
            if (client) p.setEndpointIdentificationAlgorithm("HTTPS");
            engine.setSSLParameters(p);
        }
    }

    static String protocol(SSLEngine engine) throws Exception {
        Object value =
                engine instanceof BCSSLEngine bc
                        ? bc.getApplicationProtocol()
                        : SSLEngine.class.getMethod("getApplicationProtocol").invoke(engine);
        return value == null ? "" : value.toString();
    }
}
