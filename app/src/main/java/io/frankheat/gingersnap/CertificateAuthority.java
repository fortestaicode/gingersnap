package io.frankheat.gingersnap;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.*;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.*;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import javax.net.ssl.*;
import java.io.*;
import java.math.BigInteger;
import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.*;

/** Per-installation CA. Private material stays in app-private, non-backed-up storage. */
public final class CertificateAuthority {
    private static final Provider BC = new BouncyCastleProvider();
    private final PrivateKey privateKey;
    private final X509Certificate certificate;
    private final KeyPair leafKey;
    private final java.util.function.LongSupplier clock;

    private record CachedContext(SSLContext context, long from, long until) {}

    private final Map<String, CachedContext> cache = new LinkedHashMap<>(64, .75f, true);

    public CertificateAuthority(File directory) throws Exception {
        this(directory, System::currentTimeMillis);
    }

    CertificateAuthority(File directory, java.util.function.LongSupplier clock) throws Exception {
        this.clock = clock;
        long now = clock.getAsLong();
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IOException("CA storage is unavailable");
        File key = new File(directory, "ca.key"), cert = new File(directory, "ca.der");
        if (!key.isFile() || !cert.isFile()) recoverAuthority(directory, key, cert);
        if (key.exists() && cert.exists()) {
            privateKey =
                    KeyFactory.getInstance("RSA")
                            .generatePrivate(
                                    new PKCS8EncodedKeySpec(Files.readAllBytes(key.toPath())));
            try (InputStream input = new FileInputStream(cert)) {
                certificate =
                        (X509Certificate)
                                CertificateFactory.getInstance("X.509").generateCertificate(input);
            }
            certificate.checkValidity(new Date(now));
            if (!((java.security.interfaces.RSAPrivateKey) privateKey)
                    .getModulus()
                    .equals(
                            ((java.security.interfaces.RSAPublicKey) certificate.getPublicKey())
                                    .getModulus()))
                throw new GeneralSecurityException(
                        "CA key and certificate do not match; existing files preserved");
        } else {
            if (key.exists() || cert.exists())
                throw new IOException("CA storage is incomplete; existing files preserved");
            KeyPair pair = keys();
            privateKey = pair.getPrivate();
            X500Name name =
                    new X500Name(
                            "CN=Gingersnap CA "
                                    + UUID.randomUUID().toString().substring(0, 8)
                                    + ",O=Gingersnap");
            X509v3CertificateBuilder builder =
                    new JcaX509v3CertificateBuilder(
                            name,
                            serial(),
                            new Date(now - 86_400_000L),
                            new Date(now + 5L * 365 * 86_400_000L),
                            name,
                            pair.getPublic());
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(0));
            builder.addExtension(
                    Extension.keyUsage,
                    true,
                    new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
            builder.addExtension(
                    Extension.subjectKeyIdentifier,
                    false,
                    new JcaX509ExtensionUtils().createSubjectKeyIdentifier(pair.getPublic()));
            certificate = convert(builder, privateKey);
            stageAuthority(directory, privateKey.getEncoded(), certificate.getEncoded());
            recoverAuthority(directory, key, cert);
        }
        Files.deleteIfExists(new File(directory, "ca.pending").toPath());
        leafKey = keys();
    }

    /** Stage both values before publishing either canonical file, so first-run interruption is recoverable. */
    static void stageAuthority(File directory, byte[] key, byte[] certificate) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(0x4c434131);
            out.writeInt(key.length);
            out.write(key);
            out.writeInt(certificate.length);
            out.write(certificate);
        }
        atomicWrite(new File(directory, "ca.pending"), bytes.toByteArray());
    }

    private static void recoverAuthority(File directory, File key, File certificate)
            throws Exception {
        File pending = new File(directory, "ca.pending");
        if (!pending.isFile()) return;
        if (pending.length() > 64 * 1024)
            throw new IOException("Invalid CA recovery data; existing files preserved");
        byte[] keyBytes, certificateBytes;
        try (DataInputStream input = new DataInputStream(new FileInputStream(pending))) {
            if (input.readInt() != 0x4c434131)
                throw new IOException("Invalid CA recovery data; existing files preserved");
            keyBytes = readPart(input);
            certificateBytes = readPart(input);
            if (input.read() != -1)
                throw new IOException("Invalid CA recovery data; existing files preserved");
        }
        PrivateKey restored =
                KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
        X509Certificate cert =
                (X509Certificate)
                        CertificateFactory.getInstance("X.509")
                                .generateCertificate(new ByteArrayInputStream(certificateBytes));
        if (!((java.security.interfaces.RSAPrivateKey) restored)
                .getModulus()
                .equals(((java.security.interfaces.RSAPublicKey) cert.getPublicKey()).getModulus()))
            throw new GeneralSecurityException(
                    "CA recovery key and certificate do not match; existing files preserved");
        if (key.exists() && !Arrays.equals(Files.readAllBytes(key.toPath()), keyBytes)
                || certificate.exists()
                        && !Arrays.equals(
                                Files.readAllBytes(certificate.toPath()), certificateBytes))
            throw new IOException(
                    "CA recovery conflicts with existing files; existing files preserved");
        if (!key.exists()) atomicWrite(key, keyBytes);
        if (!certificate.exists()) atomicWrite(certificate, certificateBytes);
    }

    private static byte[] readPart(DataInputStream input) throws IOException {
        int size = input.readInt();
        if (size < 1 || size > 32 * 1024)
            throw new IOException("Invalid CA recovery data; existing files preserved");
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        return bytes;
    }

    private static void atomicWrite(File destination, byte[] bytes) throws IOException {
        File temporary = new File(destination.getPath() + ".new");
        try {
            try (FileOutputStream out = new FileOutputStream(temporary)) {
                out.write(bytes);
                out.getFD().sync();
            }
            try {
                Files.move(
                        temporary.toPath(),
                        destination.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(
                        temporary.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private static KeyPair keys() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static BigInteger serial() {
        return new BigInteger(159, new SecureRandom()).add(BigInteger.ONE);
    }

    private static X509Certificate convert(X509v3CertificateBuilder builder, PrivateKey key)
            throws Exception {
        return new JcaX509CertificateConverter()
                .setProvider(BC)
                .getCertificate(
                        builder.build(
                                new JcaContentSignerBuilder("SHA256withRSA")
                                        .setProvider(BC)
                                        .build(key)));
    }

    boolean installedIn(KeyStore store) throws GeneralSecurityException {
        certificate.checkValidity(new Date(clock.getAsLong()));
        String alias = store.getCertificateAlias(certificate);
        return alias != null && certificate.equals(store.getCertificate(alias));
    }

    public byte[] encoded() throws CertificateEncodingException {
        return certificate.getEncoded();
    }

    public String fingerprint() throws GeneralSecurityException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
        StringBuilder out = new StringBuilder();
        for (byte b : digest) {
            if (out.length() > 0) out.append(':');
            out.append(String.format(Locale.ROOT, "%02X", b));
        }
        return out.toString();
    }

    public synchronized SSLContext context(String hostname) throws Exception {
        hostname = hostname.replace("[", "").replace("]", "");
        long now = clock.getAsLong();
        certificate.checkValidity(new Date(now));
        CachedContext existing = cache.get(hostname);
        if (existing != null
                && now >= existing.from()
                && now
                        < (existing.until() == certificate.getNotAfter().getTime()
                                ? existing.until()
                                : existing.until() - 3_600_000L)) return existing.context();
        X500Name issuer = X500Name.getInstance(certificate.getSubjectX500Principal().getEncoded());
        // SAN is authoritative; a fixed subject avoids treating host names as distinguished-name
        // syntax.
        X509v3CertificateBuilder builder =
                new JcaX509v3CertificateBuilder(
                        issuer,
                        serial(),
                        new Date(now - 86_400_000L),
                        new Date(
                                Math.min(
                                        now + 30L * 86_400_000L,
                                        certificate.getNotAfter().getTime())),
                        new X500Name("CN=Gingersnap intercepted connection"),
                        leafKey.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(
                Extension.keyUsage,
                true,
                new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
        builder.addExtension(
                Extension.extendedKeyUsage,
                false,
                new ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        boolean ip =
                hostname.contains(":") || hostname.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+");
        builder.addExtension(
                Extension.subjectAlternativeName,
                false,
                new GeneralNames(
                        new GeneralName(
                                ip ? GeneralName.iPAddress : GeneralName.dNSName, hostname)));
        builder.addExtension(
                Extension.authorityKeyIdentifier,
                false,
                new JcaX509ExtensionUtils().createAuthorityKeyIdentifier(certificate));
        X509Certificate leaf = convert(builder, privateKey);
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null);
        char[] password = UUID.randomUUID().toString().toCharArray();
        store.setKeyEntry(
                "leaf",
                leafKey.getPrivate(),
                password,
                new java.security.cert.Certificate[] {leaf, certificate});
        KeyManagerFactory managers =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, password);
        SSLContext context = TlsSupport.context(managers.getKeyManagers(), null);
        cache.put(
                hostname,
                new CachedContext(
                        context, leaf.getNotBefore().getTime(), leaf.getNotAfter().getTime()));
        if (cache.size() > 64) cache.remove(cache.keySet().iterator().next());
        return context;
    }
}
