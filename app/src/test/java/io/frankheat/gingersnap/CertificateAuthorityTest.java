package io.frankheat.gingersnap;

import java.io.*;
import java.nio.file.Files;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class CertificateAuthorityTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void trustStatusFollowsTheExactInstallationAndRemoval() throws Exception {
        var current = new CertificateAuthority(temporary.newFolder());
        var previous = new CertificateAuthority(temporary.newFolder());
        var store = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
        store.load(null, null);
        var factory = java.security.cert.CertificateFactory.getInstance("X.509");
        store.setCertificateEntry(
                "old", factory.generateCertificate(new ByteArrayInputStream(previous.encoded())));
        assertFalse(current.installedIn(store));
        var certificate =
                (java.security.cert.X509Certificate)
                        factory.generateCertificate(new ByteArrayInputStream(current.encoded()));
        String subject = certificate.getSubjectX500Principal().getName();
        assertTrue(subject.contains("CN=Gingersnap CA "));
        assertTrue(subject.contains("O=Gingersnap"));
        store.setCertificateEntry("current", certificate);
        assertTrue(current.installedIn(store));
        store.deleteEntry("current");
        assertFalse(current.installedIn(store));
    }

    @Test
    public void reopeningKeepsTheInstalledAuthority() throws Exception {
        File directory = temporary.newFolder();
        var first = new CertificateAuthority(directory);
        assertArrayEquals(first.encoded(), new CertificateAuthority(directory).encoded());
    }

    @Test
    public void reopeningAndIssuingSiteCertificatesDoNotRewriteThePersistedAuthority()
            throws Exception {
        File directory = temporary.newFolder();
        var first = new CertificateAuthority(directory);
        var key = new File(directory, "ca.key").toPath();
        var cert = new File(directory, "ca.der").toPath();
        byte[] originalKey = Files.readAllBytes(key),
                originalCertificate = Files.readAllBytes(cert);
        var sentinel = java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L);
        Files.setLastModifiedTime(key, sentinel);
        Files.setLastModifiedTime(cert, sentinel);
        var keyTime = Files.getLastModifiedTime(key);
        var certTime = Files.getLastModifiedTime(cert);
        var reopened = new CertificateAuthority(directory);
        reopened.context("example.test");
        reopened.context("other.test");
        assertEquals(first.fingerprint(), reopened.fingerprint());
        assertArrayEquals(originalKey, Files.readAllBytes(key));
        assertArrayEquals(originalCertificate, Files.readAllBytes(cert));
        assertEquals(keyTime, Files.getLastModifiedTime(key));
        assertEquals(certTime, Files.getLastModifiedTime(cert));
    }

    @Test
    public void separateInstallationsGenerateDifferentAuthorities() throws Exception {
        var first = new CertificateAuthority(temporary.newFolder());
        var second = new CertificateAuthority(temporary.newFolder());
        assertNotEquals(first.fingerprint(), second.fingerprint());
    }

    @Test
    public void corruptStoredMaterialIsNeverSilentlyRegenerated() throws Exception {
        for (String damaged : new String[] {"ca.key", "ca.der"}) {
            File directory = temporary.newFolder();
            new CertificateAuthority(directory);
            Files.write(new File(directory, damaged).toPath(), new byte[] {1, 2, 3});
            byte[] key = Files.readAllBytes(new File(directory, "ca.key").toPath()),
                    cert = Files.readAllBytes(new File(directory, "ca.der").toPath());
            try {
                new CertificateAuthority(directory);
                fail("Corrupt authority must not be replaced");
            } catch (java.security.GeneralSecurityException expected) {
            }
            assertArrayEquals(key, Files.readAllBytes(new File(directory, "ca.key").toPath()));
            assertArrayEquals(cert, Files.readAllBytes(new File(directory, "ca.der").toPath()));
        }
    }

    @Test
    public void reopeningAnExpiredAuthorityPreservesBothFiles() throws Exception {
        File directory = temporary.newFolder();
        long now = System.currentTimeMillis();
        new CertificateAuthority(directory, () -> now);
        byte[] key = Files.readAllBytes(new File(directory, "ca.key").toPath()),
                cert = Files.readAllBytes(new File(directory, "ca.der").toPath());
        try {
            new CertificateAuthority(directory, () -> now + 6L * 365 * 86_400_000);
            fail("Expired authority must not be replaced");
        } catch (java.security.cert.CertificateExpiredException expected) {
        }
        assertArrayEquals(key, Files.readAllBytes(new File(directory, "ca.key").toPath()));
        assertArrayEquals(cert, Files.readAllBytes(new File(directory, "ca.der").toPath()));
    }

    @Test
    public void incompleteAuthorityIsPreservedInsteadOfSilentlyReplaced() throws Exception {
        File directory = temporary.newFolder();
        var ca = new CertificateAuthority(directory);
        byte[] certificate = ca.encoded();
        Files.delete(new File(directory, "ca.key").toPath());
        try {
            new CertificateAuthority(directory);
            fail("Incomplete authority must not be replaced");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("incomplete"));
        }
        assertArrayEquals(certificate, Files.readAllBytes(new File(directory, "ca.der").toPath()));
        assertFalse(new File(directory, "ca.key").exists());
    }

    @Test
    public void mismatchedKeyAndCertificateFailBeforeServingInvalidTls() throws Exception {
        File first = temporary.newFolder(), second = temporary.newFolder();
        new CertificateAuthority(first);
        new CertificateAuthority(second);
        byte[] wrongKey = Files.readAllBytes(new File(second, "ca.key").toPath());
        Files.write(new File(first, "ca.key").toPath(), wrongKey);
        try {
            new CertificateAuthority(first);
            fail("Mismatched authority accepted");
        } catch (java.security.GeneralSecurityException expected) {
            assertTrue(expected.getMessage().contains("do not match"));
        }
        assertArrayEquals(wrongKey, Files.readAllBytes(new File(first, "ca.key").toPath()));
    }

    @Test
    public void expiredLeafContextsAreRenewedWithoutChangingTheInstalledAuthority()
            throws Exception {
        var clock = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        var ca = new CertificateAuthority(temporary.newFolder(), clock::get);
        byte[] installed = ca.encoded();
        var first = ca.context("example.test");
        assertSame(first, ca.context("example.test"));
        clock.addAndGet(31L * 86_400_000);
        assertNotSame(first, ca.context("example.test"));
        assertArrayEquals(installed, ca.encoded());
    }

    @Test
    public void movingTheClockBackDoesNotReuseAFutureDatedLeaf() throws Exception {
        var clock = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        var ca = new CertificateAuthority(temporary.newFolder(), clock::get);
        clock.addAndGet(10L * 86_400_000);
        var future = ca.context("example.test");
        clock.addAndGet(-5L * 86_400_000);
        assertNotSame(future, ca.context("example.test"));
    }

    @Test
    public void anExpiredRootIsReportedRatherThanReplaced() throws Exception {
        var clock = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        var ca = new CertificateAuthority(temporary.newFolder(), clock::get);
        byte[] installed = ca.encoded();
        ca.context("example.test");
        clock.addAndGet(6L * 365 * 86_400_000);
        try {
            ca.context("example.test");
            fail("Expired CA accepted");
        } catch (java.security.cert.CertificateExpiredException expected) {
        }
        assertArrayEquals(installed, ca.encoded());
    }

    @Test
    public void aStagedFirstRunRecoversTheSameKeyAndCertificateAfterInterruption()
            throws Exception {
        File directory = temporary.newFolder();
        var ca = new CertificateAuthority(directory);
        byte[] installed = ca.encoded(),
                key = Files.readAllBytes(new File(directory, "ca.key").toPath());
        CertificateAuthority.stageAuthority(directory, key, installed);
        Files.delete(new File(directory, "ca.der").toPath());
        assertArrayEquals(installed, new CertificateAuthority(directory).encoded());
        assertFalse(new File(directory, "ca.pending").exists());
        assertArrayEquals(key, Files.readAllBytes(new File(directory, "ca.key").toPath()));
    }

    @Test
    public void aCommittedJournalRecoversBeforeEitherCanonicalFileExists() throws Exception {
        File first = temporary.newFolder(), interrupted = temporary.newFolder();
        var ca = new CertificateAuthority(first);
        CertificateAuthority.stageAuthority(
                interrupted, Files.readAllBytes(new File(first, "ca.key").toPath()), ca.encoded());
        assertArrayEquals(ca.encoded(), new CertificateAuthority(interrupted).encoded());
    }

    @Test
    public void conflictingRecoveryDataNeverOverwritesExistingKeyMaterial() throws Exception {
        File first = temporary.newFolder(), other = temporary.newFolder();
        var ca = new CertificateAuthority(first);
        var different = new CertificateAuthority(other);
        byte[] key = Files.readAllBytes(new File(first, "ca.key").toPath());
        CertificateAuthority.stageAuthority(
                first, Files.readAllBytes(new File(other, "ca.key").toPath()), different.encoded());
        Files.delete(new File(first, "ca.der").toPath());
        try {
            new CertificateAuthority(first);
            fail("Conflicting journal accepted");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("conflicts"));
        }
        assertArrayEquals(key, Files.readAllBytes(new File(first, "ca.key").toPath()));
    }

    @Test
    public void aLeafLimitedByRootExpiryDoesNotRegenerateOnEveryConnection() throws Exception {
        long initial = System.currentTimeMillis();
        var clock = new java.util.concurrent.atomic.AtomicLong(initial);
        var ca = new CertificateAuthority(temporary.newFolder(), clock::get);
        clock.set(initial + 5L * 365 * 86_400_000L - 30 * 60_000);
        var last = ca.context("example.test");
        assertSame(last, ca.context("example.test"));
    }
}
