package com.bablsoft.accessflow.security.internal.saml;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.ExternalLocalAccountConflictException;
import com.bablsoft.accessflow.core.api.InactiveUserException;
import com.bablsoft.accessflow.core.api.OrganizationLookupService;
import com.bablsoft.accessflow.core.api.ServiceAccountUserException;
import com.bablsoft.accessflow.core.api.UserProvisioningService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.security.api.SamlConfigService;
import com.bablsoft.accessflow.security.api.SamlConfigView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.saml2.provider.service.authentication.Saml2AssertionAuthentication;
import org.springframework.security.saml2.provider.service.authentication.Saml2ResponseAssertion;
import org.springframework.security.web.firewall.StrictHttpFirewall;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SamlLoginSuccessHandlerTest {

    @Mock UserProvisioningService userProvisioningService;
    @Mock SamlConfigService samlConfigService;
    @Mock OrganizationLookupService organizationLookupService;
    @Mock SamlExchangeCodeStore exchangeCodeStore;
    @Mock AuditLogService auditLogService;
    @Mock com.bablsoft.accessflow.core.api.UserGroupService userGroupService;

    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();
    private SamlLoginSuccessHandler handler;
    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var props = new SamlRedirectProperties("http://frontend/auth/saml/callback", Duration.ofMinutes(1));
        handler = new SamlLoginSuccessHandler(userProvisioningService, samlConfigService,
                organizationLookupService, exchangeCodeStore, props, auditLogService,
                userGroupService);
        logged.start();
        handlerLogger().addAppender(logged);
    }

    @AfterEach
    void detachAppender() {
        handlerLogger().detachAppender(logged);
    }

    private List<ILoggingEvent> warnings() {
        return logged.list.stream().filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN)).toList();
    }

    private static Logger handlerLogger() {
        return (Logger) LoggerFactory.getLogger(SamlLoginSuccessHandler.class);
    }

    @Test
    void happyPathProvisionsUserIssuesCodeAndRedirectsWithCode() throws Exception {
        var auth = samlAuth("alice", Map.of(
                "email", List.<Object>of("alice@example.com"),
                "displayName", List.<Object>of("Alice")));
        var request = mockRequest();
        var response = org.mockito.Mockito.mock(HttpServletResponse.class);

        when(organizationLookupService.singleOrganization()).thenReturn(orgId);
        when(samlConfigService.getOrDefault(orgId)).thenReturn(activeConfig());
        when(userProvisioningService.findOrProvision(eq(orgId), eq("alice@example.com"), eq("Alice"),
                eq(AuthProviderType.SAML), eq(UserRoleType.ANALYST)))
                .thenReturn(view(userId, "alice@example.com"));
        when(exchangeCodeStore.issue(userId)).thenReturn("CODE_XYZ");

        handler.onAuthenticationSuccess(request, response, auth);

        var captor = ArgumentCaptor.forClass(String.class);
        verify(response).sendRedirect(captor.capture());
        assertThat(captor.getValue()).startsWith("http://frontend/auth/saml/callback?code=CODE_XYZ");
        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().metadata()).containsOnlyKeys("provider", "registration_id");
        assertThat(entry.getValue().userAgent()).isEqualTo("AccessFlow-Test/1.0");
        assertThat(warnings()).isEmpty();
    }

    // Spring Security's firewall refuses a header when it is read, by throwing. Read next to the
    // audit write, that left the sign-in without its row.
    @Test
    void signInIsAuditedWithoutAUserAgentWhenTheFirewallRefusesTheHeader() throws Exception {
        var auth = samlAuth("alice", Map.of(
                "email", List.<Object>of("alice@example.com"),
                "displayName", List.<Object>of("Alice")));
        var acs = new MockHttpServletRequest("POST", "/api/v1/auth/saml/acs/accessflow");
        acs.setRemoteAddr("198.51.100.4");
        acs.addHeader("User-Agent", "probe\u0085");
        var response = org.mockito.Mockito.mock(HttpServletResponse.class);

        when(organizationLookupService.singleOrganization()).thenReturn(orgId);
        when(samlConfigService.getOrDefault(orgId)).thenReturn(activeConfig());
        when(userProvisioningService.findOrProvision(eq(orgId), eq("alice@example.com"), eq("Alice"),
                eq(AuthProviderType.SAML), eq(UserRoleType.ANALYST)))
                .thenReturn(view(userId, "alice@example.com"));
        when(exchangeCodeStore.issue(userId)).thenReturn("CODE_XYZ");

        handler.onAuthenticationSuccess(new StrictHttpFirewall().getFirewalledRequest(acs), response, auth);

        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().action()).isEqualTo(AuditAction.USER_LOGIN);
        assertThat(entry.getValue().metadata()).containsEntry("user_agent_refused", true);
        assertThat(warnings()).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains(userId.toString()).doesNotContain("probe");
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(entry.getValue().metadata()).containsEntry("registration_id", "accessflow");
        assertThat(entry.getValue().ipAddress()).isEqualTo("198.51.100.4");
        assertThat(entry.getValue().userAgent()).isNull();
        assertThat(lastRedirect(response)).startsWith("http://frontend/auth/saml/callback?code=CODE_XYZ");
    }

    @Test
    void redirectsWithErrorWhenAuthenticationIsNotSamlAssertion() throws Exception {
        var auth = new TestingAuthenticationToken("not-a-saml-principal", "n/a");
        var request = mockRequest();
        var response = org.mockito.Mockito.mock(HttpServletResponse.class);

        handler.onAuthenticationSuccess(request, response, auth);

        assertThat(lastRedirect(response)).contains("error=SAML_UNEXPECTED_AUTH");
        verify(exchangeCodeStore, never()).issue(any());
    }

    @Test
    void redirectsWithErrorWhenEmailMissing() throws Exception {
        var auth = samlAuth("opaque", Map.of(
                "displayName", List.<Object>of("Anon")));
        var request = mockRequest();
        var response = org.mockito.Mockito.mock(HttpServletResponse.class);

        when(organizationLookupService.singleOrganization()).thenReturn(orgId);
        when(samlConfigService.getOrDefault(orgId)).thenReturn(activeConfig());

        handler.onAuthenticationSuccess(request, response, auth);

        assertThat(lastRedirect(response)).contains("error=SAML_EMAIL_MISSING");
        verify(userProvisioningService, never()).findOrProvision(any(), any(), any(), any(), any());
    }

    @Test
    void mapsExternalLocalConflictToLocalEmailConflictError() throws Exception {
        var auth = samlAuth("user", Map.of(
                "email", List.<Object>of("bob@example.com"),
                "displayName", List.<Object>of("Bob")));
        var request = mockRequest();
        var response = org.mockito.Mockito.mock(HttpServletResponse.class);

        when(organizationLookupService.singleOrganization()).thenReturn(orgId);
        when(samlConfigService.getOrDefault(orgId)).thenReturn(activeConfig());
        when(userProvisioningService.findOrProvision(any(), any(), any(), any(), any()))
                .thenThrow(new ExternalLocalAccountConflictException("bob@example.com"));

        handler.onAuthenticationSuccess(request, response, auth);

        assertThat(lastRedirect(response)).contains("error=SAML_LOCAL_EMAIL_CONFLICT");
    }

    @Test
    void mapsInactiveUserToAccountDisabledError() throws Exception {
        var auth = samlAuth("user", Map.of(
                "email", List.<Object>of("carol@example.com"),
                "displayName", List.<Object>of("Carol")));
        var request = mockRequest();
        var response = org.mockito.Mockito.mock(HttpServletResponse.class);

        when(organizationLookupService.singleOrganization()).thenReturn(orgId);
        when(samlConfigService.getOrDefault(orgId)).thenReturn(activeConfig());
        when(userProvisioningService.findOrProvision(any(), any(), any(), any(), any()))
                .thenThrow(new InactiveUserException("carol@example.com"));

        handler.onAuthenticationSuccess(request, response, auth);

        assertThat(lastRedirect(response)).contains("error=ACCOUNT_DISABLED");
    }

    private Saml2AssertionAuthentication samlAuth(String nameId, Map<String, List<Object>> attributes) {
        var assertion = Saml2ResponseAssertion.withResponseValue("response")
                .nameId(nameId)
                .attributes(attributes)
                .build();
        return new Saml2AssertionAuthentication(assertion, List.of(), "accessflow");
    }

    private HttpServletRequest mockRequest() {
        var request = org.mockito.Mockito.mock(HttpServletRequest.class);
        org.mockito.Mockito.lenient().when(request.getRemoteAddr()).thenReturn("198.51.100.4");
        org.mockito.Mockito.lenient().when(request.getHeader("User-Agent")).thenReturn("AccessFlow-Test/1.0");
        return request;
    }

    private String lastRedirect(HttpServletResponse response) throws Exception {
        var captor = ArgumentCaptor.forClass(String.class);
        verify(response).sendRedirect(captor.capture());
        return captor.getValue();
    }

    private SamlConfigView activeConfig() {
        return new SamlConfigView(UUID.randomUUID(), orgId,
                "https://idp.example.com/metadata", "idp-entity", "sp-entity",
                "https://app.example.com/api/v1/auth/saml/acs", null, true,
                "email", "displayName", null,
                null, java.util.Map.of(),
                UserRoleType.ANALYST, true, Instant.now(), Instant.now());
    }

    @Test
    void serviceAccountRedirectsWithSpecificErrorAndIssuesNoCode() throws Exception {
        var auth = samlAuth("bot", Map.of(
                "email", List.<Object>of("bot@example.com"),
                "displayName", List.<Object>of("CI bot")));
        var request = mockRequest();
        var response = org.mockito.Mockito.mock(HttpServletResponse.class);

        when(organizationLookupService.singleOrganization()).thenReturn(orgId);
        when(samlConfigService.getOrDefault(orgId)).thenReturn(activeConfig());
        when(userProvisioningService.findOrProvision(any(), any(), any(), any(), any()))
                .thenThrow(new ServiceAccountUserException("bot@example.com"));

        handler.onAuthenticationSuccess(request, response, auth);

        assertThat(lastRedirect(response)).contains("error=SERVICE_ACCOUNT_SIGN_IN_BLOCKED");
        verify(exchangeCodeStore, never()).issue(any());
        verify(auditLogService, never()).record(any());
    }

    private UserView view(UUID id, String email) {
        return new UserView(id, email, "Display", UserRoleType.ANALYST, orgId, true,
                AuthProviderType.SAML, null, null, null, false, Instant.now());
    }
}
