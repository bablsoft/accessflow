package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiConnectionTestResult;
import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthCheckView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthStatus;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorView;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.core.api.UserRoleType;
import jakarta.validation.Validation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApiConnectorControllerTest {

    private ApiConnectorAdminService service;
    private ApiConnectorHealthService healthService;
    private AuditLogService auditLogService;
    private ApiConnectorController controller;
    private com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService usageService;
    private com.bablsoft.accessflow.core.api.SecretResolutionService secretResolutionService;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("203.0.113.9", "ua/1");
    private com.bablsoft.accessflow.apigov.api.ApiConnectorVariableLookupService variableLookupService;

    @BeforeEach
    void setUp() {
        service = mock(ApiConnectorAdminService.class);
        healthService = mock(ApiConnectorHealthService.class);
        auditLogService = mock(AuditLogService.class);
        variableLookupService =
                mock(com.bablsoft.accessflow.apigov.api.ApiConnectorVariableLookupService.class);
        usageService = mock(com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService.class);
        secretResolutionService = mock(com.bablsoft.accessflow.core.api.SecretResolutionService.class);
        controller = new ApiConnectorController(service, healthService, variableLookupService,
                new ApiGovAuditWriter(auditLogService), usageService, secretResolutionService,
                new org.springframework.context.support.StaticMessageSource());
    }

    @Test
    void listSecretProvidersReturnsTheEnabledProviders() {
        when(secretResolutionService.enabledProviders()).thenReturn(List.of("vault", "aws"));

        assertThat(controller.listSecretProviders().providers()).containsExactly("vault", "aws");
    }

    private Authentication auth(UserRoleType role) {
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(JwtClaims.forSystemRole(userId, "a@acme.test", role, orgId));
        return authentication;
    }

    private ApiConnectorView view() {
        return new ApiConnectorView(connectorId, orgId, "Stripe", ApiProtocol.REST, "https://api.stripe.com",
                Map.of(), Map.of(), 5000, true, ApiAuthMethod.BEARER_TOKEN, true,
                null, null, null, null, null,
                com.bablsoft.accessflow.apigov.api.Oauth2GrantType.CLIENT_CREDENTIALS,
                com.bablsoft.accessflow.apigov.api.Oauth2ClientAuth.CLIENT_SECRET_BASIC,
                false, false, false,
                null, true, null, false, false,
                true, 2048L, true, false,
                15, com.bablsoft.accessflow.apigov.api.ApiConnectorHealthStatus.UNHEALTHY, Instant.now(),
                Instant.now(), 60, 1_000, 25, 1_500L, 9_000_000L, false, null, null, null, null, false, null);
    }

    @Test
    void listForAdminUsesAdminListing() {
        when(service.listForAdmin(eq(orgId), isNull(), any())).thenReturn(new PageResponse<>(List.of(view()), 0, 20, 1, 1));

        var page = controller.list(auth(UserRoleType.ADMIN), null, Pageable.ofSize(20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).name()).isEqualTo("Stripe");
    }

    @Test
    void listPassesTheSearchTextToEitherListing() {
        when(service.listForAdmin(eq(orgId), eq("str"), any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
        when(service.listForUser(eq(orgId), eq(userId), eq("str"), any()))
                .thenReturn(new PageResponse<>(List.of(view()), 0, 20, 1, 1));

        assertThat(controller.list(auth(UserRoleType.ADMIN), "str", Pageable.ofSize(20)).content()).isEmpty();
        assertThat(controller.list(auth(UserRoleType.ANALYST), "str", Pageable.ofSize(20)).content()).hasSize(1);
    }

    @Test
    void listForNonAdminUsesUserListing() {
        when(service.listForUser(eq(orgId), eq(userId), isNull(), any()))
                .thenReturn(new PageResponse<>(List.of(view()), 0, 20, 1, 1));

        var page = controller.list(auth(UserRoleType.ANALYST), null, Pageable.ofSize(20));

        assertThat(page.content()).hasSize(1);
        verify(service).listForUser(eq(orgId), eq(userId), isNull(), any());
    }

    private ApiConnectorView viewWithHeaders(Map<String, String> headers) {
        var v = view();
        return new ApiConnectorView(v.id(), v.organizationId(), v.name(), v.protocol(), v.baseUrl(), headers,
                v.traceHeaderMapping(), v.timeoutMs(), v.tlsVerify(), v.authMethod(), v.hasCredentials(),
                v.oauth2TokenUri(), v.oauth2ClientId(), v.oauth2Scopes(), v.oauth2Audience(), v.oauth2Username(),
                v.oauth2GrantType(), v.oauth2ClientAuth(), v.oauth2ClientSecretConfigured(),
                v.oauth2RefreshTokenConfigured(), v.oauth2PasswordConfigured(), v.reviewPlanId(),
                v.aiAnalysisEnabled(), v.aiConfigId(), v.textToApiEnabled(), v.requireReviewReads(),
                v.requireReviewWrites(), v.maxResponseBytes(), v.active(), v.schemaPresent(),
                v.healthCheckIntervalMinutes(), v.lastProbeStatus(), v.lastProbeAt(), v.createdAt(),
                v.callsPerMinute(), v.callsPerDay(), v.perUserSharePercent(), v.costPerCallMicros(),
                v.monthlyBudgetMicros(), v.mtlsConfigured(), v.mtlsCertSubject(), v.mtlsCertFingerprintSha256(),
                v.mtlsCertNotAfter(), v.credentialsRotatedAt(), v.credentialsStale(), v.paginationDefaults());
    }

    @Test
    void aGranteeSeesDefaultHeadersButNotACredentialStoredAmongThem() {
        var stored = viewWithHeaders(Map.of("Accept", "application/json", "Authorization", "Bearer abc"));
        when(service.getForUser(connectorId, orgId, userId)).thenReturn(stored);
        when(service.listForUser(eq(orgId), eq(userId), isNull(), any()))
                .thenReturn(new PageResponse<>(List.of(stored), 0, 20, 1, 1));

        var one = controller.get(connectorId, auth(UserRoleType.ANALYST));
        var listed = controller.list(auth(UserRoleType.ANALYST), null, Pageable.ofSize(20)).content().getFirst();

        assertThat(one.defaultHeaders()).containsEntry("Accept", "application/json")
                .containsEntry("Authorization", "***");
        assertThat(listed.defaultHeaders()).containsEntry("Authorization", "***");
    }

    @Test
    void aConnectorManagerSeesTheStoredDefaultHeadersSoTheyCanBeFixed() {
        var stored = viewWithHeaders(Map.of("Authorization", "Bearer abc"));
        when(service.getForAdmin(connectorId, orgId)).thenReturn(stored);
        when(service.listForAdmin(eq(orgId), isNull(), any())).thenReturn(new PageResponse<>(List.of(stored), 0, 20, 1, 1));

        assertThat(controller.get(connectorId, auth(UserRoleType.ADMIN)).defaultHeaders())
                .containsEntry("Authorization", "Bearer abc");
        assertThat(controller.list(auth(UserRoleType.ADMIN), null, Pageable.ofSize(20)).content().getFirst()
                .defaultHeaders()).containsEntry("Authorization", "Bearer abc");
    }

    @Test
    void getAdminVsUserRoutes() {
        when(service.getForAdmin(connectorId, orgId)).thenReturn(view());
        var adminView = controller.get(connectorId, auth(UserRoleType.ADMIN));
        assertThat(adminView.id()).isEqualTo(connectorId);
        assertThat(adminView.healthCheckIntervalMinutes()).isEqualTo(15);
        assertThat(adminView.lastProbeStatus())
                .isEqualTo(com.bablsoft.accessflow.apigov.api.ApiConnectorHealthStatus.UNHEALTHY);
        assertThat(adminView.lastProbeAt()).isNotNull();

        when(service.getForUser(connectorId, orgId, userId)).thenReturn(view());
        assertThat(controller.get(connectorId, auth(UserRoleType.ANALYST)).id()).isEqualTo(connectorId);
    }

    @Test
    void responseCarriesRateLimitsAndBudget() {
        when(service.getForAdmin(connectorId, orgId)).thenReturn(view());

        var response = controller.get(connectorId, auth(UserRoleType.ADMIN));

        assertThat(response.callsPerMinute()).isEqualTo(60);
        assertThat(response.callsPerDay()).isEqualTo(1_000);
        assertThat(response.perUserSharePercent()).isEqualTo(25);
        assertThat(response.costPerCallMicros()).isEqualTo(1_500L);
        assertThat(response.monthlyBudgetMicros()).isEqualTo(9_000_000L);
    }

    @Test
    void responseCarriesMtlsDescriptionButNeverTheKey() {
        var notAfter = Instant.parse("2030-01-01T00:00:00Z");
        var base = view();
        var mtlsView = new ApiConnectorView(base.id(), base.organizationId(), base.name(), base.protocol(),
                base.baseUrl(), base.defaultHeaders(), base.traceHeaderMapping(), base.timeoutMs(), base.tlsVerify(),
                ApiAuthMethod.MTLS, false, null, null, null, null, null, base.oauth2GrantType(),
                base.oauth2ClientAuth(), false, false, false, null, true, null, false, false, true, 2048L, true,
                false, null, base.lastProbeStatus(), null, base.createdAt(), null, null, null, null, null,
                true, "CN=client", "ab".repeat(32), notAfter, null, false, null);
        when(service.getForAdmin(connectorId, orgId)).thenReturn(mtlsView);

        var response = controller.get(connectorId, auth(UserRoleType.ADMIN));
        var json = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(response);

        assertThat(response.mtlsConfigured()).isTrue();
        assertThat(response.mtlsCertSubject()).isEqualTo("CN=client");
        assertThat(response.mtlsCertFingerprintSha256()).isEqualTo("ab".repeat(32));
        assertThat(response.mtlsCertNotAfter()).isEqualTo(notAfter);
        assertThat(json).contains("mtlsCertSubject").doesNotContain("mtlsClientKey").doesNotContain("KeyEncrypted");
    }

    @Test
    void createForwardsMtlsMaterialToService() {
        when(service.create(any())).thenReturn(view());
        var body = new CreateApiConnectorRequest("Bank", ApiProtocol.REST, "https://bank",
                Map.of(), null, 5000, true, ApiAuthMethod.MTLS, null,
                null, null, null, null, null, null, null, null, null, null,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, "CERT", "KEY");

        controller.create(body, auth(UserRoleType.ADMIN), auditContext);

        var captor = org.mockito.ArgumentCaptor.forClass(com.bablsoft.accessflow.apigov.api.CreateApiConnectorCommand.class);
        verify(service).create(captor.capture());
        assertThat(captor.getValue().mtlsClientCertPem()).isEqualTo("CERT");
        assertThat(captor.getValue().mtlsClientKey()).isEqualTo("KEY");
    }

    @Test
    void createReturnsResponseAndAudits() {
        when(service.create(any())).thenReturn(view());
        var body = new CreateApiConnectorRequest("Stripe", ApiProtocol.REST, "https://api.stripe.com",
                Map.of(), null, 5000, true, ApiAuthMethod.BEARER_TOKEN, Map.of("token", "x"),
                null, null, null, null, null, null, null, null, null, null,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, null, null);

        var response = controller.create(body, auth(UserRoleType.ADMIN), auditContext);

        assertThat(response.name()).isEqualTo("Stripe");
        verify(auditLogService).record(auditEntry(AuditAction.API_CONNECTOR_CREATED));
    }

    @Test
    void updateAudits() {
        when(service.update(eq(connectorId), eq(orgId), any())).thenReturn(view());
        var body = new UpdateApiConnectorRequest("Stripe",
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);

        controller.update(connectorId, body, auth(UserRoleType.ADMIN), auditContext);

        verify(auditLogService).record(auditEntry(AuditAction.API_CONNECTOR_UPDATED));
    }

    @Test
    void rotateCredentialsForwardsSecretsAndAuditsFieldNamesOnly() {
        when(service.rotateCredentials(eq(connectorId), eq(orgId), any())).thenReturn(
                new com.bablsoft.accessflow.apigov.api.ApiConnectorCredentialRotationView(view(),
                        List.of("credentials", "oauth2_client_secret")));
        var body = new RotateApiConnectorCredentialsRequest(Map.of("token", "sk_new"), "cs_new", null, null,
                null, null);

        var response = controller.rotateCredentials(connectorId, body, auth(UserRoleType.ADMIN), auditContext);

        assertThat(response.id()).isEqualTo(connectorId);
        var command = org.mockito.ArgumentCaptor.forClass(
                com.bablsoft.accessflow.apigov.api.RotateApiConnectorCredentialsCommand.class);
        verify(service).rotateCredentials(eq(connectorId), eq(orgId), command.capture());
        assertThat(command.getValue().credentials()).containsEntry("token", "sk_new");
        assertThat(command.getValue().oauth2ClientSecret()).isEqualTo("cs_new");
        var entry = org.mockito.ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().action()).isEqualTo(AuditAction.API_CONNECTOR_CREDENTIALS_ROTATED);
        assertThat(entry.getValue().resourceId()).isEqualTo(connectorId);
        assertThat(entry.getValue().metadata())
                .containsEntry("rotated_fields", List.of("credentials", "oauth2_client_secret"))
                .containsEntry("name", "Stripe");
        assertThat(entry.getValue().metadata().toString()).doesNotContain("sk_new").doesNotContain("cs_new");
    }

    @Test
    void rotateRequestEnforcesTheUpdateSizeLimits() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var tooLong = new RotateApiConnectorCredentialsRequest(null, "x".repeat(1025), "x".repeat(4097),
                    "x".repeat(1025), "x".repeat(65537), "x".repeat(16385));
            var ok = new RotateApiConnectorCredentialsRequest(null, "x".repeat(1024), "x".repeat(4096),
                    "x".repeat(1024), "x".repeat(65536), "x".repeat(16384));

            assertThat(validator.validate(tooLong)).hasSize(5);
            assertThat(validator.validate(ok)).isEmpty();
        }
    }

    @Test
    void responseCarriesCredentialAge() {
        var base = view();
        var rotatedAt = Instant.parse("2026-01-01T00:00:00Z");
        var aged = new ApiConnectorView(base.id(), base.organizationId(), base.name(), base.protocol(),
                base.baseUrl(), base.defaultHeaders(), base.traceHeaderMapping(), base.timeoutMs(), base.tlsVerify(),
                base.authMethod(), true, null, null, null, null, null, base.oauth2GrantType(),
                base.oauth2ClientAuth(), false, false, false, null, true, null, false, false, true, 2048L, true,
                false, null, base.lastProbeStatus(), null, base.createdAt(), null, null, null, null, null,
                false, null, null, null, rotatedAt, true, null);
        when(service.getForAdmin(connectorId, orgId)).thenReturn(aged);

        var response = controller.get(connectorId, auth(UserRoleType.ADMIN));

        assertThat(response.credentialsRotatedAt()).isEqualTo(rotatedAt);
        assertThat(response.credentialsStale()).isTrue();
    }

    @Test
    void deleteAudits() {
        controller.delete(connectorId, auth(UserRoleType.ADMIN), auditContext);

        verify(service).delete(connectorId, orgId);
        verify(auditLogService).record(auditEntry(AuditAction.API_CONNECTOR_DELETED));
    }

    @Test
    void testProbeMapsResult() {
        when(service.test(connectorId, orgId)).thenReturn(new ApiConnectionTestResult(true, "HTTP 200"));

        var response = controller.test(connectorId, auth(UserRoleType.ADMIN));

        assertThat(response.success()).isTrue();
        assertThat(response.message()).isEqualTo("HTTP 200");
    }

    @Test
    void listPermissionsMapsViews() {
        when(service.listPermissions(connectorId, orgId)).thenReturn(List.of(permissionView()));

        var list = controller.listPermissions(connectorId, auth(UserRoleType.ADMIN));

        assertThat(list).hasSize(1);
        assertThat(list.get(0).canRead()).isTrue();
    }

    @Test
    void grantAndRevokeAudit() {
        var target = UUID.randomUUID();
        when(service.grantPermission(eq(connectorId), eq(orgId), eq(userId), any()))
                .thenReturn(permissionView());
        controller.grant(connectorId, new GrantApiConnectorPermissionRequest(target, true, false, false, false,
                null, null, null), auth(UserRoleType.ADMIN), auditContext);
        verify(auditLogService).record(auditEntry(AuditAction.API_PERMISSION_GRANTED));

        var permId = UUID.randomUUID();
        controller.revoke(connectorId, permId, auth(UserRoleType.ADMIN), auditContext);
        verify(service).revokePermission(connectorId, orgId, permId);
        verify(auditLogService).record(auditEntry(AuditAction.API_PERMISSION_REVOKED));
    }

    @Test
    void updatePermissionDelegatesAndAudits() {
        var permId = UUID.randomUUID();
        when(service.updatePermission(eq(connectorId), eq(orgId), eq(permId), any()))
                .thenReturn(permissionView());

        var response = controller.update(connectorId, permId,
                new UpdateApiConnectorPermissionRequest(false, true, false, false, null,
                        List.of("createPet"), List.of("data.token")),
                auth(UserRoleType.ADMIN), auditContext);

        assertThat(response.canRead()).isTrue();
        verify(service).updatePermission(eq(connectorId), eq(orgId), eq(permId), any());
        verify(auditLogService).record(auditEntry(AuditAction.API_PERMISSION_UPDATED));
    }

    @Test
    void listGroupPermissionsMapsViews() {
        when(service.listGroupPermissions(connectorId, orgId)).thenReturn(List.of(groupPermissionView()));

        var list = controller.listGroupPermissions(connectorId, auth(UserRoleType.ADMIN));

        assertThat(list).hasSize(1);
        assertThat(list.get(0).groupName()).isEqualTo("Analysts");
        assertThat(list.get(0).memberCount()).isEqualTo(3);
    }

    @Test
    void grantAndRevokeGroupAudit() {
        var groupId = UUID.randomUUID();
        when(service.grantGroupPermission(eq(connectorId), eq(orgId), eq(userId), any()))
                .thenReturn(groupPermissionView());
        controller.grantGroup(connectorId,
                new GrantApiConnectorGroupPermissionRequest(groupId, true, false, false, false, null, null, null),
                auth(UserRoleType.ADMIN), auditContext);
        verify(auditLogService).record(auditEntry(AuditAction.API_PERMISSION_GROUP_GRANTED));

        var permId = UUID.randomUUID();
        controller.revokeGroup(connectorId, permId, auth(UserRoleType.ADMIN), auditContext);
        verify(service).revokeGroupPermission(connectorId, orgId, permId);
        verify(auditLogService).record(auditEntry(AuditAction.API_PERMISSION_GROUP_REVOKED));
    }

    @Test
    void updateGroupPermissionDelegatesAndAudits() {
        var permId = UUID.randomUUID();
        when(service.updateGroupPermission(eq(connectorId), eq(orgId), eq(permId), any()))
                .thenReturn(groupPermissionView());

        var response = controller.updateGroup(connectorId, permId,
                new UpdateApiConnectorGroupPermissionRequest(true, false, false, false, null,
                        List.of("listPets"), List.of("data.ssn")),
                auth(UserRoleType.ADMIN), auditContext);

        assertThat(response.groupName()).isEqualTo("Analysts");
        verify(service).updateGroupPermission(eq(connectorId), eq(orgId), eq(permId), any());
        verify(auditLogService).record(auditEntry(AuditAction.API_PERMISSION_GROUP_UPDATED));
    }

    private ApiConnectorPermissionView permissionView() {
        return new ApiConnectorPermissionView(UUID.randomUUID(), connectorId, UUID.randomUUID(),
                "u@acme.test", "User", true, false, false, false, null, List.of(), List.of(), Instant.now());
    }

    private com.bablsoft.accessflow.apigov.api.ApiConnectorGroupPermissionView groupPermissionView() {
        return new com.bablsoft.accessflow.apigov.api.ApiConnectorGroupPermissionView(UUID.randomUUID(),
                connectorId, UUID.randomUUID(), "Analysts", 3, true, false, false, false, null,
                List.of(), List.of(), Instant.now());
    }

    private static AuditEntry auditEntry(AuditAction action) {
        return org.mockito.ArgumentMatchers.argThat(e -> e != null && e.action() == action);
    }

    @Test
    void healthMapsViewToResponse() {
        var checkedAt = Instant.parse("2026-11-09T10:00:00Z");
        when(healthService.health(connectorId, orgId)).thenReturn(new ApiConnectorHealthView(
                ApiConnectorHealthStatus.UNHEALTHY, checkedAt, 3, 5,
                List.of(new ApiConnectorHealthCheckView(checkedAt, false, "Connection refused", 12))));

        var response = controller.health(connectorId, auth(UserRoleType.ADMIN));

        assertThat(response.status()).isEqualTo(ApiConnectorHealthStatus.UNHEALTHY);
        assertThat(response.lastProbeAt()).isEqualTo(checkedAt);
        assertThat(response.consecutiveFailures()).isEqualTo(3);
        assertThat(response.healthCheckIntervalMinutes()).isEqualTo(5);
        assertThat(response.recentChecks()).singleElement().satisfies(check -> {
            assertThat(check.checkedAt()).isEqualTo(checkedAt);
            assertThat(check.success()).isFalse();
            assertThat(check.message()).isEqualTo("Connection refused");
            assertThat(check.durationMs()).isEqualTo(12);
        });
    }

    @Test
    void healthPropagatesNotFound() {
        when(healthService.health(connectorId, orgId)).thenThrow(new ApiConnectorNotFoundException(connectorId));

        assertThatThrownBy(() -> controller.health(connectorId, auth(UserRoleType.ADMIN)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void healthCheckIntervalMustBeAtLeastOne() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var create = new CreateApiConnectorRequest("Stripe", ApiProtocol.REST, "https://api.stripe.com",
                    Map.of(), null, 5000, true, ApiAuthMethod.NONE, null,
                    null, null, null, null, null, null, null, null, null, null,
                    null, true, null, false, false, true, 2048L, 0, null, null, null, null, null, null, null);
            assertThat(validator.validate(create))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("healthCheckIntervalMinutes"));

            var update = new UpdateApiConnectorRequest(null,
                    null, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, 0, null, null, null, null, null, null, null, null, null);
            assertThat(validator.validate(update))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("healthCheckIntervalMinutes"));

            var valid = new UpdateApiConnectorRequest(null,
                    null, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, 1, null, null, null, null, null, null, null, null, null);
            assertThat(validator.validate(valid)).isEmpty();
        }
    }

    // ── #973: usage read ───────────────────────────────────────────────────

    private com.bablsoft.accessflow.apigov.api.ApiConnectorUsageView usageView() {
        return new com.bablsoft.accessflow.apigov.api.ApiConnectorUsageView(connectorId,
                java.time.LocalDate.parse("2026-11-01"), 7_500L, 10_000L, 75, 2_500L,
                List.of(new com.bablsoft.accessflow.apigov.api.ApiConnectorUsageDayView(
                        java.time.LocalDate.parse("2026-11-01"), 3, 1, 2, 7_500L)));
    }

    @Test
    void usageForAdminReadsTheWholeConnector() {
        var from = java.time.LocalDate.parse("2026-11-01");
        when(usageService.usage(connectorId, orgId, null, from, null)).thenReturn(usageView());

        var response = controller.usage(connectorId, from, null, auth(UserRoleType.ADMIN));

        assertThat(response.connectorId()).isEqualTo(connectorId);
        assertThat(response.monthToDateSpendMicros()).isEqualTo(7_500L);
        assertThat(response.budgetUsedPercent()).isEqualTo(75);
        assertThat(response.monthlyBudgetMicros()).isEqualTo(10_000L);
        assertThat(response.costPerCallMicros()).isEqualTo(2_500L);
        assertThat(response.monthStart()).isEqualTo(from);
        assertThat(response.days()).singleElement().satisfies(d -> {
            assertThat(d.calls()).isEqualTo(3);
            assertThat(d.failedCalls()).isEqualTo(1);
            assertThat(d.throttledCalls()).isEqualTo(2);
            assertThat(d.spendMicros()).isEqualTo(7_500L);
            assertThat(d.date()).isEqualTo(from);
        });
    }

    @Test
    void usageForAGrantedUserIsScopedToTheirOwnRows() {
        when(usageService.usage(connectorId, orgId, userId, null, null)).thenReturn(usageView());

        var response = controller.usage(connectorId, null, null, auth(UserRoleType.ANALYST));

        assertThat(response.days()).hasSize(1);
        verify(usageService).usage(connectorId, orgId, userId, null, null);
    }

    @Test
    void usageForAnUngrantedUserIs404() {
        when(usageService.usage(connectorId, orgId, userId, null, null))
                .thenThrow(new com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException(connectorId));

        assertThatThrownBy(() -> controller.usage(connectorId, null, null, auth(UserRoleType.ANALYST)))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException.class);
    }
}
