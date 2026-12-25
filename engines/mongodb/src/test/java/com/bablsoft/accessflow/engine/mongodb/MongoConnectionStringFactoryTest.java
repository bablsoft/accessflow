package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.engine.mongodb.MongoConnectionStringFactory.MongoClientOptions;
import com.mongodb.ConnectionString;

import java.time.Duration;
import com.bablsoft.accessflow.core.api.SslMode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MongoConnectionStringFactoryTest {

    private final MongoConnectionStringFactory factory = new MongoConnectionStringFactory();
    private final MongoClientOptions options = new MongoClientOptions(
            Duration.ofSeconds(10), Duration.ofSeconds(10), 10);

    @Test
    void buildsFieldBasedUriWithCredentialsAndAuthSource() {
        var uri = factory.build(descriptor("mongo.host", 27017, "appdb", "svc", SslMode.REQUIRE,
                null), "p@ss/word", options);
        assertThat(uri).startsWith("mongodb://svc:p%40ss%2Fword@mongo.host:27017/appdb?");
        assertThat(uri).contains("authSource=admin");
        assertThat(uri).contains("tls=true").contains("tlsAllowInvalidCertificates=true");
        assertThat(uri).contains("connectTimeoutMS=10000");
        assertThat(uri).contains("maxPoolSize=10");
    }

    @Test
    void omitsCredentialsAndAuthSourceWhenNoUsername() {
        var uri = factory.build(descriptor("h", 27017, "db", null, SslMode.DISABLE, null), "", options);
        assertThat(uri).startsWith("mongodb://h:27017/db?");
        assertThat(uri).doesNotContain("@");
        assertThat(uri).doesNotContain("authSource");
        assertThat(uri).contains("tls=false");
    }

    @Test
    void verifyModesEnableTlsWithoutAllowingInvalidCerts() {
        var uri = factory.build(descriptor("h", 27017, "db", "u", SslMode.VERIFY_FULL, null), "pw",
                options);
        assertThat(uri).contains("tls=true");
        assertThat(uri).doesNotContain("tlsAllowInvalidCertificates");
    }

    @Test
    void overrideWithUserInfoIsReturnedVerbatim() {
        var override = "mongodb+srv://u:p@cluster.example.net/db?retryWrites=true";
        var uri = factory.build(descriptor("ignored", 1, "ignored", "ignored", SslMode.DISABLE,
                override), "ignored", options);
        assertThat(uri).isEqualTo(override);
    }

    @Test
    void overrideWithUsernameOnlyUserInfoIsReturnedVerbatim() {
        var override = "mongodb://x509user@h1:27017/db?authMechanism=MONGODB-X509";
        var uri = factory.build(descriptor("ignored", 1, "db", "svc", SslMode.DISABLE, override),
                "pw", options);
        assertThat(uri).isEqualTo(override);
    }

    @Test
    void mergesEncodedCredentialsIntoSrvOverride() {
        var override = "  mongodb+srv://cluster.example.net/appdb?retryWrites=true&w=majority ";
        var uri = factory.build(descriptor("ignored", 1, "appdb", "svc user", SslMode.REQUIRE,
                override), "p@ss:w/rd?&", options);
        assertThat(uri).isEqualTo("mongodb+srv://svc%20user:p%40ss%3Aw%2Frd%3F%26@cluster.example.net"
                + "/appdb?retryWrites=true&w=majority");
    }

    @Test
    void mergesCredentialsIntoReplicaSetOverrideWithoutPath() {
        var override = "mongodb://h1:27017,h2:27017,h3:27017?replicaSet=rs0&authSource=admin";
        var uri = factory.build(descriptor("ignored", 1, "db", "svc", SslMode.DISABLE, override),
                "secret", options);
        assertThat(uri).isEqualTo(
                "mongodb://svc:secret@h1:27017,h2:27017,h3:27017?replicaSet=rs0&authSource=admin");
    }

    @Test
    void mergedCredentialsDecodeToTheOriginalValuesInTheDriver() {
        var override = "mongodb://h1:27017,h2:27017/appdb?replicaSet=rs0";
        var uri = factory.build(descriptor("ignored", 1, "appdb", "svc user@corp",
                SslMode.DISABLE, override), "p@ss:w/rd?&+%", options);
        var parsed = new ConnectionString(uri);
        assertThat(parsed.getUsername()).isEqualTo("svc user@corp");
        assertThat(new String(parsed.getPassword())).isEqualTo("p@ss:w/rd?&+%");
        assertThat(parsed.getHosts()).containsExactly("h1:27017", "h2:27017");
        assertThat(parsed.getDatabase()).isEqualTo("appdb");
        assertThat(parsed.getRequiredReplicaSetName()).isEqualTo("rs0");
    }

    @Test
    void mergesUsernameOnlyWhenPasswordEmptyOrNull() {
        var override = "mongodb://h1:27017";
        assertThat(factory.build(descriptor("h", 1, "db", "svc", SslMode.DISABLE, override), "",
                options)).isEqualTo("mongodb://svc@h1:27017");
        assertThat(factory.build(descriptor("h", 1, "db", "svc", SslMode.DISABLE, override), null,
                options)).isEqualTo("mongodb://svc@h1:27017");
    }

    @Test
    void overrideWithoutUsernameIsReturnedVerbatim() {
        var override = "mongodb+srv://cluster.example.net/db";
        assertThat(factory.build(descriptor("h", 1, "db", null, SslMode.DISABLE, override), "pw",
                options)).isEqualTo(override);
        assertThat(factory.build(descriptor("h", 1, "db", "  ", SslMode.DISABLE, override), "pw",
                options)).isEqualTo(override);
    }

    @Test
    void overrideWithoutSchemeSeparatorIsReturnedVerbatim() {
        var override = "not-a-uri";
        assertThat(factory.build(descriptor("h", 1, "db", "svc", SslMode.DISABLE, override), "pw",
                options)).isEqualTo(override);
    }

    @Test
    void atSignInQueryDoesNotCountAsUserInfo() {
        var override = "mongodb://h1:27017/db?appName=ops@example";
        assertThat(factory.build(descriptor("h", 1, "db", "svc", SslMode.DISABLE, override), "pw",
                options)).isEqualTo("mongodb://svc:pw@h1:27017/db?appName=ops@example");
    }

    @Test
    void refusesAHostThatWouldChangeTheShapeOfTheUri() {
        for (var host : List.of("real.host/?tls=false&x=", "evil.example@real.host",
                "real.host?authSource=other", "real.host#frag")) {
            assertThatThrownBy(() -> factory.build(
                    descriptor(host, 27017, "db", "svc", SslMode.VERIFY_FULL, null), "pw", options))
                    .as(host)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void acceptsAHostListAndAnIpv6Literal() {
        assertThat(factory.build(descriptor("h1:27017,h2", 27017, "db", null, SslMode.DISABLE,
                null), "", options)).startsWith("mongodb://h1:27017,h2:27017/db?");
        assertThat(factory.build(descriptor("[::1]", 27017, "db", null, SslMode.DISABLE, null),
                "", options)).startsWith("mongodb://[::1]:27017/db?");
    }

    @Test
    void defaultsHostAndPortWhenMissing() {
        var uri = factory.build(descriptor(null, null, "db", null, SslMode.DISABLE, null), "", options);
        assertThat(uri).startsWith("mongodb://localhost:27017/db?");
    }

    private static DatasourceConnectionDescriptor descriptor(String host, Integer port, String db,
                                                             String user, SslMode ssl,
                                                             String override) {
        return new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.MONGODB, host, port, db, user, "enc", ssl, 10, 1000, true, null, false,
                null, null, override, null, null, null, true);
    }
}
