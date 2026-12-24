package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectionFailureDiagnosticsTest {

    private final List<String> lookedUp = new ArrayList<>();
    private boolean hostResolves = true;
    private final ConnectionFailureDiagnostics failures = new ConnectionFailureDiagnostics(host -> {
        lookedUp.add(host);
        return hostResolves;
    });

    private ConnectionFailureReason reasonOf(String message, String host, String urlOverride) {
        return failures.reclassify(new DatasourceConnectionTestException(message),
                descriptor(host, urlOverride)).reason();
    }

    private static DatasourceConnectionDescriptor descriptor(String host, String urlOverride) {
        return descriptor(DbType.MONGODB, host, urlOverride);
    }

    private static DatasourceConnectionDescriptor descriptor(DbType dbType, String host,
                                                             String urlOverride) {
        return new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                dbType, host, 1234, "db", "svc", "ENC", SslMode.DISABLE, 5, 1000, false,
                null, false, null, null, urlOverride, null, null, null, true);
    }

    @ParameterizedTest
    @EnumSource(value = ConnectionFailureReason.class, names = "UNKNOWN",
            mode = EnumSource.Mode.EXCLUDE)
    void aFailureThatAlreadyHasAReasonIsReturnedUntouched(ConnectionFailureReason reason) {
        hostResolves = false;
        var failure = new DatasourceConnectionTestException("Connection refused", reason);

        assertThat(failures.reclassify(failure, descriptor("db.corp", null))).isSameAs(failure);
        assertThat(lookedUp).isEmpty();
    }

    @Test
    void keepsTheMessageAndTheOriginalAsCause() {
        var failure = new DatasourceConnectionTestException("Connection refused");

        var classified = failures.reclassify(failure, descriptor("db.corp", null));

        assertThat(classified.reason()).isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
        assertThat(classified).hasMessage("Connection refused").hasCause(failure);
    }

    /** What Neo4j, Databricks, Redis, Snowflake, BigQuery and Elasticsearch report. */
    @ParameterizedTest
    @ValueSource(strings = {
            "Unable to connect to nope.invalid:7687, ensure the database is running and that there "
                    + "is a working network connection to it.",
            "Databricks API request failed: ConnectException",
            "Failed to create socket.",
            "JDBC driver encountered communication error. Message: Exception encountered for HTTP "
                    + "request: nope.invalid.",
            "nope.invalid",
            "Search transport error"
    })
    void anInconclusiveMessageForAHostThatDoesNotResolveIsHostNotFound(String message) {
        hostResolves = false;

        assertThat(reasonOf(message, "nope.invalid", null))
                .isEqualTo(ConnectionFailureReason.HOST_NOT_FOUND);
        assertThat(lookedUp).containsExactly("nope.invalid");
    }

    @ParameterizedTest
    @CsvSource({
            "Connection refused, HOST_UNREACHABLE",
            "Read timed out, TIMEOUT",
            "Search transport error, UNKNOWN",
    })
    void theWordingStandsWhenTheHostResolves(String message, ConnectionFailureReason expected) {
        assertThat(reasonOf(message, "db.corp", null)).isEqualTo(expected);
        assertThat(lookedUp).containsExactly("db.corp");
    }

    @ParameterizedTest
    @CsvSource({
            "The client is unauthorized due to authentication failure., AUTHENTICATION",
            "SSLHandshakeException, SSL",
            "java.net.UnknownHostException: x, HOST_NOT_FOUND",
            "Invalid keyspace nope, DATABASE_NOT_FOUND",
    })
    void aConclusiveMessageNeedsNoLookup(String message, ConnectionFailureReason expected) {
        hostResolves = false;

        assertThat(reasonOf(message, "db.corp", null)).isEqualTo(expected);
        assertThat(lookedUp).isEmpty();
    }

    @Test
    void theHostNameItselfIsNotReadAsAReason() {
        assertThat(reasonOf("Unable to connect to TLS-db.corp:7687, ensure the database is running",
                "tls-db.corp", null)).isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
    }

    @ParameterizedTest
    @CsvSource({
            "neo4j+s://graph.example.com:7687, graph.example.com",
            "jdbc:snowflake://acct.example.com/?warehouse=WH, acct.example.com",
            "JDBC:snowflake://acct.example.com, acct.example.com",
            "http://localhost:8000, localhost",
            "https://my_org-acct.example.com/x, my_org-acct.example.com",
            "bolt://user@graph.example.com, graph.example.com",
            "bolt://[::1]:7687, [::1]",
            "/sql/1.0/warehouses/abc, field.example.com",
            "'', field.example.com",
    })
    void looksUpTheHostTheEngineContacted(String urlOverride, String expected) {
        reasonOf("Connection refused", " field.example.com ", urlOverride);

        assertThat(lookedUp).containsExactly(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://", "https://not a url", "https:///path-only", "bolt://[::1",
            "mongodb://a.example.com:27017,b.example.com/app", "mongodb+srv://cluster0.example.com"})
    void anOverrideThatIsNotOneAddressableHostIsNotLookedUp(String urlOverride) {
        hostResolves = false;

        assertThat(reasonOf("Connection refused", "field.example.com", urlOverride))
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
        assertThat(lookedUp).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "db.example.com:27018, db.example.com",
            "acct.example.com/?warehouse=WH, acct.example.com",
            "::1, ::1",
            "'a.example.com:27017,b.example.com', ",
    })
    void aHostFieldThatIsNotABareNameIsRead(String host, String expected) {
        hostResolves = false;

        var reason = reasonOf("Connection refused", host, null);

        if (expected == null) {
            assertThat(reason).isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
            assertThat(lookedUp).isEmpty();
        } else {
            assertThat(lookedUp).containsExactly(expected);
        }
    }

    /** A Couchbase host may be an SRV name, which has no address, so only the SDK's word counts. */
    @ParameterizedTest
    @CsvSource({
            "cb.example.com, HOST_NOT_FOUND",
            "Did not observe any item, TIMEOUT",
            "Connection refused: cb.example.com, HOST_UNREACHABLE",
    })
    void couchbaseIsNeverLookedUp(String attemptFailure, ConnectionFailureReason expected) {
        hostResolves = false;
        var failure = new DatasourceConnectionTestException("WaitUntilReady timed out in stage "
                + "WAIT_FOR_CONFIG {\"kv\":[{\"lastConnectAttemptFailure\":\"" + attemptFailure + "\"}]}");

        assertThat(failures.reclassify(failure, descriptor(DbType.COUCHBASE, "cb.example.com", null))
                .reason()).isEqualTo(expected);
        assertThat(failures.reclassify(new DatasourceConnectionTestException(null),
                descriptor(DbType.COUCHBASE, "cb.example.com", null)).reason())
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
        assertThat(lookedUp).isEmpty();
    }

    /** mssql-jdbc 12.10 passes no cause on, and once the JVM has cached the miss, no wording. */
    @ParameterizedTest
    @CsvSource({"false, HOST_NOT_FOUND", "true, HOST_UNREACHABLE"})
    void aJdbcFailureThatNamesNoCauseIsLookedUp(boolean resolves, ConnectionFailureReason expected) {
        hostResolves = resolves;
        var failure = new SQLException("The TCP/IP connection to the host db.corp, port 1433 has "
                + "failed. Error: \"db.corp. Verify the connection properties.\"", "08S01");

        assertThat(failures.classify(failure, "jdbc:sqlserver://db.corp:1433;databaseName=app"))
                .isEqualTo(expected);
        assertThat(lookedUp).containsExactly("db.corp");
    }

    @Test
    void aConclusiveJdbcFailureOrAUrlWithoutAHostNeedsNoLookup() {
        hostResolves = false;

        assertThat(failures.classify(new SQLException("bad password", "28P01"),
                "jdbc:postgresql://db.corp:5432/app"))
                .isEqualTo(ConnectionFailureReason.AUTHENTICATION);
        assertThat(failures.classify(new SQLException("Connection reset", "08006"),
                "jdbc:oracle:thin:@db.corp:1521/app"))
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
        assertThat(lookedUp).isEmpty();
    }

    @Test
    void aCloudEngineWithoutAHostIsNotLookedUp() {
        hostResolves = false;

        assertThat(reasonOf("Connection refused", null, null))
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
        assertThat(reasonOf(null, " ", null)).isEqualTo(ConnectionFailureReason.UNKNOWN);
        assertThat(lookedUp).isEmpty();
    }

    @Test
    void theRealLookupTellsAResolvableHostFromAnUnresolvableOne() {
        var real = new ConnectionFailureDiagnostics();
        var failure = new DatasourceConnectionTestException("Connection refused");

        assertThat(real.reclassify(failure, descriptor("127.0.0.1", null)).reason())
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
        assertThat(real.reclassify(failure, descriptor("nope.invalid", null)).reason())
                .isEqualTo(ConnectionFailureReason.HOST_NOT_FOUND);
    }
}
