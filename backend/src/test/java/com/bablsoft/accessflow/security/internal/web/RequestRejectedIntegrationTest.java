package com.bablsoft.accessflow.security.internal.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.bablsoft.accessflow.CapturedLogs;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.api.ApiKeyService;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * What a request gets when the HTTP firewall refuses it, on a real Tomcat. The firewall refuses
 * some requests when they arrive (a method or URL it does not allow, a refused value in a header
 * Spring MVC reads late) and others only when something reads the offending header: a filter, the
 * audit context a controller asks for, a controller's own binding. Each is a 400 that says so,
 * with nothing done, no header or parameter quoted, and nothing of one left in a log or in an
 * error marked on an observation. On a real server because that is where the answers differed:
 * the container dispatches a {@code sendError} to {@code /error}, which MockMvc does not, and
 * requests are written to a socket so that a header reaches Tomcat byte for byte. Byte 0x85 is
 * U+0085 once Tomcat has read it, a control character.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class RequestRejectedIntegrationTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String PASSWORD = "Password123!";
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String EXPORT = "/api/v1/queries/export.csv";
    private static final Pattern ACCESS_TOKEN = Pattern.compile("\"access_token\":\"([^\"]+)\"");
    private static final int ANSWER_TIMEOUT_MILLIS = 30_000;
    private static final Observed OBSERVED = new Observed();

    private static String passwordHash;

    @LocalServerPort int port;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObservationRegistry observationRegistry;
    @Autowired ApiKeyService apiKeyService;
    // Beans are built lazily under test, and nothing else asks for the MCP endpoint's.
    @Autowired McpStatelessSyncServer mcpServer;
    @Value("${accessflow.cors.allowed-origin}") String allowedOrigin;

    @BeforeEach
    void observe() {
        OBSERVED.listenTo(observationRegistry);
    }

    @Test
    void aHeaderAFilterReadsIsRefused() throws IOException {
        var exchange = send("POST", LOGIN, Map.of("Authorization", "Bearer filter-marker\u0085"), "{}");

        assertRefused(exchange, "filter-marker");
    }

    @Test
    void aHeaderTheAuditContextNeedsIsRefused() throws IOException {
        var user = saveUser();

        var exchange = send("POST", LOGIN, Map.of("User-Agent", "agent-marker\u0085"), signIn(user, PASSWORD));

        assertNothingDone(user, exchange);
        assertRefused(exchange, "agent-marker");
    }

    @Test
    void aHeaderAControllerBindsIsRefused() throws IOException {
        var exchange = send("POST", "/api/v1/integrations/jira/webhook/" + UUID.randomUUID(),
                Map.of("X-AccessFlow-Signature", "sha256=bound-marker\u0085"), "{}");

        assertRefused(exchange, "bound-marker");
    }

    // Refused when it arrives, before any filter of the application runs: a semicolon in the path.
    @Test
    void aUrlTheFirewallDoesNotAllowIsRefused() throws IOException {
        var exchange = send("GET", "/api/v1/auth/setup-status;url-marker=1", Map.of(), null);

        assertRefused(exchange, "url-marker");
    }

    @Test
    void aMethodTheFirewallDoesNotAllowIsRefused() throws IOException {
        var exchange = send("METHODMARKER", "/api/v1/auth/setup-status", Map.of(), null);

        assertRefused(exchange, "METHODMARKER");
    }

    // The SCIM token filter reads Authorization before a SCIM controller could answer in the SCIM
    // envelope, so this one is a ProblemDetail like the rest.
    @Test
    void aScimHeaderAFilterReadsIsRefused() throws IOException {
        var exchange = send("GET", "/scim/v2/Users", Map.of("Authorization", "Bearer scim-marker\u0085"), null);

        assertRefused(exchange, "scim-marker");
    }

    // Spring MVC reads Accept after a controller has returned, to choose the form of the answer,
    // and reads it again while it looks for an exception handler. Checked only then, a refused
    // Accept turned a sign-in that had happened into an error answer.
    @Test
    void aRefusedAcceptIsRefusedBeforeAnythingIsDone() throws IOException {
        var user = saveUser();

        var exchange = send("POST", LOGIN, Map.of("Accept", "application/json;x=accept-marker\u0085"),
                signIn(user, PASSWORD));

        assertNothingDone(user, exchange);
        assertRefused(exchange, "accept-marker");
    }

    // Spring MVC reads these after a controller has answered, once the answer carries an ETag, a
    // Last-Modified or a file. None does, this export's ResponseEntity included, so the values
    // went unchecked and the request was served; they are refused on arrival, so that the first
    // answer to carry one cannot be refused after it was made.
    @ParameterizedTest
    @ValueSource(strings = {"If-Match", "If-None-Match", "If-Modified-Since", "If-Unmodified-Since", "If-Range",
        "Range"})
    void aRefusedConditionalOrRangeHeaderIsRefusedWhenTheRequestArrives(String header) throws IOException {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Authorization", "Bearer " + accessToken(saveUser()));
        var served = send("GET", EXPORT, headers, null);
        headers.put(header, "\"late-marker\u0085\"");

        var refused = send("GET", EXPORT, headers, null);

        assertThat(served.status()).as(served.body()).isEqualTo(200);
        assertRefused(refused, "late-marker");
    }

    // The same for every header: whichever one holds the refused byte, a sign-in is either
    // refused with nothing done or carried out and answered 200. A header nothing reads is not
    // checked, so most of these are served; what must never be seen is a sign-in that happened
    // and an answer that says it did not.
    @ParameterizedTest
    @ValueSource(strings = {"Accept", "Accept-Charset", "Accept-Encoding", "Accept-Language", "Authorization",
        "Cache-Control", "Cookie", "Forwarded", "If-Match", "If-Modified-Since", "If-None-Match", "If-Range",
        "If-Unmodified-Since", "Origin", "Pragma", "Range", "Referer", "TE", "User-Agent", "Via",
        "X-AccessFlow-Application", "X-AccessFlow-CI", "X-AccessFlow-On-Behalf-Of", "X-AccessFlow-Signature",
        "X-API-Key", "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Proto", "X-Request-Id",
        "X-Requested-With", "X-Unrelated", "traceparent"})
    void aRefusedHeaderNeverLeavesASignInHalfDone(String header) throws IOException {
        var user = saveUser();

        var exchange = send("POST", LOGIN, Map.of(header, "m=matrix-marker\u0085"), signIn(user, PASSWORD));

        if (exchange.status() == 200) {
            assertThat(auditActions(user)).as(header).containsExactly("USER_LOGIN");
            assertThat(exchange.head()).as(header).containsIgnoringCase("Set-Cookie");
            assertNothingOfItLeft(exchange, "matrix-marker");
        } else {
            assertNothingDone(user, exchange);
            assertRefused(exchange, "matrix-marker");
        }
    }

    // Spring's own loggers print the firewall's message at DEBUG, and Spring Security's
    // observations mark it on the trace span; left as Spring Security words it, it quotes the
    // header. The first assertion is on a line of Spring's, to show that its DEBUG was being
    // read; the second is on the application's own, the one place that says what was refused.
    @Test
    void atDebugNothingOfARefusedHeaderIsPrintedEither() throws IOException {
        var user = saveUser();
        var loggers = List.of((Logger) LoggerFactory.getLogger("org.springframework.web"),
                (Logger) LoggerFactory.getLogger("org.springframework.security"),
                (Logger) LoggerFactory.getLogger("com.bablsoft.accessflow.security"));
        loggers.forEach(logger -> logger.setLevel(Level.DEBUG));
        try {
            var inAFilter = send("POST", LOGIN, Map.of("Authorization", "Bearer debug-filter-marker\u0085"), "{}");
            var forAController = send("POST", LOGIN, Map.of("User-Agent", "debug-agent-marker\u0085"),
                    signIn(user, PASSWORD));

            assertThat(forAController.logged()).contains("RequestRejectedException: The request was rejected: "
                    + "the value of the User-Agent header is not allowed");
            assertThat(inAFilter.logged())
                    .contains("Refused by the HTTP firewall: the value of the Authorization header is not allowed");
            assertRefused(inAFilter, "debug-filter-marker");
            assertRefused(forAController, "debug-agent-marker");
        } finally {
            loggers.forEach(logger -> logger.setLevel(null));
        }
    }

    // X-AccessFlow-Application names the calling application for the audit row, and a value the
    // firewall refuses is dropped: the request is served and its row carries no application.
    @Test
    void anApplicationHeaderTheFirewallRefusesIsDropped() throws IOException {
        var user = saveUser();

        var exchange = send("POST", LOGIN, Map.of("X-AccessFlow-Application", "app-marker\u0085"),
                signIn(user, "wrong-password"));

        assertThat(exchange.status()).as(exchange.body()).isEqualTo(401);
        assertThat(jdbcTemplate.queryForList(
                "SELECT action, (metadata -> 'application_name') IS NOT NULL AS named "
                        + "FROM audit_log WHERE organization_id = ?", user.getOrganization().getId()))
                .containsExactly(Map.of("action", "USER_LOGIN_FAILED", "named", false));
        assertNothingOfItLeft(exchange, "app-marker");
    }

    // Not so on /mcp: its transport reads every header of a request before a tool runs, so any
    // header the firewall refuses, that one included, refuses the request.
    @Test
    void onTheMcpEndpointAnyRefusedHeaderRefusesTheRequest() throws IOException {
        var user = saveUser();
        var headers = new LinkedHashMap<String, String>();
        headers.put("X-API-Key", apiKeyService.issue(user.getId(), user.getOrganization().getId(),
                "refused-header", null).rawKey());
        headers.put("Accept", "application/json, text/event-stream");
        var listTools = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";

        var served = send("POST", "/mcp", headers, listTools);
        headers.put("X-AccessFlow-Application", "mcp-marker\u0085");
        var refused = send("POST", "/mcp", headers, listTools);

        assertThat(served.status()).as(served.body()).isEqualTo(200);
        assertRefused(refused, "mcp-marker");
    }

    // Nor on the WebSocket handshake, which copies every header of the request before it upgrades
    // the connection. HTTP/1.1, as an upgrade needs; the server closes a connection it answers 400.
    @Test
    void onTheWebSocketHandshakeAnyRefusedHeaderRefusesTheRequest() throws IOException {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Connection", "Upgrade");
        headers.put("Upgrade", "websocket");
        headers.put("Sec-WebSocket-Version", "13");
        headers.put("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==");
        headers.put("Origin", allowedOrigin);
        headers.put("X-Unrelated", "m=ws-marker\u0085");

        var refused = send("GET", "/ws?token=" + accessToken(saveUser()), "HTTP/1.1", headers, null);

        assertRefused(refused, "ws-marker");
    }

    // Every part is reported, not only the first to fail: the status says nothing about the log.
    // An error is marked on an observation only for a refusal inside the security filters, so
    // that is where the last line can fail.
    private static void assertRefused(Exchange exchange, String marker) {
        assertSoftly(softly -> {
            softly.assertThat(exchange.status()).as(exchange.body()).isEqualTo(400);
            softly.assertThat(exchange.body()).as("the answer")
                    .contains("\"error\":\"REQUEST_REJECTED\"").doesNotContain(marker);
            softly.assertThat(exchange.logged()).as("the log").doesNotContain(marker);
            softly.assertThat(exchange.observed().started()).as("observations heard")
                    .contains("http.server.requests");
            softly.assertThat(exchange.observed().errors()).as("errors marked on an observation")
                    .noneMatch(error -> error.contains(marker));
        });
    }

    // Neither in a log line nor on an observation, which is what a tracing backend is sent. The
    // request's own observation must have been heard, or the second half would prove nothing.
    private static void assertNothingOfItLeft(Exchange exchange, String marker) {
        assertThat(exchange.logged()).doesNotContain(marker);
        assertThat(exchange.observed().started()).contains("http.server.requests");
        assertThat(exchange.observed().errors()).noneMatch(error -> error.contains(marker));
    }

    private void assertNothingDone(UserEntity user, Exchange exchange) {
        assertThat(auditActions(user)).as(exchange.head()).isEmpty();
        assertThat(exchange.head()).doesNotContainIgnoringCase("Set-Cookie");
        assertThat(jdbcTemplate.queryForObject("SELECT last_login_at FROM users WHERE id = ?",
                Timestamp.class, user.getId())).isNull();
    }

    private List<String> auditActions(UserEntity user) {
        return jdbcTemplate.queryForList("SELECT action FROM audit_log WHERE organization_id = ?",
                String.class, user.getOrganization().getId());
    }

    private String accessToken(UserEntity user) throws IOException {
        var signedIn = send("POST", LOGIN, Map.of(), signIn(user, PASSWORD));
        var token = ACCESS_TOKEN.matcher(signedIn.body());
        assertThat(token.find()).as(signedIn.body()).isTrue();
        return token.group(1);
    }

    private static String signIn(UserEntity user, String password) {
        return "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(user.getEmail(), password);
    }

    private UserEntity saveUser() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Refused request " + org.getId());
        org.setSlug("refused-request-" + org.getId());
        organizationRepository.save(org);
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("refused-request-" + user.getId() + "@example.com");
        user.setDisplayName("Refused Request");
        user.setPasswordHash(passwordHash());
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String passwordHash() {
        if (passwordHash == null) {
            passwordHash = passwordEncoder.encode(PASSWORD);
        }
        return passwordHash;
    }

    /** One answer, and what the application logged and observed while giving it. */
    private record Exchange(int status, String head, String body, String logged, Capture observed) {
    }

    /** One HTTP/1.0 request, so the answer is not chunked and the server closes the connection. */
    private Exchange send(String method, String pathAndQuery, Map<String, String> headers, String json)
            throws IOException {
        return send(method, pathAndQuery, "HTTP/1.0", headers, json);
    }

    /**
     * One request, with header values written as the bytes of their ISO-8859-1 characters. The
     * answer is read until the server closes the connection; one that never did fails the test
     * after the timeout, where it would otherwise hang the suite.
     */
    private Exchange send(String method, String pathAndQuery, String protocol, Map<String, String> headers,
                          String json) throws IOException {
        var body = json == null ? new byte[0] : json.getBytes(StandardCharsets.UTF_8);
        var head = new StringBuilder(method).append(' ').append(pathAndQuery).append(' ').append(protocol)
                .append("\r\n").append("Host: ").append(LOOPBACK).append(':').append(port).append("\r\n");
        if (json != null) {
            head.append("Content-Type: application/json\r\n")
                    .append("Content-Length: ").append(body.length).append("\r\n");
        }
        headers.forEach((name, value) -> head.append(name).append(": ").append(value).append("\r\n"));
        head.append("\r\n");
        var observed = OBSERVED.begin();
        try (var logs = CapturedLogs.start(); var socket = new Socket(LOOPBACK, port)) {
            socket.setSoTimeout(ANSWER_TIMEOUT_MILLIS);
            socket.getOutputStream().write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().write(body);
            socket.getOutputStream().flush();
            var answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int blankLine = answer.indexOf("\r\n\r\n");
            assertThat(blankLine).as(answer).isPositive();
            return new Exchange(Integer.parseInt(answer.substring(9, 12)), answer.substring(0, blankLine),
                    answer.substring(blankLine + 4), logs.text(), observed);
        } finally {
            OBSERVED.end();
        }
    }

    /** The observations that started, and the errors marked on any, while one request was in flight. */
    private record Capture(List<String> started, List<String> errors) {
    }

    /**
     * Hears the application's observations while a request of this class is in flight. A handler
     * cannot be taken off a registry again, so it stays on, and declines every observation, once
     * the request is over.
     */
    private static final class Observed implements ObservationHandler<Observation.Context> {

        private final Set<ObservationRegistry> registries = Collections.newSetFromMap(new IdentityHashMap<>());
        private volatile Capture capture;

        synchronized void listenTo(ObservationRegistry registry) {
            if (registries.add(registry)) {
                registry.observationConfig().observationHandler(this);
            }
        }

        Capture begin() {
            capture = new Capture(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());
            return capture;
        }

        void end() {
            capture = null;
        }

        @Override
        public boolean supportsContext(Observation.Context context) {
            return capture != null;
        }

        @Override
        public void onStart(Observation.Context context) {
            var current = capture;
            if (current != null) {
                current.started().add(String.valueOf(context.getName()));
            }
        }

        @Override
        public void onError(Observation.Context context) {
            var current = capture;
            if (current != null) {
                var text = new StringBuilder();
                for (var error = context.getError(); error != null; error = error.getCause()) {
                    text.append(error).append('\n');
                }
                current.errors().add(text.toString());
            }
        }
    }
}
