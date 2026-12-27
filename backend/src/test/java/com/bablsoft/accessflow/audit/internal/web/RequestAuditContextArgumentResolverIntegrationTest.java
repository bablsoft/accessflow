package com.bablsoft.accessflow.audit.internal.web;

import com.bablsoft.accessflow.CapturedLogs;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.internal.AuditChainHasher;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditLogRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * Sign-in through the real controller, resolver, audit service and PostgreSQL: whatever a request
 * says about where it came from, the audit row is written and the organization's hash chain still
 * verifies. {@code audit_log.ip_address} is an {@code inet} column, so both depend on what reaches
 * the insert.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RequestAuditContextArgumentResolverIntegrationTest {

    private static final String PASSWORD = "Password123!";
    private static final String PEER = "198.51.100.7";

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuditLogService auditLogService;
    @Autowired AuditChainHasher hasher;
    @Autowired AuditLogRepository auditLogRepository;

    private MockMvcTester mvc;
    private UUID organizationId;
    private String email;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());

        // A fresh organization per test: each one has its own hash chain to verify.
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Forwarded " + org.getId());
        org.setSlug("forwarded-" + org.getId());
        organizationRepository.save(org);
        organizationId = org.getId();

        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("forwarded-" + user.getId() + "@example.com");
        user.setDisplayName("Forwarded User");
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        userRepository.save(user);
        email = user.getEmail();
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "unknown", "_hidden", "example.com", "localhost", "203.0.113.5:port",
            "[2001:db8::1", "1.2.3", "1.2.3.4.5", "256.1.1.1", "0x7f.1", "2130706433",
            "' OR 1=1 --"})
    void failedSignInIsAuditedWhenTheForwardedValueIsNotAnAddress(String forwarded) {
        var result = signIn("wrong-password", forwarded, PEER);

        assertThat(result).hasStatus(401);
        assertThat(auditRows()).containsExactly(Map.of("action", "USER_LOGIN_FAILED", "ip", PEER));
        assertChainVerifies(1);
    }

    @Test
    void signInIsAuditedWhenTheForwardedValueIsNotAnAddress() {
        var result = signIn(PASSWORD, "x", PEER);

        assertThat(result).hasStatus(200);
        assertThat(auditRows()).containsExactly(Map.of("action", "USER_LOGIN", "ip", PEER));
        assertChainVerifies(1);
    }

    @Test
    void failedSignInIsAuditedWhenTheForwardedValueIsLongerThanAnyAddress() {
        var result = signIn("wrong-password", "9".repeat(4_000), PEER);

        assertThat(result).hasStatus(401);
        assertThat(auditRows()).containsExactly(Map.of("action", "USER_LOGIN_FAILED", "ip", PEER));
        assertChainVerifies(1);
    }

    @Test
    void aForwardedAddressIsRecordedInPlaceOfThePeer() {
        signIn("wrong-password", "203.0.113.5, 10.0.0.1", PEER);

        assertThat(auditRows())
                .containsExactly(Map.of("action", "USER_LOGIN_FAILED", "ip", "203.0.113.5"));
        assertChainVerifies(1);
    }

    /** PostgreSQL prints one form of each address; the hash has to cover that form. */
    @ParameterizedTest
    @CsvSource({
            "2001:DB8::1, 2001:db8::1",
            "2001:db8:0:0:0:0:0:1, 2001:db8::1",
            "2001:0db8::0001, 2001:db8::1",
            "0:0:0:0:0:0:0:1, ::1",
            "::FFFF:203.0.113.5, ::ffff:203.0.113.5",
            "2001:db8:0:0:1:0:0:1, 2001:db8::1:0:0:1",
            "fe80::1%eth0, fe80::1",
            "203.0.113.5:8080, 203.0.113.5",
            "[2001:DB8::1]:443, 2001:db8::1"})
    void aForwardedAddressInAnotherSpellingKeepsTheChainVerifiable(String forwarded, String stored) {
        signIn("wrong-password", forwarded, PEER);
        signIn("wrong-password", forwarded, PEER);

        assertThat(auditRows()).containsExactly(
                Map.of("action", "USER_LOGIN_FAILED", "ip", stored),
                Map.of("action", "USER_LOGIN_FAILED", "ip", stored));
        assertChainVerifies(2);
    }

    /** Values PostgreSQL would take as an {@code inet} but that do not name one host. */
    @ParameterizedTest
    @ValueSource(strings = {"203.0.113.5/32", "203.0.113.5/24", "010.001.002.003", "10.1/16",
            "2001:db8::1/64"})
    void aForwardedValueThatIsNotOneHostAddressFallsBackToThePeer(String forwarded) {
        signIn("wrong-password", forwarded, PEER);

        assertThat(auditRows()).containsExactly(Map.of("action", "USER_LOGIN_FAILED", "ip", PEER));
        assertChainVerifies(1);
    }

    /** No header at all: the servlet container reports an IPv6 peer in a form PostgreSQL rewrites. */
    @ParameterizedTest
    @CsvSource({
            "0:0:0:0:0:0:0:1, ::1",
            "2001:db8:0:0:0:0:0:1, 2001:db8::1",
            "fe80:0:0:0:0:0:0:1%en0, fe80::1"})
    void anIpv6PeerKeepsTheChainVerifiable(String peer, String stored) {
        signIn("wrong-password", null, peer);
        signIn("wrong-password", null, peer);

        assertThat(auditRows()).containsExactly(
                Map.of("action", "USER_LOGIN_FAILED", "ip", stored),
                Map.of("action", "USER_LOGIN_FAILED", "ip", stored));
        assertChainVerifies(2);
    }

    @Test
    void theRowIsWrittenWithoutAnAddressWhenNeitherTheHeaderNorThePeerIsOne() {
        var result = signIn("wrong-password", "x", "unknown");

        assertThat(result).hasStatus(401);
        assertThat(jdbcTemplate.queryForList(
                "SELECT action, ip_address FROM audit_log WHERE organization_id = ?", organizationId))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.get("action")).isEqualTo("USER_LOGIN_FAILED");
                    assertThat(row.get("ip_address")).isNull();
                });
        assertChainVerifies(1);
    }

    // Spring Security's firewall checks a header when it is read and throws for a value holding a
    // control character. The resolver reads User-Agent before the controller is called, so such a
    // request is refused before anything has happened that a row would have to record, and none
    // of the header may reach a log. What every other kind of refusal is answered with, on a
    // real server, is RequestRejectedIntegrationTest's.
    @Test
    void aRequestWhoseUserAgentTheFirewallRefusesIsRefusedBeforeItActs() {
        MvcTestResult result;
        String logged;
        try (var logs = CapturedLogs.start()) {
            result = mvc.post().uri("/api/v1/auth/login")
                    .header("User-Agent", "probe-marker\u0085")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"email":"%s","password":"%s"}
                            """.formatted(email, PASSWORD))
                    .exchange();
            logged = logs.text();
        }

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.error").isEqualTo("REQUEST_REJECTED");
        assertThat(result).bodyText().doesNotContain("probe-marker");
        assertThat(logged).doesNotContain("probe-marker");
        assertThat(result.getResponse().getCookies()).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT last_login_at FROM users WHERE email = ?",
                java.sql.Timestamp.class, email)).isNull();
        assertThat(auditRows()).isEmpty();
    }

    private MvcTestResult signIn(String password, String forwardedFor, String peer) {
        var request = mvc.post().uri("/api/v1/auth/login")
                .with(servletRequest -> {
                    servletRequest.setRemoteAddr(peer);
                    return servletRequest;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","password":"%s"}
                        """.formatted(email, password));
        if (forwardedFor != null) {
            request = request.header("X-Forwarded-For", forwardedFor);
        }
        return request.exchange();
    }

    private List<Map<String, Object>> auditRows() {
        return jdbcTemplate.queryForList(
                "SELECT action, host(ip_address) AS ip FROM audit_log WHERE organization_id = ? "
                        + "ORDER BY created_at, id", organizationId);
    }

    private void assertChainVerifies(long rows) {
        var verification = auditLogService.verify(organizationId, null, null);
        assertThat(verification.firstBadReason()).isNull();
        assertThat(verification.ok()).isTrue();
        assertThat(verification.rowsChecked()).isEqualTo(rows);
        // verify() also accepts the spelling an IPv6 peer was hashed in before record() respelled
        // addresses, so each hash is held to its row exactly as the row is read back.
        assertThat(auditLogRepository.findAll(
                (root, query, builder) -> builder.equal(root.get("organizationId"), organizationId)))
                .hasSize((int) rows)
                .allSatisfy(row -> assertThat(hasher.hash(row, row.getPreviousHash()))
                        .isEqualTo(row.getCurrentHash()));
    }
}
