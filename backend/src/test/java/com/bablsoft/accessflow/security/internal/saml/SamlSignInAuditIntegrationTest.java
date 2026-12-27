package com.bablsoft.accessflow.security.internal.saml;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.saml2.provider.service.authentication.Saml2AssertionAuthentication;
import org.springframework.security.saml2.provider.service.authentication.Saml2ResponseAssertion;
import org.springframework.security.web.firewall.HttpFirewall;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SamlLoginSuccessHandler} as the application wires it, with the real provisioning, exchange
 * code store and audit service on PostgreSQL. The assertion is handed over already validated: what
 * is under test starts where Spring Security's SAML filter ends. The request comes through the
 * application's HTTP firewall, as every request to the application does.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SamlSignInAuditIntegrationTest {

    @Autowired SamlLoginSuccessHandler handler;
    @Autowired SamlRedirectProperties redirectProperties;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuditLogService auditLogService;
    @Autowired HttpFirewall firewall;

    private UUID organizationId;

    @BeforeAll
    void createTheOneOrganization() {
        // The sign-in resolves the deployment's one organization, so the class keeps one.
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("SAML sign-in audit");
        org.setSlug("saml-sign-in-audit-" + org.getId());
        organizationRepository.save(org);
        organizationId = org.getId();
    }

    @BeforeEach
    void forgetEarlierRows() {
        jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?", organizationId);
    }

    @Test
    void aSignInIsAuditedWithItsUserAgent() throws Exception {
        var response = signIn("Mozilla/5.0 (probe)");

        assertThat(response.getRedirectedUrl()).startsWith(redirectProperties.frontendCallbackUrl() + "?code=");
        assertThat(auditRows()).containsExactly(row("Mozilla/5.0 (probe)", null));
        assertChainVerifies();
    }

    // U+0085 is what Tomcat makes of byte 0x85 in a header. The firewall refuses such a value,
    // but only when the header is read. The row is written without a user agent and says why.
    @Test
    void aSignInIsAuditedWhenTheFirewallRefusesItsUserAgent() throws Exception {
        var response = signIn("probe\u0085");

        assertThat(response.getRedirectedUrl()).startsWith(redirectProperties.frontendCallbackUrl() + "?code=");
        assertThat(auditRows()).containsExactly(row(null, "true"));
        assertChainVerifies();
    }

    private static Map<String, Object> row(String userAgent, String userAgentRefused) {
        var row = new HashMap<String, Object>();
        row.put("action", "USER_LOGIN");
        row.put("provider", "SAML");
        row.put("registration_id", "accessflow");
        row.put("ip", "198.51.100.4");
        row.put("user_agent", userAgent);
        row.put("user_agent_refused", userAgentRefused);
        return row;
    }

    private MockHttpServletResponse signIn(String userAgent) throws Exception {
        var acs = new MockHttpServletRequest("POST", "/api/v1/auth/saml/acs/accessflow");
        acs.setRemoteAddr("198.51.100.4");
        acs.addHeader("User-Agent", userAgent);
        var response = new MockHttpServletResponse();
        var email = "saml-" + UUID.randomUUID() + "@example.com";
        var assertion = Saml2ResponseAssertion.withResponseValue("response")
                .nameId(email)
                .attributes(Map.of("displayName", List.<Object>of("Sam L")))
                .build();

        handler.onAuthenticationSuccess(firewall.getFirewalledRequest(acs), response,
                new Saml2AssertionAuthentication(assertion, List.of(), "accessflow"));

        assertThat(jdbcTemplate.queryForList("SELECT auth_provider::text FROM users WHERE email = ?",
                String.class, email)).containsExactly("SAML");
        return response;
    }

    private List<Map<String, Object>> auditRows() {
        return jdbcTemplate.queryForList(
                "SELECT action, metadata ->> 'provider' AS provider, "
                        + "metadata ->> 'registration_id' AS registration_id, host(ip_address) AS ip, user_agent, "
                        + "metadata ->> 'user_agent_refused' AS user_agent_refused "
                        + "FROM audit_log WHERE organization_id = ? ORDER BY created_at, id", organizationId);
    }

    private void assertChainVerifies() {
        var verification = auditLogService.verify(organizationId, null, null);
        assertThat(verification.firstBadReason()).isNull();
        assertThat(verification.ok()).isTrue();
        assertThat(verification.rowsChecked()).isEqualTo(1);
    }
}
