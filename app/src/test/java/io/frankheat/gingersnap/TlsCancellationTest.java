package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.SocketException;
import javax.net.ssl.SSLHandshakeException;
import static org.junit.Assert.*;

public class TlsCancellationTest {
    @Test
    public void clientResetsAndClosedEnginesAreCancellations() {
        assertTrue(
                ProxyServer.transportClosed(
                        new SSLHandshakeExceptionWithCause(
                                new SocketException("Connection reset by peer"))));
        assertTrue(ProxyServer.transportClosed(new SocketException("Broken pipe")));
        assertTrue(ProxyServer.transportClosed(new SocketException("Socket closed")));
        assertTrue(
                ProxyServer.transportClosed(
                        new io.netty.handler.ssl.SslClosedEngineException(
                                "SSLEngine closed already")));
    }

    @Test
    public void certificateAlertsAndHandshakeTimeoutsRemainVisible() {
        assertFalse(
                ProxyServer.transportClosed(
                        new SSLHandshakeException("Received fatal alert: certificate_unknown")));
        assertFalse(
                ProxyServer.transportClosed(
                        new io.netty.handler.ssl.SslHandshakeTimeoutException(
                                "handshake timed out")));
        assertFalse(ProxyServer.transportClosed(new SocketException("Network is unreachable")));
        var rejected = new SSLHandshakeException("Received fatal alert: certificate_unknown");
        rejected.initCause(new SocketException("Connection reset"));
        assertFalse(ProxyServer.transportClosed(rejected));
    }

    @Test
    public void conscryptSyscallDisconnectsWithoutSocketCausesAreCancellations() {
        assertTrue(
                ProxyServer.transportClosed(
                        new SSLHandshakeException(
                                "Read error: ssl=0xb4001234: I/O error during system call, Connection reset by peer")));
        assertTrue(
                ProxyServer.transportClosed(
                        new SSLHandshakeException(
                                "Write error: ssl=0xb4001234: I/O error during system call, Broken pipe")));
    }

    @Test
    public void incompleteReadErrorsAndRealTlsFailuresMustNotBeHidden() {
        assertFalse(
                ProxyServer.transportClosed(
                        new SSLHandshakeException("Read error: ssl=0xb4001234")));
        assertFalse(
                ProxyServer.transportClosed(
                        new SSLHandshakeException(
                                "Read error: ssl=0xb4001234: I/O error during system call, Network is unreachable")));
        assertFalse(
                ProxyServer.transportClosed(
                        new SSLHandshakeException(
                                "Read error: ssl=0xb4001234: Failure in SSL library: certificate verify failed")));
        var protocol = new javax.net.ssl.SSLProtocolException("Protocol failure");
        protocol.initCause(new SocketException("Connection reset by peer"));
        assertFalse(ProxyServer.transportClosed(protocol));
        var certificate =
                new SSLHandshakeException(
                        "Read error: ssl=0xb4001234: I/O error during system call, Connection reset by peer");
        certificate.initCause(new java.security.cert.CertificateException("untrusted"));
        assertFalse(ProxyServer.transportClosed(certificate));
    }

    private static final class SSLHandshakeExceptionWithCause extends SSLHandshakeException {
        SSLHandshakeExceptionWithCause(Throwable cause) {
            super("TLS handshake failed");
            initCause(cause);
        }
    }
}
