package com.bablsoft.accessflow.security.internal.oauth2;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.security.api.OAuth2ProviderType;
import com.bablsoft.accessflow.security.internal.persistence.entity.OAuth2ConfigEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.OAuth2ConfigRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A whole OAuth2 sign-in on a real Tomcat: the authorization redirect, the provider's callback,
 * the code exchange and the user lookup against a provider stood up on the loopback interface,
 * then {@link OAuth2LoginSuccessHandler} and the audit row in PostgreSQL. Requests are written
 * to a socket, so a header reaches Tomcat byte for byte.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OAuth2SignInAuditIntegrationTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final int ANSWER_TIMEOUT_MILLIS = 30_000;
    private static final String REGISTRATION = "github_enterprise";
    private static final String EMAIL = "octo-" + UUID.randomUUID() + "@example.com";
    private static final Pattern STATUS = Pattern.compile("^HTTP/1\\.1 (\\d{3})");
    private static final Pattern LOCATION = Pattern.compile("(?im)^Location: (\\S+)\\r?$");
    private static final Pattern SESSION = Pattern.compile("(?im)^Set-Cookie: (JSESSIONID=[^;\\r\\n]+)");

    @LocalServerPort int port;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired OAuth2ConfigRepository oauth2ConfigRepository;
    @Autowired DynamicClientRegistrationRepository clientRegistrationRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired OAuth2RedirectProperties redirectProperties;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuditLogService auditLogService;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;

    private HttpServer provider;
    private UUID organizationId;
    private OAuth2ConfigEntity config;

    @BeforeAll
    void startProviderAndRegisterIt() throws IOException {
        provider = HttpServer.create(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), 0);
        provider.createContext("/login/oauth/access_token", exchange -> json(exchange, """
                {"access_token":"provider-token","token_type":"bearer","scope":"read:user user:email"}
                """));
        provider.createContext("/api/v3/user/emails", exchange -> json(exchange, """
                [{"email":"%s","primary":true,"verified":true}]
                """.formatted(EMAIL)));
        provider.createContext("/api/v3/user", exchange -> json(exchange, """
                {"id":4242,"login":"octo","name":"Octo Cat","email":"%s"}
                """.formatted(EMAIL)));
        provider.start();

        // The sign-in resolves the deployment's one organization, so the class keeps one.
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("OAuth2 sign-in audit");
        org.setSlug("oauth2-sign-in-audit-" + org.getId());
        organizationRepository.save(org);
        organizationId = org.getId();

        config = new OAuth2ConfigEntity();
        config.setId(UUID.randomUUID());
        config.setOrganizationId(organizationId);
        config.setProvider(OAuth2ProviderType.GITHUB_ENTERPRISE);
        config.setBaseUrl("http://" + LOOPBACK + ":" + provider.getAddress().getPort());
        config.setClientId("client-id");
        config.setClientSecretEncrypted(encryptionService.encrypt("client-secret"));
        config.setActive(true);
        oauth2ConfigRepository.save(config);
        // A registration another class left cached in this shared context would point elsewhere:
        // the event drops it, after commit and on another thread.
        publish(new OAuth2ConfigUpdatedEvent(organizationId, OAuth2ProviderType.GITHUB_ENTERPRISE, true));
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(clientRegistrationRepository.findByRegistrationId(REGISTRATION)
                        .getProviderDetails().getTokenUri()).startsWith(config.getBaseUrl()));
    }

    @AfterAll
    void stopProviderAndForgetIt() {
        // Either is unset when the set-up before the first test did not get that far.
        if (provider != null) {
            provider.stop(0);
        }
        if (config == null) {
            return;
        }
        // Leave nothing cached for the next class in this context: its registration would name a
        // port nobody listens on any more.
        oauth2ConfigRepository.deleteById(config.getId());
        publish(new OAuth2ConfigDeletedEvent(organizationId, OAuth2ProviderType.GITHUB_ENTERPRISE));
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(clientRegistrationRepository.findByRegistrationId(REGISTRATION)).isNull());
    }

    @BeforeEach
    void forgetEarlierRows() {
        jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?", organizationId);
    }

    @Test
    void aSignInIsAuditedWithItsUserAgent() throws IOException {
        var callback = signIn("Mozilla/5.0 (probe)");

        assertSignedIn(callback);
        assertThat(auditRows()).containsExactly(row("Mozilla/5.0 (probe)", null));
        assertChainVerifies();
    }

    // Byte 0x85 is U+0085 once Tomcat has read the header as ISO-8859-1, a control character.
    // Spring Security's firewall refuses such a value, but only when the header is read. The row
    // is written without a user agent and says why.
    @Test
    void aSignInIsAuditedWhenTheFirewallRefusesItsUserAgent() throws IOException {
        var callback = signIn("probe\u0085");

        assertSignedIn(callback);
        assertThat(auditRows()).containsExactly(row(null, "true"));
        assertChainVerifies();
    }

    private static Map<String, Object> row(String userAgent, String userAgentRefused) {
        var row = new HashMap<String, Object>();
        row.put("action", "USER_LOGIN");
        row.put("provider", "GITHUB_ENTERPRISE");
        row.put("ip", LOOPBACK);
        row.put("user_agent", userAgent);
        row.put("user_agent_refused", userAgentRefused);
        return row;
    }

    /** Both legs of the redirect dance; returns the response to the provider's callback. */
    private String signIn(String userAgent) throws IOException {
        var authorize = get("/api/v1/auth/oauth2/authorize/" + REGISTRATION, Map.of());
        assertThat(status(authorize)).as(authorize).isEqualTo(302);
        var providerUrl = URLDecoder.decode(first(LOCATION, authorize), StandardCharsets.UTF_8);
        var state = providerUrl.replaceFirst("^.*[?&]state=([^&]+).*$", "$1");

        return get("/api/v1/auth/oauth2/callback/" + REGISTRATION + "?code=provider-code&state="
                        + URLEncoder.encode(state, StandardCharsets.UTF_8),
                Map.of("Cookie", first(SESSION, authorize), "User-Agent", userAgent));
    }

    private void assertSignedIn(String callback) {
        assertThat(status(callback)).as(callback).isEqualTo(302);
        assertThat(first(LOCATION, callback)).startsWith(redirectProperties.frontendCallbackUrl() + "?code=");
        assertThat(jdbcTemplate.queryForList("SELECT auth_provider::text FROM users WHERE email = ?",
                String.class, EMAIL)).containsExactly("OAUTH2");
    }

    private List<Map<String, Object>> auditRows() {
        return jdbcTemplate.queryForList(
                "SELECT action, metadata ->> 'provider' AS provider, host(ip_address) AS ip, user_agent, "
                        + "metadata ->> 'user_agent_refused' AS user_agent_refused "
                        + "FROM audit_log WHERE organization_id = ? ORDER BY created_at, id", organizationId);
    }

    private void assertChainVerifies() {
        var verification = auditLogService.verify(organizationId, null, null);
        assertThat(verification.firstBadReason()).isNull();
        assertThat(verification.ok()).isTrue();
        assertThat(verification.rowsChecked()).isEqualTo(1);
    }

    private void publish(Object event) {
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> eventPublisher.publishEvent(event));
    }

    /** One HTTP/1.1 request, header values written as the bytes of their ISO-8859-1 characters. */
    private String get(String pathAndQuery, Map<String, String> headers) throws IOException {
        var request = new StringBuilder("GET ").append(pathAndQuery).append(" HTTP/1.1\r\n")
                .append("Host: ").append(LOOPBACK).append(':').append(port).append("\r\n")
                .append("Connection: close\r\n");
        headers.forEach((name, value) -> request.append(name).append(": ").append(value).append("\r\n"));
        request.append("\r\n");
        try (var socket = new Socket(LOOPBACK, port)) {
            // A server that never closed the connection would otherwise hang the suite here.
            socket.setSoTimeout(ANSWER_TIMEOUT_MILLIS);
            socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static int status(String response) {
        return Integer.parseInt(first(STATUS, response));
    }

    private static String first(Pattern pattern, String response) {
        var matcher = pattern.matcher(response);
        assertThat(matcher.find()).as("%s in:%n%s", pattern, response).isTrue();
        return matcher.group(1);
    }

    private static void json(HttpExchange exchange, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
