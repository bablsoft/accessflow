package com.bablsoft.accessflow;

import com.bablsoft.accessflow.security.api.ExportSignatureService;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;

/**
 * A real {@code SHA256withRSA} signer over a throwaway key, for a test that has to show which bytes
 * an export signed. A mocked signer accepts any bytes, so it cannot show that.
 */
public final class RsaTestSigner implements ExportSignatureService {

    private static final String ALGORITHM = "SHA256withRSA";

    private final KeyPair keyPair;

    public RsaTestSigner() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keyPair = generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to generate a test RSA key pair", e);
        }
    }

    /** Lowercase hex SHA-256 of {@code content}, as the export services report it. */
    public static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    @Override
    public String sign(byte[] content) {
        try {
            var signature = Signature.getInstance(ALGORITHM);
            signature.initSign(keyPair.getPrivate());
            signature.update(content);
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Test signing failed", e);
        }
    }

    @Override
    public boolean verify(byte[] content, String signatureBase64) {
        try {
            var signature = Signature.getInstance(ALGORITHM);
            signature.initVerify(keyPair.getPublic());
            signature.update(content);
            return signature.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Test verification failed", e);
        }
    }

    @Override
    public String algorithm() {
        return ALGORITHM;
    }

    @Override
    public String publicKeyPem() {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'})
                        .encodeToString(keyPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
    }
}
