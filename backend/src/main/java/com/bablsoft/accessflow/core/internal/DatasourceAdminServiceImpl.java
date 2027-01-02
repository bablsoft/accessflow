package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConnectionTestResult;
import com.bablsoft.accessflow.core.api.CreateDatasourceCommand;
import com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand;
import com.bablsoft.accessflow.core.api.CreatePermissionCommand;
import com.bablsoft.accessflow.core.api.CustomDriverNotFoundException;
import com.bablsoft.accessflow.core.api.DatabaseSchemaView;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceAiBindingPolicy;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DatasourceNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourceGroupPermissionAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourceGroupPermissionView;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionView;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DeniedColumns;
import com.bablsoft.accessflow.core.api.DeniedColumnsNotSupportedException;
import com.bablsoft.accessflow.core.api.BytesScannedCapNotSupportedException;
import com.bablsoft.accessflow.core.api.BytesScannedCapSupport;
import com.bablsoft.accessflow.core.api.DeniedShapes;
import com.bablsoft.accessflow.core.api.DeniedShapesNotSupportedException;
import com.bablsoft.accessflow.core.api.DeniedTables;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.DriverCatalogService;
import com.bablsoft.accessflow.core.api.QueryEngine;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.IllegalDatasourcePermissionException;
import com.bablsoft.accessflow.core.api.InvalidRowLimitOverrideException;
import com.bablsoft.accessflow.core.api.JdbcCoordinatesFactory;
import com.bablsoft.accessflow.core.api.MissingAiConfigForDatasourceException;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.core.api.ResolvedDriver;
import com.bablsoft.accessflow.core.api.ReviewPlanNotFoundException;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.TestReplicaCommand;
import com.bablsoft.accessflow.core.api.TextSearch;
import com.bablsoft.accessflow.core.api.UpdateDatasourceCommand;
import com.bablsoft.accessflow.core.internal.persistence.repo.CustomJdbcDriverRepository;
import com.bablsoft.accessflow.core.internal.persistence.entity.CustomJdbcDriverEntity;
import com.bablsoft.accessflow.core.api.ReplicaEndpointInput;
import com.bablsoft.accessflow.core.api.ReplicaPasswordRequiredException;
import com.bablsoft.accessflow.core.api.DatasourceSecretRequiredException;
import com.bablsoft.accessflow.core.api.DatasourceUrlCredentialsException;
import com.bablsoft.accessflow.core.api.JdbcUrlCredentials;
import com.bablsoft.accessflow.core.events.DatasourceCacheConfigChangedEvent;
import com.bablsoft.accessflow.core.events.DatasourceConfigChangedEvent;
import com.bablsoft.accessflow.core.events.DatasourceDeactivatedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceReadReplicaEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceGroupPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Predicate;

@Service
@RequiredArgsConstructor
class DatasourceAdminServiceImpl implements DatasourceAdminService {

    private static final Logger log = LoggerFactory.getLogger(DatasourceAdminServiceImpl.class);

    /** The entity also holds the encrypted credentials and a JDBC URL not every caller is shown. */
    private static final Set<String> SORTABLE_PROPERTIES = Set.of("name", "dbType", "createdAt", "id");

    private static final Set<String> POSTGRES_SYSTEM_SCHEMAS = Set.of(
            "pg_catalog", "information_schema", "pg_toast");
    private static final Set<String> MYSQL_SYSTEM_SCHEMAS = Set.of(
            "mysql", "information_schema", "performance_schema", "sys");
    private static final int CONNECTION_TIMEOUT_SECONDS = 5;
    private static final String JDBC_URL_OVERRIDE_FIELD = "jdbc_url_override";

    private final DatasourceRepository datasourceRepository;
    private final DatasourceUserPermissionRepository permissionRepository;
    private final DatasourceGroupPermissionRepository groupPermissionRepository;
    private final UserGroupService userGroupService;
    private final UserGroupRepository userGroupRepository;
    private final UserGroupMembershipRepository groupMembershipRepository;
    private final OrganizationRepository organizationRepository;
    private final QuotaService quotaService;
    private final UserRepository userRepository;
    private final ReviewPlanRepository reviewPlanRepository;
    private final CustomJdbcDriverRepository customJdbcDriverRepository;
    private final CredentialEncryptionService encryptionService;
    private final SecretResolutionService secretResolutionService;
    private final JdbcCoordinatesFactory coordinatesFactory;
    private final DriverCatalogService driverCatalog;
    private final QueryEngineCatalog engineCatalog;
    private final ApplicationEventPublisher eventPublisher;
    private final MessageSource messageSource;
    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final ConnectionFailureDiagnostics connectionFailureDiagnostics;
    private final DatasourceAiBindingPolicy aiBindingPolicy;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DatasourceView> listForAdmin(UUID organizationId, Set<UUID> datasourceIds,
                                                     PageRequest pageRequest) {
        return listForAdmin(organizationId, datasourceIds, null, pageRequest);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DatasourceView> listForAdmin(UUID organizationId, Set<UUID> datasourceIds, String q,
                                                     PageRequest pageRequest) {
        var pageable = PageAdapter.toSpringPageable(pageRequest, SORTABLE_PROPERTIES);
        if (datasourceIds != null && datasourceIds.isEmpty()) {
            return PageAdapter.toPageResponse(Page.<DatasourceEntity>empty(pageable).map(this::toView));
        }
        return PageAdapter.toPageResponse(datasourceRepository
                .findAll(DatasourceSpecifications.forAdminList(organizationId, datasourceIds, q), pageable)
                .map(this::toView));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DatasourceView> listForUser(UUID organizationId, UUID userId, Set<UUID> datasourceIds,
                                                    PageRequest pageRequest) {
        return listForUser(organizationId, userId, datasourceIds, null, pageRequest);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DatasourceView> listForUser(UUID organizationId, UUID userId, Set<UUID> datasourceIds,
                                                    String q, PageRequest pageRequest) {
        var pageable = PageAdapter.toSpringPageable(pageRequest, SORTABLE_PROPERTIES);
        var pattern = TextSearch.likePattern(q);
        if (datasourceIds == null) {
            return PageAdapter.toPageResponse(datasourceRepository
                    .findAllVisibleToUser(organizationId, userId, pattern, Instant.now(), pageable).map(this::toView));
        }
        if (datasourceIds.isEmpty()) {
            return PageAdapter.toPageResponse(Page.<DatasourceEntity>empty(pageable).map(this::toView));
        }
        return PageAdapter.toPageResponse(datasourceRepository
                .findAllVisibleToUserAmong(organizationId, userId, datasourceIds, pattern, Instant.now(), pageable)
                .map(this::toView));
    }

    @Override
    @Transactional(readOnly = true)
    public DatasourceView getForAdmin(UUID id, UUID organizationId) {
        return toView(loadInOrganization(id, organizationId));
    }

    @Override
    @Transactional(readOnly = true)
    public DatasourceView getForUser(UUID id, UUID organizationId, UUID userId) {
        var entity = loadInOrganization(id, organizationId);
        if (!datasourceRepository.existsVisibleToUser(id, userId, Instant.now())) {
            throw new DatasourceNotFoundException(id);
        }
        return toView(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isVisibleToUser(UUID id, UUID organizationId, UUID userId) {
        return datasourceRepository.findById(id)
                .filter(entity -> entity.getOrganization().getId().equals(organizationId))
                .isPresent()
                && datasourceRepository.existsVisibleToUser(id, userId, Instant.now());
    }

    @Override
    @Transactional
    public DatasourceView create(CreateDatasourceCommand command) {
        if (datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(
                command.organizationId(), command.name())) {
            throw new DatasourceNameAlreadyExistsException(command.name());
        }
        quotaService.checkDatasourceQuota(command.organizationId());
        requireNoUrlCredentials(command.jdbcUrlOverride(), JDBC_URL_OVERRIDE_FIELD);
        if (command.readReplicas() != null) {
            for (int i = 0; i < command.readReplicas().size(); i++) {
                requireNoUrlCredentials(command.readReplicas().get(i).jdbcUrl(), replicaUrlField(i));
            }
        }
        var customDriver = resolveCustomDriverForCreate(command);
        var connectorId = blankToNull(command.connectorId());
        validateDriverChoice(command.dbType(), command.customDriverId(), customDriver, connectorId,
                command.jdbcUrlOverride(), command.host(), command.port(), command.databaseName());
        var apiKey = blankToNull(command.apiKey());
        var privateKeyPassphrase = blankToNull(command.privateKeyPassphrase());
        validateCredentials(command.dbType(), command.username(), command.password(), apiKey,
                privateKeyPassphrase);
        if (connectorId != null) {
            // Fail-fast: download + load the connector's driver now (mirrors the bundled path).
            driverCatalog.resolveConnector(connectorId);
        } else if (engineCatalog.isEngineManaged(command.dbType())) {
            // Fail-fast for non-JDBC engines: resolves (downloading if needed) the engine
            // plugin through the connector catalog, at parity with the JDBC lanes.
            engineCatalog.engineFor(command.dbType());
        } else if (customDriver == null) {
            // Fail-fast for bundled drivers (mirrors pre-#94 behaviour). Custom drivers are
            // probe-loaded at upload time, so we trust the catalog cache here.
            driverCatalog.resolve(command.dbType());
        }
        var entity = new DatasourceEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganization(organizationRepository.getReferenceById(command.organizationId()));
        entity.setName(command.name());
        entity.setDbType(command.dbType());
        entity.setHost(command.host());
        entity.setPort(command.port());
        entity.setDatabaseName(command.databaseName());
        entity.setUsername(command.username() != null ? command.username() : "");
        entity.setPasswordEncrypted(storeCredential(
                command.password() != null ? command.password() : ""));
        entity.setApiKeyEncrypted(apiKey != null ? storeCredential(apiKey) : null);
        entity.setPrivateKeyPassphraseEncrypted(
                privateKeyPassphrase != null ? storeCredential(privateKeyPassphrase) : null);
        entity.setSslMode(command.sslMode() != null ? command.sslMode() : SslMode.DISABLE);
        entity.setCustomDriver(customDriver);
        entity.setConnectorId(connectorId);
        entity.setJdbcUrlOverride(command.jdbcUrlOverride());
        entity.setLocalDatacenter(blankToNull(command.localDatacenter()));
        requireLocalDatacenterForEngine(command.dbType(), entity.getLocalDatacenter());
        if (command.connectionPoolSize() != null) {
            entity.setConnectionPoolSize(command.connectionPoolSize());
        }
        if (command.maxRowsPerQuery() != null) {
            entity.setMaxRowsPerQuery(command.maxRowsPerQuery());
        }
        if (command.requireReviewReads() != null) {
            entity.setRequireReviewReads(command.requireReviewReads());
        }
        if (command.requireReviewWrites() != null) {
            entity.setRequireReviewWrites(command.requireReviewWrites());
        }
        if (command.aiAnalysisEnabled() != null) {
            entity.setAiAnalysisEnabled(command.aiAnalysisEnabled());
        }
        if (command.aiConfigId() != null) {
            aiBindingPolicy.requireBindable(command.aiConfigId(), command.organizationId());
            entity.setAiConfigId(command.aiConfigId());
        }
        if (command.textToSqlEnabled() != null) {
            entity.setTextToSqlEnabled(command.textToSqlEnabled());
        }
        if ((entity.isAiAnalysisEnabled() || entity.isTextToSqlEnabled())
                && entity.getAiConfigId() == null) {
            throw new MissingAiConfigForDatasourceException();
        }
        if (command.reviewPlanId() != null) {
            entity.setReviewPlan(reviewPlanInOrganization(command.reviewPlanId(),
                    command.organizationId()));
        }
        applyReplicasOnCreate(entity, command.readReplicas());
        if (command.resultCacheEnabled() != null) {
            entity.setResultCacheEnabled(command.resultCacheEnabled());
        }
        if (command.resultCacheTtlSeconds() != null) {
            entity.setResultCacheTtlSeconds(command.resultCacheTtlSeconds());
        }
        entity.setEnvironment(command.environment());
        entity.setMaxBytesScannedPerQuery(bytesCap(entity.getDbType(),
                command.maxBytesScannedPerQuery()));
        if (command.bytesCapMissingEstimate() != null) {
            entity.setBytesCapMissingEstimate(command.bytesCapMissingEstimate());
        }
        entity.setActive(true);
        return toView(datasourceRepository.save(entity));
    }

    @Override
    @Transactional
    public DatasourceView update(UUID id, UUID organizationId, UpdateDatasourceCommand command) {
        var entity = loadInOrganization(id, organizationId);
        var before = poolFingerprint(entity);
        var cacheBefore = cacheFingerprint(entity);
        var targetBefore = ConnectionTarget.of(entity);
        var wasActive = entity.isActive();
        if (command.name() != null && !command.name().equals(entity.getName())) {
            if (datasourceRepository.existsByOrganization_IdAndNameIgnoreCaseAndIdNot(
                    organizationId, command.name(), id)) {
                throw new DatasourceNameAlreadyExistsException(command.name());
            }
            entity.setName(command.name());
        }
        if (command.host() != null) {
            entity.setHost(command.host());
        }
        if (command.port() != null) {
            entity.setPort(command.port());
        }
        if (command.databaseName() != null) {
            entity.setDatabaseName(command.databaseName());
        }
        if (command.username() != null) {
            entity.setUsername(command.username());
        }
        if (command.password() != null) {
            entity.setPasswordEncrypted(storeCredential(command.password()));
        }
        if (command.apiKey() != null) {
            // A blank API key clears it (revert to basic auth); a non-blank one is re-encrypted.
            entity.setApiKeyEncrypted(command.apiKey().isBlank()
                    ? null : storeCredential(command.apiKey()));
        }
        if (command.privateKeyPassphrase() != null) {
            // validateCredentials() runs on create only, so the Snowflake-only rule is re-checked
            // here rather than left to the create path.
            requireSnowflakeForPassphrase(entity.getDbType(), command.privateKeyPassphrase());
            // A blank passphrase clears it (the key is no longer encrypted, or the credential went
            // back to a password); a non-blank one is re-encrypted.
            entity.setPrivateKeyPassphraseEncrypted(command.privateKeyPassphrase().isBlank()
                    ? null : storeCredential(command.privateKeyPassphrase()));
        }
        if (command.sslMode() != null) {
            entity.setSslMode(command.sslMode());
        }
        if (command.connectionPoolSize() != null) {
            entity.setConnectionPoolSize(command.connectionPoolSize());
        }
        if (command.maxRowsPerQuery() != null) {
            entity.setMaxRowsPerQuery(command.maxRowsPerQuery());
        }
        if (command.requireReviewReads() != null) {
            entity.setRequireReviewReads(command.requireReviewReads());
        }
        if (command.requireReviewWrites() != null) {
            entity.setRequireReviewWrites(command.requireReviewWrites());
        }
        if (command.aiAnalysisEnabled() != null) {
            entity.setAiAnalysisEnabled(command.aiAnalysisEnabled());
        }
        if (Boolean.TRUE.equals(command.clearAiConfig())) {
            entity.setAiConfigId(null);
        }
        if (command.aiConfigId() != null) {
            // Asked even when the id is the one already stored: a binding saved before this check
            // existed is then refused on the next save that names it, rather than kept.
            aiBindingPolicy.requireBindable(command.aiConfigId(), organizationId);
            entity.setAiConfigId(command.aiConfigId());
        }
        if (command.textToSqlEnabled() != null) {
            entity.setTextToSqlEnabled(command.textToSqlEnabled());
        }
        if ((entity.isAiAnalysisEnabled() || entity.isTextToSqlEnabled())
                && entity.getAiConfigId() == null) {
            throw new MissingAiConfigForDatasourceException();
        }
        if (command.jdbcUrlOverride() != null) {
            entity.setJdbcUrlOverride(command.jdbcUrlOverride().isBlank()
                    ? null
                    : submittedUrl(command.jdbcUrlOverride(), entity.getJdbcUrlOverride(),
                            JDBC_URL_OVERRIDE_FIELD));
        }
        if (command.localDatacenter() != null) {
            entity.setLocalDatacenter(blankToNull(command.localDatacenter()));
        }
        requireLocalDatacenterForEngine(entity.getDbType(), entity.getLocalDatacenter());
        validateDriverChoice(entity.getDbType(),
                entity.getCustomDriver() != null ? entity.getCustomDriver().getId() : null,
                entity.getCustomDriver(),
                entity.getConnectorId(),
                entity.getJdbcUrlOverride(),
                entity.getHost(),
                entity.getPort(),
                entity.getDatabaseName());
        if (command.reviewPlanId() != null) {
            // Looked up on every save that names it, the plan already bound included.
            entity.setReviewPlan(reviewPlanInOrganization(command.reviewPlanId(), organizationId));
        }
        requireSecretsForAMovedTarget(entity, targetBefore, command);
        applyReplicasOnUpdate(entity, command.readReplicas(), command.password() != null);
        if (command.resultCacheEnabled() != null) {
            entity.setResultCacheEnabled(command.resultCacheEnabled());
        }
        if (command.resultCacheTtlSeconds() != null) {
            entity.setResultCacheTtlSeconds(command.resultCacheTtlSeconds());
        }
        // #861: null leaves the environment unchanged; clearEnvironment unsets it; a value wins.
        if (Boolean.TRUE.equals(command.clearEnvironment())) {
            entity.setEnvironment(null);
        }
        if (command.environment() != null) {
            entity.setEnvironment(command.environment());
        }
        // #941: same null / clear / value shape as the environment.
        if (Boolean.TRUE.equals(command.clearMaxBytesScannedPerQuery())) {
            entity.setMaxBytesScannedPerQuery(null);
        }
        if (command.maxBytesScannedPerQuery() != null) {
            entity.setMaxBytesScannedPerQuery(bytesCap(entity.getDbType(),
                    command.maxBytesScannedPerQuery()));
        }
        if (command.bytesCapMissingEstimate() != null) {
            entity.setBytesCapMissingEstimate(command.bytesCapMissingEstimate());
        }
        if (command.active() != null) {
            entity.setActive(command.active());
        }
        if (wasActive && !entity.isActive()) {
            eventPublisher.publishEvent(new DatasourceDeactivatedEvent(entity.getId()));
        } else if (!Objects.equals(before, poolFingerprint(entity))) {
            eventPublisher.publishEvent(new DatasourceConfigChangedEvent(entity.getId()));
        } else if (!Objects.equals(cacheBefore, cacheFingerprint(entity))) {
            // Cache-setting changes purge cached results without evicting connection pools.
            eventPublisher.publishEvent(new DatasourceCacheConfigChangedEvent(entity.getId()));
        }
        return toView(entity);
    }

    @Override
    @Transactional
    public void deactivate(UUID id, UUID organizationId) {
        var entity = loadInOrganization(id, organizationId);
        if (!entity.isActive()) {
            return;
        }
        entity.setActive(false);
        eventPublisher.publishEvent(new DatasourceDeactivatedEvent(entity.getId()));
    }

    private static PoolFingerprint poolFingerprint(DatasourceEntity entity) {
        return new PoolFingerprint(
                entity.getHost(),
                entity.getPort(),
                entity.getDatabaseName(),
                entity.getUsername(),
                entity.getPasswordEncrypted(),
                entity.getSslMode(),
                entity.getConnectionPoolSize(),
                entity.getCustomDriver() != null ? entity.getCustomDriver().getId() : null,
                entity.getConnectorId(),
                entity.getJdbcUrlOverride(),
                entity.getReadReplicas().stream()
                        .map(replica -> new ReplicaFingerprint(replica.getId(),
                                replica.getJdbcUrl(), replica.getUsername(),
                                replica.getPasswordEncrypted()))
                        .toList(),
                entity.getLocalDatacenter(),
                entity.getApiKeyEncrypted(),
                entity.getPrivateKeyPassphraseEncrypted());
    }

    private record PoolFingerprint(String host, Integer port, String databaseName, String username,
                                   String passwordEncrypted, SslMode sslMode,
                                   int connectionPoolSize, UUID customDriverId, String connectorId,
                                   String jdbcUrlOverride,
                                   List<ReplicaFingerprint> readReplicas, String localDatacenter,
                                   String apiKeyEncrypted, String privateKeyPassphraseEncrypted) {
    }

    private record ReplicaFingerprint(UUID id, String jdbcUrl, String username,
                                      String passwordEncrypted) {
    }

    /**
     * Where a datasource's stored secrets are sent. The database name counts: it is concatenated
     * into the connection URL unvalidated, so it can carry a parameter that moves the connection.
     */
    private record ConnectionTarget(String host, Integer port, String databaseName,
                                    String jdbcUrlOverride) {

        static ConnectionTarget of(DatasourceEntity entity) {
            return new ConnectionTarget(entity.getHost(), entity.getPort(),
                    entity.getDatabaseName(), comparableUrl(entity.getJdbcUrlOverride()));
        }
    }

    private static String comparableUrl(String url) {
        return url == null ? null : url.strip();
    }

    /**
     * A stored secret goes only to the target it was saved for. Someone who can edit the
     * datasource but never saw the password must not be able to have it sent to a host of their
     * choosing, so a change of target has to come with every stored secret that is sent there.
     * The private-key passphrase is not one: it never leaves this process.
     */
    private static void requireSecretsForAMovedTarget(DatasourceEntity entity,
                                                      ConnectionTarget before,
                                                      UpdateDatasourceCommand command) {
        if (before.equals(ConnectionTarget.of(entity))) {
            return;
        }
        if (command.password() == null && entity.getPasswordEncrypted() != null) {
            throw new DatasourceSecretRequiredException(
                    DatasourceSecretRequiredException.Secret.PASSWORD, "password");
        }
        if (command.apiKey() == null && entity.getApiKeyEncrypted() != null) {
            throw new DatasourceSecretRequiredException(
                    DatasourceSecretRequiredException.Secret.API_KEY, "api_key");
        }
    }

    private record CacheFingerprint(boolean enabled, Integer ttlSeconds) {
    }

    private static CacheFingerprint cacheFingerprint(DatasourceEntity entity) {
        return new CacheFingerprint(entity.isResultCacheEnabled(),
                entity.getResultCacheTtlSeconds());
    }

    /**
     * Full-list replacement merged by endpoint id (AF-457): {@code null} keeps the current list,
     * an empty list deletes every endpoint. Items with an {@code id} matching a stored row update
     * it — a {@code null} password keeps the stored secret, an empty one clears it (primary
     * credential fallback), a non-blank one is re-encrypted. Items without an {@code id} create
     * new rows. Stored rows absent from the list are removed (orphanRemoval).
     *
     * <p>A stored secret stays with the URL it was saved for. An endpoint's own password is not
     * kept across a change of its URL, and an endpoint with no password of its own — which
     * connects with the datasource's — may only sit at a URL that already did so, unless the
     * request supplies the datasource password ({@code primaryPasswordSupplied}).
     */
    private void applyReplicasOnUpdate(DatasourceEntity entity, List<ReplicaEndpointInput> inputs,
                                       boolean primaryPasswordSupplied) {
        if (inputs == null) {
            return;
        }
        Map<UUID, DatasourceReadReplicaEntity> existing = new LinkedHashMap<>();
        Set<String> urlsOnThePrimaryPassword = new HashSet<>();
        for (var replica : entity.getReadReplicas()) {
            existing.put(replica.getId(), replica);
            if (replica.getPasswordEncrypted() == null) {
                urlsOnThePrimaryPassword.add(comparableUrl(replica.getJdbcUrl()));
            }
        }
        boolean primaryPasswordGuarded = entity.getPasswordEncrypted() != null
                && !primaryPasswordSupplied;
        List<DatasourceReadReplicaEntity> merged = new ArrayList<>();
        int position = 0;
        for (var input : inputs) {
            var current = input.id() != null ? existing.get(input.id()) : null;
            var field = replicaUrlField(position);
            if (current != null) {
                var url = submittedUrl(input.jdbcUrl(), current.getJdbcUrl(), field);
                boolean hadOwnPassword = current.getPasswordEncrypted() != null;
                if (input.password() == null && hadOwnPassword
                        && !Objects.equals(comparableUrl(current.getJdbcUrl()), comparableUrl(url))) {
                    throw new DatasourceSecretRequiredException(
                            DatasourceSecretRequiredException.Secret.REPLICA_PASSWORD,
                            replicaPasswordField(position), position + 1);
                }
                boolean ownPassword = input.password() == null
                        ? hadOwnPassword : !input.password().isEmpty();
                if (primaryPasswordGuarded && !ownPassword) {
                    requireUrlOnThePrimaryPassword(urlsOnThePrimaryPassword, url, position);
                }
                current.setJdbcUrl(url);
                current.setUsername(blankToNull(input.username()));
                if (input.password() != null) {
                    current.setPasswordEncrypted(
                            input.password().isEmpty() ? null : storeCredential(input.password()));
                }
                current.setPosition(position++);
                merged.add(current);
            } else {
                requireNoUrlCredentials(input.jdbcUrl(), field);
                if (primaryPasswordGuarded && (input.password() == null || input.password().isEmpty())) {
                    requireUrlOnThePrimaryPassword(urlsOnThePrimaryPassword, input.jdbcUrl(), position);
                }
                merged.add(newReplica(entity, input, position++));
            }
        }
        entity.getReadReplicas().clear();
        entity.getReadReplicas().addAll(merged);
    }

    /**
     * A submitted connection URL (#1520). Echoing back the masked form of the stored URL — what
     * every read returns — keeps the stored value; any other URL carrying a credential is refused.
     */
    private static String submittedUrl(String submitted, String stored, String field) {
        if (stored != null && submitted.equals(JdbcUrlCredentials.redact(stored))) {
            return stored;
        }
        requireNoUrlCredentials(submitted, field);
        return submitted;
    }

    private static void requireNoUrlCredentials(String url, String field) {
        if (JdbcUrlCredentials.containsCredentials(url)) {
            throw new DatasourceUrlCredentialsException(field);
        }
    }

    static String storedUrlForEcho(DatasourceEntity entity, UUID replicaId, String url) {
        if (replicaId == null || url == null) {
            return url;
        }
        return entity.getReadReplicas().stream()
                .filter(replica -> replicaId.equals(replica.getId()))
                .map(DatasourceReadReplicaEntity::getJdbcUrl)
                .filter(stored -> url.equals(JdbcUrlCredentials.redact(stored)))
                .findFirst()
                .orElse(url);
    }

    /**
     * The stored password goes to the stored URL only. The whole URL is compared, not its host
     * and port: a parameter can move the connection too ({@code serverName}, a SOCKS proxy).
     */
    private static boolean isStoredReplicaUrl(DatasourceEntity entity, UUID replicaId, String url) {
        return entity.getReadReplicas().stream()
                .filter(replica -> replicaId.equals(replica.getId()))
                .map(DatasourceReadReplicaEntity::getJdbcUrl)
                .anyMatch(stored -> stored != null && stored.strip().equals(url.strip()));
    }

    private static void requireUrlOnThePrimaryPassword(Set<String> urlsOnThePrimaryPassword,
                                                       String url, int position) {
        if (!urlsOnThePrimaryPassword.contains(comparableUrl(url))) {
            throw new DatasourceSecretRequiredException(
                    DatasourceSecretRequiredException.Secret.REPLICA_PRIMARY_PASSWORD,
                    replicaPasswordField(position), position + 1);
        }
    }

    private static String replicaUrlField(int index) {
        return "read_replicas[" + index + "].jdbc_url";
    }

    private static String replicaPasswordField(int index) {
        return "read_replicas[" + index + "].password";
    }

    private void applyReplicasOnCreate(DatasourceEntity entity, List<ReplicaEndpointInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return;
        }
        int position = 0;
        for (var input : inputs) {
            entity.getReadReplicas().add(newReplica(entity, input, position++));
        }
    }

    private DatasourceReadReplicaEntity newReplica(DatasourceEntity entity,
                                                   ReplicaEndpointInput input, int position) {
        var replica = new DatasourceReadReplicaEntity();
        replica.setId(UUID.randomUUID());
        replica.setDatasource(entity);
        replica.setJdbcUrl(input.jdbcUrl());
        replica.setUsername(blankToNull(input.username()));
        if (input.password() != null && !input.password().isEmpty()) {
            replica.setPasswordEncrypted(storeCredential(input.password()));
        }
        replica.setPosition(position);
        return replica;
    }

    @Override
    @Transactional(readOnly = true)
    public ConnectionTestResult test(UUID id, UUID organizationId) {
        var entity = loadInOrganization(id, organizationId);
        if (engineCatalog.isEngineManaged(entity.getDbType())) {
            return callEngine(entity, QueryEngine::testConnection);
        }
        var resolved = resolveDriver(entity);
        var url = buildJdbcUrl(entity);
        var props = jdbcProperties(entity);
        var start = System.currentTimeMillis();
        try (var connection = resolved.driver().connect(url, props);
             var stmt = connection.createStatement();
             var rs = stmt.executeQuery(probeSql(entity.getDbType()))) {
            rs.next();
            var latency = System.currentTimeMillis() - start;
            return new ConnectionTestResult(true, latency, "ok");
        } catch (SQLException e) {
            log.warn("Connection test failed for datasource {}: {}", id, e.getMessage());
            throw new DatasourceConnectionTestException(e.getMessage(),
                    connectionFailureDiagnostics.classify(e, url));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ConnectionTestResult testReplica(UUID id, UUID organizationId, TestReplicaCommand command) {
        var entity = loadInOrganization(id, organizationId);
        var url = storedUrlForEcho(entity, command.replicaId(), command.jdbcUrl());
        if (url == null || url.isBlank()) {
            throw new DatasourceConnectionTestException(
                    messageSource.getMessage("error.replica_not_configured", null,
                            LocaleContextHolder.getLocale()));
        }
        String plaintextPassword;
        String storedPassword = command.replicaId() == null ? null
                : entity.getReadReplicas().stream()
                        .filter(replica -> command.replicaId().equals(replica.getId()))
                        .map(DatasourceReadReplicaEntity::getPasswordEncrypted)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null);
        if (command.password() != null && !command.password().isEmpty()) {
            plaintextPassword = command.password();
        } else if (storedPassword != null) {
            if (!isStoredReplicaUrl(entity, command.replicaId(), url)) {
                throw new ReplicaPasswordRequiredException();
            }
            plaintextPassword = secretResolutionService.resolve(
                    storedPassword, entity.getId(), organizationId);
        } else {
            throw new DatasourceConnectionTestException(
                    messageSource.getMessage("error.replica_not_configured", null,
                            LocaleContextHolder.getLocale()));
        }
        var resolved = resolveDriver(entity);
        var props = new Properties();
        props.setProperty("user", command.username() != null ? command.username() : entity.getUsername());
        props.setProperty("password", plaintextPassword);
        if (entity.getDbType() == DbType.POSTGRESQL) {
            props.setProperty("connectTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS));
            props.setProperty("socketTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS));
        } else if (entity.getDbType() == DbType.MYSQL) {
            props.setProperty("connectTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS * 1000));
            props.setProperty("socketTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS * 1000));
        }
        var start = System.currentTimeMillis();
        try (var connection = resolved.driver().connect(url, props);
             var stmt = connection.createStatement();
             var rs = stmt.executeQuery(probeSql(entity.getDbType()))) {
            rs.next();
            var latency = System.currentTimeMillis() - start;
            return new ConnectionTestResult(true, latency, "ok");
        } catch (SQLException e) {
            log.warn("Replica connection test failed for datasource {}: {}", id, e.getMessage());
            throw new DatasourceConnectionTestException(e.getMessage(),
                    connectionFailureDiagnostics.classify(e, url));
        }
    }

    private ResolvedDriver resolveDriver(DatasourceEntity entity) {
        if (entity.getCustomDriver() != null) {
            var c = entity.getCustomDriver();
            return driverCatalog.resolveCustom(new com.bablsoft.accessflow.core.api.CustomDriverDescriptor(
                    c.getId(),
                    c.getOrganization().getId(),
                    c.getTargetDbType(),
                    c.getVendorName(),
                    c.getDriverClass(),
                    c.getJarFilename(),
                    c.getJarSha256(),
                    c.getJarSizeBytes(),
                    c.getStoragePath()));
        }
        return driverCatalog.resolve(entity.getDbType());
    }

    @Override
    @Transactional(readOnly = true)
    public DatabaseSchemaView introspectSchema(UUID id, UUID organizationId, UUID userId,
                                               boolean isAdmin) {
        var entity = loadInOrganization(id, organizationId);
        if (isAdmin) {
            return introspect(id, entity);
        }
        if (!datasourceRepository.existsVisibleToUser(id, userId, Instant.now())) {
            throw new DatasourceNotFoundException(id);
        }
        var permission = permissionLookupService.findFor(userId, id)
                .orElseThrow(() -> new DatasourceNotFoundException(id));
        return SchemaViewPermissionFilter.apply(introspect(id, entity), permission);
    }

    @Override
    @Transactional(readOnly = true, propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public DatabaseSchemaView introspectSchemaForSystem(UUID id, UUID organizationId) {
        var entity = loadInOrganization(id, organizationId);
        return introspect(id, entity);
    }

    /** Engine plugins report a failed connection without a reason; it is worked out here. */
    private <T> T callEngine(DatasourceEntity entity,
                             BiFunction<QueryEngine, DatasourceConnectionDescriptor, T> call) {
        var engine = engineCatalog.engineFor(entity.getDbType());
        var descriptor = DatasourceDescriptorMapper.from(entity);
        try {
            return call.apply(engine, descriptor);
        } catch (DatasourceConnectionTestException e) {
            throw connectionFailureDiagnostics.reclassify(e, descriptor);
        }
    }

    private DatabaseSchemaView introspect(UUID id, DatasourceEntity entity) {
        if (engineCatalog.isEngineManaged(entity.getDbType())) {
            return callEngine(entity, QueryEngine::introspectSchema);
        }
        var resolved = resolveDriver(entity);
        var url = buildJdbcUrl(entity);
        var props = jdbcProperties(entity);
        try (var connection = resolved.driver().connect(url, props)) {
            return readSchema(connection, entity.getDbType());
        } catch (SQLException e) {
            log.warn("Schema introspection failed for datasource {}: {}", id, e.getMessage());
            throw new DatasourceConnectionTestException(e.getMessage(),
                    connectionFailureDiagnostics.classify(e, url));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<DatasourcePermissionView> listPermissions(UUID datasourceId, UUID organizationId) {
        loadInOrganization(datasourceId, organizationId);
        return permissionRepository.findAllByDatasource_Id(datasourceId).stream()
                .map(this::toPermissionView)
                .toList();
    }

    @Override
    @Transactional
    public DatasourcePermissionView grantPermission(UUID datasourceId, UUID organizationId,
                                                    UUID grantedByUserId,
                                                    CreatePermissionCommand command) {
        var datasource = loadInOrganization(datasourceId, organizationId);
        var user = userRepository.findById(command.userId())
                .orElseThrow(() -> new IllegalDatasourcePermissionException(
                        "User not found: " + command.userId()));
        if (!user.getOrganization().getId().equals(organizationId)) {
            throw new IllegalDatasourcePermissionException(
                    "User does not belong to this organization");
        }
        if (permissionRepository.existsByUser_IdAndDatasource_Id(command.userId(), datasourceId)) {
            throw new DatasourcePermissionAlreadyExistsException(command.userId(), datasourceId);
        }
        var grantedBy = userRepository.getReferenceById(grantedByUserId);
        var entity = new DatasourceUserPermissionEntity();
        entity.setId(UUID.randomUUID());
        entity.setDatasource(datasource);
        entity.setUser(user);
        entity.setCanRead(Boolean.TRUE.equals(command.canRead()));
        entity.setCanWrite(Boolean.TRUE.equals(command.canWrite()));
        entity.setCanDdl(Boolean.TRUE.equals(command.canDdl()));
        entity.setCanBreakGlass(Boolean.TRUE.equals(command.canBreakGlass()));
        entity.setRowLimitOverride(rowLimit(command.rowLimitOverride()));
        entity.setBytesScannedLimitOverride(bytesCap(datasource.getDbType(),
                command.bytesScannedLimitOverride()));
        entity.setAllowedSchemas(toArray(command.allowedSchemas()));
        entity.setAllowedTables(toArray(command.allowedTables()));
        entity.setRestrictedColumns(toArray(command.restrictedColumns()));
        entity.setDeniedColumns(toArray(deniedColumns(datasource, command.deniedColumns())));
        entity.setDeniedSchemas(toArray(deniedTables(command.deniedSchemas(),
                DeniedTables::isValidSchemaEntry, "denied_schemas")));
        entity.setDeniedTables(toArray(deniedTables(command.deniedTables(),
                DeniedTables::isValidTableEntry, "denied_tables")));
        entity.setDeniedShapes(deniedShapes(datasource, command.deniedShapes()));
        entity.setExpiresAt(command.expiresAt());
        entity.setAccessGrantRequestId(command.accessGrantRequestId());
        entity.setCreatedBy(grantedBy);
        return toPermissionView(permissionRepository.save(entity));
    }

    @Override
    @Transactional
    public void revokePermission(UUID datasourceId, UUID organizationId, UUID permissionId) {
        loadInOrganization(datasourceId, organizationId);
        var permission = permissionRepository.findById(permissionId)
                .orElseThrow(() -> new DatasourcePermissionNotFoundException(permissionId));
        if (!permission.getDatasource().getId().equals(datasourceId)) {
            throw new DatasourcePermissionNotFoundException(permissionId);
        }
        permissionRepository.delete(permission);
    }

    @Override
    @Transactional
    public boolean revokePermissionIfPresent(UUID datasourceId, UUID organizationId,
                                             UUID permissionId) {
        var permission = permissionRepository.findById(permissionId)
                .filter(p -> p.getDatasource().getId().equals(datasourceId))
                .filter(p -> p.getDatasource().getOrganization().getId().equals(organizationId));
        permission.ifPresent(permissionRepository::delete);
        return permission.isPresent();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DatasourceGroupPermissionView> listGroupPermissions(UUID datasourceId,
                                                                    UUID organizationId) {
        loadInOrganization(datasourceId, organizationId);
        return groupPermissionRepository.findAllByDatasource_Id(datasourceId).stream()
                .map(this::toGroupPermissionView)
                .toList();
    }

    @Override
    @Transactional
    public DatasourceGroupPermissionView grantGroupPermission(
            UUID datasourceId, UUID organizationId, UUID grantedByUserId,
            CreateDatasourceGroupPermissionCommand command) {
        var datasource = loadInOrganization(datasourceId, organizationId);
        // Validates the group exists in this organization (throws UserGroupNotFoundException → 404).
        userGroupService.getGroup(command.groupId(), organizationId);
        if (groupPermissionRepository.existsByGroup_IdAndDatasource_Id(command.groupId(), datasourceId)) {
            throw new DatasourceGroupPermissionAlreadyExistsException(command.groupId(), datasourceId);
        }
        UserGroupEntity group = userGroupRepository.getReferenceById(command.groupId());
        var grantedBy = userRepository.getReferenceById(grantedByUserId);
        var entity = new DatasourceGroupPermissionEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organizationId);
        entity.setDatasource(datasource);
        entity.setGroup(group);
        entity.setCanRead(Boolean.TRUE.equals(command.canRead()));
        entity.setCanWrite(Boolean.TRUE.equals(command.canWrite()));
        entity.setCanDdl(Boolean.TRUE.equals(command.canDdl()));
        entity.setCanBreakGlass(Boolean.TRUE.equals(command.canBreakGlass()));
        entity.setRowLimitOverride(rowLimit(command.rowLimitOverride()));
        entity.setBytesScannedLimitOverride(bytesCap(datasource.getDbType(),
                command.bytesScannedLimitOverride()));
        entity.setAllowedSchemas(toArray(command.allowedSchemas()));
        entity.setAllowedTables(toArray(command.allowedTables()));
        entity.setRestrictedColumns(toArray(command.restrictedColumns()));
        entity.setDeniedColumns(toArray(deniedColumns(datasource, command.deniedColumns())));
        entity.setDeniedSchemas(toArray(deniedTables(command.deniedSchemas(),
                DeniedTables::isValidSchemaEntry, "denied_schemas")));
        entity.setDeniedTables(toArray(deniedTables(command.deniedTables(),
                DeniedTables::isValidTableEntry, "denied_tables")));
        entity.setDeniedShapes(deniedShapes(datasource, command.deniedShapes()));
        entity.setExpiresAt(command.expiresAt());
        entity.setCreatedBy(grantedBy);
        return toGroupPermissionView(groupPermissionRepository.save(entity));
    }

    @Override
    @Transactional
    public void revokeGroupPermission(UUID datasourceId, UUID organizationId, UUID permissionId) {
        loadInOrganization(datasourceId, organizationId);
        var permission = groupPermissionRepository.findById(permissionId)
                .orElseThrow(() -> new DatasourcePermissionNotFoundException(permissionId));
        if (!permission.getDatasource().getId().equals(datasourceId)) {
            throw new DatasourcePermissionNotFoundException(permissionId);
        }
        groupPermissionRepository.delete(permission);
    }

    private DatasourceEntity loadInOrganization(UUID id, UUID organizationId) {
        var entity = datasourceRepository.findById(id)
                .orElseThrow(() -> new DatasourceNotFoundException(id));
        if (!entity.getOrganization().getId().equals(organizationId)) {
            throw new DatasourceNotFoundException(id);
        }
        return entity;
    }

    /**
     * The plan to bind. A plan of another organization reads as not found, like an id that does
     * not exist: its approvers and its policy would otherwise govern this datasource's queries, and
     * the answer must not confirm that the id exists elsewhere.
     */
    private ReviewPlanEntity reviewPlanInOrganization(UUID reviewPlanId, UUID organizationId) {
        return reviewPlanRepository.findById(reviewPlanId)
                .filter(plan -> plan.getOrganization().getId().equals(organizationId))
                .orElseThrow(() -> new ReviewPlanNotFoundException(reviewPlanId));
    }

    private DatasourceView toView(DatasourceEntity entity) {
        return new DatasourceView(
                entity.getId(),
                entity.getOrganization().getId(),
                entity.getName(),
                entity.getDbType(),
                entity.getHost(),
                entity.getPort(),
                entity.getDatabaseName(),
                entity.getUsername(),
                entity.getSslMode(),
                entity.getConnectionPoolSize(),
                entity.getMaxRowsPerQuery(),
                entity.isRequireReviewReads(),
                entity.isRequireReviewWrites(),
                entity.getReviewPlan() != null ? entity.getReviewPlan().getId() : null,
                entity.isAiAnalysisEnabled(),
                entity.getAiConfigId(),
                entity.isTextToSqlEnabled(),
                entity.getCustomDriver() != null ? entity.getCustomDriver().getId() : null,
                entity.getConnectorId(),
                entity.getJdbcUrlOverride(),
                entity.getReadReplicas().stream()
                        .map(replica -> new DatasourceView.ReadReplicaView(replica.getId(),
                                replica.getJdbcUrl(), replica.getUsername()))
                        .toList(),
                entity.isActive(),
                entity.getCreatedAt(),
                entity.getLocalDatacenter(),
                entity.isResultCacheEnabled(),
                entity.getResultCacheTtlSeconds(),
                entity.getEnvironment(),
                entity.getMaxBytesScannedPerQuery(),
                entity.getBytesCapMissingEstimate());
    }

    private CustomJdbcDriverEntity resolveCustomDriverForCreate(CreateDatasourceCommand command) {
        if (command.customDriverId() == null) {
            return null;
        }
        var driver = customJdbcDriverRepository
                .findByIdAndOrganization_Id(command.customDriverId(), command.organizationId())
                .orElseThrow(() -> new CustomDriverNotFoundException(command.customDriverId()));
        return driver;
    }

    /**
     * Enforces the connection-shape invariants that the JPA constraints can't. A
     * {@link DbType#CUSTOM} datasource takes exactly one of two shapes:
     * <ul>
     *   <li><b>Connector-backed</b> ({@code connectorId} set): host/port/databaseName are
     *       required (the proxy builds the JDBC URL from the connector's template) and
     *       {@code jdbcUrlOverride} must be absent.</li>
     *   <li><b>Uploaded-driver</b> ({@code customDriverId} set): a non-blank
     *       {@code jdbcUrlOverride} is required and host/port/databaseName must be absent.</li>
     * </ul>
     * For the bundled dialects, host/port/databaseName are required and neither
     * {@code jdbcUrlOverride} nor {@code connectorId} is allowed. If a custom driver is
     * referenced, its {@code target_db_type} must equal the datasource's {@code db_type} or be
     * {@code CUSTOM}.
     */
    private void validateDriverChoice(DbType dbType, java.util.UUID customDriverId,
                                      CustomJdbcDriverEntity customDriver, String connectorId,
                                      String jdbcUrlOverride, String host, Integer port,
                                      String databaseName) {
        boolean hasOverride = jdbcUrlOverride != null && !jdbcUrlOverride.isBlank();
        boolean hasConnector = connectorId != null && !connectorId.isBlank();
        boolean hasHostPortDb = host != null || port != null
                || (databaseName != null && !databaseName.isBlank());
        if (dbType == DbType.CUSTOM) {
            if (hasConnector && customDriverId != null) {
                throw new IllegalDatasourcePermissionException(
                        "CUSTOM datasources take exactly one of connector_id or custom_driver_id");
            }
            if (hasConnector) {
                requireHostPortDb(dbType, host, port, databaseName);
                if (hasOverride) {
                    throw new IllegalDatasourcePermissionException(
                            "jdbc_url_override is not allowed when connector_id is set");
                }
            } else if (customDriverId != null) {
                if (!hasOverride) {
                    throw new IllegalDatasourcePermissionException(
                            "CUSTOM datasources require a jdbc_url_override");
                }
                if (hasHostPortDb) {
                    throw new IllegalDatasourcePermissionException(
                            "CUSTOM datasources must not set host/port/database_name");
                }
            } else {
                throw new IllegalDatasourcePermissionException(
                        "CUSTOM datasources require a connector_id or custom_driver_id");
            }
        } else if (isDynamoDb(dbType)) {
            // DynamoDB's "connection" is cloud credentials + region, not host/port: database_name
            // is the AWS region (required for SDK request signing), and jdbc_url_override is an
            // optional custom endpoint (DynamoDB Local / VPC). Host/port are unused, and the
            // override IS allowed (unlike every other non-CUSTOM dialect).
            if (hasConnector) {
                throw new IllegalDatasourcePermissionException(
                        "connector_id is only allowed when db_type is CUSTOM");
            }
            requireRegion(dbType, databaseName);
        } else if (dbType == DbType.NEO4J) {
            // Neo4j connects over Bolt: the proxy builds a bolt:// / neo4j:// URI from host/port +
            // SSL mode, OR the admin supplies a full URI verbatim via jdbc_url_override (Aura /
            // clustered routing, e.g. neo4j+s://). database_name selects the Neo4j database and is
            // always required; host/port are required only when no override is given. Unlike every
            // other non-CUSTOM dialect, the override IS allowed (like DynamoDB).
            if (hasConnector) {
                throw new IllegalDatasourcePermissionException(
                        "connector_id is only allowed when db_type is CUSTOM");
            }
            requireDatabaseName(dbType, databaseName);
            if (!hasOverride) {
                requireHostPort(dbType, host, port);
            }
        } else if (dbType == DbType.SNOWFLAKE) {
            // Snowflake's connection is the account host (<account>.snowflakecomputing.com) +
            // database + user, with the credential column holding either a password or a PKCS#8
            // private-key PEM (key-pair JWT auth) — encrypted PEMs additionally carry their
            // passphrase in private_key_passphrase. Port is unused (always 443), and
            // jdbc_url_override is an OPTIONAL full jdbc:snowflake:// URL carrying
            // warehouse / role / schema parameters (like Neo4j's Bolt-URI override).
            if (hasConnector) {
                throw new IllegalDatasourcePermissionException(
                        "connector_id is only allowed when db_type is CUSTOM");
            }
            requireHost(dbType, host);
            requireDatabaseName(dbType, databaseName);
        } else if (dbType == DbType.BIGQUERY) {
            // BigQuery's "connection" is cloud credentials, not host/port: database_name is the
            // GCP project id, optionally "project.dataset" to pin a default dataset, and the
            // credential column holds the service-account key JSON. Host/port are unused, and
            // jdbc_url_override is an optional custom endpoint (emulator).
            if (hasConnector) {
                throw new IllegalDatasourcePermissionException(
                        "connector_id is only allowed when db_type is CUSTOM");
            }
            requireProjectDataset(dbType, databaseName);
        } else if (dbType == DbType.DATABRICKS) {
            // Databricks SQL connects to a workspace host with a personal access token; the
            // REQUIRED jdbc_url_override carries the SQL warehouse HTTP path
            // (/sql/1.0/warehouses/<id>) because the Statement Execution API needs a warehouse id.
            // database_name is an optional Unity Catalog catalog; port is unused (always 443).
            if (hasConnector) {
                throw new IllegalDatasourcePermissionException(
                        "connector_id is only allowed when db_type is CUSTOM");
            }
            requireHost(dbType, host);
            requireWarehousePath(dbType, jdbcUrlOverride);
        } else {
            if (hasConnector) {
                throw new IllegalDatasourcePermissionException(
                        "connector_id is only allowed when db_type is CUSTOM");
            }
            requireHostPortDb(dbType, host, port, databaseName);
            if (hasOverride) {
                throw new IllegalDatasourcePermissionException(
                        "jdbc_url_override is only allowed when db_type is CUSTOM");
            }
        }
        if (customDriver != null && customDriver.getTargetDbType() != DbType.CUSTOM
                && customDriver.getTargetDbType() != dbType) {
            throw new IllegalDatasourcePermissionException(
                    "Custom driver target_db_type " + customDriver.getTargetDbType()
                            + " does not match datasource db_type " + dbType);
        }
    }

    /**
     * DynamoDB carries the AWS region in {@code database_name} (the SDK needs it for request
     * signing even against a custom endpoint). Host/port are unused; the optional custom endpoint
     * lives in {@code jdbc_url_override}. This cross-field rule can't be expressed with a Bean
     * Validation annotation, so it lives here (mirroring {@link #requireHostPortDb}).
     */
    private void requireRegion(DbType dbType, String databaseName) {
        if (databaseName == null || databaseName.isBlank()) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource database_name (AWS region) is required for db_type " + dbType);
        }
    }

    private static boolean isDynamoDb(DbType dbType) {
        return dbType == DbType.DYNAMODB;
    }

    /**
     * Neo4j requires a {@code database_name} (the Bolt session's target database) regardless of
     * whether the connection is host/port or a {@code jdbc_url_override} URI — the Bolt URI carries
     * no database. This cross-field rule can't be expressed with a Bean Validation annotation.
     */
    private void requireDatabaseName(DbType dbType, String databaseName) {
        if (databaseName == null || databaseName.isBlank()) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource database_name is required for db_type " + dbType);
        }
    }

    /**
     * Snowflake and Databricks connect to an HTTPS endpoint derived from the host alone (the
     * port is always 443), so unlike {@link #requireHostPort} only the host is mandatory.
     */
    private void requireHost(DbType dbType, String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource host is required for db_type " + dbType);
        }
    }

    /**
     * BigQuery carries the GCP project id — optionally {@code project.dataset} to pin a default
     * dataset — in {@code database_name}. Project and dataset ids cannot themselves contain dots,
     * so at most one dot is valid. This cross-field rule can't be expressed with a Bean
     * Validation annotation (mirroring {@link #requireRegion}).
     */
    private void requireProjectDataset(DbType dbType, String databaseName) {
        if (databaseName == null || databaseName.isBlank()
                || !databaseName.matches("[^.\\s]+(\\.[^.\\s]+)?")) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource database_name (GCP project or project.dataset) is required for db_type "
                            + dbType);
        }
    }

    /**
     * Databricks needs a SQL warehouse id, carried as the warehouse HTTP path
     * ({@code /sql/1.0/warehouses/<id>} or a full {@code https://} URL ending in it) in
     * {@code jdbc_url_override} — the one non-CUSTOM dialect where the override is required.
     */
    private void requireWarehousePath(DbType dbType, String jdbcUrlOverride) {
        boolean valid = jdbcUrlOverride != null
                && jdbcUrlOverride.matches("(https?://[^/\\s]+)?/sql/[^/\\s]+/warehouses/[A-Za-z0-9-]+/?");
        if (!valid) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource jdbc_url_override (SQL warehouse HTTP path /sql/1.0/warehouses/<id>) "
                            + "is required for db_type " + dbType);
        }
    }

    private void requireHostPort(DbType dbType, String host, Integer port) {
        if (host == null || host.isBlank()) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource host is required for db_type " + dbType);
        }
        if (port == null) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource port is required for db_type " + dbType);
        }
    }

    private void requireHostPortDb(DbType dbType, String host, Integer port, String databaseName) {
        if (host == null || host.isBlank()) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource host is required for db_type " + dbType);
        }
        if (port == null) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource port is required for db_type " + dbType);
        }
        // Elasticsearch / OpenSearch have no "database" — the index is named in the query; the
        // optional database_name only scopes introspection. Every other dialect requires it.
        if (!isSearchEngine(dbType) && (databaseName == null || databaseName.isBlank())) {
            throw new IllegalDatasourcePermissionException(
                    "Datasource database_name is required for db_type " + dbType);
        }
    }

    /**
     * The search engines (Elasticsearch / OpenSearch) authenticate with either HTTP basic
     * (username + password) or an API key. BigQuery (service-account key JSON) and Databricks
     * (personal access token) are password-only — their credential has no username. Every other
     * dialect requires username + password and must not carry an API key. This cross-field rule
     * can't be expressed with Bean Validation annotations, so it lives here (mirroring
     * {@link #requireLocalDatacenterForEngine}).
     */
    private void validateCredentials(DbType dbType, String username, String password,
                                     String apiKey, String privateKeyPassphrase) {
        boolean hasBasic = username != null && !username.isBlank()
                && password != null && !password.isBlank();
        boolean hasApiKey = apiKey != null && !apiKey.isBlank();
        requireSnowflakeForPassphrase(dbType, privateKeyPassphrase);
        if (isSearchEngine(dbType)) {
            if (!hasBasic && !hasApiKey) {
                throw new IllegalDatasourcePermissionException(
                        "db_type " + dbType + " requires either username + password or an api_key");
            }
        } else if (isPasswordOnly(dbType)) {
            if (hasApiKey) {
                throw new IllegalDatasourcePermissionException(
                        "api_key is only allowed for Elasticsearch / OpenSearch datasources");
            }
            if (password == null || password.isBlank()) {
                throw new IllegalDatasourcePermissionException(
                        "Datasource password is required for db_type " + dbType);
            }
        } else {
            if (hasApiKey) {
                throw new IllegalDatasourcePermissionException(
                        "api_key is only allowed for Elasticsearch / OpenSearch datasources");
            }
            if (username == null || username.isBlank()) {
                throw new IllegalDatasourcePermissionException(
                        "Datasource username is required for db_type " + dbType);
            }
            if (password == null || password.isBlank()) {
                throw new IllegalDatasourcePermissionException(
                        "Datasource password is required for db_type " + dbType);
            }
        }
    }

    /**
     * The private-key passphrase only means anything for Snowflake key-pair auth, mirroring how
     * {@code api_key} is search-engine-only. Shared by create (through
     * {@code validateCredentials}) and update, which never calls it.
     */
    private static void requireSnowflakeForPassphrase(DbType dbType, String privateKeyPassphrase) {
        if (privateKeyPassphrase != null && !privateKeyPassphrase.isBlank()
                && dbType != DbType.SNOWFLAKE) {
            throw new IllegalDatasourcePermissionException(
                    "private_key_passphrase is only allowed for Snowflake datasources");
        }
    }

    private static boolean isSearchEngine(DbType dbType) {
        return dbType == DbType.ELASTICSEARCH || dbType == DbType.OPENSEARCH;
    }

    /**
     * BigQuery's credential is a service-account key JSON and Databricks' a personal access
     * token — both live in the password column with no username counterpart.
     */
    private static boolean isPasswordOnly(DbType dbType) {
        return dbType == DbType.BIGQUERY || dbType == DbType.DATABRICKS;
    }

    /**
     * Cassandra / ScyllaDB datasources require a {@code local_datacenter} for the driver's
     * load-balancing policy ({@code withLocalDatacenter(...)}). The column is nullable for every
     * other dialect; this cross-field rule can't be expressed with a Bean Validation annotation.
     */
    private void requireLocalDatacenterForEngine(DbType dbType, String localDatacenter) {
        if ((dbType == DbType.CASSANDRA || dbType == DbType.SCYLLADB)
                && (localDatacenter == null || localDatacenter.isBlank())) {
            throw new IllegalDatasourcePermissionException(
                    "local_datacenter is required for db_type " + dbType);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * Normalises a grant's {@code denied_schemas} / {@code denied_tables} (#939), refusing an entry
     * that could never match a reference (so would silently deny nothing); empty → null.
     */
    private static List<String> deniedTables(List<String> raw, Predicate<String> valid,
                                             String field) {
        var denied = DeniedTables.normalize(raw);
        for (String entry : denied) {
            if (!valid.test(entry)) {
                throw new IllegalDatasourcePermissionException(
                        field + " entry is not a valid name: " + entry);
            }
        }
        return denied.isEmpty() ? null : denied;
    }

    /**
     * Normalises a grant's {@code denied_columns} (#935), refusing an entry that does not name its
     * table and any entry on an engine that cannot resolve column references.
     */
    private List<String> deniedColumns(DatasourceEntity datasource, List<String> raw) {
        var denied = DeniedColumns.normalize(raw);
        if (denied.isEmpty()) {
            return null;
        }
        for (String entry : denied) {
            if (!DeniedColumns.isQualified(entry)) {
                throw new IllegalDatasourcePermissionException(
                        "denied_columns entry must be table.column or schema.table.column: " + entry);
            }
        }
        if (engineCatalog.isEngineManaged(datasource.getDbType())) {
            throw new DeniedColumnsNotSupportedException(datasource.getDbType());
        }
        return denied;
    }

    /**
     * Stores a grant's {@code denied_shapes} (#940), refusing them on an engine whose queries are
     * not parsed into a SQL AST — there the shape can never be verified.
     */
    private String[] deniedShapes(DatasourceEntity datasource, List<QueryShape> raw) {
        var names = DeniedShapes.toNames(raw);
        if (names != null && engineCatalog.isEngineManaged(datasource.getDbType())) {
            throw new DeniedShapesNotSupportedException(datasource.getDbType());
        }
        return names;
    }

    /** Service-level twin of the web DTO's {@code @Min(1)} (#1085); null means no override. */
    private static Integer rowLimit(Integer limit) {
        if (limit != null && limit < 1) {
            throw new InvalidRowLimitOverrideException(limit);
        }
        return limit;
    }

    /**
     * A bytes-scanned cap (#941) is refused on an engine that reports no bytes estimate — there it
     * could only reject everything or nothing. Null passes through (no cap).
     */
    private static Long bytesCap(DbType dbType, Long cap) {
        if (cap != null && !BytesScannedCapSupport.supports(dbType)) {
            throw new BytesScannedCapNotSupportedException(dbType);
        }
        return cap;
    }

    private DatasourcePermissionView toPermissionView(DatasourceUserPermissionEntity entity) {
        UserEntity user = entity.getUser();
        return new DatasourcePermissionView(
                entity.getId(),
                entity.getDatasource().getId(),
                user.getId(),
                user.getEmail(),
                user.getDisplayName(),
                entity.isCanRead(),
                entity.isCanWrite(),
                entity.isCanDdl(),
                entity.isCanBreakGlass(),
                entity.getRowLimitOverride(),
                entity.getBytesScannedLimitOverride(),
                toList(entity.getAllowedSchemas()),
                toList(entity.getAllowedTables()),
                toList(entity.getRestrictedColumns()),
                toList(entity.getDeniedColumns()),
                toList(entity.getDeniedSchemas()),
                toList(entity.getDeniedTables()),
                DeniedShapes.fromNames(toList(entity.getDeniedShapes())),
                entity.getExpiresAt(),
                entity.getCreatedBy() != null ? entity.getCreatedBy().getId() : null,
                entity.getCreatedAt());
    }

    private DatasourceGroupPermissionView toGroupPermissionView(
            DatasourceGroupPermissionEntity entity) {
        UserGroupEntity group = entity.getGroup();
        return new DatasourceGroupPermissionView(
                entity.getId(),
                entity.getDatasource().getId(),
                group.getId(),
                group.getName(),
                groupMembershipRepository.countByGroup_Id(group.getId()),
                entity.isCanRead(),
                entity.isCanWrite(),
                entity.isCanDdl(),
                entity.isCanBreakGlass(),
                entity.getRowLimitOverride(),
                entity.getBytesScannedLimitOverride(),
                toList(entity.getAllowedSchemas()),
                toList(entity.getAllowedTables()),
                toList(entity.getRestrictedColumns()),
                toList(entity.getDeniedColumns()),
                toList(entity.getDeniedSchemas()),
                toList(entity.getDeniedTables()),
                DeniedShapes.fromNames(toList(entity.getDeniedShapes())),
                entity.getExpiresAt(),
                entity.getCreatedBy() != null ? entity.getCreatedBy().getId() : null,
                entity.getCreatedAt());
    }

    static String probeSql(DbType dbType) {
        // Oracle rejects bare SELECT 1 with ORA-00923 — every SELECT must have a FROM.
        // CUSTOM datasources use a portable bare SELECT 1; admins targeting Oracle-flavoured
        // engines without using db_type=ORACLE need to ensure that works in their dialect.
        return dbType == DbType.ORACLE ? "SELECT 1 FROM DUAL" : "SELECT 1";
    }

    private String buildJdbcUrl(DatasourceEntity entity) {
        if (entity.getJdbcUrlOverride() != null && !entity.getJdbcUrlOverride().isBlank()) {
            return entity.getJdbcUrlOverride();
        }
        return coordinatesFactory.from(
                entity.getDbType(), entity.getHost(),
                entity.getPort() != null ? entity.getPort() : 0,
                entity.getDatabaseName(), entity.getUsername(), entity.getSslMode()).url();
    }

    private Properties jdbcProperties(DatasourceEntity entity) {
        var props = new Properties();
        props.setProperty("user", entity.getUsername());
        props.setProperty("password", secretResolutionService.resolve(
                entity.getPasswordEncrypted(), entity.getId(), entity.getOrganization().getId()));
        if (entity.getDbType() == DbType.POSTGRESQL) {
            props.setProperty("connectTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS));
            props.setProperty("socketTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS));
        } else if (entity.getDbType() == DbType.MYSQL) {
            props.setProperty("connectTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS * 1000));
            props.setProperty("socketTimeout", String.valueOf(CONNECTION_TIMEOUT_SECONDS * 1000));
        }
        return props;
    }

    /**
     * Persistable form of a submitted credential (AF-448): a secret reference
     * ({@code vault:}/{@code aws:}/{@code azure:}) is validated against the enabled providers
     * and stored verbatim so it can be resolved at credential-use time; anything else is
     * AES-256-GCM encrypted as before.
     */
    private String storeCredential(String raw) {
        if (secretResolutionService.isReference(raw)) {
            secretResolutionService.validateReference(raw);
            return raw;
        }
        return encryptionService.encrypt(raw);
    }

    private DatabaseSchemaView readSchema(Connection connection, DbType dbType) throws SQLException {
        DatabaseMetaData md = connection.getMetaData();
        // CUSTOM dialects can't be statically classified — use the Postgres allowlist as the
        // sensible default (it's the AccessFlow internal DB's flavour). Admins can refine via
        // permissions if needed.
        Set<String> systemSchemas = switch (dbType) {
            case MYSQL -> MYSQL_SYSTEM_SCHEMAS;
            case POSTGRESQL -> POSTGRES_SYSTEM_SCHEMAS;
            default -> POSTGRES_SYSTEM_SCHEMAS;
        };
        Map<String, Map<String, TableData>> grouped = new LinkedHashMap<>();
        try (ResultSet tables = md.getTables(connection.getCatalog(), null, "%",
                new String[]{"TABLE"})) {
            while (tables.next()) {
                String schemaName = tables.getString("TABLE_SCHEM");
                if (dbType == DbType.MYSQL && schemaName == null) {
                    schemaName = tables.getString("TABLE_CAT");
                }
                if (schemaName == null || systemSchemas.contains(schemaName)) {
                    continue;
                }
                String tableName = tables.getString("TABLE_NAME");
                Set<String> primaryKeys = readPrimaryKeys(md, connection.getCatalog(), schemaName,
                        tableName);
                List<DatabaseSchemaView.Column> columns = readColumns(md, connection.getCatalog(),
                        schemaName, tableName, primaryKeys);
                List<DatabaseSchemaView.ForeignKey> foreignKeys = readForeignKeys(md,
                        connection.getCatalog(), schemaName, tableName, systemSchemas);
                grouped.computeIfAbsent(schemaName, k -> new LinkedHashMap<>())
                        .put(tableName, new TableData(columns, foreignKeys));
            }
        }
        List<DatabaseSchemaView.Schema> schemaList = new ArrayList<>();
        grouped.forEach((schemaName, tableMap) -> {
            List<DatabaseSchemaView.Table> tableViews = new ArrayList<>();
            tableMap.forEach((tableName, data) ->
                    tableViews.add(new DatabaseSchemaView.Table(tableName, data.columns(),
                            data.foreignKeys())));
            schemaList.add(new DatabaseSchemaView.Schema(schemaName, tableViews));
        });
        return new DatabaseSchemaView(schemaList);
    }

    private record TableData(List<DatabaseSchemaView.Column> columns,
                             List<DatabaseSchemaView.ForeignKey> foreignKeys) {}

    private Set<String> readPrimaryKeys(DatabaseMetaData md, String catalog, String schema,
                                        String table) throws SQLException {
        var keys = new java.util.HashSet<String>();
        try (ResultSet pk = md.getPrimaryKeys(catalog, schema, table)) {
            while (pk.next()) {
                keys.add(pk.getString("COLUMN_NAME"));
            }
        }
        return keys;
    }

    private List<DatabaseSchemaView.Column> readColumns(DatabaseMetaData md, String catalog,
                                                        String schema, String table,
                                                        Set<String> primaryKeys)
            throws SQLException {
        var columns = new ArrayList<DatabaseSchemaView.Column>();
        try (ResultSet cols = md.getColumns(catalog, schema, table, "%")) {
            while (cols.next()) {
                String name = cols.getString("COLUMN_NAME");
                String type = cols.getString("TYPE_NAME");
                boolean nullable = cols.getInt("NULLABLE") == DatabaseMetaData.columnNullable;
                columns.add(new DatabaseSchemaView.Column(
                        name, type, nullable, primaryKeys.contains(name)));
            }
        }
        return columns;
    }

    private List<DatabaseSchemaView.ForeignKey> readForeignKeys(DatabaseMetaData md, String catalog,
                                                                String schema, String table,
                                                                Set<String> systemSchemas) {
        var foreignKeys = new ArrayList<DatabaseSchemaView.ForeignKey>();
        try (ResultSet fks = md.getImportedKeys(catalog, schema, table)) {
            while (fks.next()) {
                String referencedSchema = fks.getString("PKTABLE_SCHEM");
                if (referencedSchema != null && systemSchemas.contains(referencedSchema)) {
                    continue;
                }
                String fromColumn = fks.getString("FKCOLUMN_NAME");
                String toTable = fks.getString("PKTABLE_NAME");
                String toColumn = fks.getString("PKCOLUMN_NAME");
                if (fromColumn == null || toTable == null || toColumn == null) {
                    continue;
                }
                foreignKeys.add(new DatabaseSchemaView.ForeignKey(fromColumn, toTable, toColumn));
            }
        } catch (SQLException ex) {
            log.warn("Failed to introspect foreign keys for {}.{}: {}", schema, table,
                    ex.getMessage());
        }
        return foreignKeys;
    }

    private static String[] toArray(List<String> values) {
        return values == null ? null : values.toArray(new String[0]);
    }

    private static List<String> toList(String[] values) {
        return values == null ? null : List.of(values);
    }
}
