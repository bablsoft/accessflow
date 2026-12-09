package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives the real Snowflake driver through the engine's connection path against a local stub of
 * the Snowflake REST protocol, on a JVM started the way the backend is — no {@code --add-opens}.
 *
 * <p>The stub behaves like Snowflake where it matters for #1340: it answers a query in the Arrow
 * result format unless the login request carried the session parameter
 * {@code JDBC_QUERY_RESULT_FORMAT=JSON}. An Arrow answer makes the driver build its
 * {@code RootAllocator}, which cannot initialise without {@code --add-opens=java.base/java.nio}
 * and fails the statement — so these tests fail if the engine stops pinning the JSON format.
 */
class SnowflakeResultFormatIT {

    private static final Pattern JSON_FORMAT_REQUESTED = Pattern.compile(
            "\"JDBC_QUERY_RESULT_FORMAT\"\\s*:\\s*\"JSON\"", Pattern.CASE_INSENSITIVE);
    private static final String LOGIN_PATH = "/session/v1/login-request";
    private static final String QUERY_PATH = "/queries/v1/query-request";

    private final List<String> servedQueryFormats = new CopyOnWriteArrayList<>();
    private volatile boolean jsonRequested;
    private HttpServer server;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    @Test
    void connectionTestSucceedsWithoutAddOpens() {
        var factory = new SnowflakeConnectionFactory(ciphertext -> ciphertext,
                SnowflakeEngineSettings.from(Map.of()));
        var probe = new SnowflakeConnectionProbe(factory, TestMessages.keyEcho());

        var result = probe.test(descriptor(""));

        assertThat(result.ok()).isTrue();
        assertThat(jsonRequested).isTrue();
        assertThat(servedQueryFormats).containsExactly("json");
    }

    @Test
    void queryResultsAreReadableWithoutAddOpens() throws Exception {
        var factory = new SnowflakeConnectionFactory(ciphertext -> ciphertext,
                SnowflakeEngineSettings.from(Map.of()));

        try (var connection = factory.open(descriptor(""));
             var statement = connection.prepareStatement("SELECT 1");
             var resultSet = statement.executeQuery()) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getInt(1)).isEqualTo(1);
            assertThat(resultSet.next()).isFalse();
        }

        assertThat(servedQueryFormats).containsExactly("json");
    }

    @Test
    void aUrlOverrideAskingForArrowStillGetsJson() {
        var factory = new SnowflakeConnectionFactory(ciphertext -> ciphertext,
                SnowflakeEngineSettings.from(Map.of()));
        var probe = new SnowflakeConnectionProbe(factory, TestMessages.keyEcho());

        var result = probe.test(descriptor("&JDBC_QUERY_RESULT_FORMAT=ARROW"));

        assertThat(result.ok()).isTrue();
        assertThat(servedQueryFormats).containsExactly("json");
    }

    private DatasourceConnectionDescriptor descriptor(String extraUrlParameters) {
        var url = "jdbc:snowflake://localhost:" + server.getAddress().getPort()
                + "/?ssl=off&account=stub" + extraUrlParameters;
        return new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.SNOWFLAKE, "localhost", 443, "DB", "svc", "pw", SslMode.REQUIRE,
                1, 1000, false, null, false, null, "snowflake", url,
                null, null, null, true);
    }

    private void handle(HttpExchange exchange) throws IOException {
        var path = exchange.getRequestURI().getPath();
        var body = requestBody(exchange);
        String response;
        if (LOGIN_PATH.equals(path)) {
            jsonRequested = JSON_FORMAT_REQUESTED.matcher(body).find();
            response = LOGIN_RESPONSE;
        } else if (QUERY_PATH.equals(path)) {
            var format = jsonRequested ? "json" : "arrow";
            servedQueryFormats.add(format);
            response = jsonRequested ? JSON_QUERY_RESPONSE : ARROW_QUERY_RESPONSE;
        } else {
            response = GENERIC_RESPONSE;
        }
        var bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String requestBody(HttpExchange exchange) throws IOException {
        var gzip = "gzip".equalsIgnoreCase(
                exchange.getRequestHeaders().getFirst("Content-Encoding"));
        try (InputStream raw = exchange.getRequestBody();
             InputStream in = gzip ? new GZIPInputStream(raw) : raw) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static final String GENERIC_RESPONSE = """
            {"data": {}, "code": null, "message": null, "success": true}
            """;

    private static final String LOGIN_RESPONSE = """
            {"data": {
               "masterToken": "master-token", "token": "session-token",
               "validityInSeconds": 3600, "masterValidityInSeconds": 14400,
               "displayUserName": "SVC", "serverVersion": "10.41.0", "firstLogin": false,
               "remMeToken": null, "remMeValidityInSeconds": 0, "healthCheckInterval": 45,
               "newClientForUpgrade": null, "sessionId": 1, "idToken": null,
               "parameters": [{"name": "AUTOCOMMIT", "value": true}],
               "sessionInfo": {"databaseName": "DB", "schemaName": "PUBLIC",
                               "warehouseName": "WH", "roleName": "R"}},
             "code": null, "message": null, "success": true}
            """;

    private static final String QUERY_RESPONSE_TEMPLATE = """
            {"data": {
               "parameters": [],
               "rowtype": [{"name": "1", "database": "", "schema": "", "table": "",
                            "nullable": false, "length": null, "type": "fixed", "scale": 0,
                            "precision": 1, "byteLength": null, "collation": null}],
               %s,
               "total": 1, "returned": 1, "queryId": "01b0a1b2-0000-0000-0000-000000000001",
               "databaseProvider": null, "finalDatabaseName": "DB",
               "finalSchemaName": "PUBLIC", "finalWarehouseName": "WH", "finalRoleName": "R",
               "numberOfBinds": 0, "arrayBindSupported": false, "statementTypeId": 4096,
               "version": 1, "sendResultTime": 1700000000000, "queryResultFormat": "%s"},
             "code": null, "message": null, "success": true}
            """;

    private static final String JSON_QUERY_RESPONSE =
            QUERY_RESPONSE_TEMPLATE.formatted("\"rowset\": [[\"1\"]]", "json");

    private static final String ARROW_QUERY_RESPONSE =
            QUERY_RESPONSE_TEMPLATE.formatted("\"rowsetBase64\": \"\"", "arrow");
}
