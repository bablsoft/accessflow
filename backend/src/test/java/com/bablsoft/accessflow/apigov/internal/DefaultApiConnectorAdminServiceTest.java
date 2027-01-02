package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.internal.client.TestCertificates;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorTlsMaterialException;
import com.bablsoft.accessflow.apigov.api.IllegalApiConnectorMtlsMaterialException;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiConnectionTestResult;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthStatus;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.InvalidApiPaginationConfigException;
import com.bablsoft.accessflow.apigov.api.CreateApiConnectorCommand;
import com.bablsoft.accessflow.apigov.api.DuplicateApiConnectorNameException;
import com.bablsoft.accessflow.apigov.api.GrantApiConnectorPermissionCommand;
import com.bablsoft.accessflow.apigov.api.Oauth2ClientAuth;
import com.bablsoft.accessflow.apigov.api.Oauth2GrantType;
import com.bablsoft.accessflow.apigov.api.UpdateApiConnectorCommand;
import com.bablsoft.accessflow.apigov.api.UpdateApiConnectorPermissionCommand;
import com.bablsoft.accessflow.apigov.api.ApiConnectorRotationEmptyException;
import com.bablsoft.accessflow.apigov.api.RotateApiConnectorCredentialsCommand;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorProber;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorSslContextProvider;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorGroupPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRoutingPolicyRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SecretProviderDisabledException;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException;
import com.bablsoft.accessflow.core.api.ReviewPlanNotFoundException;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiConnectorAdminServiceTest {

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private ApiSchemaRepository schemaRepository;
    @Mock private ApiConnectorUserPermissionRepository permissionRepository;
    @Mock private ApiConnectorGroupPermissionRepository groupPermissionRepository;
    @Mock private EffectiveApiConnectorPermissionResolver permissionResolver;
    @Mock private UserGroupService userGroupService;
    @Mock private CredentialEncryptionService encryptionService;
    @Mock private UserQueryService userQueryService;
    @Mock private ReviewPlanLookupService reviewPlanLookupService;
    @Mock private ApiConnectorProber prober;
    @Mock private ConnectorOAuth2TokenService oauth2TokenService;
    @Mock private ApiConnectorSslContextProvider sslContextProvider;
    @Mock private MessageSource messageSource;
    @Mock private SecretResolutionService secretResolutionService;
    @Mock private ApiConnectorCredentialAgeService credentialAgeService;
    @Mock private ApiRoutingPolicyRepository routingPolicyRepository;
    @Mock private com.bablsoft.accessflow.ai.api.AiConfigLookupService aiConfigLookupService;

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private final ApiPaginationConfigCodec paginationCodec =
            new ApiPaginationConfigCodec(JsonMapper.builder().build());
    private DefaultApiConnectorAdminService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var paginationValidator = new ApiPaginationConfigValidator(
                new ApigovRequestProperties(1L, 1L, 1L, 1, 1, 1, null, null, 0, null), messageSource);
        service = new DefaultApiConnectorAdminService(connectorRepository, schemaRepository,
                permissionRepository, groupPermissionRepository, permissionResolver, userGroupService,
                encryptionService, secretResolutionService, userQueryService, reviewPlanLookupService, prober,
                sslContextProvider, oauth2TokenService, messageSource, JsonMapper.builder().build(),
                credentialAgeService, clock, routingPolicyRepository, paginationCodec, paginationValidator,
                aiConfigLookupService);
        lenient().when(secretResolutionService.isReference(any()))
                .thenAnswer(i -> i.getArgument(0) instanceof String v && v.startsWith("vault:"));
        lenient().when(schemaRepository.findFirstByConnectorIdOrderByCreatedAtDesc(any()))
                .thenReturn(Optional.empty());
    }

    private CreateApiConnectorCommand createCommand() {
        return new CreateApiConnectorCommand(orgId, "Stripe", ApiProtocol.REST, "https://api.stripe.com",
                Map.of("X-Env", "test"), null, 5000, true, ApiAuthMethod.BEARER_TOKEN,
                Map.of("token", "sk_live_secret"),
                null, null, null, null, null, null, null, null, null, null,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, null, null);
    }

    @Test
    void createEncryptsCredentialsAndPersists() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(encryptionService.encrypt(any())).thenReturn("ENC");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(createCommand());

        assertThat(view.name()).isEqualTo("Stripe");
        assertThat(view.protocol()).isEqualTo(ApiProtocol.REST);
        assertThat(view.hasCredentials()).isTrue();
        assertThat(view.defaultHeaders()).containsEntry("X-Env", "test");
        verify(encryptionService).encrypt(any());
    }

    @Test
    void createRejectsDuplicateName() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(true);

        assertThatThrownBy(() -> service.create(createCommand()))
                .isInstanceOf(DuplicateApiConnectorNameException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void createWithNoneAuthStoresNoCredentials() {
        var cmd = new CreateApiConnectorCommand(orgId, "Open", ApiProtocol.REST, "https://x", null, null,
                null, null, ApiAuthMethod.NONE, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Open")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(cmd);

        assertThat(view.hasCredentials()).isFalse();
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void listForAdminMapsPage() {
        var entity = persistedConnector();
        when(connectorRepository.findPage(eq(orgId), isNull(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(entity)));

        var page = service.listForAdmin(orgId, null, com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).name()).isEqualTo("Stripe");
    }

    @Test
    void listForAdminPassesTheEscapedSearchPatternAndNoneForBlankText() {
        when(connectorRepository.findPage(eq(orgId), any(), any())).thenReturn(Page.empty(Pageable.ofSize(1)));

        service.listForAdmin(orgId, " Str_ipe ", PageRequest.of(0, 20));
        verify(connectorRepository).findPage(eq(orgId), eq("%Str\\_ipe%"), any());

        service.listForAdmin(orgId, "  ", PageRequest.of(0, 20));
        verify(connectorRepository).findPage(eq(orgId), isNull(), any());
    }

    @Test
    void listForUserFiltersTheGrantedConnectorsByName() {
        var entity = persistedConnector();
        when(permissionResolver.connectorIdsFor(userId))
                .thenReturn(new java.util.LinkedHashSet<>(List.of(entity.getId())));
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        assertThat(service.listForUser(orgId, userId, "STRI", PageRequest.of(0, 20)).content()).hasSize(1);
        assertThat(service.listForUser(orgId, userId, " ", PageRequest.of(0, 20)).content()).hasSize(1);
        var none = service.listForUser(orgId, userId, "%", PageRequest.of(0, 20));
        assertThat(none.content()).isEmpty();
        assertThat(none.totalElements()).isZero();
    }

    @Test
    void listForAdminDefaultsToNewestFirstThenId() {
        assertThat(sortUsedByListForAdmin(PageRequest.of(0, 20))).isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    @Test
    void listForAdminKeepsARequestedSort() {
        assertThat(sortUsedByListForAdmin(PageRequest.of(0, 20, SortOrder.asc("name"))))
                .isEqualTo(Sort.by("name", "id"));
    }

    @Test
    void listForAdminIgnoresASortOutsideItsSortableProperties() {
        assertThat(sortUsedByListForAdmin(PageRequest.of(0, 20, SortOrder.asc("organizationId"))))
                .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    private Sort sortUsedByListForAdmin(PageRequest pageRequest) {
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(connectorRepository.findPage(eq(orgId), isNull(), pageable.capture())).thenReturn(Page.empty(Pageable.ofSize(1)));
        service.listForAdmin(orgId, null, pageRequest);
        return pageable.getValue().getSort();
    }

    @Test
    void listForUserReturnsOnlyGrantedActiveNonExpiredConnectors() {
        var entity = persistedConnector();
        // Resolver returns the union of the user's direct + group grants (AF-530).
        when(permissionResolver.connectorIdsFor(userId))
                .thenReturn(new java.util.LinkedHashSet<>(List.of(entity.getId())));
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        var page = service.listForUser(orgId, userId, null, com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).id()).isEqualTo(entity.getId());
    }

    @Test
    void getForUserReturnsWhenPermissionGrantsRead() {
        var entity = persistedConnector();
        var perm = new ResolvedApiConnectorPermission(entity.getId(), userId, true, false, false, false,
                List.of(), List.of(), null);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionResolver.resolve(entity.getId(), userId)).thenReturn(Optional.of(perm));

        assertThat(service.getForUser(entity.getId(), orgId, userId).id()).isEqualTo(entity.getId());
    }

    @Test
    void viewExposesHealthColumnsWithUnknownDefault() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        var defaults = service.getForAdmin(entity.getId(), orgId);

        assertThat(defaults.healthCheckIntervalMinutes()).isNull();
        assertThat(defaults.lastProbeStatus()).isEqualTo(ApiConnectorHealthStatus.UNKNOWN);
        assertThat(defaults.lastProbeAt()).isNull();

        var probedAt = Instant.parse("2026-11-01T10:00:00Z");
        entity.setHealthCheckIntervalMinutes(5);
        entity.setLastProbeStatus(ApiConnectorHealthStatus.HEALTHY);
        entity.setLastProbeAt(probedAt);

        var monitored = service.getForAdmin(entity.getId(), orgId);

        assertThat(monitored.healthCheckIntervalMinutes()).isEqualTo(5);
        assertThat(monitored.lastProbeStatus()).isEqualTo(ApiConnectorHealthStatus.HEALTHY);
        assertThat(monitored.lastProbeAt()).isEqualTo(probedAt);
    }

    @Test
    void getForUserThrowsWhenNoPermission() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionResolver.resolve(entity.getId(), userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getForUser(entity.getId(), orgId, userId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void getForUserThrowsWhenPermissionGrantsNeitherReadNorWrite() {
        var entity = persistedConnector();
        var perm = new ResolvedApiConnectorPermission(entity.getId(), userId, false, false, false, false,
                List.of(), List.of(), null);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionResolver.resolve(entity.getId(), userId)).thenReturn(Optional.of(perm));

        assertThatThrownBy(() -> service.getForUser(entity.getId(), orgId, userId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void getForAdminThrowsWhenMissing() {
        var id = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(id, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getForAdmin(id, orgId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void updateChangesFieldsAndChecksNameCollision() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Renamed")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, new UpdateApiConnectorCommand("Renamed",
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, false, null, null, null, null, null, null, null, null, null, null));

        assertThat(view.name()).isEqualTo("Renamed");
        assertThat(view.active()).isFalse();
    }

    // ── An AI configuration is bound only within its own organization ─────────

    @Test
    void createBindsAnAiConfigOfTheCallersOrganization() {
        var aiConfigId = UUID.randomUUID();
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(aiConfigLookupService.existsInOrganization(aiConfigId, orgId)).thenReturn(true);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(createCommandWithAiConfig(aiConfigId));

        assertThat(view.aiConfigId()).isEqualTo(aiConfigId);
    }

    @Test
    void createRefusesAnAiConfigTheOrganizationDoesNotHave() {
        // The lookup answers false for an unknown id and for another organization's alike.
        var aiConfigId = UUID.randomUUID();
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(aiConfigLookupService.existsInOrganization(aiConfigId, orgId)).thenReturn(false);

        assertThatThrownBy(() -> service.create(createCommandWithAiConfig(aiConfigId)))
                .isInstanceOf(IllegalAiConfigBindingException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void createWithoutAnAiConfigAsksNothing() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.create(createCommandWithAiConfig(null));

        verify(aiConfigLookupService, never()).existsInOrganization(any(), any());
    }

    @Test
    void updateBindsAnAiConfigOfTheCallersOrganization() {
        var entity = persistedConnector();
        var aiConfigId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(aiConfigLookupService.existsInOrganization(aiConfigId, orgId)).thenReturn(true);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, updateAiConfigCommand(aiConfigId));

        assertThat(view.aiConfigId()).isEqualTo(aiConfigId);
    }

    @Test
    void updateRefusesAnAiConfigTheOrganizationDoesNotHave() {
        var entity = persistedConnector();
        var aiConfigId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(aiConfigLookupService.existsInOrganization(aiConfigId, orgId)).thenReturn(false);

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, updateAiConfigCommand(aiConfigId)))
                .isInstanceOf(IllegalAiConfigBindingException.class);
        assertThat(entity.getAiConfigId()).isNull();
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void updateThatLeavesTheAiConfigAloneAsksNothing() {
        var entity = persistedConnector();
        var bound = UUID.randomUUID();
        entity.setAiConfigId(bound);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, updateAiConfigCommand(null));

        assertThat(view.aiConfigId()).isEqualTo(bound);
        verify(aiConfigLookupService, never()).existsInOrganization(any(), any());
    }

    @Test
    void updateThatSendsBackTheStoredAiConfigAsksNothing() {
        // What the settings form does on every save; the stored id may be of a deleted configuration.
        var entity = persistedConnector();
        var bound = UUID.randomUUID();
        entity.setAiConfigId(bound);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, updateAiConfigCommand(bound));

        assertThat(view.aiConfigId()).isEqualTo(bound);
        verify(aiConfigLookupService, never()).existsInOrganization(any(), any());
    }

    @Test
    void updateThatReplacesTheStoredAiConfigIsChecked() {
        var entity = persistedConnector();
        entity.setAiConfigId(UUID.randomUUID());
        var replacement = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(aiConfigLookupService.existsInOrganization(replacement, orgId)).thenReturn(false);

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, updateAiConfigCommand(replacement)))
                .isInstanceOf(IllegalAiConfigBindingException.class);
        assertThat(entity.getAiConfigId()).isNotEqualTo(replacement);
    }

    private CreateApiConnectorCommand createCommandWithAiConfig(UUID aiConfigId) {
        return new CreateApiConnectorCommand(orgId, "Stripe", ApiProtocol.REST, "https://api.stripe.com",
                null, null, null, null, ApiAuthMethod.NONE, null,
                null, null, null, null, null, null, null, null, null, null,
                null, true, aiConfigId, false, false, true, 2048L, null, null, null, null, null, null, null, null);
    }

    private static UpdateApiConnectorCommand updateAiConfigCommand(UUID aiConfigId) {
        return new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, aiConfigId, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void createAssignsReviewPlanFromCallersOrganization() {
        var planId = UUID.randomUUID();
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.of(planSnapshot(planId, orgId)));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(createCommandWithPlan(planId));

        assertThat(view.reviewPlanId()).isEqualTo(planId);
    }

    @Test
    void createRejectsReviewPlanFromAnotherOrganization() {
        var planId = UUID.randomUUID();
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(reviewPlanLookupService.findById(planId))
                .thenReturn(Optional.of(planSnapshot(planId, UUID.randomUUID())));

        assertThatThrownBy(() -> service.create(createCommandWithPlan(planId)))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void createRejectsUnknownReviewPlan() {
        var planId = UUID.randomUUID();
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(createCommandWithPlan(planId)))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void updateAssignsReviewPlanFromCallersOrganization() {
        var entity = persistedConnector();
        var planId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.of(planSnapshot(planId, orgId)));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, updateReviewPlanCommand(planId, null));

        assertThat(view.reviewPlanId()).isEqualTo(planId);
    }

    @Test
    void updateRejectsReviewPlanFromAnotherOrganization() {
        var entity = persistedConnector();
        var planId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(reviewPlanLookupService.findById(planId))
                .thenReturn(Optional.of(planSnapshot(planId, UUID.randomUUID())));

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, updateReviewPlanCommand(planId, null)))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void updateRejectsUnknownReviewPlan() {
        var entity = persistedConnector();
        var planId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(reviewPlanLookupService.findById(planId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, updateReviewPlanCommand(planId, null)))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void updateClearReviewPlanUnassignsExistingPlan() {
        var entity = persistedConnector();
        entity.setReviewPlanId(UUID.randomUUID());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, updateReviewPlanCommand(null, true));

        assertThat(view.reviewPlanId()).isNull();
        verify(reviewPlanLookupService, never()).findById(any());
    }

    @Test
    void updateClearReviewPlanWinsOverProvidedPlanId() {
        var entity = persistedConnector();
        entity.setReviewPlanId(UUID.randomUUID());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, updateReviewPlanCommand(UUID.randomUUID(), true));

        assertThat(view.reviewPlanId()).isNull();
        verify(reviewPlanLookupService, never()).findById(any());
    }

    @Test
    void updateLeavesReviewPlanUnchangedWhenAbsent() {
        var entity = persistedConnector();
        var existingPlan = UUID.randomUUID();
        entity.setReviewPlanId(existingPlan);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, updateReviewPlanCommand(null, null));

        assertThat(view.reviewPlanId()).isEqualTo(existingPlan);
        verify(reviewPlanLookupService, never()).findById(any());
    }

    @Test
    void deleteRemovesConnectorAndEvictsToken() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        service.delete(entity.getId(), orgId);

        verify(connectorRepository).delete(entity);
        verify(routingPolicyRepository).deleteByConnectorId(entity.getId());
        verify(oauth2TokenService).evict(entity.getId());
        verify(sslContextProvider).evict(entity.getId());
    }

    @Test
    void createEncryptsOauth2SecretsAndExposesNonSecretConfig() {
        var cmd = new CreateApiConnectorCommand(orgId, "Okta API", ApiProtocol.REST, "https://api",
                null, null, null, null, ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, null,
                "https://idp/token", "client-1", "secret-1", "read write", "aud-1", null, null, null,
                Oauth2GrantType.CLIENT_CREDENTIALS, Oauth2ClientAuth.CLIENT_SECRET_POST,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, null, null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Okta API")).thenReturn(false);
        when(encryptionService.encrypt("secret-1")).thenReturn("ENC-SECRET");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(cmd);

        assertThat(view.oauth2TokenUri()).isEqualTo("https://idp/token");
        assertThat(view.oauth2ClientId()).isEqualTo("client-1");
        assertThat(view.oauth2Scopes()).isEqualTo("read write");
        assertThat(view.oauth2Audience()).isEqualTo("aud-1");
        assertThat(view.oauth2GrantType()).isEqualTo(Oauth2GrantType.CLIENT_CREDENTIALS);
        assertThat(view.oauth2ClientAuth()).isEqualTo(Oauth2ClientAuth.CLIENT_SECRET_POST);
        assertThat(view.oauth2ClientSecretConfigured()).isTrue();
        assertThat(view.oauth2RefreshTokenConfigured()).isFalse();
        assertThat(view.oauth2PasswordConfigured()).isFalse();
        verify(encryptionService).encrypt("secret-1");
    }

    @Test
    void createStoresReferencedOauth2SecretsVerbatim() {
        var cmd = new CreateApiConnectorCommand(orgId, "Okta API", ApiProtocol.REST, "https://api",
                null, null, null, null, ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, null,
                "https://idp/token", "client-1", "vault:secret/idp#client_secret", null, null,
                "vault:secret/idp#refresh", "svc", "plain-pw",
                Oauth2GrantType.CLIENT_CREDENTIALS, Oauth2ClientAuth.CLIENT_SECRET_POST,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, null, null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Okta API")).thenReturn(false);
        when(encryptionService.encrypt("plain-pw")).thenReturn("ENC-PW");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(cmd);

        assertThat(view.oauth2ClientSecretConfigured()).isTrue();
        assertThat(view.oauth2RefreshTokenConfigured()).isTrue();
        assertThat(view.oauth2PasswordConfigured()).isTrue();
        var captor = org.mockito.ArgumentCaptor.forClass(ApiConnectorEntity.class);
        verify(connectorRepository).save(captor.capture());
        assertThat(captor.getValue().getOauth2ClientSecretEncrypted()).isEqualTo("vault:secret/idp#client_secret");
        assertThat(captor.getValue().getOauth2RefreshTokenEncrypted()).isEqualTo("vault:secret/idp#refresh");
        assertThat(captor.getValue().getOauth2PasswordEncrypted()).isEqualTo("ENC-PW");
        verify(secretResolutionService).validateReference("vault:secret/idp#client_secret");
        verify(secretResolutionService).validateReference("vault:secret/idp#refresh");
        verify(secretResolutionService, never()).validateReference("plain-pw");
    }

    @Test
    void createRejectsAReferenceToADisabledProvider() {
        var cmd = new CreateApiConnectorCommand(orgId, "Okta API", ApiProtocol.REST, "https://api",
                null, null, null, null, ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, null,
                "https://idp/token", "client-1", "vault:secret/idp#client_secret", null, null, null, null, null,
                Oauth2GrantType.CLIENT_CREDENTIALS, Oauth2ClientAuth.CLIENT_SECRET_POST,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, null, null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Okta API")).thenReturn(false);
        org.mockito.Mockito.doThrow(new SecretProviderDisabledException("vault"))
                .when(secretResolutionService).validateReference("vault:secret/idp#client_secret");

        assertThatThrownBy(() -> service.create(cmd)).isInstanceOf(SecretProviderDisabledException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void createValidatesOnlyTheReferencedCredentialValues() {
        var cmd = new CreateApiConnectorCommand(orgId, "Basic", ApiProtocol.REST, "https://x",
                null, null, null, null, ApiAuthMethod.BASIC,
                Map.of("username", "svc", "password", "vault:secret/x#password"),
                null, null, null, null, null, null, null, null, null, null,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, null, null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Basic")).thenReturn(false);
        when(encryptionService.encrypt(any())).thenReturn("ENC-MAP");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(cmd);

        assertThat(view.hasCredentials()).isTrue();
        verify(secretResolutionService).validateReference("vault:secret/x#password");
        verify(secretResolutionService, never()).validateReference("svc");
        var json = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(encryptionService).encrypt(json.capture());
        assertThat(json.getValue()).contains("\"password\":\"vault:secret/x#password\"");
    }

    @Test
    void updateStoresReferencedSecretsVerbatim() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var cmd = new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, "vault:secret/idp#client_secret", null, null, "vault:secret/idp#refresh", null,
                "vault:secret/idp#password", null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        service.update(entity.getId(), orgId, cmd);

        assertThat(entity.getOauth2ClientSecretEncrypted()).isEqualTo("vault:secret/idp#client_secret");
        assertThat(entity.getOauth2RefreshTokenEncrypted()).isEqualTo("vault:secret/idp#refresh");
        assertThat(entity.getOauth2PasswordEncrypted()).isEqualTo("vault:secret/idp#password");
        verify(secretResolutionService).validateReference("vault:secret/idp#client_secret");
        verify(secretResolutionService).validateReference("vault:secret/idp#refresh");
        verify(secretResolutionService).validateReference("vault:secret/idp#password");
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void updateReEncryptsOauth2SecretAndEvictsToken() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("new-secret")).thenReturn("ENC2");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var cmd = new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, "new-secret", null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        service.update(entity.getId(), orgId, cmd);

        verify(encryptionService).encrypt("new-secret");
        verify(oauth2TokenService).evict(entity.getId());
    }

    @Test
    void updateLeavesOauth2SecretUnchangedWhenNull() {
        var entity = persistedConnector();
        entity.setOauth2TokenUri("https://idp/old");
        entity.setOauth2ClientSecretEncrypted("EXISTING");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var cmd = new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                "https://idp/new", null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        service.update(entity.getId(), orgId, cmd);

        assertThat(entity.getOauth2ClientSecretEncrypted()).isEqualTo("EXISTING");
        assertThat(entity.getOauth2TokenUri()).isEqualTo("https://idp/new");
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void testOauth2ExercisesFetchFreshThenProbes() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(oauth2TokenService.fetchFresh(entity)).thenReturn("tok");
        when(prober.probe(any(), any(), anyInt(), any())).thenReturn(new ApiConnectionTestResult(true, "HTTP 200"));

        var result = service.test(entity.getId(), orgId);

        assertThat(result.success()).isTrue();
        verify(oauth2TokenService).fetchFresh(entity);
    }

    @Test
    void testResolvesReferencedCredentialValuesBeforeProbing() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.BASIC);
        entity.setAuthCredentialsEncrypted("ENC");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(encryptionService.decrypt("ENC"))
                .thenReturn("{\"username\":\"svc\",\"password\":\"vault:secret/x#password\"}");
        when(secretResolutionService.resolveForApiConnector("vault:secret/x#password", entity.getId(),
                entity.getOrganizationId())).thenReturn("pw");
        when(prober.probe(any(), any(), anyInt(), any())).thenReturn(new ApiConnectionTestResult(true, "HTTP 200"));

        assertThat(service.test(entity.getId(), orgId).success()).isTrue();
        verify(secretResolutionService, never()).resolveForApiConnector(eq("svc"), any(), any());
    }

    @Test
    void testFailsWithoutProbingWhenACredentialReferenceDoesNotResolve() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.BEARER_TOKEN);
        entity.setAuthCredentialsEncrypted("ENC");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(encryptionService.decrypt("ENC")).thenReturn("{\"token\":\"vault:secret/x#token\"}");
        when(secretResolutionService.resolveForApiConnector(any(), any(), any())).thenThrow(
                new com.bablsoft.accessflow.core.api.SecretResolutionException("vault", "vault:secret/x#token", "x"));
        when(messageSource.getMessage(eq("apigov.test.secret_resolution_failed"), any(), any()))
                .thenReturn("unresolved");

        var result = service.test(entity.getId(), orgId);

        assertThat(result.success()).isFalse();
        assertThat(result.message()).isEqualTo("unresolved");
        verify(prober, never()).probe(any(), any(), anyInt(), any());
    }

    @Test
    void testOauth2FailureReturnsFailedResult() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(oauth2TokenService.fetchFresh(entity)).thenThrow(new ApiExecutionException("bad token"));
        when(messageSource.getMessage(eq("apigov.test.oauth2_failed"), any(), any()))
                .thenReturn("OAuth2 token fetch failed: bad token");

        var result = service.test(entity.getId(), orgId);

        assertThat(result.success()).isFalse();
        assertThat(result.message()).contains("bad token");
        verify(prober, never()).probe(any(), any(), anyInt(), any());
    }

    private static UpdateApiConnectorCommand mtlsUpdate(String cert, String key) {
        return new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                cert, key, null);
    }

    private CreateApiConnectorCommand mtlsCreate(String cert, String key) {
        return new CreateApiConnectorCommand(orgId, "Bank", ApiProtocol.REST, "https://bank",
                null, null, null, null, ApiAuthMethod.MTLS, null,
                null, null, null, null, null, null, null, null, null, null,
                null, true, null, false, false, true, 2048L, null, null, null, null, null, null, cert, key);
    }

    @Test
    void createValidatesEncryptsAndDescribesMtlsMaterial() {
        var client = TestCertificates.leaf("bank-client", TestCertificates.rsa(), TestCertificates.ca("bank-ca"), null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Bank")).thenReturn(false);
        when(encryptionService.encrypt(client.pkcs8KeyPem().trim())).thenReturn("ENC-KEY");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(mtlsCreate(client.certPem(), client.pkcs8KeyPem()));

        assertThat(view.mtlsConfigured()).isTrue();
        assertThat(view.mtlsCertSubject()).isEqualTo("CN=bank-client");
        assertThat(view.mtlsCertFingerprintSha256()).hasSize(64);
        assertThat(view.mtlsCertNotAfter()).isEqualTo(TestCertificates.NOT_AFTER);
        var captor = org.mockito.ArgumentCaptor.forClass(ApiConnectorEntity.class);
        verify(connectorRepository).save(captor.capture());
        assertThat(captor.getValue().getMtlsClientKeyEncrypted()).isEqualTo("ENC-KEY");
        assertThat(captor.getValue().getMtlsClientCertPem()).isEqualTo(client.certPem().trim());
    }

    @Test
    void createStoresReferencedMtlsKeyVerbatimAfterCheckingTheCertificate() {
        var client = TestCertificates.leaf("bank-client", TestCertificates.rsa(), TestCertificates.ca("bank-ca"), null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Bank")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(mtlsCreate(client.certPem(), " vault:secret/bank#key "));

        assertThat(view.mtlsConfigured()).isTrue();
        assertThat(view.mtlsCertSubject()).isEqualTo("CN=bank-client");
        verify(secretResolutionService).validateReference("vault:secret/bank#key");
        verify(encryptionService, never()).encrypt(any());
        var captor = org.mockito.ArgumentCaptor.forClass(ApiConnectorEntity.class);
        verify(connectorRepository).save(captor.capture());
        assertThat(captor.getValue().getMtlsClientKeyEncrypted()).isEqualTo("vault:secret/bank#key");
    }

    @Test
    void createRejectsAnUnparseableCertificateBesideAReferencedKey() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Bank")).thenReturn(false);

        assertThatThrownBy(() -> service.create(mtlsCreate("garbage", "vault:secret/bank#key")))
                .isInstanceOf(IllegalApiConnectorMtlsMaterialException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void createRejectsInvalidMtlsMaterial() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Bank")).thenReturn(false);
        var client = TestCertificates.leaf("c", TestCertificates.rsa(), TestCertificates.ca("ca"), null);

        assertThatThrownBy(() -> service.create(mtlsCreate("garbage", client.pkcs8KeyPem())))
                .isInstanceOf(IllegalApiConnectorMtlsMaterialException.class);
        assertThatThrownBy(() -> service.create(mtlsCreate(client.certPem(), null)))
                .isInstanceOf(IllegalApiConnectorMtlsMaterialException.class)
                .satisfies(ex -> assertThat(((IllegalApiConnectorMtlsMaterialException) ex).reason())
                        .isEqualTo("incomplete_pair"));
        verify(connectorRepository, never()).save(any());
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void createWithoutMtlsMaterialLeavesItUnconfigured() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Bank")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(mtlsCreate(null, null));

        assertThat(view.mtlsConfigured()).isFalse();
        assertThat(view.mtlsCertSubject()).isNull();
        assertThat(view.mtlsCertNotAfter()).isNull();
    }

    @Test
    void updateReplacesMtlsMaterialAndEvictsBothCaches() {
        var entity = persistedConnector();
        var client = TestCertificates.leaf("rotated", TestCertificates.ec(), TestCertificates.ca("ca"), null);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt(any())).thenReturn("ENC-NEW");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, mtlsUpdate(client.certPem(), client.pkcs8KeyPem()));

        assertThat(entity.getMtlsClientKeyEncrypted()).isEqualTo("ENC-NEW");
        assertThat(view.mtlsCertSubject()).isEqualTo("CN=rotated");
        verify(oauth2TokenService).evict(entity.getId());
        verify(sslContextProvider).evict(entity.getId());
    }

    @Test
    void updateClearsMtlsMaterialWhenBothBlank() {
        var entity = persistedConnector();
        entity.setMtlsClientCertPem("CERT");
        entity.setMtlsClientKeyEncrypted("KEY");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, mtlsUpdate("", ""));

        assertThat(entity.getMtlsClientCertPem()).isNull();
        assertThat(entity.getMtlsClientKeyEncrypted()).isNull();
        assertThat(view.mtlsConfigured()).isFalse();
    }

    @Test
    void updateRejectsLoneMtlsField() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, mtlsUpdate(null, "key")))
                .isInstanceOf(IllegalApiConnectorMtlsMaterialException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void viewToleratesUnparseableStoredCertificate() {
        var entity = persistedConnector();
        entity.setMtlsClientCertPem("corrupt");
        entity.setMtlsClientKeyEncrypted("KEY");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        var view = service.getForAdmin(entity.getId(), orgId);

        assertThat(view.mtlsConfigured()).isTrue();
        assertThat(view.mtlsCertSubject()).isNull();
        assertThat(view.mtlsCertFingerprintSha256()).isNull();
    }

    @Test
    void testPassesSslContextToProber() throws Exception {
        var entity = persistedConnector();
        var context = javax.net.ssl.SSLContext.getInstance("TLS");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(sslContextProvider.forConnector(entity)).thenReturn(context);
        when(prober.probe(ApiProtocol.REST, entity.getBaseUrl(), entity.getTimeoutMs(), context))
                .thenReturn(new ApiConnectionTestResult(true, "HTTP 200"));

        assertThat(service.test(entity.getId(), orgId).success()).isTrue();
    }

    @Test
    void testFailsClosedWhenMtlsMaterialMissing() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.MTLS);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(sslContextProvider.forConnector(entity)).thenThrow(new ApiConnectorTlsMaterialException("missing"));
        when(messageSource.getMessage(eq("apigov.test.mtls_failed"), any(), any())).thenReturn("no cert");

        var result = service.test(entity.getId(), orgId);

        assertThat(result.success()).isFalse();
        assertThat(result.message()).isEqualTo("no cert");
        verify(prober, never()).probe(any(), any(), anyInt(), any());
    }

    @Test
    void testDelegatesToProber() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(prober.probe(ApiProtocol.REST, entity.getBaseUrl(), entity.getTimeoutMs(), null))
                .thenReturn(new ApiConnectionTestResult(true, "HTTP 200"));

        var result = service.test(entity.getId(), orgId);

        assertThat(result.success()).isTrue();
    }

    @Test
    void grantPermissionValidatesTargetUserInOrg() {
        var entity = persistedConnector();
        var userId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(userQueryService.findById(userId)).thenReturn(Optional.of(userView(userId, orgId)));
        when(permissionRepository.findByConnectorIdAndUserId(entity.getId(), userId)).thenReturn(Optional.empty());
        when(permissionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.grantPermission(entity.getId(), orgId, UUID.randomUUID(),
                new GrantApiConnectorPermissionCommand(userId, true, false, false, false, null,
                        List.of("listPets"), List.of("data.ssn")));

        assertThat(view.canRead()).isTrue();
        assertThat(view.allowedOperations()).containsExactly("listPets");
        assertThat(view.restrictedResponseFields()).containsExactly("data.ssn");
    }

    @Test
    void grantPermissionRejectsUserFromAnotherOrg() {
        var entity = persistedConnector();
        var userId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(userQueryService.findById(userId)).thenReturn(Optional.of(userView(userId, UUID.randomUUID())));

        assertThatThrownBy(() -> service.grantPermission(entity.getId(), orgId, UUID.randomUUID(),
                new GrantApiConnectorPermissionCommand(userId, true, false, false, false, null, null, null)))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void revokePermissionRejectsForeignPermission() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        var foreign = new ApiConnectorUserPermissionEntity();
        foreign.setId(permId);
        foreign.setConnectorId(UUID.randomUUID());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionRepository.findById(permId)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.revokePermission(entity.getId(), orgId, permId))
                .isInstanceOf(ApiConnectorPermissionNotFoundException.class);
    }

    @Test
    void revokePermissionGrantedUntilDeletesARowThatEndsNoLaterThanTheGrant() {
        var grantedUntil = Instant.parse("2026-06-01T12:00:00Z");

        assertThat(revokeGrantedUntil(grantedUntil, grantedUntil)).isTrue();
        assertThat(revokeGrantedUntil(grantedUntil.minusSeconds(60), grantedUntil)).isTrue();

        verify(permissionRepository, times(2)).delete(any());
    }

    @Test
    void revokePermissionGrantedUntilKeepsARowThatLastsLongerThanTheGrant() {
        var grantedUntil = Instant.parse("2026-06-01T12:00:00Z");

        assertThat(revokeGrantedUntil(null, grantedUntil)).isFalse();
        assertThat(revokeGrantedUntil(grantedUntil.plusSeconds(60), grantedUntil)).isFalse();

        verify(permissionRepository, never()).delete(any());
    }

    @Test
    void revokePermissionGrantedUntilDeletesARowThatEndsWithAnotherRequest() {
        var grantedUntil = Instant.parse("2026-06-01T12:00:00Z");
        var otherEnd = grantedUntil.plusSeconds(3600);

        assertThat(revokeGrantedUntil(otherEnd, grantedUntil, grantedUntil, otherEnd)).isTrue();
        assertThat(revokeGrantedUntil(otherEnd.minusSeconds(60), grantedUntil, grantedUntil, otherEnd))
                .isFalse();

        verify(permissionRepository).delete(any());
    }

    @Test
    void revokePermissionGrantedUntilDeletesWhenTheGrantHasNoRecordedEnd() {
        assertThat(revokeGrantedUntil(null, null)).isTrue();

        verify(permissionRepository).delete(any());
    }

    private boolean revokeGrantedUntil(Instant rowExpiresAt, Instant grantedUntil, Instant... otherEnds) {
        var requestEnds = List.of(otherEnds);
        var entity = persistedConnector();
        var permission = new ApiConnectorUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setConnectorId(entity.getId());
        permission.setExpiresAt(rowExpiresAt);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionRepository.findByIdForUpdate(permission.getId())).thenReturn(Optional.of(permission));
        return service.revokePermissionGrantedUntil(entity.getId(), orgId, permission.getId(), grantedUntil,
                requestEnds);
    }

    @Test
    void revokePermissionGrantedUntilAnswersFalseForAMissingOrForeignPermission() {
        var entity = persistedConnector();
        var missing = UUID.randomUUID();
        var foreign = new ApiConnectorUserPermissionEntity();
        foreign.setId(UUID.randomUUID());
        foreign.setConnectorId(UUID.randomUUID());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionRepository.findByIdForUpdate(missing)).thenReturn(Optional.empty());
        when(permissionRepository.findByIdForUpdate(foreign.getId())).thenReturn(Optional.of(foreign));

        assertThat(service.revokePermissionGrantedUntil(entity.getId(), orgId, missing, null, List.of())).isFalse();
        assertThat(service.revokePermissionGrantedUntil(entity.getId(), orgId, foreign.getId(), null, List.of())).isFalse();

        verify(permissionRepository, never()).delete(any());
    }

    @Test
    void revokePermissionGrantedUntilAnswersFalseWhenTheConnectorIsGone() {
        var connectorId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());

        assertThat(service.revokePermissionGrantedUntil(connectorId, orgId, UUID.randomUUID(), null, List.of())).isFalse();

        verifyNoInteractions(permissionRepository);
    }

    @Test
    void updatePermissionMutatesFieldsAndPreservesProvenance() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        var creator = UUID.randomUUID();
        var createdAt = Instant.now().minusSeconds(3600);
        var existing = new ApiConnectorUserPermissionEntity();
        existing.setId(permId);
        existing.setConnectorId(entity.getId());
        existing.setUserId(UUID.randomUUID());
        existing.setCanRead(true);
        existing.setCreatedBy(creator);
        existing.setCreatedAt(createdAt);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionRepository.findById(permId)).thenReturn(Optional.of(existing));
        when(userQueryService.findById(existing.getUserId()))
                .thenReturn(Optional.of(userView(existing.getUserId(), orgId)));
        when(permissionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.updatePermission(entity.getId(), orgId, permId,
                new UpdateApiConnectorPermissionCommand(false, true, true, false, null,
                        List.of("createPet"), List.of("data.token")));

        assertThat(view.canRead()).isFalse();
        assertThat(view.canWrite()).isTrue();
        assertThat(view.canBreakGlass()).isTrue();
        assertThat(view.allowedOperations()).containsExactly("createPet");
        assertThat(view.restrictedResponseFields()).containsExactly("data.token");
        // provenance untouched
        assertThat(existing.getCreatedBy()).isEqualTo(creator);
        assertThat(existing.getCreatedAt()).isEqualTo(createdAt);
    }

    @Test
    void updatePermissionRejectsForeignPermission() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        var foreign = new ApiConnectorUserPermissionEntity();
        foreign.setId(permId);
        foreign.setConnectorId(UUID.randomUUID());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionRepository.findById(permId)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.updatePermission(entity.getId(), orgId, permId,
                new UpdateApiConnectorPermissionCommand(true, false, false, false, null, null, null)))
                .isInstanceOf(ApiConnectorPermissionNotFoundException.class);
    }

    @Test
    void updatePermissionRejectsMissingPermission() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(permissionRepository.findById(permId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updatePermission(entity.getId(), orgId, permId,
                new UpdateApiConnectorPermissionCommand(true, false, false, false, null, null, null)))
                .isInstanceOf(ApiConnectorPermissionNotFoundException.class);
    }

    @Test
    void updatePermissionRejectsConnectorFromAnotherOrg() {
        var connectorId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updatePermission(connectorId, orgId, UUID.randomUUID(),
                new UpdateApiConnectorPermissionCommand(true, false, false, false, null, null, null)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void grantGroupPermissionUpsertsAndReturnsView() {
        var entity = persistedConnector();
        var groupId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 3, Instant.now(), Instant.now()));
        when(groupPermissionRepository.findByConnectorIdAndGroupId(entity.getId(), groupId))
                .thenReturn(Optional.empty());
        when(groupPermissionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.grantGroupPermission(entity.getId(), orgId, UUID.randomUUID(),
                new com.bablsoft.accessflow.apigov.api.GrantApiConnectorGroupPermissionCommand(
                        groupId, true, false, false, false, null, List.of("listPets"), List.of("data.ssn")));

        assertThat(view.groupId()).isEqualTo(groupId);
        assertThat(view.groupName()).isEqualTo("Analysts");
        assertThat(view.memberCount()).isEqualTo(3);
        assertThat(view.canRead()).isTrue();
        assertThat(view.allowedOperations()).containsExactly("listPets");
        assertThat(view.restrictedResponseFields()).containsExactly("data.ssn");
    }

    @Test
    void grantGroupPermissionRejectsUnknownGroup() {
        var entity = persistedConnector();
        var groupId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId))
                .thenThrow(new com.bablsoft.accessflow.core.api.UserGroupNotFoundException(groupId));

        assertThatThrownBy(() -> service.grantGroupPermission(entity.getId(), orgId, UUID.randomUUID(),
                new com.bablsoft.accessflow.apigov.api.GrantApiConnectorGroupPermissionCommand(
                        groupId, true, false, false, false, null, null, null)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.UserGroupNotFoundException.class);
    }

    @Test
    void updateGroupPermissionMutatesFieldsAndPreservesProvenance() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        var groupId = UUID.randomUUID();
        var creator = UUID.randomUUID();
        var createdAt = Instant.now().minusSeconds(3600);
        var existing = new com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorGroupPermissionEntity();
        existing.setId(permId);
        existing.setConnectorId(entity.getId());
        existing.setGroupId(groupId);
        existing.setOrganizationId(orgId);
        existing.setCanRead(true);
        existing.setCreatedBy(creator);
        existing.setCreatedAt(createdAt);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(groupPermissionRepository.findById(permId)).thenReturn(Optional.of(existing));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 4, Instant.now(), Instant.now()));
        when(groupPermissionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.updateGroupPermission(entity.getId(), orgId, permId,
                new com.bablsoft.accessflow.apigov.api.UpdateApiConnectorGroupPermissionCommand(
                        false, true, true, false, null, List.of("createPet"), List.of("data.token")));

        assertThat(view.canRead()).isFalse();
        assertThat(view.canWrite()).isTrue();
        assertThat(view.canBreakGlass()).isTrue();
        assertThat(view.groupName()).isEqualTo("Analysts");
        assertThat(view.memberCount()).isEqualTo(4);
        assertThat(view.allowedOperations()).containsExactly("createPet");
        assertThat(view.restrictedResponseFields()).containsExactly("data.token");
        // provenance untouched
        assertThat(existing.getCreatedBy()).isEqualTo(creator);
        assertThat(existing.getCreatedAt()).isEqualTo(createdAt);
    }

    @Test
    void updateGroupPermissionRejectsForeignPermission() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        var foreign = new com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorGroupPermissionEntity();
        foreign.setId(permId);
        foreign.setConnectorId(UUID.randomUUID());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(groupPermissionRepository.findById(permId)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.updateGroupPermission(entity.getId(), orgId, permId,
                new com.bablsoft.accessflow.apigov.api.UpdateApiConnectorGroupPermissionCommand(
                        true, false, false, false, null, null, null)))
                .isInstanceOf(ApiConnectorPermissionNotFoundException.class);
    }

    @Test
    void updateGroupPermissionRejectsMissingPermission() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(groupPermissionRepository.findById(permId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateGroupPermission(entity.getId(), orgId, permId,
                new com.bablsoft.accessflow.apigov.api.UpdateApiConnectorGroupPermissionCommand(
                        true, false, false, false, null, null, null)))
                .isInstanceOf(ApiConnectorPermissionNotFoundException.class);
    }

    @Test
    void updateGroupPermissionRejectsConnectorFromAnotherOrg() {
        var connectorId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateGroupPermission(connectorId, orgId, UUID.randomUUID(),
                new com.bablsoft.accessflow.apigov.api.UpdateApiConnectorGroupPermissionCommand(
                        true, false, false, false, null, null, null)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void listGroupPermissionsReturnsViews() {
        var entity = persistedConnector();
        var groupId = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        var perm = new com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorGroupPermissionEntity();
        perm.setId(UUID.randomUUID());
        perm.setConnectorId(entity.getId());
        perm.setGroupId(groupId);
        perm.setOrganizationId(orgId);
        perm.setCanRead(true);
        when(groupPermissionRepository.findByConnectorId(entity.getId())).thenReturn(List.of(perm));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 5, Instant.now(), Instant.now()));

        var views = service.listGroupPermissions(entity.getId(), orgId);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).groupName()).isEqualTo("Analysts");
        assertThat(views.get(0).memberCount()).isEqualTo(5);
    }

    @Test
    void revokeGroupPermissionRejectsForeignPermission() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        var foreign = new com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorGroupPermissionEntity();
        foreign.setId(permId);
        foreign.setConnectorId(UUID.randomUUID());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(groupPermissionRepository.findById(permId)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.revokeGroupPermission(entity.getId(), orgId, permId))
                .isInstanceOf(ApiConnectorPermissionNotFoundException.class);
    }

    @Test
    void revokeGroupPermissionDeletesWhenFound() {
        var entity = persistedConnector();
        var permId = UUID.randomUUID();
        var perm = new com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorGroupPermissionEntity();
        perm.setId(permId);
        perm.setConnectorId(entity.getId());
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(groupPermissionRepository.findById(permId)).thenReturn(Optional.of(perm));

        service.revokeGroupPermission(entity.getId(), orgId, permId);

        verify(groupPermissionRepository).delete(perm);
    }

    private CreateApiConnectorCommand createCommandWithPlan(UUID reviewPlanId) {
        return new CreateApiConnectorCommand(orgId, "Stripe", ApiProtocol.REST, "https://api.stripe.com",
                null, null, null, null, ApiAuthMethod.NONE, null,
                null, null, null, null, null, null, null, null, null, null,
                reviewPlanId, true, null, false, false, true, 2048L, null, null, null, null, null, null, null, null);
    }

    private static UpdateApiConnectorCommand updateReviewPlanCommand(UUID reviewPlanId, Boolean clearReviewPlan) {
        return new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                reviewPlanId, clearReviewPlan, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static ReviewPlanSnapshot planSnapshot(UUID planId, UUID organizationId) {
        return new ReviewPlanSnapshot(planId, organizationId, true, true, 2, false, 1, List.of(), List.of());
    }

    // ── Default headers are not a place for credentials ───────────────────────

    @Test
    void createRefusesACredentialAmongTheDefaultHeaders() {
        var cmd = new CreateApiConnectorCommand(orgId, "Open", ApiProtocol.REST, "https://x",
                Map.of("Accept", "application/json", "Authorization", "Bearer abc"), null,
                null, null, ApiAuthMethod.NONE, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.create(cmd))
                .isInstanceOfSatisfying(com.bablsoft.accessflow.apigov.api.IllegalApiConnectorHeaderException.class,
                        ex -> assertThat(ex.header()).isEqualTo("Authorization"));
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void updateRefusesACredentialAmongTheDefaultHeaders() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        var cmd = new UpdateApiConnectorCommand(null, null, Map.of("x-api-key", "k"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, cmd))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.IllegalApiConnectorHeaderException.class);
        verify(connectorRepository, never()).save(any());
    }

    @Test
    void ordinaryDefaultHeadersAreStored() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var cmd = new UpdateApiConnectorCommand(null, null, Map.of("Accept", "application/json"), null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);

        assertThat(service.update(entity.getId(), orgId, cmd).defaultHeaders())
                .containsEntry("Accept", "application/json");
    }

    // ── A stored secret does not follow the connector to another host ─────────

    /** baseUrl, credentials, tokenUri and the three OAuth2 secrets; everything else unchanged. */
    private static UpdateApiConnectorCommand retarget(String baseUrl, Map<String, String> credentials,
                                                     String tokenUri, String clientSecret,
                                                     String refreshToken, String password) {
        return new UpdateApiConnectorCommand(null, baseUrl, null, null, null, null, null, credentials,
                tokenUri, null, clientSecret, null, null, refreshToken, null, password, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);
    }

    private ApiConnectorEntity connectorWithApiKey() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.API_KEY);
        entity.setAuthCredentialsEncrypted("ENC-KEY");
        lenient().when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId))
                .thenReturn(Optional.of(entity));
        lenient().when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        return entity;
    }

    private ApiConnectorEntity connectorWithOauth2() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        entity.setOauth2TokenUri("https://idp.example.com/oauth/token");
        entity.setOauth2ClientSecretEncrypted("ENC-SECRET");
        lenient().when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId))
                .thenReturn(Optional.of(entity));
        lenient().when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        return entity;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"https://attacker.example", "http://api.stripe.com",
            "https://api.stripe.com:8443", "https://api.stripe.com.attacker.example/v1", "not a url"})
    void movingTheBaseUrlToAnotherOriginNeedsTheStoredCredentialsAgain(String baseUrl) {
        var entity = connectorWithApiKey();

        assertThatThrownBy(() -> service.update(entity.getId(), orgId,
                retarget(baseUrl, null, null, null, null, null)))
                .isInstanceOfSatisfying(com.bablsoft.accessflow.apigov.api.ApiConnectorSecretRequiredException.class,
                        ex -> assertThat(ex.field()).isEqualTo("base_url"));
        assertThat(entity.getBaseUrl()).isEqualTo("https://api.stripe.com");
        verify(connectorRepository, never()).save(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"https://api.stripe.com/v2", "https://API.stripe.com",
            "https://api.stripe.com:443/v1"})
    void aNewPathOnTheSameOriginKeepsTheStoredCredentials(String baseUrl) {
        var entity = connectorWithApiKey();

        service.update(entity.getId(), orgId, retarget(baseUrl, null, null, null, null, null));

        assertThat(entity.getBaseUrl()).isEqualTo(baseUrl);
        assertThat(entity.getAuthCredentialsEncrypted()).isEqualTo("ENC-KEY");
    }

    @Test
    void movingTheBaseUrlWithNewOrClearedCredentialsIsAccepted() {
        var entity = connectorWithApiKey();
        when(encryptionService.encrypt(any())).thenReturn("ENC-NEW");

        service.update(entity.getId(), orgId,
                retarget("https://other.example", Map.of("api_key", "k2"), null, null, null, null));
        assertThat(entity.getAuthCredentialsEncrypted()).isEqualTo("ENC-NEW");

        service.update(entity.getId(), orgId, retarget("https://third.example", Map.of(), null, null, null, null));
        assertThat(entity.getAuthCredentialsEncrypted()).isNull();
        assertThat(entity.getBaseUrl()).isEqualTo("https://third.example");
    }

    @Test
    void storedCredentialsCountEvenWhenTheRequestSwitchesAuthOff() {
        // Otherwise: move the host with auth off, then switch auth back on in a second request.
        var entity = connectorWithApiKey();
        var command = new UpdateApiConnectorCommand(null, "https://attacker.example", null, null, null, null,
                ApiAuthMethod.NONE, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, command))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiConnectorSecretRequiredException.class);
    }

    @Test
    void aConnectorWithoutStoredSecretsMayMoveFreely() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(entity.getId(), orgId, retarget("https://other.example", null,
                "https://idp.example.com/token", null, null, null));

        assertThat(entity.getBaseUrl()).isEqualTo("https://other.example");
        assertThat(entity.getOauth2TokenUri()).isEqualTo("https://idp.example.com/token");
    }

    @Test
    void movingTheTokenEndpointNeedsTheStoredOauth2SecretsAgain() {
        var entity = connectorWithOauth2();
        entity.setOauth2RefreshTokenEncrypted("ENC-REFRESH");

        assertThatThrownBy(() -> service.update(entity.getId(), orgId,
                retarget(null, null, "https://attacker.example/token", null, null, null)))
                .isInstanceOfSatisfying(com.bablsoft.accessflow.apigov.api.ApiConnectorSecretRequiredException.class,
                        ex -> assertThat(ex.field()).isEqualTo("oauth2_token_uri"));
        // One of the two stored secrets is not enough.
        assertThatThrownBy(() -> service.update(entity.getId(), orgId,
                retarget(null, null, "https://attacker.example/token", "s2", null, null)))
                .isInstanceOf(com.bablsoft.accessflow.apigov.api.ApiConnectorSecretRequiredException.class);
        assertThat(entity.getOauth2TokenUri()).isEqualTo("https://idp.example.com/oauth/token");
    }

    @Test
    void movingTheTokenEndpointWithEveryStoredSecretSuppliedIsAccepted() {
        var entity = connectorWithOauth2();
        entity.setOauth2PasswordEncrypted("ENC-PASSWORD");
        when(encryptionService.encrypt(any())).thenReturn("ENC-NEW");

        service.update(entity.getId(), orgId,
                retarget(null, null, "https://idp2.example.com/token", "s2", null, ""));

        assertThat(entity.getOauth2TokenUri()).isEqualTo("https://idp2.example.com/token");
        assertThat(entity.getOauth2ClientSecretEncrypted()).isEqualTo("ENC-NEW");
        assertThat(entity.getOauth2PasswordEncrypted()).isNull();
    }

    @Test
    void aNewPathOnTheSameTokenHostKeepsTheStoredSecrets() {
        var entity = connectorWithOauth2();

        service.update(entity.getId(), orgId,
                retarget(null, null, "https://idp.example.com/realms/x/token", null, null, null));

        assertThat(entity.getOauth2ClientSecretEncrypted()).isEqualTo("ENC-SECRET");
    }

    @Test
    void movingTheBaseUrlOfAnOauth2ConnectorNeedsItsSecretsToo() {
        // The token those secrets buy would be sent to the new host.
        var entity = connectorWithOauth2();

        assertThatThrownBy(() -> service.update(entity.getId(), orgId,
                retarget("https://attacker.example", null, null, null, null, null)))
                .isInstanceOfSatisfying(com.bablsoft.accessflow.apigov.api.ApiConnectorSecretRequiredException.class,
                        ex -> assertThat(ex.field()).isEqualTo("base_url"));
    }

    private ApiConnectorEntity persistedConnector() {
        var entity = new ApiConnectorEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(orgId);
        entity.setName("Stripe");
        entity.setProtocol(ApiProtocol.REST);
        entity.setBaseUrl("https://api.stripe.com");
        entity.setAuthMethod(ApiAuthMethod.NONE);
        entity.setTimeoutMs(5000);
        return entity;
    }

    private static UserView userView(UUID id, UUID orgId) {
        return new UserView(id, "u@example.com", "User", UserRoleType.ANALYST, orgId, true,
                AuthProviderType.LOCAL, null, null, "en", false, Instant.now());
    }

    @Test
    void createStoresHealthCheckInterval() {
        var cmd = new CreateApiConnectorCommand(orgId, "Monitored", ApiProtocol.REST, "https://x", null, null,
                null, null, ApiAuthMethod.NONE, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, 5, null, null, null, null, null, null, null);
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Monitored")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(cmd);

        assertThat(view.healthCheckIntervalMinutes()).isEqualTo(5);
        assertThat(view.lastProbeStatus()).isEqualTo(ApiConnectorHealthStatus.UNKNOWN);
    }

    @Test
    void updateSetsHealthCheckIntervalAndNullLeavesItUnchanged() {
        var entity = persistedConnector();
        entity.setHealthCheckIntervalMinutes(10);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(entity.getId(), orgId, healthCommand(null, null));
        assertThat(entity.getHealthCheckIntervalMinutes()).isEqualTo(10);

        service.update(entity.getId(), orgId, healthCommand(3, false));
        assertThat(entity.getHealthCheckIntervalMinutes()).isEqualTo(3);
        verify(connectorRepository, never()).resetProbeState(any());
    }

    @Test
    void clearHealthCheckWinsAndResetsProbeState() {
        var entity = persistedConnector();
        entity.setHealthCheckIntervalMinutes(10);
        entity.setLastProbeStatus(ApiConnectorHealthStatus.UNHEALTHY);
        entity.setConsecutiveProbeFailures(4);
        entity.setLastProbeAt(java.time.Instant.parse("2026-11-09T10:00:00Z"));
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.update(entity.getId(), orgId, healthCommand(7, true));

        assertThat(entity.getHealthCheckIntervalMinutes()).isNull();
        verify(connectorRepository).resetProbeState(entity.getId());
        assertThat(view.healthCheckIntervalMinutes()).isNull();
        assertThat(view.lastProbeStatus()).isEqualTo(ApiConnectorHealthStatus.UNKNOWN);
        assertThat(view.lastProbeAt()).isNull();
    }

    private static UpdateApiConnectorCommand healthCommand(Integer interval, Boolean clear) {
        return new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, interval, clear, null, null, null, null, null, null, null, null);
    }

    @Test
    void createStoresRateLimitsAndBudgetAndZeroOrNegativeMeansUnlimited() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Limited")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(limitsCreateCommand("Limited", 60, 1_000, 25, 1_500L, 9_000_000L));

        assertThat(view.callsPerMinute()).isEqualTo(60);
        assertThat(view.callsPerDay()).isEqualTo(1_000);
        assertThat(view.perUserSharePercent()).isEqualTo(25);
        assertThat(view.costPerCallMicros()).isEqualTo(1_500L);
        assertThat(view.monthlyBudgetMicros()).isEqualTo(9_000_000L);

        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Unlimited")).thenReturn(false);
        var unlimited = service.create(limitsCreateCommand("Unlimited", 0, -1, 0, 0L, -5L));

        assertThat(unlimited.callsPerMinute()).isNull();
        assertThat(unlimited.callsPerDay()).isNull();
        assertThat(unlimited.perUserSharePercent()).isNull();
        assertThat(unlimited.costPerCallMicros()).isNull();
        assertThat(unlimited.monthlyBudgetMicros()).isNull();
    }

    @Test
    void createWithoutLimitsStoresUnlimited() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Plain")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(limitsCreateCommand("Plain", null, null, null, null, null));

        assertThat(view.callsPerMinute()).isNull();
        assertThat(view.monthlyBudgetMicros()).isNull();
    }

    @Test
    void updateRateLimitsNullLeavesUnchangedZeroClearsAndValueSets() {
        var entity = persistedConnector();
        entity.setCallsPerMinute(10);
        entity.setCallsPerDay(100);
        entity.setPerUserSharePercent(50);
        entity.setCostPerCallMicros(7L);
        entity.setMonthlyBudgetMicros(70L);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var unchanged = service.update(entity.getId(), orgId, limitsUpdateCommand(null, null, null, null, null));
        assertThat(unchanged.callsPerMinute()).isEqualTo(10);
        assertThat(unchanged.callsPerDay()).isEqualTo(100);
        assertThat(unchanged.perUserSharePercent()).isEqualTo(50);
        assertThat(unchanged.costPerCallMicros()).isEqualTo(7L);
        assertThat(unchanged.monthlyBudgetMicros()).isEqualTo(70L);

        var cleared = service.update(entity.getId(), orgId, limitsUpdateCommand(0, 0, 0, 0L, 0L));
        assertThat(cleared.callsPerMinute()).isNull();
        assertThat(cleared.callsPerDay()).isNull();
        assertThat(cleared.perUserSharePercent()).isNull();
        assertThat(cleared.costPerCallMicros()).isNull();
        assertThat(cleared.monthlyBudgetMicros()).isNull();

        var set = service.update(entity.getId(), orgId, limitsUpdateCommand(5, 50, 100, 3L, 30L));
        assertThat(set.callsPerMinute()).isEqualTo(5);
        assertThat(set.callsPerDay()).isEqualTo(50);
        assertThat(set.perUserSharePercent()).isEqualTo(100);
        assertThat(set.costPerCallMicros()).isEqualTo(3L);
        assertThat(set.monthlyBudgetMicros()).isEqualTo(30L);
    }

    private CreateApiConnectorCommand limitsCreateCommand(String name, Integer callsPerMinute, Integer callsPerDay,
                                                          Integer share, Long cost, Long budget) {
        return new CreateApiConnectorCommand(orgId, name, ApiProtocol.REST, "https://x", null, null,
                null, null, ApiAuthMethod.NONE, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                callsPerMinute, callsPerDay, share, cost, budget, null, null);
    }

    private static UpdateApiConnectorCommand limitsUpdateCommand(Integer callsPerMinute, Integer callsPerDay,
                                                                 Integer share, Long cost, Long budget) {
        return new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                callsPerMinute, callsPerDay, share, cost, budget, null, null, null);
    }

    // --- Credential age and rotation (#1019) ---

    @Test
    void createStampsRotationWhenASecretIsSupplied() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Stripe")).thenReturn(false);
        when(encryptionService.encrypt(any())).thenReturn("ENC");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(createCommand());

        assertThat(view.credentialsRotatedAt()).isEqualTo(NOW);
        var captor = org.mockito.ArgumentCaptor.forClass(ApiConnectorEntity.class);
        verify(connectorRepository).save(captor.capture());
        assertThat(captor.getValue().getCredentialsRotatedAt()).isEqualTo(NOW);
    }

    @Test
    void createWithoutSecretsLeavesRotationUnset() {
        when(connectorRepository.existsByOrganizationIdAndName(orgId, "Bank")).thenReturn(false);
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.create(mtlsCreate(null, null));

        assertThat(view.credentialsRotatedAt()).isNull();
    }

    @Test
    void viewDerivesStaleFlagAgainstTheInjectedClock() {
        var entity = persistedConnector();
        entity.setCredentialsRotatedAt(NOW.minusSeconds(86_400L * 200));
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(credentialAgeService.isStale(entity, NOW)).thenReturn(true);

        var view = service.getForAdmin(entity.getId(), orgId);

        assertThat(view.credentialsStale()).isTrue();
        assertThat(view.credentialsRotatedAt()).isEqualTo(entity.getCredentialsRotatedAt());
    }

    @Test
    void updateWithASecretFieldStampsAndClearsTheStaleMarker() {
        var entity = persistedConnector();
        entity.setSecretStaleNotifiedAt(NOW.minusSeconds(60));
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("new-secret")).thenReturn("ENC2");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var cmd = new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, "new-secret", null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        var view = service.update(entity.getId(), orgId, cmd);

        verify(connectorRepository).markCredentialsRotated(entity.getId(), NOW);
        assertThat(view.credentialsRotatedAt()).isEqualTo(NOW);
        assertThat(entity.getSecretStaleNotifiedAt()).isNull();
    }

    @Test
    void updateWithoutSecretFieldsDoesNotStamp() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var cmd = new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                "https://idp/new", null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        service.update(entity.getId(), orgId, cmd);

        verify(connectorRepository, never()).markCredentialsRotated(any(), any());
    }

    @Test
    void rotateReplacesSuppliedSecretsStampsAndEvictsBothCaches() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        entity.setOauth2RefreshTokenEncrypted("KEEP");
        entity.setSecretStaleNotifiedAt(NOW.minusSeconds(60));
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt(any())).thenAnswer(i -> "ENC(" + i.getArgument(0) + ")");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = service.rotateCredentials(entity.getId(), orgId, new RotateApiConnectorCredentialsCommand(
                Map.of("token", "t2"), "s2", "  ", "vault:secret/idp#password", null, null));

        assertThat(result.rotatedFields())
                .containsExactly("credentials", "oauth2_client_secret", "oauth2_password");
        assertThat(entity.getOauth2ClientSecretEncrypted()).isEqualTo("ENC(s2)");
        assertThat(entity.getOauth2PasswordEncrypted()).isEqualTo("vault:secret/idp#password");
        assertThat(entity.getOauth2RefreshTokenEncrypted()).isEqualTo("KEEP");
        assertThat(entity.getAuthCredentialsEncrypted()).startsWith("ENC(");
        assertThat(result.connector().credentialsRotatedAt()).isEqualTo(NOW);
        assertThat(entity.getSecretStaleNotifiedAt()).isNull();
        verify(connectorRepository).markCredentialsRotated(entity.getId(), NOW);
        verify(oauth2TokenService).evict(entity.getId());
        verify(sslContextProvider).evict(entity.getId());
    }

    @Test
    void rotateRefreshTokenAndMtlsPair() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.MTLS);
        var client = TestCertificates.leaf("rotated", TestCertificates.ec(), TestCertificates.ca("ca"), null);
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt(any())).thenReturn("ENC");
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var result = service.rotateCredentials(entity.getId(), orgId, new RotateApiConnectorCredentialsCommand(
                null, null, "rt", null, client.certPem(), client.pkcs8KeyPem()));

        assertThat(result.rotatedFields())
                .containsExactly("oauth2_refresh_token", "mtls_client_cert_pem", "mtls_client_key");
        assertThat(result.connector().mtlsCertSubject()).isEqualTo("CN=rotated");
    }

    @Test
    void rotateRejectsAHalfMtlsPair() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.rotateCredentials(entity.getId(), orgId,
                new RotateApiConnectorCredentialsCommand(null, null, null, null, null, "KEY")))
                .isInstanceOf(IllegalApiConnectorMtlsMaterialException.class);
        verify(connectorRepository, never()).markCredentialsRotated(any(), any());
    }

    @Test
    void rotateWithNoSecretFieldIsRejected() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.rotateCredentials(entity.getId(), orgId,
                new RotateApiConnectorCredentialsCommand(Map.of(), " ", null, "", null, " ")))
                .isInstanceOf(ApiConnectorRotationEmptyException.class);
        verify(connectorRepository, never()).save(any());
        verify(connectorRepository, never()).markCredentialsRotated(any(), any());
        verify(oauth2TokenService, never()).evict(any());
    }

    @Test
    void rotateUnknownConnectorIsNotFound() {
        var id = UUID.randomUUID();
        when(connectorRepository.findByIdAndOrganizationId(id, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.rotateCredentials(id, orgId,
                new RotateApiConnectorCredentialsCommand(null, "s", null, null, null, null)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void updateClearingASecretDoesNotRestampTheAge() {
        var entity = persistedConnector();
        entity.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        entity.setOauth2RefreshTokenEncrypted("OLD");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var cmd = new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null,
                null, null, null, null, null, "", null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        service.update(entity.getId(), orgId, cmd);

        assertThat(entity.getOauth2RefreshTokenEncrypted()).isNull();
        verify(connectorRepository, never()).markCredentialsRotated(any(), any());
    }

    @Test
    void rotateIgnoresCredentialsOnANoneConnector() {
        var entity = persistedConnector();
        entity.setAuthCredentialsEncrypted("LEFTOVER");
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.rotateCredentials(entity.getId(), orgId,
                new RotateApiConnectorCredentialsCommand(Map.of("token", "t"), null, null, null, null, null)))
                .isInstanceOf(ApiConnectorRotationEmptyException.class);
        assertThat(entity.getAuthCredentialsEncrypted()).isEqualTo("LEFTOVER");
        verify(connectorRepository, never()).markCredentialsRotated(any(), any());
    }

    // --- Pagination defaults (#980) ---

    private static UpdateApiConnectorCommand paginationUpdate(ApiPaginationConfig defaults) {
        return new UpdateApiConnectorCommand(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, defaults);
    }

    @Test
    void updateStoresKeepsAndClearsThePaginationDefaults() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        when(connectorRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var link = new ApiPaginationConfig(ApiPaginationStrategy.LINK_HEADER, null, null, null, null, null,
                " data ", 3);

        var stored = service.update(entity.getId(), orgId, paginationUpdate(link));
        assertThat(stored.paginationDefaults().strategy()).isEqualTo(ApiPaginationStrategy.LINK_HEADER);
        assertThat(stored.paginationDefaults().itemsPath()).isEqualTo("data");

        var untouched = service.update(entity.getId(), orgId, paginationUpdate(null));
        assertThat(untouched.paginationDefaults()).isEqualTo(stored.paginationDefaults());

        var cleared = service.update(entity.getId(), orgId, paginationUpdate(ApiPaginationConfig.EMPTY));
        assertThat(cleared.paginationDefaults()).isNull();
        assertThat(entity.getPaginationDefaults()).isNull();
    }

    @Test
    void anIncompletePaginationDefaultIsRefused() {
        var entity = persistedConnector();
        when(connectorRepository.findByIdAndOrganizationId(entity.getId(), orgId)).thenReturn(Optional.of(entity));
        var noStrategy = new ApiPaginationConfig(null, "next", null, null, null, null, null, null);

        assertThatThrownBy(() -> service.update(entity.getId(), orgId, paginationUpdate(noStrategy)))
                .isInstanceOf(InvalidApiPaginationConfigException.class);
        verify(connectorRepository, never()).save(any());
    }
}
