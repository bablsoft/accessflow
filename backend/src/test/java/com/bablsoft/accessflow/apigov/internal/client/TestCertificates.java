package com.bablsoft.accessflow.apigov.internal.client;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.CertIOException;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Test-only X.509 fixtures for the mTLS tests (#1017): a CA, CA-signed leaves and PEM encoding. */
public final class TestCertificates {

    private static final AtomicLong SERIAL = new AtomicLong(1000);
    public static final Instant NOT_AFTER = Instant.parse("2036-01-01T00:00:00Z");

    private TestCertificates() {
    }

    public record Issued(KeyPair keyPair, X509Certificate certificate) {
        public String certPem() {
            return pem("CERTIFICATE", encoded(certificate));
        }

        public String pkcs8KeyPem() {
            return pem("PRIVATE KEY", keyPair.getPrivate().getEncoded());
        }
    }

    public static KeyPair rsa() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static KeyPair ec() {
        try {
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static Issued ca(String cn) {
        var keys = rsa();
        return new Issued(keys, sign(cn, keys, cn, keys.getPrivate(), true, null));
    }

    public static Issued leaf(String cn, KeyPair keys, Issued issuer, String dnsName) {
        var issuerCn = issuer.certificate().getSubjectX500Principal().getName().replace("CN=", "");
        return new Issued(keys, sign(cn, keys, issuerCn, issuer.keyPair().getPrivate(), false, dnsName));
    }

    public static String pem(String type, byte[] der) {
        var body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n";
    }

    /** Server-side context: presents {@code server}, trusts client certificates issued by {@code ca}. */
    public static SSLContext serverContext(Issued server, Issued ca) throws GeneralSecurityException, java.io.IOException {
        var password = "test".toCharArray();
        var keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("server", server.keyPair().getPrivate(), password,
                new X509Certificate[] {server.certificate(), ca.certificate()});
        var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, password);
        var context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), trustManagers(ca).getTrustManagers(), null);
        return context;
    }

    /** Client-side context: presents {@code client}, trusts servers issued by {@code ca}. */
    public static SSLContext clientContext(Issued client, Issued ca) throws GeneralSecurityException, java.io.IOException {
        var password = "test".toCharArray();
        var keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("client", client.keyPair().getPrivate(), password,
                new X509Certificate[] {client.certificate()});
        var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, password);
        var context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), trustManagers(ca).getTrustManagers(), null);
        return context;
    }

    /** Client context that trusts {@code ca} but presents no certificate. */
    public static SSLContext trustOnlyContext(Issued ca) throws GeneralSecurityException, java.io.IOException {
        var context = SSLContext.getInstance("TLS");
        context.init(null, trustManagers(ca).getTrustManagers(), null);
        return context;
    }

    /**
     * HTTPS server on localhost that demands a client certificate issued by {@code ca} and answers
     * every request with 200 and the client certificate's subject.
     */
    public static HttpsServer mtlsServer(Issued ca) throws GeneralSecurityException, java.io.IOException {
        var server = leaf("localhost", rsa(), ca, "localhost");
        var https = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        https.setHttpsConfigurator(new HttpsConfigurator(serverContext(server, ca)) {
            @Override
            public void configure(HttpsParameters params) {
                var parameters = getSSLContext().getDefaultSSLParameters();
                parameters.setNeedClientAuth(true);
                params.setSSLParameters(parameters);
            }
        });
        https.createContext("/", exchange -> {
            var session = ((com.sun.net.httpserver.HttpsExchange) exchange).getSSLSession();
            var subject = ((X509Certificate) session.getPeerCertificates()[0]).getSubjectX500Principal().getName();
            var body = subject.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        https.start();
        return https;
    }

    /**
     * HTTPS server on 127.0.0.1 that asks for (but does not require) a client certificate issued by
     * {@code ca} and answers every request with {@code 302 Location: location}.
     */
    public static HttpsServer redirectingServer(Issued ca, String location)
            throws GeneralSecurityException, java.io.IOException {
        var https = wantClientAuthServer(ca, null);
        https.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Location", location);
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        https.start();
        return https;
    }

    /**
     * HTTPS server on 127.0.0.1 that counts every accepted TLS connection in {@code connections}
     * (the configurator runs per connection, before the handshake) and answers 200.
     */
    public static HttpsServer countingServer(Issued ca, AtomicInteger connections)
            throws GeneralSecurityException, java.io.IOException {
        var https = wantClientAuthServer(ca, connections);
        https.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        https.start();
        return https;
    }

    private static HttpsServer wantClientAuthServer(Issued ca, AtomicInteger connections)
            throws GeneralSecurityException, java.io.IOException {
        var server = leaf("localhost", rsa(), ca, "localhost");
        var https = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        https.setHttpsConfigurator(new HttpsConfigurator(serverContext(server, ca)) {
            @Override
            public void configure(HttpsParameters params) {
                if (connections != null) {
                    connections.incrementAndGet();
                }
                var parameters = getSSLContext().getDefaultSSLParameters();
                parameters.setWantClientAuth(true);
                params.setSSLParameters(parameters);
            }
        });
        return https;
    }

    /**
     * HTTPS server on 127.0.0.1 that verifies client certificates against {@code ca} but advertises only
     * {@code advertised} in its {@code CertificateRequest} (#1405). It requires a client certificate when
     * {@code need}, otherwise only asks for one, and pins {@code protocol}. Every request is answered with
     * 200 and the client certificate's subject, or {@code none} when the client presented no certificate.
     */
    public static HttpsServer mismatchedCaServer(Issued ca, Issued advertised, boolean need, String protocol)
            throws GeneralSecurityException, java.io.IOException {
        var server = leaf("localhost", rsa(), ca, "localhost");
        var password = "test".toCharArray();
        var keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("server", server.keyPair().getPrivate(), password,
                new X509Certificate[] {server.certificate(), ca.certificate()});
        var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, password);
        var verifier = (X509ExtendedTrustManager) trustManagers(ca).getTrustManagers()[0];
        var context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(),
                new TrustManager[] {new AdvertisingTrustManager(verifier, advertised.certificate())}, null);
        var https = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        https.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override
            public void configure(HttpsParameters params) {
                var parameters = getSSLContext().getDefaultSSLParameters();
                parameters.setProtocols(new String[] {protocol});
                if (need) {
                    parameters.setNeedClientAuth(true);
                } else {
                    parameters.setWantClientAuth(true);
                }
                params.setSSLParameters(parameters);
            }
        });
        https.createContext("/", exchange -> {
            var session = ((com.sun.net.httpserver.HttpsExchange) exchange).getSSLSession();
            String subject;
            try {
                subject = ((X509Certificate) session.getPeerCertificates()[0]).getSubjectX500Principal().getName();
            } catch (SSLPeerUnverifiedException ex) {
                subject = "none";
            }
            var body = subject.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        https.start();
        return https;
    }

    /** Verifies with {@code verifier} but names only {@code advertised} as an acceptable issuer. */
    private static final class AdvertisingTrustManager extends X509ExtendedTrustManager {
        private final X509ExtendedTrustManager verifier;
        private final X509Certificate advertised;

        AdvertisingTrustManager(X509ExtendedTrustManager verifier, X509Certificate advertised) {
            this.verifier = verifier;
            this.advertised = advertised;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            verifier.checkClientTrusted(chain, authType, socket);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            verifier.checkClientTrusted(chain, authType, engine);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            verifier.checkClientTrusted(chain, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            verifier.checkServerTrusted(chain, authType, socket);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            verifier.checkServerTrusted(chain, authType, engine);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            verifier.checkServerTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[] {advertised};
        }
    }

    public static String localhostUrl(HttpsServer server) {
        return "https://localhost:" + server.getAddress().getPort();
    }

    public static TrustManagerFactory trustManagers(Issued ca) throws GeneralSecurityException, java.io.IOException {
        var trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("ca", ca.certificate());
        var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        return tmf;
    }

    private static byte[] encoded(X509Certificate certificate) {
        try {
            return certificate.getEncoded();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static X509Certificate sign(String subjectCn, KeyPair subjectKeys, String issuerCn,
                                        PrivateKey issuerKey, boolean ca, String dnsName) {
        try {
            var now = Instant.now().minus(Duration.ofDays(1));
            var builder = new JcaX509v3CertificateBuilder(new X500Name("CN=" + issuerCn),
                    BigInteger.valueOf(SERIAL.incrementAndGet()), Date.from(now), Date.from(NOT_AFTER),
                    new X500Name("CN=" + subjectCn), subjectKeys.getPublic());
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(ca));
            if (dnsName != null) {
                builder.addExtension(Extension.subjectAlternativeName, false,
                        new GeneralNames(new GeneralName(GeneralName.dNSName, dnsName)));
            }
            var algorithm = issuerKey.getAlgorithm().equals("EC") ? "SHA256withECDSA" : "SHA256withRSA";
            var signer = new JcaContentSignerBuilder(algorithm).build(issuerKey);
            return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
        } catch (GeneralSecurityException | CertIOException | OperatorCreationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
