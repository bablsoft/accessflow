package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.IllegalApiConnectorMtlsMaterialException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * Parsed mTLS client material for an API connector (#1017): the X.509 chain (leaf first) and the
 * private key that matches the leaf. Accepts a PKCS#8 RSA or EC key and a PKCS#1 RSA key (wrapped into
 * PKCS#8 with the same DER shape as {@code security.internal.config.RsaKeyLoader}, copied because that
 * package is module-private). Every failure is an {@link IllegalApiConnectorMtlsMaterialException}
 * whose reason never carries key bytes.
 */
public final class PemMaterial {

    static final String CERT_UNPARSEABLE = "cert_unparseable";
    static final String KEY_UNPARSEABLE = "key_unparseable";
    static final String KEY_UNSUPPORTED_SEC1 = "key_unsupported_sec1";
    static final String KEY_ENCRYPTED = "key_encrypted";
    static final String KEY_MISMATCH = "key_mismatch";
    public static final String INCOMPLETE_PAIR = "incomplete_pair";

    private static final String PKCS8_BEGIN = "-----BEGIN PRIVATE KEY-----";
    private static final String PKCS8_END = "-----END PRIVATE KEY-----";
    private static final String PKCS1_BEGIN = "-----BEGIN RSA PRIVATE KEY-----";
    private static final String PKCS1_END = "-----END RSA PRIVATE KEY-----";
    private static final String SEC1_BEGIN = "-----BEGIN EC PRIVATE KEY-----";
    private static final String ENCRYPTED_BEGIN = "-----BEGIN ENCRYPTED PRIVATE KEY-----";
    private static final byte[] CHALLENGE = "accessflow-mtls-key-match".getBytes(StandardCharsets.US_ASCII);

    private final List<X509Certificate> chain;
    private final PrivateKey privateKey;

    private PemMaterial(List<X509Certificate> chain, PrivateKey privateKey) {
        this.chain = chain;
        this.privateKey = privateKey;
    }

    /** Parses and cross-checks the pair; the key must match the leaf certificate's public key. */
    public static PemMaterial parse(String certPem, String keyPem) {
        var chain = parseChain(certPem);
        var key = parseKey(keyPem);
        if (!matches(key, chain.getFirst())) {
            throw new IllegalApiConnectorMtlsMaterialException(KEY_MISMATCH);
        }
        return new PemMaterial(chain, key);
    }

    /** Read-view description of the leaf certificate (subject, SHA-256 fingerprint, notAfter). */
    public static Description describe(String certPem) {
        var leaf = parseChain(certPem).getFirst();
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(leaf.getEncoded());
            return new Description(leaf.getSubjectX500Principal().getName(), HexFormat.of().formatHex(digest),
                    leaf.getNotAfter().toInstant());
        } catch (GeneralSecurityException ex) {
            throw new IllegalApiConnectorMtlsMaterialException(CERT_UNPARSEABLE);
        }
    }

    public X509Certificate[] chain() {
        return chain.toArray(X509Certificate[]::new);
    }

    public PrivateKey privateKey() {
        return privateKey;
    }

    static List<X509Certificate> parseChain(String certPem) {
        if (certPem == null || certPem.isBlank()) {
            throw new IllegalApiConnectorMtlsMaterialException(CERT_UNPARSEABLE);
        }
        var chain = new ArrayList<X509Certificate>();
        try {
            var certs = CertificateFactory.getInstance("X.509")
                    .generateCertificates(new ByteArrayInputStream(certPem.trim().getBytes(StandardCharsets.US_ASCII)));
            for (var cert : certs) {
                if (cert instanceof X509Certificate x509) {
                    chain.add(x509);
                }
            }
        } catch (CertificateException | RuntimeException ex) {
            throw new IllegalApiConnectorMtlsMaterialException(CERT_UNPARSEABLE);
        }
        if (chain.isEmpty()) {
            throw new IllegalApiConnectorMtlsMaterialException(CERT_UNPARSEABLE);
        }
        return List.copyOf(chain);
    }

    static PrivateKey parseKey(String keyPem) {
        if (keyPem == null || keyPem.isBlank()) {
            throw new IllegalApiConnectorMtlsMaterialException(KEY_UNPARSEABLE);
        }
        var trimmed = keyPem.trim();
        if (trimmed.contains(ENCRYPTED_BEGIN)) {
            throw new IllegalApiConnectorMtlsMaterialException(KEY_ENCRYPTED);
        }
        if (trimmed.contains(SEC1_BEGIN)) {
            throw new IllegalApiConnectorMtlsMaterialException(KEY_UNSUPPORTED_SEC1);
        }
        byte[] pkcs8;
        try {
            if (trimmed.contains(PKCS1_BEGIN)) {
                var pkcs1 = decodeBody(trimmed, PKCS1_BEGIN, PKCS1_END);
                pkcs8 = wrapPkcs1InPkcs8(pkcs1);
                Arrays.fill(pkcs1, (byte) 0);
            } else if (trimmed.contains(PKCS8_BEGIN)) {
                pkcs8 = decodeBody(trimmed, PKCS8_BEGIN, PKCS8_END);
            } else {
                throw new IllegalApiConnectorMtlsMaterialException(KEY_UNPARSEABLE);
            }
        } catch (IllegalArgumentException ex) {
            throw new IllegalApiConnectorMtlsMaterialException(KEY_UNPARSEABLE);
        }
        try {
            for (var algorithm : List.of("RSA", "EC")) {
                try {
                    return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
                } catch (GeneralSecurityException | RuntimeException ex) {
                    // try the next algorithm
                }
            }
        } finally {
            Arrays.fill(pkcs8, (byte) 0);
        }
        throw new IllegalApiConnectorMtlsMaterialException(KEY_UNPARSEABLE);
    }

    private static byte[] decodeBody(String pem, String begin, String end) {
        int start = pem.indexOf(begin);
        int stop = pem.indexOf(end, start);
        if (start < 0 || stop < 0) {
            throw new IllegalArgumentException("PEM markers missing");
        }
        var body = pem.substring(start + begin.length(), stop).replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }

    private static boolean matches(PrivateKey key, X509Certificate leaf) {
        var algorithm = switch (key.getAlgorithm()) {
            case "RSA" -> "SHA256withRSA";
            case "EC" -> "SHA256withECDSA";
            default -> null;
        };
        if (algorithm == null || !key.getAlgorithm().equals(leaf.getPublicKey().getAlgorithm())) {
            return false;
        }
        try {
            var signer = Signature.getInstance(algorithm);
            signer.initSign(key);
            signer.update(CHALLENGE);
            var signature = signer.sign();
            var verifier = Signature.getInstance(algorithm);
            verifier.initVerify(leaf.getPublicKey());
            verifier.update(CHALLENGE);
            return verifier.verify(signature);
        } catch (GeneralSecurityException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Wraps a PKCS#1 RSAPrivateKey in a PKCS#8 PrivateKeyInfo: INTEGER 0, AlgorithmIdentifier
     * (rsaEncryption, NULL), OCTET STRING (the PKCS#1 bytes).
     */
    private static byte[] wrapPkcs1InPkcs8(byte[] pkcs1) {
        var version = new byte[] {0x02, 0x01, 0x00};
        var algorithmIdentifier = new byte[] {
                0x30, 0x0d,
                0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01,
                0x05, 0x00
        };
        var octetStringHeader = derTagAndLength((byte) 0x04, pkcs1.length);
        var bodyLength = version.length + algorithmIdentifier.length + octetStringHeader.length + pkcs1.length;
        var sequenceHeader = derTagAndLength((byte) 0x30, bodyLength);
        var out = new byte[sequenceHeader.length + bodyLength];
        var off = 0;
        System.arraycopy(sequenceHeader, 0, out, off, sequenceHeader.length);
        off += sequenceHeader.length;
        System.arraycopy(version, 0, out, off, version.length);
        off += version.length;
        System.arraycopy(algorithmIdentifier, 0, out, off, algorithmIdentifier.length);
        off += algorithmIdentifier.length;
        System.arraycopy(octetStringHeader, 0, out, off, octetStringHeader.length);
        off += octetStringHeader.length;
        System.arraycopy(pkcs1, 0, out, off, pkcs1.length);
        return out;
    }

    private static byte[] derTagAndLength(byte tag, int length) {
        if (length < 0x80) {
            return new byte[] {tag, (byte) length};
        }
        if (length < 0x100) {
            return new byte[] {tag, (byte) 0x81, (byte) length};
        }
        if (length < 0x10000) {
            return new byte[] {tag, (byte) 0x82, (byte) (length >> 8), (byte) length};
        }
        return new byte[] {tag, (byte) 0x83, (byte) (length >> 16), (byte) (length >> 8), (byte) length};
    }

    /** Leaf-certificate facts exposed on the connector read view. */
    public record Description(String subject, String fingerprintSha256, Instant notAfter) {
    }
}
