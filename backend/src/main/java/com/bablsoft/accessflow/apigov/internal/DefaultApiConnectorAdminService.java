package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.ai.api.AiConfigLookupService;
import com.bablsoft.accessflow.apigov.api.ApiConnectionTestResult;
import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorCredentialRotationView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorGroupPermissionView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthStatus;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorRotationEmptyException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorSecretRequiredException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorView;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.CreateApiConnectorCommand;
import com.bablsoft.accessflow.apigov.api.DuplicateApiConnectorNameException;
import com.bablsoft.accessflow.apigov.api.GrantApiConnectorGroupPermissionCommand;
import com.bablsoft.accessflow.apigov.api.GrantApiConnectorPermissionCommand;
import com.bablsoft.accessflow.apigov.api.IllegalApiConnectorHeaderException;
import com.bablsoft.accessflow.apigov.api.IllegalApiConnectorMtlsMaterialException;
import com.bablsoft.accessflow.apigov.api.Oauth2ClientAuth;
import com.bablsoft.accessflow.apigov.api.Oauth2GrantType;
import com.bablsoft.accessflow.apigov.api.RotateApiConnectorCredentialsCommand;
import com.bablsoft.accessflow.apigov.api.UpdateApiConnectorCommand;
import com.bablsoft.accessflow.apigov.api.UpdateApiConnectorGroupPermissionCommand;
import com.bablsoft.accessflow.apigov.api.UpdateApiConnectorPermissionCommand;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorProber;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorSslContextProvider;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorTlsMaterialException;
import com.bablsoft.accessflow.apigov.internal.client.ApiRequestOrigin;
import com.bablsoft.accessflow.apigov.internal.client.PemMaterial;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorGroupPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorGroupPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRoutingPolicyRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanNotFoundException;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import com.bablsoft.accessflow.core.api.TextSearch;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserGroupView;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class DefaultApiConnectorAdminService implements ApiConnectorAdminService {

    private static final Set<String> SORTABLE_PROPERTIES = Set.of("name", "createdAt", "id");

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final ApiConnectorRepository connectorRepository;
    private final ApiSchemaRepository schemaRepository;
    private final ApiConnectorUserPermissionRepository permissionRepository;
    private final ApiConnectorGroupPermissionRepository groupPermissionRepository;
    private final EffectiveApiConnectorPermissionResolver permissionResolver;
    private final UserGroupService userGroupService;
    private final CredentialEncryptionService encryptionService;
    private final SecretResolutionService secretResolutionService;
    private final UserQueryService userQueryService;
    private final ReviewPlanLookupService reviewPlanLookupService;
    private final ApiConnectorProber prober;
    private final ApiConnectorSslContextProvider sslContextProvider;
    private final ConnectorOAuth2TokenService oauth2TokenService;
    private final MessageSource messageSource;
    private final ObjectMapper objectMapper;
    private final ApiConnectorCredentialAgeService credentialAgeService;
    private final Clock clock;
    private final ApiRoutingPolicyRepository routingPolicyRepository;
    private final ApiPaginationConfigCodec paginationCodec;
    private final ApiPaginationConfigValidator paginationValidator;
    private final AiConfigLookupService aiConfigLookupService;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ApiConnectorView> listForAdmin(UUID organizationId, String q, PageRequest pageRequest) {
        var page = connectorRepository.findPage(organizationId, TextSearch.likePattern(q),
                ApiGovPageAdapter.toSpringPageable(pageRequest, SORTABLE_PROPERTIES));
        return toPageResponse(page.map(this::toView));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ApiConnectorView> listForUser(UUID organizationId, UUID userId, String q,
                                                      PageRequest pageRequest) {
        // Union of the user's direct and group grants (AF-530).
        var granted = permissionResolver.connectorIdsFor(userId);
        var views = granted.stream()
                .map(id -> connectorRepository.findByIdAndOrganizationId(id, organizationId))
                .flatMap(Optional::stream)
                .filter(ApiConnectorEntity::isActive)
                .filter(connector -> TextSearch.matches(connector.getName(), q))
                .map(this::toView)
                .toList();
        return new PageResponse<>(views, 0, Math.max(views.size(), 1), views.size(), 1);
    }

    @Override
    @Transactional(readOnly = true)
    public ApiConnectorView getForAdmin(UUID id, UUID organizationId) {
        return toView(require(id, organizationId));
    }

    @Override
    @Transactional(readOnly = true)
    public ApiConnectorView getForUser(UUID id, UUID organizationId, UUID userId) {
        var connector = require(id, organizationId);
        // Effective permission = union of the user's direct and group grants (AF-530).
        var permission = permissionResolver.resolve(id, userId)
                .orElseThrow(() -> new ApiConnectorNotFoundException(id));
        if (!permission.canRead() && !permission.canWrite()) {
            throw new ApiConnectorNotFoundException(id);
        }
        return toView(connector);
    }

    @Override
    @Transactional
    public ApiConnectorView create(CreateApiConnectorCommand command) {
        if (connectorRepository.existsByOrganizationIdAndName(command.organizationId(), command.name())) {
            throw new DuplicateApiConnectorNameException(command.name());
        }
        requireNoCredentialHeader(command.defaultHeaders());
        var entity = new ApiConnectorEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(command.organizationId());
        entity.setName(command.name());
        entity.setProtocol(command.protocol());
        entity.setBaseUrl(command.baseUrl());
        entity.setDefaultHeaders(writeJson(command.defaultHeaders()));
        if (command.traceHeaderMapping() != null) {
            entity.setTraceHeaderMapping(writeJson(command.traceHeaderMapping()));
        }
        entity.setTimeoutMs(command.timeoutMs() != null ? command.timeoutMs() : 30000);
        entity.setTlsVerify(command.tlsVerify() == null || command.tlsVerify());
        entity.setAuthMethod(command.authMethod() != null ? command.authMethod() : ApiAuthMethod.NONE);
        entity.setAuthCredentialsEncrypted(encryptCredentials(command.authMethod(), command.credentials()));
        if (command.mtlsClientCertPem() != null || command.mtlsClientKey() != null) {
            applyMtlsMaterial(entity, command.mtlsClientCertPem(), command.mtlsClientKey());
        }
        entity.setOauth2TokenUri(command.oauth2TokenUri());
        entity.setOauth2ClientId(command.oauth2ClientId());
        entity.setOauth2ClientSecretEncrypted(storeSecret(command.oauth2ClientSecret()));
        entity.setOauth2Scopes(command.oauth2Scopes());
        entity.setOauth2Audience(command.oauth2Audience());
        entity.setOauth2RefreshTokenEncrypted(storeSecret(command.oauth2RefreshToken()));
        entity.setOauth2Username(command.oauth2Username());
        entity.setOauth2PasswordEncrypted(storeSecret(command.oauth2Password()));
        entity.setOauth2GrantType(command.oauth2GrantType() != null
                ? command.oauth2GrantType() : Oauth2GrantType.CLIENT_CREDENTIALS);
        entity.setOauth2ClientAuth(command.oauth2ClientAuth() != null
                ? command.oauth2ClientAuth() : Oauth2ClientAuth.CLIENT_SECRET_BASIC);
        if (anySecretStored(entity)) {
            entity.setCredentialsRotatedAt(clock.instant());
        }
        requireReviewPlanInOrganization(command.reviewPlanId(), command.organizationId());
        entity.setReviewPlanId(command.reviewPlanId());
        entity.setAiAnalysisEnabled(command.aiAnalysisEnabled() == null || command.aiAnalysisEnabled());
        requireAiConfigInOrganization(command.aiConfigId(), command.organizationId());
        entity.setAiConfigId(command.aiConfigId());
        entity.setTextToApiEnabled(Boolean.TRUE.equals(command.textToApiEnabled()));
        entity.setRequireReviewReads(Boolean.TRUE.equals(command.requireReviewReads()));
        entity.setRequireReviewWrites(command.requireReviewWrites() == null || command.requireReviewWrites());
        entity.setMaxResponseBytes(command.maxResponseBytes() != null ? command.maxResponseBytes() : 10_485_760L);
        entity.setHealthCheckIntervalMinutes(command.healthCheckIntervalMinutes());
        entity.setCallsPerMinute(positiveOrNull(command.callsPerMinute()));
        entity.setCallsPerDay(positiveOrNull(command.callsPerDay()));
        entity.setPerUserSharePercent(positiveOrNull(command.perUserSharePercent()));
        entity.setCostPerCallMicros(positiveOrNull(command.costPerCallMicros()));
        entity.setMonthlyBudgetMicros(positiveOrNull(command.monthlyBudgetMicros()));
        entity.setActive(true);
        return toView(connectorRepository.save(entity));
    }

    @Override
    @Transactional
    public ApiConnectorView update(UUID id, UUID organizationId, UpdateApiConnectorCommand command) {
        var entity = require(id, organizationId);
        requireSecretsFollowNoMovedUrl(entity, command);
        requireNoCredentialHeader(command.defaultHeaders());
        if (command.name() != null && !command.name().equals(entity.getName())) {
            if (connectorRepository.existsByOrganizationIdAndName(organizationId, command.name())) {
                throw new DuplicateApiConnectorNameException(command.name());
            }
            entity.setName(command.name());
        }
        if (command.baseUrl() != null) {
            entity.setBaseUrl(command.baseUrl());
        }
        if (command.defaultHeaders() != null) {
            entity.setDefaultHeaders(writeJson(command.defaultHeaders()));
        }
        if (command.traceHeaderMapping() != null) {
            entity.setTraceHeaderMapping(writeJson(command.traceHeaderMapping()));
        }
        if (command.timeoutMs() != null) {
            entity.setTimeoutMs(command.timeoutMs());
        }
        if (command.tlsVerify() != null) {
            entity.setTlsVerify(command.tlsVerify());
        }
        if (command.authMethod() != null) {
            entity.setAuthMethod(command.authMethod());
        }
        if (command.credentials() != null) {
            entity.setAuthCredentialsEncrypted(encryptCredentials(entity.getAuthMethod(), command.credentials()));
        }
        if (command.mtlsClientCertPem() != null || command.mtlsClientKey() != null) {
            applyMtlsMaterial(entity, command.mtlsClientCertPem(), command.mtlsClientKey());
        }
        if (command.oauth2TokenUri() != null) {
            entity.setOauth2TokenUri(command.oauth2TokenUri());
        }
        if (command.oauth2ClientId() != null) {
            entity.setOauth2ClientId(command.oauth2ClientId());
        }
        if (command.oauth2ClientSecret() != null) {
            entity.setOauth2ClientSecretEncrypted(storeSecret(command.oauth2ClientSecret()));
        }
        if (command.oauth2Scopes() != null) {
            entity.setOauth2Scopes(command.oauth2Scopes());
        }
        if (command.oauth2Audience() != null) {
            entity.setOauth2Audience(command.oauth2Audience());
        }
        if (command.oauth2RefreshToken() != null) {
            entity.setOauth2RefreshTokenEncrypted(storeSecret(command.oauth2RefreshToken()));
        }
        if (command.oauth2Username() != null) {
            entity.setOauth2Username(command.oauth2Username());
        }
        if (command.oauth2Password() != null) {
            entity.setOauth2PasswordEncrypted(storeSecret(command.oauth2Password()));
        }
        if (command.oauth2GrantType() != null) {
            entity.setOauth2GrantType(command.oauth2GrantType());
        }
        if (command.oauth2ClientAuth() != null) {
            entity.setOauth2ClientAuth(command.oauth2ClientAuth());
        }
        if (Boolean.TRUE.equals(command.clearReviewPlan())) {
            entity.setReviewPlanId(null);
        } else if (command.reviewPlanId() != null) {
            requireReviewPlanInOrganization(command.reviewPlanId(), organizationId);
            entity.setReviewPlanId(command.reviewPlanId());
        }
        if (command.aiAnalysisEnabled() != null) {
            entity.setAiAnalysisEnabled(command.aiAnalysisEnabled());
        }
        // Only a new or changed id is a binding to check. The settings form sends the stored id
        // back with every save, and with no foreign key a deleted configuration leaves its id
        // behind: checking that again would refuse every later save of the connector.
        if (command.aiConfigId() != null && !command.aiConfigId().equals(entity.getAiConfigId())) {
            requireAiConfigInOrganization(command.aiConfigId(), organizationId);
            entity.setAiConfigId(command.aiConfigId());
        }
        if (command.textToApiEnabled() != null) {
            entity.setTextToApiEnabled(command.textToApiEnabled());
        }
        if (command.requireReviewReads() != null) {
            entity.setRequireReviewReads(command.requireReviewReads());
        }
        if (command.requireReviewWrites() != null) {
            entity.setRequireReviewWrites(command.requireReviewWrites());
        }
        if (command.maxResponseBytes() != null) {
            entity.setMaxResponseBytes(command.maxResponseBytes());
        }
        if (command.active() != null) {
            entity.setActive(command.active());
        }
        var clearHealthCheck = Boolean.TRUE.equals(command.clearHealthCheck());
        if (clearHealthCheck) {
            entity.setHealthCheckIntervalMinutes(null);
        } else if (command.healthCheckIntervalMinutes() != null) {
            entity.setHealthCheckIntervalMinutes(command.healthCheckIntervalMinutes());
        }
        // Rate limits and budget (#971): null = unchanged, 0 = clear.
        if (command.callsPerMinute() != null) {
            entity.setCallsPerMinute(positiveOrNull(command.callsPerMinute()));
        }
        if (command.callsPerDay() != null) {
            entity.setCallsPerDay(positiveOrNull(command.callsPerDay()));
        }
        if (command.perUserSharePercent() != null) {
            entity.setPerUserSharePercent(positiveOrNull(command.perUserSharePercent()));
        }
        if (command.costPerCallMicros() != null) {
            entity.setCostPerCallMicros(positiveOrNull(command.costPerCallMicros()));
        }
        if (command.monthlyBudgetMicros() != null) {
            entity.setMonthlyBudgetMicros(positiveOrNull(command.monthlyBudgetMicros()));
        }
        if (command.paginationDefaults() != null) {
            entity.setPaginationDefaults(ApiPaginationConfig.EMPTY.equals(command.paginationDefaults())
                    ? null
                    : paginationCodec.write(paginationValidator.validate(command.paginationDefaults())));
        }
        var saved = connectorRepository.save(entity);
        // Only a supplied secret restamps the age — clearing one must not make the others look fresh.
        if (suppliesCredentials(saved.getAuthMethod(), command.credentials())
                || notBlank(command.oauth2ClientSecret()) || notBlank(command.oauth2RefreshToken())
                || notBlank(command.oauth2Password()) || notBlank(command.mtlsClientKey())) {
            markRotated(saved, clock.instant());
        }
        if (clearHealthCheck) {
            // Probe columns are not updatable through the entity; reset them with a targeted UPDATE.
            connectorRepository.resetProbeState(saved.getId());
            saved.setLastProbeStatus(ApiConnectorHealthStatus.UNKNOWN);
            saved.setLastProbeAt(null);
            saved.setConsecutiveProbeFailures(0);
        }
        // Any cached token / TLS context may now be stale (endpoint, creds, certificate changed) — drop it.
        oauth2TokenService.evict(saved.getId());
        sslContextProvider.evict(saved.getId());
        return toView(saved);
    }

    /**
     * A stored secret is write-only: whoever edits the connector cannot read it. It must not be read
     * for them by moving the URL it is sent to. When the base URL or the token endpoint changes its
     * scheme, host or port, every stored secret that would be sent there has to be replaced or
     * cleared in the same request. Checked on what is stored, not on the auth method in force: a
     * secret left behind with auth switched off would be sent once auth is switched back on.
     */
    private static void requireSecretsFollowNoMovedUrl(ApiConnectorEntity entity, UpdateApiConnectorCommand command) {
        boolean oauth2SecretKept = kept(entity.getOauth2ClientSecretEncrypted(), command.oauth2ClientSecret())
                || kept(entity.getOauth2RefreshTokenEncrypted(), command.oauth2RefreshToken())
                || kept(entity.getOauth2PasswordEncrypted(), command.oauth2Password());
        // The base URL receives the static credentials, and the token the OAuth2 secrets buy.
        if (command.baseUrl() != null && !sameOrigin(entity.getBaseUrl(), command.baseUrl())
                && (kept(entity.getAuthCredentialsEncrypted(), command.credentials()) || oauth2SecretKept)) {
            throw new ApiConnectorSecretRequiredException("base_url");
        }
        if (command.oauth2TokenUri() != null && oauth2SecretKept
                && !sameOrigin(entity.getOauth2TokenUri(), command.oauth2TokenUri())) {
            throw new ApiConnectorSecretRequiredException("oauth2_token_uri");
        }
    }

    /** Default headers are stored in the clear and shown to every grantee. */
    private static void requireNoCredentialHeader(Map<String, String> defaultHeaders) {
        ApiConnectorDefaultHeaders.firstCredentialHeader(defaultHeaders).ifPresent(header -> {
            throw new IllegalApiConnectorHeaderException(header);
        });
    }

    /** A secret is stored and the request neither replaces nor clears it. */
    private static boolean kept(String stored, Object supplied) {
        return stored != null && !stored.isBlank() && supplied == null;
    }

    /** Anything that does not parse to an origin counts as moved. */
    private static boolean sameOrigin(String stored, String updated) {
        try {
            return stored != null && ApiRequestOrigin.sameOrigin(URI.create(stored.strip()), URI.create(updated.strip()));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    @Override
    @Transactional
    public void delete(UUID id, UUID organizationId) {
        var entity = require(id, organizationId);
        connectorRepository.delete(entity);
        // No FK ties a routing policy to its connector, so the scoped ones are removed here.
        routingPolicyRepository.deleteByConnectorId(id);
        oauth2TokenService.evict(id);
        sslContextProvider.evict(id);
    }

    @Override
    @Transactional
    public ApiConnectorCredentialRotationView rotateCredentials(UUID id, UUID organizationId,
                                                                RotateApiConnectorCredentialsCommand command) {
        var entity = require(id, organizationId);
        var rotated = new ArrayList<String>();
        if (suppliesCredentials(entity.getAuthMethod(), command.credentials())) {
            entity.setAuthCredentialsEncrypted(encryptCredentials(entity.getAuthMethod(), command.credentials()));
            rotated.add("credentials");
        }
        if (notBlank(command.oauth2ClientSecret())) {
            entity.setOauth2ClientSecretEncrypted(storeSecret(command.oauth2ClientSecret()));
            rotated.add("oauth2_client_secret");
        }
        if (notBlank(command.oauth2RefreshToken())) {
            entity.setOauth2RefreshTokenEncrypted(storeSecret(command.oauth2RefreshToken()));
            rotated.add("oauth2_refresh_token");
        }
        if (notBlank(command.oauth2Password())) {
            entity.setOauth2PasswordEncrypted(storeSecret(command.oauth2Password()));
            rotated.add("oauth2_password");
        }
        if (notBlank(command.mtlsClientCertPem()) || notBlank(command.mtlsClientKey())) {
            // A half pair is refused by applyMtlsMaterial (422 API_CONNECTOR_MTLS_INVALID).
            applyMtlsMaterial(entity, command.mtlsClientCertPem(), command.mtlsClientKey());
            rotated.add("mtls_client_cert_pem");
            rotated.add("mtls_client_key");
        }
        if (rotated.isEmpty()) {
            throw new ApiConnectorRotationEmptyException();
        }
        var saved = connectorRepository.save(entity);
        markRotated(saved, clock.instant());
        oauth2TokenService.evict(saved.getId());
        sslContextProvider.evict(saved.getId());
        return new ApiConnectorCredentialRotationView(toView(saved), List.copyOf(rotated));
    }

    /**
     * Ad-hoc admin probe. Unlike the scheduled probe (#894) it also exercises the OAuth2 token fetch,
     * and it never writes health history or touches the failure streak — a manual success must not
     * mask a real outage. An {@code MTLS} connector without usable client material fails here rather
     * than probing without its certificate (#1017).
     */
    @Override
    @Transactional(readOnly = true)
    public ApiConnectionTestResult test(UUID id, UUID organizationId) {
        var entity = require(id, organizationId);
        if (entity.getAuthMethod() == ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS) {
            try {
                oauth2TokenService.fetchFresh(entity);
            } catch (ApiExecutionException ex) {
                return new ApiConnectionTestResult(false, messageSource.getMessage(
                        "apigov.test.oauth2_failed", new Object[]{ex.getMessage()},
                        LocaleContextHolder.getLocale()));
            }
        }
        var unresolvable = firstUnresolvableCredentialProvider(entity);
        if (unresolvable != null) {
            return new ApiConnectionTestResult(false, messageSource.getMessage(
                    "apigov.test.secret_resolution_failed", new Object[]{unresolvable},
                    LocaleContextHolder.getLocale()));
        }
        try {
            return prober.probe(entity.getProtocol(), entity.getBaseUrl(), entity.getTimeoutMs(),
                    sslContextProvider.forConnector(entity));
        } catch (ApiConnectorTlsMaterialException ex) {
            return new ApiConnectionTestResult(false, messageSource.getMessage(
                    "apigov.test.mtls_failed", null, LocaleContextHolder.getLocale()));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApiConnectorPermissionView> listPermissions(UUID connectorId, UUID organizationId) {
        require(connectorId, organizationId);
        return permissionRepository.findByConnectorId(connectorId).stream()
                .map(this::toPermissionView)
                .toList();
    }

    @Override
    @Transactional
    public ApiConnectorPermissionView grantPermission(UUID connectorId, UUID organizationId,
                                                      UUID grantedByUserId,
                                                      GrantApiConnectorPermissionCommand command) {
        require(connectorId, organizationId);
        var target = userQueryService.findById(command.userId())
                .filter(u -> organizationId.equals(u.organizationId()))
                .orElseThrow(() -> new UserNotFoundException(command.userId()));
        var entity = permissionRepository.findByConnectorIdAndUserId(connectorId, command.userId())
                .orElseGet(() -> {
                    var fresh = new ApiConnectorUserPermissionEntity();
                    fresh.setId(UUID.randomUUID());
                    fresh.setConnectorId(connectorId);
                    fresh.setUserId(command.userId());
                    fresh.setCreatedBy(grantedByUserId);
                    return fresh;
                });
        entity.setCanRead(command.canRead());
        entity.setCanWrite(command.canWrite());
        entity.setCanBreakGlass(command.canBreakGlass());
        entity.setCanOverrideVariables(command.canOverrideVariables());
        entity.setExpiresAt(command.expiresAt());
        entity.setAllowedOperations(toArray(command.allowedOperations()));
        entity.setRestrictedResponseFields(toArray(command.restrictedResponseFields()));
        return toPermissionView(permissionRepository.save(entity), target);
    }

    @Override
    @Transactional
    public ApiConnectorPermissionView updatePermission(UUID connectorId, UUID organizationId,
                                                       UUID permissionId,
                                                       UpdateApiConnectorPermissionCommand command) {
        require(connectorId, organizationId);
        var entity = permissionRepository.findById(permissionId)
                .filter(p -> p.getConnectorId().equals(connectorId))
                .orElseThrow(() -> new ApiConnectorPermissionNotFoundException(permissionId));
        entity.setCanRead(command.canRead());
        entity.setCanWrite(command.canWrite());
        entity.setCanBreakGlass(command.canBreakGlass());
        entity.setCanOverrideVariables(command.canOverrideVariables());
        entity.setExpiresAt(command.expiresAt());
        entity.setAllowedOperations(toArray(command.allowedOperations()));
        entity.setRestrictedResponseFields(toArray(command.restrictedResponseFields()));
        return toPermissionView(permissionRepository.save(entity));
    }

    @Override
    @Transactional
    public void revokePermission(UUID connectorId, UUID organizationId, UUID permissionId) {
        require(connectorId, organizationId);
        var entity = permissionRepository.findById(permissionId)
                .filter(p -> p.getConnectorId().equals(connectorId))
                .orElseThrow(() -> new ApiConnectorPermissionNotFoundException(permissionId));
        permissionRepository.delete(entity);
    }

    @Override
    @Transactional
    public boolean revokePermissionGrantedUntil(UUID connectorId, UUID organizationId,
                                                UUID permissionId, Instant grantedUntil,
                                                Collection<Instant> requestEnds) {
        // Locked, so an admin's grant that is committing right now is seen instead of deleted.
        var permission = connectorRepository.findByIdAndOrganizationId(connectorId, organizationId)
                .flatMap(connector -> permissionRepository.findByIdForUpdate(permissionId))
                .filter(p -> p.getConnectorId().equals(connectorId))
                .orElse(null);
        if (permission == null) {
            return false;
        }
        if (isAdminGrant(permission.getExpiresAt(), grantedUntil, requestEnds)) {
            log.info("Keeping permission {} on API connector {}: an admin has let it outlast the "
                            + "access request that granted it until {} (expiry now: {})",
                    permissionId, connectorId, grantedUntil, permission.getExpiresAt());
            return false;
        }
        permissionRepository.delete(permission);
        return true;
    }

    private static boolean isAdminGrant(Instant expiresAt, Instant grantedUntil,
                                        Collection<Instant> requestEnds) {
        if (grantedUntil == null) {
            return false;
        }
        return expiresAt == null
                || (expiresAt.isAfter(grantedUntil) && !requestEnds.contains(expiresAt));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApiConnectorGroupPermissionView> listGroupPermissions(UUID connectorId,
                                                                      UUID organizationId) {
        require(connectorId, organizationId);
        return groupPermissionRepository.findByConnectorId(connectorId).stream()
                .map(this::toGroupPermissionView)
                .toList();
    }

    @Override
    @Transactional
    public ApiConnectorGroupPermissionView grantGroupPermission(
            UUID connectorId, UUID organizationId, UUID grantedByUserId,
            GrantApiConnectorGroupPermissionCommand command) {
        require(connectorId, organizationId);
        // Validates the group exists in this organization (throws UserGroupNotFoundException → 404).
        var group = userGroupService.getGroup(command.groupId(), organizationId);
        var entity = groupPermissionRepository.findByConnectorIdAndGroupId(connectorId, command.groupId())
                .orElseGet(() -> {
                    var fresh = new ApiConnectorGroupPermissionEntity();
                    fresh.setId(UUID.randomUUID());
                    fresh.setOrganizationId(organizationId);
                    fresh.setConnectorId(connectorId);
                    fresh.setGroupId(command.groupId());
                    fresh.setCreatedBy(grantedByUserId);
                    return fresh;
                });
        entity.setCanRead(command.canRead());
        entity.setCanWrite(command.canWrite());
        entity.setCanBreakGlass(command.canBreakGlass());
        entity.setCanOverrideVariables(command.canOverrideVariables());
        entity.setExpiresAt(command.expiresAt());
        entity.setAllowedOperations(toArray(command.allowedOperations()));
        entity.setRestrictedResponseFields(toArray(command.restrictedResponseFields()));
        return toGroupPermissionView(groupPermissionRepository.save(entity), group);
    }

    @Override
    @Transactional
    public ApiConnectorGroupPermissionView updateGroupPermission(
            UUID connectorId, UUID organizationId, UUID permissionId,
            UpdateApiConnectorGroupPermissionCommand command) {
        require(connectorId, organizationId);
        var entity = groupPermissionRepository.findById(permissionId)
                .filter(p -> p.getConnectorId().equals(connectorId))
                .orElseThrow(() -> new ApiConnectorPermissionNotFoundException(permissionId));
        entity.setCanRead(command.canRead());
        entity.setCanWrite(command.canWrite());
        entity.setCanBreakGlass(command.canBreakGlass());
        entity.setCanOverrideVariables(command.canOverrideVariables());
        entity.setExpiresAt(command.expiresAt());
        entity.setAllowedOperations(toArray(command.allowedOperations()));
        entity.setRestrictedResponseFields(toArray(command.restrictedResponseFields()));
        return toGroupPermissionView(groupPermissionRepository.save(entity));
    }

    @Override
    @Transactional
    public void revokeGroupPermission(UUID connectorId, UUID organizationId, UUID permissionId) {
        require(connectorId, organizationId);
        var entity = groupPermissionRepository.findById(permissionId)
                .filter(p -> p.getConnectorId().equals(connectorId))
                .orElseThrow(() -> new ApiConnectorPermissionNotFoundException(permissionId));
        groupPermissionRepository.delete(entity);
    }

    private ApiConnectorEntity require(UUID id, UUID organizationId) {
        return connectorRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new ApiConnectorNotFoundException(id));
    }

    /** A cross-org plan id must read as "not found" — never reveal that the id exists elsewhere. */
    private void requireReviewPlanInOrganization(UUID reviewPlanId, UUID organizationId) {
        if (reviewPlanId == null) {
            return;
        }
        reviewPlanLookupService.findById(reviewPlanId)
                .filter(plan -> organizationId.equals(plan.organizationId()))
                .orElseThrow(() -> new ReviewPlanNotFoundException(reviewPlanId));
    }

    /**
     * The column has no foreign key, so nothing else stops an id of another organization — whose
     * provider key would then pay for this connector's analyses and see its calls. An unknown id is
     * refused the same way, so the answer does not confirm that an id exists elsewhere.
     */
    private void requireAiConfigInOrganization(UUID aiConfigId, UUID organizationId) {
        if (aiConfigId != null && !aiConfigLookupService.existsInOrganization(aiConfigId, organizationId)) {
            throw new IllegalAiConfigBindingException(aiConfigId);
        }
    }

    private ApiConnectorView toView(ApiConnectorEntity e) {
        boolean hasCredentials = e.getAuthMethod() != ApiAuthMethod.NONE
                && e.getAuthCredentialsEncrypted() != null && !e.getAuthCredentialsEncrypted().isBlank();
        boolean schemaPresent = schemaRepository.findFirstByConnectorIdOrderByCreatedAtDesc(e.getId()).isPresent();
        var certificate = describeCertificate(e.getMtlsClientCertPem());
        return new ApiConnectorView(
                e.getId(), e.getOrganizationId(), e.getName(), e.getProtocol(), e.getBaseUrl(),
                readJson(e.getDefaultHeaders()), readJson(e.getTraceHeaderMapping()),
                e.getTimeoutMs(), e.isTlsVerify(), e.getAuthMethod(),
                hasCredentials, e.getOauth2TokenUri(), e.getOauth2ClientId(), e.getOauth2Scopes(),
                e.getOauth2Audience(), e.getOauth2Username(), e.getOauth2GrantType(), e.getOauth2ClientAuth(),
                configured(e.getOauth2ClientSecretEncrypted()), configured(e.getOauth2RefreshTokenEncrypted()),
                configured(e.getOauth2PasswordEncrypted()), e.getReviewPlanId(), e.isAiAnalysisEnabled(),
                e.getAiConfigId(), e.isTextToApiEnabled(), e.isRequireReviewReads(), e.isRequireReviewWrites(),
                e.getMaxResponseBytes(), e.isActive(), schemaPresent, e.getHealthCheckIntervalMinutes(),
                e.getLastProbeStatus(), e.getLastProbeAt(), e.getCreatedAt(), e.getCallsPerMinute(),
                e.getCallsPerDay(), e.getPerUserSharePercent(), e.getCostPerCallMicros(),
                e.getMonthlyBudgetMicros(),
                configured(e.getMtlsClientCertPem()) && configured(e.getMtlsClientKeyEncrypted()),
                certificate == null ? null : certificate.subject(),
                certificate == null ? null : certificate.fingerprintSha256(),
                certificate == null ? null : certificate.notAfter(),
                e.getCredentialsRotatedAt(), credentialAgeService.isStale(e, clock.instant()),
                paginationCodec.read(e.getPaginationDefaults(), "connector " + e.getId()).orElse(null));
    }

    /**
     * Sets or clears the mTLS pair (#1017). Both blank clears; otherwise both are required and must
     * parse and match, so a bad certificate is a 422 now rather than a failed call later. The key is
     * stored encrypted, or as a secret reference (#1018); the certificate PEM is stored as given.
     */
    private void applyMtlsMaterial(ApiConnectorEntity entity, String certPem, String keyPem) {
        boolean certBlank = certPem == null || certPem.isBlank();
        boolean keyBlank = keyPem == null || keyPem.isBlank();
        if (certBlank && keyBlank) {
            entity.setMtlsClientCertPem(null);
            entity.setMtlsClientKeyEncrypted(null);
            return;
        }
        if (certBlank || keyBlank) {
            throw new IllegalApiConnectorMtlsMaterialException(PemMaterial.INCOMPLETE_PAIR);
        }
        var key = keyPem.trim();
        if (secretResolutionService.isReference(key)) {
            // A referenced key cannot be parsed here; the certificate still can. The key/certificate
            // match is checked when the key is first resolved, and fails closed there (#1018).
            secretResolutionService.validateReference(key);
            PemMaterial.describe(certPem);
            entity.setMtlsClientCertPem(certPem.trim());
            entity.setMtlsClientKeyEncrypted(key);
            return;
        }
        PemMaterial.parse(certPem, keyPem);
        entity.setMtlsClientCertPem(certPem.trim());
        entity.setMtlsClientKeyEncrypted(encryptionService.encrypt(key));
    }

    /**
     * The probe never sends the static credentials, so test connection resolves each referenced
     * credential-map value itself (#1018) — a wrong path fails here, not on the first real call.
     * Returns the provider of the first value that does not resolve, or {@code null}.
     */
    private String firstUnresolvableCredentialProvider(ApiConnectorEntity entity) {
        var stored = entity.getAuthCredentialsEncrypted();
        if (entity.getAuthMethod() == ApiAuthMethod.NONE || stored == null || stored.isBlank()) {
            return null;
        }
        for (var value : readJson(encryptionService.decrypt(stored)).values()) {
            if (!secretResolutionService.isReference(value)) {
                continue;
            }
            try {
                secretResolutionService.resolveForApiConnector(value, entity.getId(), entity.getOrganizationId());
            } catch (SecretResolutionException ex) {
                return ex.provider();
            }
        }
        return null;
    }

    /** A stored certificate that no longer parses leaves the description empty; reads never fail. */
    private static PemMaterial.Description describeCertificate(String certPem) {
        if (certPem == null || certPem.isBlank()) {
            return null;
        }
        try {
            return PemMaterial.describe(certPem);
        } catch (IllegalApiConnectorMtlsMaterialException ex) {
            return null;
        }
    }

    /**
     * Moves the credential-age stamp through the targeted UPDATE (the columns are not updatable through
     * the entity) and mirrors it on the in-memory row so the returned view is current.
     */
    private void markRotated(ApiConnectorEntity entity, Instant at) {
        connectorRepository.markCredentialsRotated(entity.getId(), at);
        entity.setCredentialsRotatedAt(at);
        entity.setSecretStaleNotifiedAt(null);
    }

    private static boolean anySecretStored(ApiConnectorEntity e) {
        return configured(e.getAuthCredentialsEncrypted()) || configured(e.getOauth2ClientSecretEncrypted())
                || configured(e.getOauth2RefreshTokenEncrypted()) || configured(e.getOauth2PasswordEncrypted())
                || configured(e.getMtlsClientKeyEncrypted());
    }

    /** A credentials map only stores something on a connector with an auth method (see encryptCredentials). */
    private static boolean suppliesCredentials(ApiAuthMethod method, Map<String, String> credentials) {
        return method != null && method != ApiAuthMethod.NONE && credentials != null && !credentials.isEmpty();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** A limit of {@code 0} or less (or none) is stored as NULL = unlimited (#971). */
    private static Integer positiveOrNull(Integer value) {
        return value == null || value <= 0 ? null : value;
    }

    private static Long positiveOrNull(Long value) {
        return value == null || value <= 0 ? null : value;
    }

    private static boolean configured(String encrypted) {
        return encrypted != null && !encrypted.isBlank();
    }

    /**
     * The datasource storage rule (AF-448, #1018): a secret reference is validated and stored as
     * given, anything else is AES-256-GCM ciphertext. Blank clears.
     */
    private String storeSecret(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (secretResolutionService.isReference(raw)) {
            secretResolutionService.validateReference(raw);
            return raw;
        }
        return encryptionService.encrypt(raw);
    }

    private ApiConnectorPermissionView toPermissionView(ApiConnectorUserPermissionEntity e) {
        var user = userQueryService.findById(e.getUserId()).orElse(null);
        return toPermissionView(e, user);
    }

    private ApiConnectorPermissionView toPermissionView(ApiConnectorUserPermissionEntity e, UserView user) {
        return new ApiConnectorPermissionView(
                e.getId(), e.getConnectorId(), e.getUserId(),
                user != null ? user.email() : null,
                user != null ? user.displayName() : null,
                e.isCanRead(), e.isCanWrite(), e.isCanBreakGlass(), e.isCanOverrideVariables(),
                e.getExpiresAt(),
                e.getAllowedOperations() != null ? List.of(e.getAllowedOperations()) : List.of(),
                e.getRestrictedResponseFields() != null ? List.of(e.getRestrictedResponseFields()) : List.of(),
                e.getCreatedAt());
    }

    private ApiConnectorGroupPermissionView toGroupPermissionView(ApiConnectorGroupPermissionEntity e) {
        var group = userGroupService.getGroup(e.getGroupId(), e.getOrganizationId());
        return toGroupPermissionView(e, group);
    }

    private ApiConnectorGroupPermissionView toGroupPermissionView(ApiConnectorGroupPermissionEntity e,
                                                                  UserGroupView group) {
        return new ApiConnectorGroupPermissionView(
                e.getId(), e.getConnectorId(), e.getGroupId(),
                group != null ? group.name() : null,
                group != null ? group.memberCount() : 0,
                e.isCanRead(), e.isCanWrite(), e.isCanBreakGlass(), e.isCanOverrideVariables(),
                e.getExpiresAt(),
                e.getAllowedOperations() != null ? List.of(e.getAllowedOperations()) : List.of(),
                e.getRestrictedResponseFields() != null ? List.of(e.getRestrictedResponseFields()) : List.of(),
                e.getCreatedAt());
    }

    private String encryptCredentials(ApiAuthMethod method, Map<String, String> credentials) {
        if (method == null || method == ApiAuthMethod.NONE || credentials == null || credentials.isEmpty()) {
            return null;
        }
        // The map stays one encrypted blob; each value may itself be a reference (#1018).
        for (var value : credentials.values()) {
            if (secretResolutionService.isReference(value)) {
                secretResolutionService.validateReference(value);
            }
        }
        return encryptionService.encrypt(writeJson(credentials));
    }

    private String writeJson(Map<String, String> map) {
        return objectMapper.writeValueAsString(map == null ? Map.of() : map);
    }

    private Map<String, String> readJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return objectMapper.readValue(json, MAP_TYPE);
    }

    private static String[] toArray(List<String> list) {
        return list == null || list.isEmpty() ? null : list.toArray(String[]::new);
    }

    private static <T> PageResponse<T> toPageResponse(Page<T> page) {
        return new PageResponse<>(page.getContent(), page.getNumber(),
                page.getSize() <= 0 ? 1 : page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}
