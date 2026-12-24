package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import javax.net.ssl.SSLHandshakeException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class ConnectionFailureClassifierTest {

    private static ConnectionFailureReason classify(SQLException failure) {
        return ConnectionFailureClassifier.classify(failure, failure.getMessage());
    }

    @Test
    void sslHandshakeInTheCauseChainIsSsl() {
        var failure = new SQLException("SSL error", "08006",
                new RuntimeException(new SSLHandshakeException("PKIX path building failed")));
        assertThat(classify(failure)).isEqualTo(ConnectionFailureReason.SSL);
    }

    @Test
    void serverWithoutSslIsSslByMessage() {
        assertThat(classify(new SQLException("The server does not support SSL.", "08004")))
                .isEqualTo(ConnectionFailureReason.SSL);
        assertThat(classify(new SQLException("unable to find valid certification path", "08001")))
                .isEqualTo(ConnectionFailureReason.SSL);
    }

    @Test
    void unresolvedHostIsHostNotFound() {
        assertThat(classify(new SQLException("x", "08001", new UnknownHostException("db.internal"))))
                .isEqualTo(ConnectionFailureReason.HOST_NOT_FOUND);
        assertThat(classify(new SQLException("Unknown host specified", "08006", 17868)))
                .isEqualTo(ConnectionFailureReason.HOST_NOT_FOUND);
    }

    @Test
    void refusedOrUnroutableHostIsUnreachable() {
        assertThat(classify(new SQLException("x", "08001", new ConnectException("refused"))))
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
        assertThat(classify(new SQLException("x", null, new NoRouteToHostException("no route"))))
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
    }

    @Test
    void connectionExceptionStateWithoutACauseIsUnreachable() {
        assertThat(classify(new SQLException("Communications link failure", "08S01")))
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
    }

    @Test
    void socketOrStatementTimeoutIsTimeout() {
        assertThat(classify(new SQLException("x", "08001", new SocketTimeoutException("connect"))))
                .isEqualTo(ConnectionFailureReason.TIMEOUT);
        assertThat(classify(new SQLTimeoutException("login timed out")))
                .isEqualTo(ConnectionFailureReason.TIMEOUT);
        assertThat(classify(new SQLException("Connection attempt timed out.", "08001")))
                .isEqualTo(ConnectionFailureReason.TIMEOUT);
    }

    @Test
    void invalidAuthorizationStateIsAuthentication() {
        assertThat(classify(new SQLException("password authentication failed", "28P01")))
                .isEqualTo(ConnectionFailureReason.AUTHENTICATION);
        assertThat(classify(new SQLException("Access denied for user", "28000", 1045)))
                .isEqualTo(ConnectionFailureReason.AUTHENTICATION);
    }

    @Test
    void vendorLoginCodesAreAuthentication() {
        assertThat(classify(new SQLException("Login failed for user 'sa'.", "S0001", 18456)))
                .isEqualTo(ConnectionFailureReason.AUTHENTICATION);
        assertThat(classify(new SQLException("ORA-01017: invalid credential", "72000", 1017)))
                .isEqualTo(ConnectionFailureReason.AUTHENTICATION);
    }

    @Test
    void missingDatabaseIsDatabaseNotFound() {
        assertThat(classify(new SQLException("database \"nope\" does not exist", "3D000")))
                .isEqualTo(ConnectionFailureReason.DATABASE_NOT_FOUND);
        assertThat(classify(new SQLException("Unknown database 'nope'", "42000", 1049)))
                .isEqualTo(ConnectionFailureReason.DATABASE_NOT_FOUND);
        assertThat(classify(new SQLException("Cannot open database", "S0001", 4060)))
                .isEqualTo(ConnectionFailureReason.DATABASE_NOT_FOUND);
        assertThat(classify(new SQLException("ORA-12514", "66000", 12514)))
                .isEqualTo(ConnectionFailureReason.DATABASE_NOT_FOUND);
    }

    @Test
    void sqlStateAndVendorCodesWinOverWording() {
        assertThat(classify(new SQLException("connection refused for role", "28000")))
                .isEqualTo(ConnectionFailureReason.AUTHENTICATION);
        assertThat(classify(new SQLException("Access denied: unknown database", "42000", 1049)))
                .isEqualTo(ConnectionFailureReason.DATABASE_NOT_FOUND);
    }

    @Test
    void oracleTimingTextIsNotAnAuthenticationFailure() {
        assertThat(classify(new SQLException("ORA-17002: I/O error: Connection reset, connect lapse "
                + "197 ms., Authentication lapse 0 ms.", "08006", 17002)))
                .isEqualTo(ConnectionFailureReason.HOST_UNREACHABLE);
        assertThat(classify(new SQLException("ORA-17002: I/O error: Read timed out, Authentication "
                + "lapse 5000 ms.", "08006", 17002))).isEqualTo(ConnectionFailureReason.TIMEOUT);
    }

    /** Taken from the drivers and plugins pinned in engines/&lt;id&gt;/pom.xml. */
    static Stream<Arguments> engineMessages() {
        var mongo = "Timed out while waiting for a server that matches ReadPreferenceServerSelector"
                + "{readPreference=primary}. Client view of cluster state is {type=UNKNOWN, servers="
                + "[{address=db:27017, type=UNKNOWN, state=CONNECTING, exception={%s}}]";
        var cassandra = "Could not reach any contact point, make sure you've provided valid addresses "
                + "(showing first 1 nodes, use getAllErrors() for more): Node(endPoint=/127.0.0.1:9042, "
                + "hostId=null, hashCode=401a403e): [%s]";
        var couchbase = "WaitUntilReady timed out in stage WAIT_FOR_CONFIG (spent PT10.007S in that "
                + "stage) {\"bucket\":\"b\",\"services\":{\"kv\":[{\"lastConnectAttemptFailure\":\"%s\"}]}}";
        return Stream.of(
                // MongoDB
                arguments(mongo.formatted("com.mongodb.MongoSocketException: db}, caused by "
                        + "{java.net.UnknownHostException: db"), ConnectionFailureReason.HOST_NOT_FOUND),
                arguments(mongo.formatted("com.mongodb.MongoSocketOpenException: Exception opening "
                                + "socket}, caused by {java.net.ConnectException: Connection refused"),
                        ConnectionFailureReason.HOST_UNREACHABLE),
                arguments(mongo.formatted("com.mongodb.MongoSocketReadTimeoutException: Timeout while "
                                + "receiving message}, caused by {java.net.SocketTimeoutException: Read "
                                + "timed out"), ConnectionFailureReason.TIMEOUT),
                arguments(mongo.formatted("com.mongodb.MongoSocketWriteException: Exception sending "
                                + "message}, caused by {javax.net.ssl.SSLHandshakeException: PKIX path "
                                + "building failed"), ConnectionFailureReason.SSL),
                arguments("Exception authenticating MongoCredential{mechanism=SCRAM-SHA-256, "
                        + "userName='svc', source='admin'}", ConnectionFailureReason.AUTHENTICATION),
                arguments("Failed looking up SRV record for '_mongodb._tcp.nope.example.com'.",
                        ConnectionFailureReason.HOST_NOT_FOUND),
                // Redis (Jedis)
                arguments("Failed to connect to 127.0.0.1:1.", ConnectionFailureReason.HOST_UNREACHABLE),
                arguments("WRONGPASS invalid username-password pair or user is disabled.",
                        ConnectionFailureReason.AUTHENTICATION),
                arguments("NOAUTH Authentication required.", ConnectionFailureReason.AUTHENTICATION),
                arguments("java.net.SocketTimeoutException: Read timed out",
                        ConnectionFailureReason.TIMEOUT),
                arguments("The connection to 'db' failed ssl/tls hostname verification.",
                        ConnectionFailureReason.SSL),
                arguments("Failed to create socket.", ConnectionFailureReason.UNKNOWN),
                // Cassandra / ScyllaDB
                arguments(cassandra.formatted("java.net.UnknownHostException: nope"),
                        ConnectionFailureReason.HOST_NOT_FOUND),
                arguments(cassandra.formatted("com.datastax.oss.driver.api.core.connection."
                                + "ConnectionInitException: failed to send request"),
                        ConnectionFailureReason.HOST_UNREACHABLE),
                arguments(cassandra.formatted("com.datastax.oss.driver.api.core.auth."
                                + "AuthenticationException: Authentication error on node /127.0.0.1:9042"),
                        ConnectionFailureReason.AUTHENTICATION),
                arguments(cassandra.formatted("io.netty.handler.ssl.SslHandshakeTimeoutException: "
                        + "handshake timed out after 10000ms"), ConnectionFailureReason.SSL),
                arguments("Invalid keyspace nope", ConnectionFailureReason.DATABASE_NOT_FOUND),
                arguments("Keyspace 'nope' does not exist", ConnectionFailureReason.DATABASE_NOT_FOUND),
                // Neo4j
                arguments("Unable to connect to 127.0.0.1:1, ensure the database is running and that "
                                + "there is a working network connection to it.",
                        ConnectionFailureReason.HOST_UNREACHABLE),
                arguments("The client is unauthorized due to authentication failure.",
                        ConnectionFailureReason.AUTHENTICATION),
                arguments("Failed to establish secured connection with the server",
                        ConnectionFailureReason.SSL),
                arguments("Connection to the database terminated. Please ensure that your database is "
                        + "listening on the correct host and port and that you have compatible "
                        + "encryption settings both on Neo4j server and driver.",
                        ConnectionFailureReason.SSL),
                // Elasticsearch / OpenSearch
                arguments("Search request failed with HTTP 401: {}",
                        ConnectionFailureReason.AUTHENTICATION),
                arguments("Search request timed out", ConnectionFailureReason.TIMEOUT),
                arguments("Search transport error", ConnectionFailureReason.UNKNOWN),
                // Couchbase
                arguments(couchbase.formatted("finishConnect(..) failed with error(-61): Connection "
                                + "refused: /127.0.0.1:1 - Check server ports and cluster encryption "
                                + "setting."), ConnectionFailureReason.HOST_UNREACHABLE),
                arguments(couchbase.formatted("The user does not have the right credentials to access "
                        + "the cluster"), ConnectionFailureReason.AUTHENTICATION),
                arguments(couchbase.formatted("Either the bucket with name \\\"b\\\" is not present, "
                        + "the user does not have the right privileges to access it, or the bucket is "
                        + "hibernated"), ConnectionFailureReason.DATABASE_NOT_FOUND),
                arguments("Bucket [b] not found.", ConnectionFailureReason.DATABASE_NOT_FOUND),
                arguments(couchbase.formatted("nope"), ConnectionFailureReason.TIMEOUT),
                // Snowflake
                arguments("JDBC driver encountered communication error. Message: Exception encountered "
                                + "for HTTP request: Connect to 127.0.0.1:1 [/127.0.0.1] failed: "
                                + "Connection refused.", ConnectionFailureReason.HOST_UNREACHABLE),
                arguments("JDBC driver encountered communication error. Message: HTTP status=401.",
                        ConnectionFailureReason.AUTHENTICATION),
                arguments("JDBC driver encountered communication error. Message: HTTP status=403.",
                        ConnectionFailureReason.UNKNOWN),
                arguments("JWT token is invalid.", ConnectionFailureReason.AUTHENTICATION),
                arguments("Incorrect username or password was specified.",
                        ConnectionFailureReason.AUTHENTICATION),
                // DynamoDB (AWS SDK)
                arguments("Received an UnknownHostException when attempting to interact with a "
                        + "service. See cause for the exact endpoint that is failing to resolve.",
                        ConnectionFailureReason.HOST_NOT_FOUND),
                arguments("Unable to execute HTTP request: Connection refused (SDK Attempt Count: 9)",
                        ConnectionFailureReason.HOST_UNREACHABLE),
                arguments("The security token included in the request is invalid. (Service: DynamoDb, "
                        + "Status Code: 400)", ConnectionFailureReason.AUTHENTICATION),
                arguments("Client execution did not complete before the specified timeout "
                        + "configuration: 8000 millis", ConnectionFailureReason.TIMEOUT),
                // BigQuery
                arguments("401 Unauthorized GET http://127.0.0.1:1/bigquery/v2/projects/p/datasets",
                        ConnectionFailureReason.AUTHENTICATION),
                arguments("Error getting access token for service account: 400 Bad Request POST "
                        + "https://oauth2.googleapis.com/token {\"error\":\"invalid_grant\"}, iss: svc",
                        ConnectionFailureReason.AUTHENTICATION),
                arguments("403 Forbidden", ConnectionFailureReason.AUTHENTICATION),
                arguments("Connection refused", ConnectionFailureReason.HOST_UNREACHABLE),
                // Databricks
                arguments("Databricks API returned HTTP 401", ConnectionFailureReason.AUTHENTICATION),
                arguments("Invalid access token", ConnectionFailureReason.AUTHENTICATION),
                arguments("Databricks API request failed: ConnectException",
                        ConnectionFailureReason.HOST_UNREACHABLE),
                arguments("Databricks API request timed out: HTTP connect timed out",
                        ConnectionFailureReason.TIMEOUT));
    }

    @ParameterizedTest
    @MethodSource("engineMessages")
    void engineMessagesAreClassifiedByWording(String message, ConnectionFailureReason expected) {
        assertThat(ConnectionFailureClassifier.classifyMessage(message)).isEqualTo(expected);
    }

    @Test
    void digitsThatAreNotAnHttpStatusAreNotAnAuthenticationFailure() {
        assertThat(ConnectionFailureClassifier.classifyMessage("Unexpected reply from 10.0.0.1:401"))
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
        assertThat(ConnectionFailureClassifier.classifyMessage("GET http://db:403/ gave no reply"))
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
        assertThat(ConnectionFailureClassifier.classifyMessage("hashCode=401a403e"))
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
    }

    @Test
    void aMissingOrUnfamiliarMessageIsUnknown() {
        assertThat(ConnectionFailureClassifier.classifyMessage(null))
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
        assertThat(ConnectionFailureClassifier.classifyMessage("Something odd happened"))
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
    }

    @Test
    void anythingElseIsUnknown() {
        assertThat(classify(new SQLException("syntax error", "42601")))
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
        assertThat(classify(new SQLException((String) null)))
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
    }

    @Test
    void aSelfReferencingCauseDoesNotLoop() {
        var failure = new SQLException("odd", "42000") {
            @Override
            public synchronized Throwable getCause() {
                return this;
            }
        };
        assertThat(classify(failure)).isEqualTo(ConnectionFailureReason.UNKNOWN);
    }
}
