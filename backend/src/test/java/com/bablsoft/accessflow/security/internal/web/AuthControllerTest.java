package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.OrganizationSurfaces;
import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.BootstrapService;
import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.PublicLocalizationConfigView;
import com.bablsoft.accessflow.core.api.SetupCommand;
import com.bablsoft.accessflow.core.api.SetupResult;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.security.api.AuthResult;
import com.bablsoft.accessflow.security.api.AuthenticationService;
import com.bablsoft.accessflow.security.api.PasswordResetPreview;
import com.bablsoft.accessflow.security.api.PasswordResetService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.api.PasswordResetTokenExpiredException;
import com.bablsoft.accessflow.security.api.StepUpService;
import com.bablsoft.accessflow.security.api.StepUpService.StepUpToken;
import com.bablsoft.accessflow.security.api.StepUpVerificationException;
import com.bablsoft.accessflow.security.api.TotpAuthenticationException;
import com.bablsoft.accessflow.security.api.TotpRequiredException;
import com.bablsoft.accessflow.security.api.UserInvitationService;
import com.bablsoft.accessflow.security.internal.web.model.ForgotPasswordRequest;
import com.bablsoft.accessflow.security.internal.web.model.LoginRequest;
import com.bablsoft.accessflow.security.internal.web.model.ResetPasswordRequest;
import com.bablsoft.accessflow.security.internal.web.model.SetupRequest;
import com.bablsoft.accessflow.security.internal.web.model.StepUpRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuthControllerTest {

    private AuthenticationService authenticationService;
    private AuditLogService auditLogService;
    private UserQueryService userQueryService;
    private BootstrapService bootstrapService;
    private PasswordEncoder passwordEncoder;
    private UserInvitationService userInvitationService;
    private PasswordResetService passwordResetService;
    private LocalizationConfigService localizationConfigService;
    private StepUpService stepUpService;
    private OrganizationSetupLookupService organizationSetupLookupService;
    private AuthController controller;

    private final RequestAuditContext auditContext =
            new RequestAuditContext("203.0.113.5", "ua/1");

    @BeforeEach
    void setUp() {
        authenticationService = mock(AuthenticationService.class);
        auditLogService = mock(AuditLogService.class);
        userQueryService = mock(UserQueryService.class);
        bootstrapService = mock(BootstrapService.class);
        passwordEncoder = mock(PasswordEncoder.class);
        userInvitationService = mock(UserInvitationService.class);
        passwordResetService = mock(PasswordResetService.class);
        localizationConfigService = mock(LocalizationConfigService.class);
        stepUpService = mock(StepUpService.class);
        organizationSetupLookupService = mock(OrganizationSetupLookupService.class);
        when(organizationSetupLookupService.surfaces(any())).thenReturn(OrganizationSurfaces.NONE);
        controller = new AuthController(authenticationService,
                new UserSummaryFactory(
                        (roleId, fallback) -> fallback != null
                                ? SystemRolePermissions.of(fallback) : java.util.Set.of(),
                        organizationSetupLookupService),
                auditLogService, userQueryService,
                bootstrapService, passwordEncoder, new RefreshCookieWriter(), userInvitationService,
                passwordResetService, localizationConfigService, stepUpService);
    }

    @Test
    void stepUpVerifiesCredentialAndReturnsToken() {
        var userId = UUID.randomUUID();
        var caller = JwtClaims.forSystemRole(userId, "rev@acme.test", UserRoleType.REVIEWER, UUID.randomUUID(), false);
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(caller);
        var expiry = Instant.parse("2026-06-22T00:05:00Z");
        when(stepUpService.issue(userId, "rev@acme.test", "pw", null))
                .thenReturn(new StepUpToken("tok-123", expiry));

        var response = controller.stepUp(new StepUpRequest("pw", null), authentication);

        assertThat(response.stepUpToken()).isEqualTo("tok-123");
        assertThat(response.expiresAt()).isEqualTo(expiry);
    }

    @Test
    void stepUpPropagatesVerificationFailure() {
        var userId = UUID.randomUUID();
        var caller = JwtClaims.forSystemRole(userId, "rev@acme.test", UserRoleType.REVIEWER, UUID.randomUUID(), false);
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(caller);
        when(stepUpService.issue(userId, "rev@acme.test", null, "000000"))
                .thenThrow(new StepUpVerificationException());

        assertThatThrownBy(() -> controller.stepUp(new StepUpRequest(null, "000000"), authentication))
                .isInstanceOf(StepUpVerificationException.class);
    }

    @Test
    void setupStatusDelegatesToBootstrapService() {
        when(bootstrapService.isSetupRequired()).thenReturn(true);
        assertThat(controller.setupStatus().setupRequired()).isTrue();
    }

    @Test
    void publicLocalizationConfigMapsServiceView() {
        when(localizationConfigService.getPublicConfig())
                .thenReturn(new PublicLocalizationConfigView(List.of("en", "es"), "en"));

        var response = controller.publicLocalizationConfig();

        assertThat(response.availableLanguages()).containsExactly("en", "es");
        assertThat(response.defaultLanguage()).isEqualTo("en");
    }

    @Test
    void setupSwallowsAuditFailure() {
        when(passwordEncoder.encode("Password123!")).thenReturn("hashed");
        var userId = UUID.randomUUID();
        var orgId = UUID.randomUUID();
        when(bootstrapService.performSetup(any())).thenReturn(new SetupResult(orgId, userId));
        when(auditLogService.record(any(AuditEntry.class)))
                .thenThrow(new RuntimeException("audit down"));
        var user = userView(UserRoleType.ADMIN);
        when(authenticationService.login(any()))
                .thenReturn(new AuthResult("access", "refresh", "Bearer", 900L, user));

        var response = controller.setup(
                new SetupRequest("Acme", "admin@example.com", "Admin", "Password123!", null, null),
                auditContext, new MockHttpServletResponse());

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getBody().accessToken()).isEqualTo("access");
    }

    @Test
    void setupPassesTheGovernanceDomainHintsThroughAndDefaultsAbsentFlagsToFalse() {
        when(passwordEncoder.encode("Password123!")).thenReturn("hashed");
        when(bootstrapService.performSetup(any()))
                .thenReturn(new SetupResult(UUID.randomUUID(), UUID.randomUUID()));
        var user = userView(UserRoleType.ADMIN);
        when(authenticationService.login(any()))
                .thenReturn(new AuthResult("access", "refresh", "Bearer", 900L, user));

        controller.setup(
                new SetupRequest("Acme", "admin@example.com", "Admin", "Password123!", null, true),
                auditContext, new MockHttpServletResponse());

        var command = ArgumentCaptor.forClass(SetupCommand.class);
        verify(bootstrapService).performSetup(command.capture());
        // Asymmetric: an absent flag defaults to false, a present true survives.
        assertThat(command.getValue().governsApis()).isFalse();
        assertThat(command.getValue().governsDeployments()).isTrue();
    }

    @Test
    void loginRecordsSuccessfulLoginAudit() {
        HttpServletResponse response = new MockHttpServletResponse();
        var user = userView(UserRoleType.ANALYST);
        var result = new AuthResult("access", "refresh", "Bearer", 900L, user);
        when(authenticationService.login(any())).thenReturn(result);

        var login = controller.login(
                new LoginRequest("alice@example.com", "Password123!", null), auditContext, response);

        assertThat(login.getStatusCode().value()).isEqualTo(200);
        assertThat(login.getBody().accessToken()).isEqualTo("access");
        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void loginPayloadCarriesTheOrganizationsSelfServiceSurfaces() {
        var user = userView(UserRoleType.ANALYST);
        when(authenticationService.login(any()))
                .thenReturn(new AuthResult("access", "refresh", "Bearer", 900L, user));
        when(organizationSetupLookupService.surfaces(any()))
                .thenReturn(new OrganizationSurfaces(false, false, true, false));

        var login = controller.login(new LoginRequest("alice@example.com", "Password123!", null),
                auditContext, new MockHttpServletResponse());

        assertThat(login.getBody().user().offersAccessRequests()).isTrue();
        assertThat(login.getBody().user().offersErasureRequests()).isFalse();
    }

    @Test
    void loginPropagatesTotpRequiredWithoutAudit() {
        when(authenticationService.login(any()))
                .thenThrow(new TotpRequiredException("totp required"));

        assertThatThrownBy(() -> controller.login(
                new LoginRequest("alice@example.com", "Password123!", null),
                auditContext, new MockHttpServletResponse()))
                .isInstanceOf(TotpRequiredException.class);

        verifyNoInteractions(auditLogService, userQueryService);
    }

    @Test
    void loginRecordsAuditAndRethrowsOnTotpFailure() {
        when(authenticationService.login(any()))
                .thenThrow(new TotpAuthenticationException("bad code"));
        when(userQueryService.findByEmail("alice@example.com"))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));

        assertThatThrownBy(() -> controller.login(
                new LoginRequest("alice@example.com", "Password123!", "000000"),
                auditContext, new MockHttpServletResponse()))
                .isInstanceOf(TotpAuthenticationException.class);

        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void loginRecordsAuditAndRethrowsOnBadCredentials() {
        when(authenticationService.login(any()))
                .thenThrow(new BadCredentialsException("bad creds"));
        when(userQueryService.findByEmail("alice@example.com"))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));

        assertThatThrownBy(() -> controller.login(
                new LoginRequest("alice@example.com", "Password123!", null),
                auditContext, new MockHttpServletResponse()))
                .isInstanceOf(BadCredentialsException.class);

        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void loginFailureForUnknownEmailSkipsAuditWrite() {
        when(authenticationService.login(any()))
                .thenThrow(new BadCredentialsException("bad creds"));
        when(userQueryService.findByEmail("ghost@example.com"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.login(
                new LoginRequest("ghost@example.com", "Password123!", null),
                auditContext, new MockHttpServletResponse()))
                .isInstanceOf(BadCredentialsException.class);

        verify(auditLogService, never()).record(any(AuditEntry.class));
    }

    @Test
    void loginFailureSwallowsAuditException() {
        when(authenticationService.login(any()))
                .thenThrow(new BadCredentialsException("bad creds"));
        when(userQueryService.findByEmail("alice@example.com"))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));
        when(auditLogService.record(any(AuditEntry.class)))
                .thenThrow(new RuntimeException("audit down"));

        assertThatThrownBy(() -> controller.login(
                new LoginRequest("alice@example.com", "Password123!", null),
                auditContext, new MockHttpServletResponse()))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void successfulLoginSwallowsAuditException() {
        var user = userView(UserRoleType.ANALYST);
        when(authenticationService.login(any()))
                .thenReturn(new AuthResult("access", "refresh", "Bearer", 900L, user));
        when(auditLogService.record(any(AuditEntry.class)))
                .thenThrow(new RuntimeException("audit down"));

        var resp = controller.login(
                new LoginRequest("alice@example.com", "Password123!", null),
                auditContext, new MockHttpServletResponse());
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void loginFailureWithNullReasonOmitsReasonMetadata() {
        when(authenticationService.login(any()))
                .thenThrow(new BadCredentialsException(null) {
                    @Override
                    public String getMessage() {
                        return null;
                    }
                });
        when(userQueryService.findByEmail(anyString()))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));

        assertThatThrownBy(() -> controller.login(
                new LoginRequest("alice@example.com", "Password123!", null),
                auditContext, new MockHttpServletResponse()))
                .isInstanceOf(BadCredentialsException.class);

        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void refreshReturnsUnauthorizedWhenCookieMissing() {
        var resp = controller.refresh(null, new MockHttpServletResponse());
        assertThat(resp.getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(authenticationService);
    }

    @Test
    void refreshSetsCookieAndReturnsToken() {
        var user = userView(UserRoleType.ANALYST);
        when(authenticationService.refresh("token"))
                .thenReturn(new AuthResult("new-access", "new-refresh", "Bearer", 900L, user));
        when(organizationSetupLookupService.surfaces(any()))
                .thenReturn(new OrganizationSurfaces(false, true, false, true));

        var resp = controller.refresh("token", new MockHttpServletResponse());

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody().accessToken()).isEqualTo("new-access");
        // The refresh payload comes from the same factory as login, so it carries the same flags.
        assertThat(resp.getBody().user().governsDeployments()).isTrue();
        assertThat(resp.getBody().user().offersAccessRequests()).isFalse();
        assertThat(resp.getBody().user().offersErasureRequests()).isTrue();
    }

    @Test
    void previewInvitationDelegatesToService() {
        when(userInvitationService.previewByToken("raw-token"))
                .thenReturn(new com.bablsoft.accessflow.security.api.InvitationPreview(
                        "alice@example.com", "Alice", UserRoleType.ANALYST, "ANALYST", "Acme",
                        Instant.now()));

        var resp = controller.previewInvitation("raw-token");

        assertThat(resp.email()).isEqualTo("alice@example.com");
        assertThat(resp.organizationName()).isEqualTo("Acme");
    }

    @Test
    void acceptInvitationReturns201AndAudits() {
        var newUserId = UUID.randomUUID();
        var orgId = UUID.randomUUID();
        var groupId = UUID.randomUUID();
        when(userInvitationService.acceptInvitation(any(), any(), any()))
                .thenReturn(new com.bablsoft.accessflow.security.api.AcceptedInvitation(newUserId, orgId, List.of(groupId)));

        var resp = controller.acceptInvitation("raw-token",
                new com.bablsoft.accessflow.security.internal.web.model.AcceptInvitationRequest(
                        "password1", "Override"),
                auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(201);
        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().actorId()).isEqualTo(newUserId);
        assertThat(entry.getValue().metadata()).containsEntry("source", "invitation")
                .containsEntry("group_ids", List.of(groupId.toString()));
    }

    @Test
    void logoutClearsCookie() {
        var resp = controller.logout("token", new MockHttpServletResponse());
        assertThat(resp.getStatusCode().value()).isEqualTo(204);
        verify(authenticationService).logout("token");
    }

    @Test
    void forgotPasswordReturns202AndAuditsKnownEmail() {
        when(userQueryService.findByEmail("alice@example.com"))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));

        var resp = controller.forgotPassword(
                new ForgotPasswordRequest("alice@example.com"), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(202);
        verify(passwordResetService).requestReset("alice@example.com");
        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void forgotPasswordSkipsAuditForUnknownEmail() {
        when(userQueryService.findByEmail("ghost@example.com")).thenReturn(Optional.empty());

        var resp = controller.forgotPassword(
                new ForgotPasswordRequest("ghost@example.com"), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(202);
        verify(passwordResetService).requestReset("ghost@example.com");
        verify(auditLogService, never()).record(any(AuditEntry.class));
    }

    @Test
    void forgotPasswordSwallowsAuditException() {
        when(userQueryService.findByEmail("alice@example.com"))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));
        when(auditLogService.record(any(AuditEntry.class)))
                .thenThrow(new RuntimeException("audit down"));

        var resp = controller.forgotPassword(
                new ForgotPasswordRequest("alice@example.com"), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(202);
    }

    @Test
    void previewPasswordResetDelegatesToService() {
        var expiresAt = Instant.now().plusSeconds(600);
        when(passwordResetService.previewByToken("raw-token"))
                .thenReturn(new PasswordResetPreview("alice@example.com", expiresAt));

        var resp = controller.previewPasswordReset("raw-token");

        assertThat(resp.email()).isEqualTo("alice@example.com");
        assertThat(resp.expiresAt()).isEqualTo(expiresAt);
    }

    @Test
    void previewPasswordResetPropagatesServiceExceptions() {
        when(passwordResetService.previewByToken("raw-token"))
                .thenThrow(new PasswordResetTokenExpiredException());

        assertThatThrownBy(() -> controller.previewPasswordReset("raw-token"))
                .isInstanceOf(PasswordResetTokenExpiredException.class);
    }

    @Test
    void resetPasswordReturns204AndAudits() {
        var userId = UUID.randomUUID();
        when(passwordResetService.resetPassword("raw-token", "NewPass123!"))
                .thenReturn(userId);
        when(userQueryService.findById(userId))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));

        var resp = controller.resetPassword("raw-token",
                new ResetPasswordRequest("NewPass123!"), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(204);
        verify(auditLogService).record(any(AuditEntry.class));
    }

    @Test
    void resetPasswordSwallowsAuditException() {
        var userId = UUID.randomUUID();
        when(passwordResetService.resetPassword("raw-token", "NewPass123!"))
                .thenReturn(userId);
        when(userQueryService.findById(userId))
                .thenReturn(Optional.of(userView(UserRoleType.ANALYST)));
        when(auditLogService.record(any(AuditEntry.class)))
                .thenThrow(new RuntimeException("audit down"));

        var resp = controller.resetPassword("raw-token",
                new ResetPasswordRequest("NewPass123!"), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(204);
    }

    @Test
    void resetPasswordSkipsAuditWhenUserLookupMissing() {
        var userId = UUID.randomUUID();
        when(passwordResetService.resetPassword("raw-token", "NewPass123!"))
                .thenReturn(userId);
        when(userQueryService.findById(userId)).thenReturn(Optional.empty());

        var resp = controller.resetPassword("raw-token",
                new ResetPasswordRequest("NewPass123!"), auditContext);

        assertThat(resp.getStatusCode().value()).isEqualTo(204);
        verify(auditLogService, never()).record(any(AuditEntry.class));
    }

    private static UserView userView(UserRoleType role) {
        return new UserView(UUID.randomUUID(), "alice@example.com", "Alice", role,
                UUID.randomUUID(), true, AuthProviderType.LOCAL, "hash",
                Instant.now(), "en", false, Instant.now());
    }
}
