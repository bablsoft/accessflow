package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.CreateDatasourceCommand;
import com.bablsoft.accessflow.core.api.CreatePermissionCommand;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionNotFoundException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DeniedShapesNotSupportedException;
import com.bablsoft.accessflow.core.api.DriverResolutionException;
import com.bablsoft.accessflow.core.api.IllegalDatasourcePermissionException;
import com.bablsoft.accessflow.core.api.DatasourceSecretRequiredException;
import com.bablsoft.accessflow.core.api.DatasourceUrlCredentialsException;
import com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException;
import com.bablsoft.accessflow.core.api.MissingAiConfigForDatasourceException;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.ReplicaEndpointInput;
import com.bablsoft.accessflow.core.api.ReviewPlanNotFoundException;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UpdateDatasourceCommand;
import com.bablsoft.accessflow.core.events.DatasourceCacheConfigChangedEvent;
import com.bablsoft.accessflow.core.events.DatasourceConfigChangedEvent;
import com.bablsoft.accessflow.core.events.DatasourceDeactivatedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceReadReplicaEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DatasourceAdminServiceImplTest {

    private static final Sort NEWEST_FIRST_THEN_ID =
            Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"));

    @Mock DatasourceRepository datasourceRepository;
    @Mock DatasourceUserPermissionRepository permissionRepository;
    @Mock com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceGroupPermissionRepository
            groupPermissionRepository;
    @Mock com.bablsoft.accessflow.core.api.UserGroupService userGroupService;
    @Mock com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository userGroupRepository;
    @Mock com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository
            groupMembershipRepository;
    @Mock OrganizationRepository organizationRepository;
    @Mock UserRepository userRepository;
    @Mock ReviewPlanRepository reviewPlanRepository;
    @Mock com.bablsoft.accessflow.core.internal.persistence.repo.CustomJdbcDriverRepository
            customJdbcDriverRepository;
    @Mock CredentialEncryptionService encryptionService;
    @Mock com.bablsoft.accessflow.core.api.SecretResolutionService secretResolutionService;
    @Spy DefaultJdbcCoordinatesFactory coordinatesFactory = new DefaultJdbcCoordinatesFactory();
    @Mock com.bablsoft.accessflow.core.api.DriverCatalogService driverCatalog;
    @Mock com.bablsoft.accessflow.core.api.QueryEngineCatalog engineCatalog;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock org.springframework.context.MessageSource messageSource;
    @Mock com.bablsoft.accessflow.core.api.QuotaService quotaService;
    @Mock com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService
            permissionLookupService;
    @org.mockito.Spy ConnectionFailureDiagnostics connectionFailureDiagnostics =
            new ConnectionFailureDiagnostics(host -> !host.equals("nope.invalid"));
    @Mock com.bablsoft.accessflow.core.api.DatasourceAiBindingPolicy aiBindingPolicy;
    @InjectMocks DatasourceAdminServiceImpl service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID otherOrgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();

    @Test
    void listForAdminKeepsToTheGivenDatasourcesInTheQuery() {
        var allowed = Set.of(UUID.randomUUID());
        when(datasourceRepository.findAll(ArgumentMatchers.<Specification<DatasourceEntity>>any(), any(Pageable.class)))
                .thenAnswer(inv -> new org.springframework.data.domain.PageImpl<DatasourceEntity>(List.of(), inv.getArgument(1), 0));

        try (var specifications = mockStatic(DatasourceSpecifications.class)) {
            var page = service.listForAdmin(orgId, allowed, "orders", PageRequest.of(0, 20));

            assertThat(page.content()).isEmpty();
            specifications.verify(() -> DatasourceSpecifications.forAdminList(orgId, allowed, "orders"));
        }
    }

    @Test
    void listForAdminWithAnEmptyRestrictionReadsNothing() {
        var page = service.listForAdmin(orgId, Set.of(), com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
        verifyNoInteractions(datasourceRepository);
    }

    @Test
    void listForUserReadsEveryVisibleDatasourceWithoutARestriction() {
        var userId = UUID.randomUUID();
        when(datasourceRepository.findAllVisibleToUser(eq(orgId), eq(userId), isNull(), any(Instant.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenAnswer(inv -> new org.springframework.data.domain.PageImpl<DatasourceEntity>(List.of(), inv.getArgument(4), 0));

        service.listForUser(orgId, userId, null, com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        verify(datasourceRepository, never()).findAllVisibleToUserAmong(any(), any(), any(), any(), any(), any());
    }

    @Test
    void listForUserKeepsToTheGivenDatasourcesInTheQuery() {
        var userId = UUID.randomUUID();
        var allowed = Set.of(UUID.randomUUID());
        when(datasourceRepository.findAllVisibleToUserAmong(eq(orgId), eq(userId), eq(allowed), eq("%Orders%"),
                any(Instant.class), any(org.springframework.data.domain.Pageable.class)))
                .thenAnswer(inv -> new org.springframework.data.domain.PageImpl<DatasourceEntity>(List.of(), inv.getArgument(5), 0));

        service.listForUser(orgId, userId, allowed, "Orders", com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        verify(datasourceRepository, never()).findAllVisibleToUser(any(), any(), any(), any(), any());
    }

    @Test
    void listForUserPassesTheEscapedSearchPatternAndNoneForBlankText() {
        when(datasourceRepository.findAllVisibleToUser(eq(orgId), eq(userId), any(), any(Instant.class),
                any(Pageable.class))).thenReturn(Page.empty(Pageable.ofSize(1)));

        service.listForUser(orgId, userId, null, " 50%_A ", PageRequest.of(0, 20));
        verify(datasourceRepository).findAllVisibleToUser(eq(orgId), eq(userId), eq("%50\\%\\_A%"),
                any(Instant.class), any(Pageable.class));

        service.listForUser(orgId, userId, null, "   ", PageRequest.of(0, 20));
        verify(datasourceRepository).findAllVisibleToUser(eq(orgId), eq(userId), isNull(),
                any(Instant.class), any(Pageable.class));
    }

    @Test
    void listForUserWithAnEmptyRestrictionReadsNothing() {
        var page = service.listForUser(orgId, UUID.randomUUID(), Set.of(),
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.totalElements()).isZero();
        verifyNoInteractions(datasourceRepository);
    }

    @Test
    void listForAdminDefaultsToNewestFirstThenIdWhenNoSortRequested() {
        // Without a default sort the page order is unspecified heap order, and the
        // datasource-health dashboard (which reads only page 0) misses fresh rows.
        assertThat(sortUsedByListForAdmin(PageRequest.of(0, 50))).isEqualTo(NEWEST_FIRST_THEN_ID);
    }

    @Test
    void listForAdminKeepsARequestedSort() {
        assertThat(sortUsedByListForAdmin(PageRequest.of(0, 50, SortOrder.asc("name"))))
                .isEqualTo(Sort.by("name", "id"));
    }

    @Test
    void listForUserDefaultsToNewestFirstThenIdWhenNoSortRequested() {
        assertThat(sortUsedByListForUser(PageRequest.of(0, 50))).isEqualTo(NEWEST_FIRST_THEN_ID);
    }

    @Test
    void listForUserKeepsARequestedSort() {
        assertThat(sortUsedByListForUser(PageRequest.of(0, 50, SortOrder.asc("name"))))
                .isEqualTo(Sort.by("name", "id"));
    }

    @Test
    void theListsIgnoreASortByACredential() {
        var byPassword = PageRequest.of(0, 50, SortOrder.asc("passwordEncrypted"));

        assertThat(sortUsedByListForAdmin(byPassword)).isEqualTo(NEWEST_FIRST_THEN_ID);
        assertThat(sortUsedByListForUser(byPassword)).isEqualTo(NEWEST_FIRST_THEN_ID);
    }

    private Sort sortUsedByListForAdmin(PageRequest pageRequest) {
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(datasourceRepository.findAll(ArgumentMatchers.<Specification<DatasourceEntity>>any(), pageable.capture()))
                .thenReturn(Page.empty(Pageable.ofSize(1)));
        service.listForAdmin(orgId, null, pageRequest);
        return pageable.getValue().getSort();
    }

    private Sort sortUsedByListForUser(PageRequest pageRequest) {
        var userId = UUID.randomUUID();
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(datasourceRepository.findAllVisibleToUser(eq(orgId), eq(userId), isNull(), any(Instant.class),
                pageable.capture())).thenReturn(Page.empty(Pageable.ofSize(1)));
        service.listForUser(orgId, userId, null, pageRequest);
        return pageable.getValue().getSort();
    }

    @Test
    void createEncryptsPasswordAndAppliesDefaults() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("plaintext-pw")).thenReturn("ENC(plaintext-pw)");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db.example.com", 5432, "appdb", "svc", "plaintext-pw",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null);
        var result = service.create(command);

        assertThat(result.name()).isEqualTo("Prod");
        assertThat(result.dbType()).isEqualTo(DbType.POSTGRESQL);
        assertThat(result.sslMode()).isEqualTo(SslMode.REQUIRE);
        assertThat(result.connectionPoolSize()).isEqualTo(10);
        assertThat(result.maxRowsPerQuery()).isEqualTo(1000);
        assertThat(result.requireReviewWrites()).isTrue();
        assertThat(result.requireReviewReads()).isFalse();
        assertThat(result.aiAnalysisEnabled()).isFalse();
        assertThat(result.active()).isTrue();
        verify(encryptionService).encrypt("plaintext-pw");
    }

    @Test
    void createWithDuplicateNameThrows() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(true);

        assertThatThrownBy(() -> service.create(new CreateDatasourceCommand(orgId, "Prod",
                DbType.POSTGRESQL, "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, null, null, null, null, null)))
                .isInstanceOf(DatasourceNameAlreadyExistsException.class);
        verify(datasourceRepository, never()).save(any());
        verify(driverCatalog, never()).resolve(any());
    }

    @Test
    void createThrowsWhenDatasourceQuotaExceeded() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        org.mockito.Mockito.doThrow(new com.bablsoft.accessflow.core.api.QuotaExceededException(
                        com.bablsoft.accessflow.core.api.QuotaType.DATASOURCE, orgId, 3, 3))
                .when(quotaService).checkDatasourceQuota(orgId);

        assertThatThrownBy(() -> service.create(new CreateDatasourceCommand(orgId, "Prod",
                DbType.POSTGRESQL, "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, null, null, null, null, null)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.QuotaExceededException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createResolvesDriverBeforePersisting() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Analytics"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateDatasourceCommand(orgId, "Analytics", DbType.MYSQL,
                "db.example.com", 3306, "appdb", "svc", "pw",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null);
        service.create(command);

        var inOrder = inOrder(driverCatalog, datasourceRepository, encryptionService);
        inOrder.verify(driverCatalog).resolve(DbType.MYSQL);
        inOrder.verify(encryptionService).encrypt("pw");
        inOrder.verify(datasourceRepository).save(any(DatasourceEntity.class));
    }

    @Test
    void createPropagatesDriverResolutionExceptionAndDoesNotPersist() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Analytics"))
                .thenReturn(false);
        when(driverCatalog.resolve(DbType.MYSQL)).thenThrow(new DriverResolutionException(
                DbType.MYSQL, DriverResolutionException.Reason.CHECKSUM_MISMATCH, "boom"));

        var command = new CreateDatasourceCommand(orgId, "Analytics", DbType.MYSQL,
                "db.example.com", 3306, "appdb", "svc", "pw",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(DriverResolutionException.class);
        verify(datasourceRepository, never()).save(any());
        verify(encryptionService, never()).encrypt(any());
        verify(organizationRepository, never()).getReferenceById(any(UUID.class));
    }

    @Test
    void createCassandraWithoutLocalDatacenterThrows() {
        var command = new CreateDatasourceCommand(orgId, "Cass", DbType.CASSANDRA, "node1", 9042,
                "app", "svc", "pw", SslMode.DISABLE, null, null, null, null, null, false, null,
                null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createCassandraWithLocalDatacenterSucceedsAndSurfacesIt() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(engineCatalog.isEngineManaged(DbType.CASSANDRA)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateDatasourceCommand(orgId, "Cass", DbType.CASSANDRA, "node1", 9042,
                "app", "svc", "pw", SslMode.DISABLE, null, null, null, null, null, false, null,
                null, null, null, null, null, null, null, "dc1");
        var result = service.create(command);

        assertThat(result.localDatacenter()).isEqualTo("dc1");
        verify(engineCatalog).engineFor(DbType.CASSANDRA);
    }

    @Test
    void updateCassandraClearingLocalDatacenterThrows() {
        var entity = buildDatasource(datasourceId, orgId, "Cass");
        entity.setDbType(DbType.CASSANDRA);
        entity.setLocalDatacenter("dc1");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        var command = new UpdateDatasourceCommand(null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, "  ");
        assertThatThrownBy(() -> service.update(datasourceId, orgId, command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
    }

    @Test
    void createDynamoDbWithoutRegionThrows() {
        // DynamoDB requires database_name (the AWS region); host/port are unused.
        var command = new CreateDatasourceCommand(orgId, "Dyn", DbType.DYNAMODB, null, null,
                null, "AKIA", "secret", SslMode.DISABLE, null, null, null, null, null, false, null,
                null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createDynamoDbWithRegionAndCustomEndpointSucceeds() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("secret")).thenReturn("ENC(secret)");
        when(engineCatalog.isEngineManaged(DbType.DYNAMODB)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        // No host/port; region in database_name and the custom endpoint in jdbc_url_override —
        // which is allowed for DynamoDB even though it is forbidden for every other non-CUSTOM type.
        var command = new CreateDatasourceCommand(orgId, "Dyn", DbType.DYNAMODB, null, null,
                "us-east-1", "AKIA", "secret", SslMode.DISABLE, null, null, null, null, null, false,
                null, null, null, null, "http://localhost:8000", null, null, null, null);
        var result = service.create(command);

        assertThat(result.databaseName()).isEqualTo("us-east-1");
        verify(engineCatalog).engineFor(DbType.DYNAMODB);
    }

    @Test
    void createNeo4jWithoutDatabaseNameThrows() {
        // Neo4j always requires database_name (the Bolt session's target database).
        var command = new CreateDatasourceCommand(orgId, "Graph", DbType.NEO4J, "graph.example.com",
                7687, null, "neo4j", "pw", SslMode.REQUIRE, null, null, null, null, null, false,
                null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createNeo4jWithoutHostAndWithoutOverrideThrows() {
        // No host/port and no bolt URI override — nothing to connect to.
        var command = new CreateDatasourceCommand(orgId, "Graph", DbType.NEO4J, null, null,
                "neo4j", "neo4j", "pw", SslMode.REQUIRE, null, null, null, null, null, false,
                null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createNeo4jWithHostPortAndDatabaseSucceeds() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(engineCatalog.isEngineManaged(DbType.NEO4J)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateDatasourceCommand(orgId, "Graph", DbType.NEO4J, "graph.example.com",
                7687, "neo4j", "neo4j", "pw", SslMode.REQUIRE, null, null, null, null, null, false,
                null, null, null, null, null, null, null, null, null);
        var result = service.create(command);

        assertThat(result.databaseName()).isEqualTo("neo4j");
        verify(engineCatalog).engineFor(DbType.NEO4J);
    }

    @Test
    void createNeo4jWithBoltUriOverrideAndDatabaseSucceeds() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(engineCatalog.isEngineManaged(DbType.NEO4J)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        // No host/port; a full neo4j+s:// routing URI in jdbc_url_override — allowed for Neo4j
        // (like DynamoDB) even though it is forbidden for every other non-CUSTOM type.
        var command = new CreateDatasourceCommand(orgId, "Aura", DbType.NEO4J, null, null,
                "neo4j", "neo4j", "pw", SslMode.VERIFY_FULL, null, null, null, null, null, false,
                null, null, null, null, "neo4j+s://abc.databases.neo4j.io", null, null, null, null);
        var result = service.create(command);

        assertThat(result.databaseName()).isEqualTo("neo4j");
        verify(engineCatalog).engineFor(DbType.NEO4J);
    }

    @Test
    void createSnowflakeWithoutDatabaseNameThrows() {
        // Snowflake requires the database in database_name; the account host alone is not enough.
        var command = new CreateDatasourceCommand(orgId, "Wh", DbType.SNOWFLAKE,
                "xy1.eu-central-1.snowflakecomputing.com", null, null, "svc", "pw",
                SslMode.REQUIRE, null, null, null, null, null, false, null,
                null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createSnowflakeWithoutHostThrows() {
        var command = new CreateDatasourceCommand(orgId, "Wh", DbType.SNOWFLAKE, null, null,
                "ANALYTICS", "svc", "pw", SslMode.REQUIRE, null, null, null, null, null, false,
                null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createSnowflakeWithHostDatabaseAndUrlOverrideSucceeds() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(engineCatalog.isEngineManaged(DbType.SNOWFLAKE)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        // Port is unused (always 443); the optional jdbc_url_override carries warehouse/role/schema
        // params — allowed for Snowflake even though it is forbidden for most non-CUSTOM types.
        var command = new CreateDatasourceCommand(orgId, "Wh", DbType.SNOWFLAKE,
                "xy1.eu-central-1.snowflakecomputing.com", null, "ANALYTICS", "svc", "pw",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null,
                "jdbc:snowflake://xy1.eu-central-1.snowflakecomputing.com/?warehouse=WH&role=GOV",
                null, null, null, null);
        var result = service.create(command);

        assertThat(result.databaseName()).isEqualTo("ANALYTICS");
        verify(engineCatalog).engineFor(DbType.SNOWFLAKE);
    }

    @Test
    void createSnowflakeEncryptsThePrivateKeyPassphrase() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pem")).thenReturn("ENC(pem)");
        when(encryptionService.encrypt("hunter2")).thenReturn("ENC(hunter2)");
        when(engineCatalog.isEngineManaged(DbType.SNOWFLAKE)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service.create(snowflakeCommand("hunter2"));

        var saved = ArgumentCaptor.forClass(DatasourceEntity.class);
        verify(datasourceRepository).save(saved.capture());
        assertThat(saved.getValue().getPrivateKeyPassphraseEncrypted()).isEqualTo("ENC(hunter2)");
    }

    @Test
    void createSnowflakeWithoutAPassphraseLeavesTheColumnNull() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pem")).thenReturn("ENC(pem)");
        when(engineCatalog.isEngineManaged(DbType.SNOWFLAKE)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service.create(snowflakeCommand(null));

        var saved = ArgumentCaptor.forClass(DatasourceEntity.class);
        verify(datasourceRepository).save(saved.capture());
        assertThat(saved.getValue().getPrivateKeyPassphraseEncrypted()).isNull();
    }

    @Test
    void createNonSnowflakeWithAPrivateKeyPassphraseThrows() {
        // The passphrase is Snowflake-only, mirroring how api_key is search-engine-only.
        var command = new CreateDatasourceCommand(orgId, "Pg", DbType.POSTGRESQL, "db", 5432,
                "appdb", "svc", "pw", SslMode.DISABLE, null, null, null, null, null, false, null,
                null, null, null, null, null, null, null, null, null, "hunter2");
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("private_key_passphrase");
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createSnowflakeStoresAPassphraseSecretReferenceVerbatim() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pem")).thenReturn("ENC(pem)");
        when(engineCatalog.isEngineManaged(DbType.SNOWFLAKE)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(secretResolutionService.isReference("pem")).thenReturn(false);
        when(secretResolutionService.isReference("vault:secret/data/snowflake#passphrase"))
                .thenReturn(true);

        service.create(snowflakeCommand("vault:secret/data/snowflake#passphrase"));

        var saved = ArgumentCaptor.forClass(DatasourceEntity.class);
        verify(datasourceRepository).save(saved.capture());
        // A secret reference is stored as-is, never encrypted — resolved at connection time.
        assertThat(saved.getValue().getPrivateKeyPassphraseEncrypted())
                .isEqualTo("vault:secret/data/snowflake#passphrase");
        verify(secretResolutionService).validateReference("vault:secret/data/snowflake#passphrase");
        verify(encryptionService, never()).encrypt("vault:secret/data/snowflake#passphrase");
    }

    @Test
    void updateSnowflakePassphraseNullKeepsItAndBlankClearsIt() {
        var entity = buildDatasource(datasourceId, orgId, "Wh");
        entity.setDbType(DbType.SNOWFLAKE);
        entity.setPrivateKeyPassphraseEncrypted("ENC(old)");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, updatePassphraseCommand(null));
        assertThat(entity.getPrivateKeyPassphraseEncrypted()).isEqualTo("ENC(old)");

        service.update(datasourceId, orgId, updatePassphraseCommand(""));
        assertThat(entity.getPrivateKeyPassphraseEncrypted()).isNull();
    }

    @Test
    void updateSnowflakePassphraseReEncryptsANonBlankValue() {
        var entity = buildDatasource(datasourceId, orgId, "Wh");
        entity.setDbType(DbType.SNOWFLAKE);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("rotated")).thenReturn("ENC(rotated)");

        service.update(datasourceId, orgId, updatePassphraseCommand("rotated"));

        assertThat(entity.getPrivateKeyPassphraseEncrypted()).isEqualTo("ENC(rotated)");
    }

    @Test
    void updateNonSnowflakeWithAPrivateKeyPassphraseThrows() {
        // validateCredentials() runs on create only, so update carries its own dialect guard.
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() ->
                service.update(datasourceId, orgId, updatePassphraseCommand("hunter2")))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("private_key_passphrase");
    }

    @Test
    void rotatingOnlyThePassphraseEvictsThePool() {
        // The passphrase is part of the pool fingerprint: without it a rotation would leave live
        // connections using the old key.
        var entity = buildDatasource(datasourceId, orgId, "Wh");
        entity.setDbType(DbType.SNOWFLAKE);
        entity.setPrivateKeyPassphraseEncrypted("ENC(old)");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("rotated")).thenReturn("ENC(rotated)");

        service.update(datasourceId, orgId, updatePassphraseCommand("rotated"));

        verify(eventPublisher).publishEvent(new DatasourceConfigChangedEvent(datasourceId));
    }

    private CreateDatasourceCommand snowflakeCommand(String privateKeyPassphrase) {
        return new CreateDatasourceCommand(orgId, "Wh", DbType.SNOWFLAKE,
                "xy1.eu-central-1.snowflakecomputing.com", null, "ANALYTICS", "svc", "pem",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null, null, null, privateKeyPassphrase);
    }

    private static UpdateDatasourceCommand updatePassphraseCommand(String privateKeyPassphrase) {
        return new UpdateDatasourceCommand(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                privateKeyPassphrase);
    }

    @Test
    void createBigQueryWithInvalidProjectDatasetThrows() {
        // database_name is "project" or "project.dataset" — more than one dot is invalid.
        var command = new CreateDatasourceCommand(orgId, "Bq", DbType.BIGQUERY, null, null,
                "proj.dataset.extra", null, "{\"type\":\"service_account\"}", SslMode.REQUIRE,
                null, null, null, null, null, false, null, null, null, null, null, null, null,
                null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createBigQueryWithProjectDatasetAndEndpointOverrideSucceeds() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("{\"type\":\"service_account\"}"))
                .thenReturn("ENC(sa)");
        when(engineCatalog.isEngineManaged(DbType.BIGQUERY)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        // No host/port/username; project.dataset in database_name and the emulator endpoint in
        // jdbc_url_override — allowed for BigQuery (like DynamoDB's custom endpoint).
        var command = new CreateDatasourceCommand(orgId, "Bq", DbType.BIGQUERY, null, null,
                "my-project.analytics", null, "{\"type\":\"service_account\"}", SslMode.REQUIRE,
                null, null, null, null, null, false, null, null, null, null,
                "http://localhost:9050", null, null, null, null);
        var result = service.create(command);

        assertThat(result.databaseName()).isEqualTo("my-project.analytics");
        verify(engineCatalog).engineFor(DbType.BIGQUERY);
    }

    @Test
    void createBigQueryWithoutCredentialThrows() {
        // BigQuery is password-only: the service-account key JSON is mandatory.
        var command = new CreateDatasourceCommand(orgId, "Bq", DbType.BIGQUERY, null, null,
                "my-project", null, null, SslMode.REQUIRE, null, null, null, null, null, false,
                null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createDatabricksWithoutWarehousePathThrows() {
        // Databricks is the one non-CUSTOM dialect where jdbc_url_override is REQUIRED — it
        // carries the SQL warehouse HTTP path the Statement Execution API needs.
        var command = new CreateDatasourceCommand(orgId, "Lake", DbType.DATABRICKS,
                "adb-123.azuredatabricks.net", null, null, null, "dapi-token", SslMode.REQUIRE,
                null, null, null, null, null, false, null, null, null, null, null, null, null,
                null, null);
        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createDatabricksWithWarehousePathAndCatalogSucceeds() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("dapi-token")).thenReturn("ENC(pat)");
        when(engineCatalog.isEngineManaged(DbType.DATABRICKS)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateDatasourceCommand(orgId, "Lake", DbType.DATABRICKS,
                "adb-123.azuredatabricks.net", null, "main", null, "dapi-token", SslMode.REQUIRE,
                null, null, null, null, null, false, null, null, null, null,
                "/sql/1.0/warehouses/abc123def456", null, null, null, null);
        var result = service.create(command);

        assertThat(result.databaseName()).isEqualTo("main");
        verify(engineCatalog).engineFor(DbType.DATABRICKS);
    }

    @Test
    void updateAppliesNonNullFieldsAndReencryptsPassword() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("new-pw")).thenReturn("ENC(new-pw)");

        var command = new UpdateDatasourceCommand(null, "new-host", null, null, null,
                "new-pw", null, 25, null, null, null, null, null, null, null, null, null,
                null, null, null, null);
        var result = service.update(datasourceId, orgId, command);

        assertThat(result.host()).isEqualTo("new-host");
        assertThat(result.connectionPoolSize()).isEqualTo(25);
        assertThat(entity.getPasswordEncrypted()).isEqualTo("ENC(new-pw)");
        verify(encryptionService).encrypt("new-pw");
    }

    @Test
    void createStoresSecretReferenceVerbatimAfterValidation() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(secretResolutionService.isReference("vault:secret/prod/db#password")).thenReturn(true);
        var saved = new java.util.concurrent.atomic.AtomicReference<DatasourceEntity>();
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> {
                    saved.set(inv.getArgument(0));
                    return inv.getArgument(0);
                });

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db.example.com", 5432, "appdb", "svc", "vault:secret/prod/db#password",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null);
        service.create(command);

        assertThat(saved.get().getPasswordEncrypted()).isEqualTo("vault:secret/prod/db#password");
        verify(secretResolutionService).validateReference("vault:secret/prod/db#password");
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void createWithDisabledProviderReferenceThrowsAndDoesNotPersist() {
        var organization = new OrganizationEntity();
        organization.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(organization);
        when(secretResolutionService.isReference("azure:db-password")).thenReturn(true);
        org.mockito.Mockito.doThrow(new com.bablsoft.accessflow.core.api.SecretProviderDisabledException("azure"))
                .when(secretResolutionService).validateReference("azure:db-password");

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db.example.com", 5432, "appdb", "svc", "azure:db-password",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(com.bablsoft.accessflow.core.api.SecretProviderDisabledException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void updateStoresSecretReferenceVerbatim() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(secretResolutionService.isReference("aws:prod/db#password")).thenReturn(true);

        var command = new UpdateDatasourceCommand(null, null, null, null, null,
                "aws:prod/db#password", null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
        service.update(datasourceId, orgId, command);

        assertThat(entity.getPasswordEncrypted()).isEqualTo("aws:prod/db#password");
        verify(secretResolutionService).validateReference("aws:prod/db#password");
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void updateSkipsPasswordReencryptIfNotProvided() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setPasswordEncrypted("ORIG");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        var command = new UpdateDatasourceCommand("Renamed", null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCaseAndIdNot(
                eq(orgId), eq("Renamed"), eq(datasourceId))).thenReturn(false);

        service.update(datasourceId, orgId, command);

        assertThat(entity.getPasswordEncrypted()).isEqualTo("ORIG");
        verify(encryptionService, never()).encrypt(any());
    }

    @Test
    void updateRenameToConflictingNameThrows() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCaseAndIdNot(
                eq(orgId), eq("Conflict"), eq(datasourceId))).thenReturn(true);

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                new UpdateDatasourceCommand("Conflict", null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null, null, null,
                        null, null, null, null)))
                .isInstanceOf(DatasourceNameAlreadyExistsException.class);
    }

    @Test
    void updateOnDifferentOrgThrowsNotFound() {
        var entity = buildDatasource(datasourceId, otherOrgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null, null, null,
                        null, null, null, null)))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void deactivateSetsActiveFalse() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.deactivate(datasourceId, orgId);

        assertThat(entity.isActive()).isFalse();
        verify(eventPublisher).publishEvent(new DatasourceDeactivatedEvent(datasourceId));
    }

    @Test
    void deactivateIsIdempotentForAlreadyInactiveDatasource() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setActive(false);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.deactivate(datasourceId, orgId);

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void deactivateOnDifferentOrgThrowsNotFound() {
        var entity = buildDatasource(datasourceId, otherOrgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.deactivate(datasourceId, orgId))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void updatePublishesConfigChangedEventWhenPoolFieldsChange() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, "new-host", null, null, null, "typed-again", null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null));

        verify(eventPublisher).publishEvent(new DatasourceConfigChangedEvent(datasourceId));
    }

    @Test
    void createPersistsTheEnvironmentAndLeavesItUnsetWhenAbsent() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var withEnvironment = service.create(createCommand("Prod", DatasourceEnvironment.PRODUCTION));
        var withoutEnvironment = service.create(createCommand("Dev", null));

        assertThat(withEnvironment.environment()).isEqualTo(DatasourceEnvironment.PRODUCTION);
        assertThat(withoutEnvironment.environment()).isNull();
    }

    @Test
    void updateSetsTheEnvironmentWithoutPublishingAnEvent() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        var result = service.update(datasourceId, orgId,
                environmentCommand(DatasourceEnvironment.STAGING, null));

        assertThat(entity.getEnvironment()).isEqualTo(DatasourceEnvironment.STAGING);
        assertThat(result.environment()).isEqualTo(DatasourceEnvironment.STAGING);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void updateWithNullEnvironmentLeavesItUnchanged() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setEnvironment(DatasourceEnvironment.TEST);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, environmentCommand(null, null));

        assertThat(entity.getEnvironment()).isEqualTo(DatasourceEnvironment.TEST);
    }

    @Test
    void updateClearEnvironmentUnsetsItAndAnExplicitValueWins() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setEnvironment(DatasourceEnvironment.TEST);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, environmentCommand(null, true));
        assertThat(entity.getEnvironment()).isNull();

        service.update(datasourceId, orgId, environmentCommand(DatasourceEnvironment.DEVELOPMENT, true));
        assertThat(entity.getEnvironment()).isEqualTo(DatasourceEnvironment.DEVELOPMENT);

        service.update(datasourceId, orgId, environmentCommand(null, false));
        assertThat(entity.getEnvironment()).isEqualTo(DatasourceEnvironment.DEVELOPMENT);
    }

    // ── Bytes-scanned cap (#941) ──────────────────────────────────────────────

    @Test
    void createStoresABytesScannedCapOnAWarehouse() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(engineCatalog.isEngineManaged(DbType.SNOWFLAKE)).thenReturn(true);
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var result = service.create(bytesCapCreateCommand(DbType.SNOWFLAKE, 1_000_000L,
                com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT));

        assertThat(result.maxBytesScannedPerQuery()).isEqualTo(1_000_000L);
        assertThat(result.bytesCapMissingEstimate())
                .isEqualTo(com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT);
    }

    @Test
    void createWithoutACapDefaultsToRequireReview() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var result = service.create(createCommand("Prod", null));

        assertThat(result.maxBytesScannedPerQuery()).isNull();
        assertThat(result.bytesCapMissingEstimate()).isEqualTo(
                com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REQUIRE_REVIEW);
    }

    @Test
    void createRefusesABytesScannedCapOnAnEngineWithoutABytesEstimate() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");

        assertThatThrownBy(() -> service.create(bytesCapCreateCommand(DbType.POSTGRESQL, 10L, null)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.BytesScannedCapNotSupportedException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void updateSetsClearsAndGatesTheBytesScannedCap() {
        var entity = buildDatasource(datasourceId, orgId, "Wh");
        entity.setDbType(DbType.BIGQUERY);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, bytesCapUpdateCommand(500L, null,
                com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT));
        assertThat(entity.getMaxBytesScannedPerQuery()).isEqualTo(500L);
        assertThat(entity.getBytesCapMissingEstimate())
                .isEqualTo(com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction.REJECT);

        service.update(datasourceId, orgId, bytesCapUpdateCommand(null, null, null));
        assertThat(entity.getMaxBytesScannedPerQuery()).isEqualTo(500L);

        service.update(datasourceId, orgId, bytesCapUpdateCommand(null, true, null));
        assertThat(entity.getMaxBytesScannedPerQuery()).isNull();

        entity.setDbType(DbType.MYSQL);
        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                bytesCapUpdateCommand(10L, null, null)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.BytesScannedCapNotSupportedException.class);
    }

    @Test
    void grantPermissionStoresABytesScannedOverrideOnlyOnAWarehouse() {
        stubGrantableUser(DbType.DATABRICKS);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantPermission(datasourceId, orgId, adminId, bytesCapPermission(900L));

        assertThat(saved.getValue().getBytesScannedLimitOverride()).isEqualTo(900L);
        assertThat(view.bytesScannedLimitOverride()).isEqualTo(900L);
    }

    @Test
    void grantPermissionRefusesABytesScannedOverrideOnARelationalDatasource() {
        stubGrantableUser(DbType.POSTGRESQL);

        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId,
                bytesCapPermission(900L)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.BytesScannedCapNotSupportedException.class);
        verify(permissionRepository, never()).save(any());
    }

    private CreateDatasourceCommand bytesCapCreateCommand(
            DbType dbType, Long cap,
            com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction missing) {
        return new CreateDatasourceCommand(orgId, "Wh", dbType, "wh.example.com", 443, "ANALYTICS",
                "svc", "pw", SslMode.REQUIRE, null, null, null, null, null, false, null, null,
                null, null, null, null, null, null, null, null, null, null, cap, missing);
    }

    private static UpdateDatasourceCommand bytesCapUpdateCommand(
            Long cap, Boolean clear,
            com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction missing) {
        return new UpdateDatasourceCommand(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, cap, clear, missing);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, -5})
    void grantPermissionRefusesANonPositiveRowLimitOverride(int override) {
        stubGrantableUser(DbType.POSTGRESQL);

        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId,
                rowLimitPermission(override)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.InvalidRowLimitOverrideException.class)
                .satisfies(e -> assertThat(((com.bablsoft.accessflow.core.api.InvalidRowLimitOverrideException) e)
                        .value()).isEqualTo(override));
        verify(permissionRepository, never()).save(any());
    }

    @Test
    void grantPermissionStoresAPositiveOrAbsentRowLimitOverride() {
        stubGrantableUser(DbType.POSTGRESQL);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        service.grantPermission(datasourceId, orgId, adminId, rowLimitPermission(1));
        assertThat(saved.getValue().getRowLimitOverride()).isEqualTo(1);

        service.grantPermission(datasourceId, orgId, adminId, rowLimitPermission(null));
        assertThat(saved.getValue().getRowLimitOverride()).isNull();
    }

    @Test
    void grantGroupPermissionRefusesANonPositiveRowLimitOverride() {
        var groupId = UUID.randomUUID();
        when(datasourceRepository.findById(datasourceId))
                .thenReturn(Optional.of(buildDatasource(datasourceId, orgId, "Prod")));
        var command = new com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand(
                groupId, true, false, false, false, 0, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.grantGroupPermission(datasourceId, orgId, adminId, command))
                .isInstanceOf(com.bablsoft.accessflow.core.api.InvalidRowLimitOverrideException.class);
        verify(groupPermissionRepository, never()).save(any());
    }

    private CreatePermissionCommand rowLimitPermission(Integer override) {
        return new CreatePermissionCommand(userId, true, false, false, false, override, null, null,
                null, null, null, null, null, null, null, null);
    }

    private CreatePermissionCommand bytesCapPermission(Long override) {
        return new CreatePermissionCommand(userId, true, false, false, false, null, override, null,
                null, null, null, null, null, null, null, null);
    }

    private CreateDatasourceCommand createCommand(String name, DatasourceEnvironment environment) {
        return new CreateDatasourceCommand(orgId, name, DbType.POSTGRESQL, "db", 5432, "appdb",
                "svc", "pw", SslMode.DISABLE, null, null, null, null, null, false, null, null,
                null, null, null, null, null, null, null, null, null, environment);
    }

    private static UpdateDatasourceCommand environmentCommand(DatasourceEnvironment environment,
                                                              Boolean clearEnvironment) {
        return new UpdateDatasourceCommand(null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, environment, clearEnvironment);
    }

    @Test
    void updateDoesNotPublishWhenOnlyNonPoolFieldsChange() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, 5000, null, null, null, null,
                null, null, null, null, null, null, null, null));

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void updateAddsReplicaEndpointAndEncryptsPassword() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("replica-pw")).thenReturn("ENC(replica-pw)");

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null,
                "jdbc:postgresql://replica:5432/appdb", "replica-user", "replica-pw", null));

        assertThat(entity.getReadReplicas()).hasSize(1);
        var replica = entity.getReadReplicas().get(0);
        assertThat(replica.getJdbcUrl()).isEqualTo("jdbc:postgresql://replica:5432/appdb");
        assertThat(replica.getUsername()).isEqualTo("replica-user");
        assertThat(replica.getPasswordEncrypted()).isEqualTo("ENC(replica-pw)");
        assertThat(replica.getId()).isNotNull();
        assertThat(replica.getPosition()).isZero();
        verify(eventPublisher).publishEvent(new DatasourceConfigChangedEvent(datasourceId));
    }

    @Test
    void updateWithEmptyReplicaListRemovesAllEndpoints() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica/appdb", "ru", "ENC(rpw)");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null,
                "", null, null, null));

        assertThat(entity.getReadReplicas()).isEmpty();
        verify(eventPublisher).publishEvent(new DatasourceConfigChangedEvent(datasourceId));
    }

    @Test
    void updateMergesReplicaListByEndpointId() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica-a/appdb", "ua", "ENC(a)");
        addReplica(entity, "jdbc:postgresql://replica-b/appdb", "ub", "ENC(b)");
        var keptId = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("new-pw")).thenReturn("ENC(new-pw)");

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null,
                List.of(
                        // Existing endpoint: URL unchanged, password null → stored secret kept.
                        new ReplicaEndpointInput(keptId,
                                "jdbc:postgresql://replica-a/appdb", "ua2", null),
                        // New endpoint (no id) with a fresh password.
                        new ReplicaEndpointInput(null,
                                "jdbc:postgresql://replica-c/appdb", "uc", "new-pw")),
                null, null, null, null, null));

        assertThat(entity.getReadReplicas()).hasSize(2);
        var kept = entity.getReadReplicas().get(0);
        assertThat(kept.getId()).isEqualTo(keptId);
        assertThat(kept.getJdbcUrl()).isEqualTo("jdbc:postgresql://replica-a/appdb");
        assertThat(kept.getUsername()).isEqualTo("ua2");
        assertThat(kept.getPasswordEncrypted()).isEqualTo("ENC(a)");
        assertThat(kept.getPosition()).isZero();
        var added = entity.getReadReplicas().get(1);
        assertThat(added.getJdbcUrl()).isEqualTo("jdbc:postgresql://replica-c/appdb");
        assertThat(added.getPasswordEncrypted()).isEqualTo("ENC(new-pw)");
        assertThat(added.getPosition()).isEqualTo(1);
        verify(eventPublisher).publishEvent(new DatasourceConfigChangedEvent(datasourceId));
    }

    // A stored secret only goes to the target it was saved for.
    private static UpdateDatasourceCommand moveCommand(String host, Integer port, String databaseName,
                                                       String password, String jdbcUrlOverride,
                                                       List<ReplicaEndpointInput> replicas,
                                                       String apiKey) {
        return new UpdateDatasourceCommand(null, host, port, databaseName, null, password, null,
                null, null, null, null, null, null, null, null, null, jdbcUrlOverride, replicas,
                null, null, apiKey, null, null);
    }

    private static UpdateDatasourceCommand replicasCommand(String password,
                                                           ReplicaEndpointInput... replicas) {
        return moveCommand(null, null, null, password, null, List.of(replicas), null);
    }

    private void assertSecretRequired(UpdateDatasourceCommand command,
                                      DatasourceSecretRequiredException.Secret secret,
                                      String field) {
        assertThatThrownBy(() -> service.update(datasourceId, orgId, command))
                .isInstanceOf(DatasourceSecretRequiredException.class)
                .satisfies(ex -> {
                    var required = (DatasourceSecretRequiredException) ex;
                    assertThat(required.secret()).isEqualTo(secret);
                    assertThat(required.field()).isEqualTo(field);
                });
    }

    static Stream<Arguments> movesOfTheConnectionTarget() {
        return Stream.of(
                Arguments.of("host", moveCommand("other-host", null, null, null, null, null, null)),
                Arguments.of("port", moveCommand(null, 6543, null, null, null, null, null)),
                // Not validated and concatenated into the URL, so it can carry parameters.
                Arguments.of("database name", moveCommand(null, null, "appdb?socksProxyHost=other",
                        null, null, null, null)));
    }

    @Test
    void updateRefusesToSendTheStoredPasswordToAChangedUrlOverride() {
        var entity = buildDatasource(datasourceId, orgId, "Graph");
        entity.setDbType(DbType.NEO4J);
        entity.setJdbcUrlOverride("neo4j+s://graph.example.com");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertSecretRequired(updateOverride("neo4j+s://other.example.com"),
                DatasourceSecretRequiredException.Secret.PASSWORD, "password");
    }

    @Test
    void updateDoesNotTreatTheSameUrlOverrideWithStrayWhitespaceAsAMove() {
        var entity = buildDatasource(datasourceId, orgId, "Graph");
        entity.setDbType(DbType.NEO4J);
        entity.setJdbcUrlOverride("neo4j+s://graph.example.com");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, updateOverride(" neo4j+s://graph.example.com "));

        assertThat(entity.getPasswordEncrypted()).isEqualTo("ENC(secret)");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("movesOfTheConnectionTarget")
    void updateRefusesToSendTheStoredPasswordToAMovedTarget(String what,
                                                            UpdateDatasourceCommand command) {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertSecretRequired(command, DatasourceSecretRequiredException.Secret.PASSWORD, "password");
        verify(eventPublisher, never()).publishEvent(any(DatasourceConfigChangedEvent.class));
    }

    @Test
    void updateAcceptsAMovedTargetWhenThePasswordComesWithIt() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("typed-again")).thenReturn("ENC(typed-again)");

        service.update(datasourceId, orgId,
                moveCommand("other-host", 6543, "otherdb", "typed-again", null, null, null));

        assertThat(entity.getHost()).isEqualTo("other-host");
        assertThat(entity.getPasswordEncrypted()).isEqualTo("ENC(typed-again)");
    }

    @Test
    void updateKeepsTheStoredPasswordWhenTheTargetIsSentBackUnchanged() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId,
                moveCommand("db", 5432, "appdb", null, null, null, null));

        assertThat(entity.getPasswordEncrypted()).isEqualTo("ENC(secret)");
    }

    @Test
    void updateRefusesToSendTheStoredApiKeyToAMovedTargetUnlessItIsReplacedOrCleared() {
        var entity = buildDatasource(datasourceId, orgId, "Search");
        entity.setApiKeyEncrypted("ENC(key)");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("typed-again")).thenReturn("ENC(typed-again)");

        assertSecretRequired(moveCommand("other-host", null, null, "typed-again", null, null, null),
                DatasourceSecretRequiredException.Secret.API_KEY, "api_key");

        service.update(datasourceId, orgId,
                moveCommand("other-host", null, null, "typed-again", null, null, ""));
        assertThat(entity.getApiKeyEncrypted()).isNull();
    }

    @Test
    void updateRefusesToSendAReplicasStoredPasswordToAChangedUrl() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica-a/appdb", "ua", "ENC(a)");
        var id = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertSecretRequired(replicasCommand(null,
                        new ReplicaEndpointInput(id, "jdbc:postgresql://other/appdb", "ua", null)),
                DatasourceSecretRequiredException.Secret.REPLICA_PASSWORD,
                "read_replicas[0].password");
        // The datasource password does not stand in for the replica's own.
        assertSecretRequired(replicasCommand("primary-typed-again",
                        new ReplicaEndpointInput(id, "jdbc:postgresql://other/appdb", "ua", null)),
                DatasourceSecretRequiredException.Secret.REPLICA_PASSWORD,
                "read_replicas[0].password");
    }

    @Test
    void updateKeepsAReplicasStoredPasswordWhenItsUrlIsUnchanged() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica-a/appdb", "ua", "ENC(a)");
        var id = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, replicasCommand(null,
                new ReplicaEndpointInput(id, " jdbc:postgresql://replica-a/appdb ", "renamed", null)));

        assertThat(entity.getReadReplicas().get(0).getPasswordEncrypted()).isEqualTo("ENC(a)");
        assertThat(entity.getReadReplicas().get(0).getUsername()).isEqualTo("renamed");
    }

    @Test
    void updateRefusesAReplicaThatWouldTakeTheDatasourcePasswordToANewUrl() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica-a/appdb", "ua", "ENC(a)");
        addReplica(entity, "jdbc:postgresql://fallback/appdb", null, null);
        var own = entity.getReadReplicas().get(0).getId();
        var fallback = entity.getReadReplicas().get(1).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var keepOwn = new ReplicaEndpointInput(own, "jdbc:postgresql://replica-a/appdb", "ua", null);
        var keepFallback = new ReplicaEndpointInput(fallback, "jdbc:postgresql://fallback/appdb",
                null, null);
        var primaryPassword = DatasourceSecretRequiredException.Secret.REPLICA_PRIMARY_PASSWORD;

        // A new endpoint with no password of its own.
        assertSecretRequired(replicasCommand(null, keepOwn, keepFallback,
                        new ReplicaEndpointInput(null, "jdbc:postgresql://other/appdb", null, null)),
                primaryPassword, "read_replicas[2].password");
        // An endpoint that used the datasource password, moved.
        assertSecretRequired(replicasCommand(null, keepOwn,
                        new ReplicaEndpointInput(fallback, "jdbc:postgresql://other/appdb", null, null)),
                primaryPassword, "read_replicas[1].password");
        // An endpoint whose own password is cleared, so it starts using the datasource password.
        assertSecretRequired(replicasCommand(null,
                        new ReplicaEndpointInput(own, "jdbc:postgresql://replica-a/appdb", "ua", ""),
                        keepFallback),
                primaryPassword, "read_replicas[0].password");
    }

    @Test
    void updateAcceptsAReplicaOnTheDatasourcePasswordWhenThatPasswordComesWithIt() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(encryptionService.encrypt("typed-again")).thenReturn("ENC(typed-again)");

        service.update(datasourceId, orgId, replicasCommand("typed-again",
                new ReplicaEndpointInput(null, "jdbc:postgresql://other/appdb", null, null)));

        assertThat(entity.getReadReplicas()).hasSize(1);
        assertThat(entity.getReadReplicas().get(0).getPasswordEncrypted()).isNull();
    }

    @Test
    void updateLeavesAReplicaAlreadyOnTheDatasourcePasswordAlone() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://fallback/appdb", null, null);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        // Sent back without its id, as the single-replica form of the request does.
        service.update(datasourceId, orgId, replicasCommand(null,
                new ReplicaEndpointInput(null, "jdbc:postgresql://fallback/appdb", "ru", null)));

        assertThat(entity.getReadReplicas()).hasSize(1);
        assertThat(entity.getReadReplicas().get(0).getUsername()).isEqualTo("ru");
    }

    @Test
    void updateAllowsAPasswordlessReplicaWhenTheDatasourceStoresNoPassword() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setPasswordEncrypted(null);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, replicasCommand(null,
                new ReplicaEndpointInput(null, "jdbc:postgresql://other/appdb", null, null)));

        assertThat(entity.getReadReplicas()).hasSize(1);
    }

    // #1520 — credentials in connection URLs.
    @Test
    void createRefusesACredentialInTheUrlOverrideBeforeTouchingTheDriver() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Graph"))
                .thenReturn(false);
        var command = new CreateDatasourceCommand(orgId, "Graph", DbType.NEO4J,
                null, null, "neo4j", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, null,
                "neo4j+s://svc:url-secret@graph.example.com", null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(DatasourceUrlCredentialsException.class)
                .satisfies(ex -> assertThat(((DatasourceUrlCredentialsException) ex).field())
                        .isEqualTo("jdbc_url_override"));
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createRefusesACredentialInAReadReplicaUrl() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, null, null,
                List.of(new ReplicaEndpointInput(null, "jdbc:postgresql://r/appdb", null, null),
                        new ReplicaEndpointInput(null,
                                "jdbc:postgresql://r2/appdb;password=url-secret", null, null)),
                null, null, null, null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(DatasourceUrlCredentialsException.class)
                .satisfies(ex -> assertThat(((DatasourceUrlCredentialsException) ex).field())
                        .isEqualTo("read_replicas[1].jdbc_url"));
    }

    @Test
    void updateKeepsAStoredOverrideEchoedInMaskedForm() {
        var entity = buildDatasource(datasourceId, orgId, "Graph");
        entity.setDbType(DbType.NEO4J);
        entity.setJdbcUrlOverride("neo4j+s://svc:url-secret@graph.example.com");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, "neo4j+s://svc:<redacted>@graph.example.com",
                (List<ReplicaEndpointInput>) null, null, null, null, null, null));

        assertThat(entity.getJdbcUrlOverride())
                .isEqualTo("neo4j+s://svc:url-secret@graph.example.com");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:teradata://h/DATABASE=d,USER=svc,PASSWORD=url-secret|jdbc:teradata://h/DATABASE=d,USER=svc,PASSWORD=<redacted>",
        "jdbc:db2://h:50000/SAMPLE:password=url-secret;user=svc;|jdbc:db2://h:50000/SAMPLE:password=<redacted>;user=svc;",
    })
    void updateKeepsAStoredUrlWithACredentialInThePathAndRefusesItAsNew(String stored,
                                                                        String masked) {
        var entity = buildDatasource(datasourceId, orgId, "Warehouse");
        entity.setDbType(DbType.CUSTOM);
        entity.setCustomDriver(sampleCustomDriverEntity(UUID.randomUUID(),
                entity.getOrganization(), DbType.CUSTOM));
        entity.setHost(null);
        entity.setPort(null);
        entity.setDatabaseName(null);
        entity.setJdbcUrlOverride(stored);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, updateOverride(masked));
        assertThat(entity.getJdbcUrlOverride()).isEqualTo(stored);

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                updateOverride(stored.replace("url-secret", "other"))))
                .isInstanceOf(DatasourceUrlCredentialsException.class);
        assertThat(entity.getJdbcUrlOverride()).isEqualTo(stored);
    }

    private static UpdateDatasourceCommand updateOverride(String url) {
        return new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, url,
                (List<ReplicaEndpointInput>) null, null, null, null, null, null);
    }

    @Test
    void updateRefusesANewCredentialInTheOverrideAndAcceptsACleanOne() {
        var entity = buildDatasource(datasourceId, orgId, "Graph");
        entity.setDbType(DbType.NEO4J);
        entity.setJdbcUrlOverride("neo4j+s://svc:url-secret@graph.example.com");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, "neo4j+s://svc:other@graph.example.com",
                (List<ReplicaEndpointInput>) null, null, null, null, null, null)))
                .isInstanceOf(DatasourceUrlCredentialsException.class);

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, "typed-again", null, null, null, null, null, null,
                null, null, null, null, "neo4j+s://graph.example.com",
                (List<ReplicaEndpointInput>) null, null, null, null, null, null));
        assertThat(entity.getJdbcUrlOverride()).isEqualTo("neo4j+s://graph.example.com");
    }

    @Test
    void updateKeepsAMaskedReplicaEchoAndRefusesNewReplicaCredentials() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica/appdb?password=url-secret", "ru", null);
        var replicaId = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null,
                List.of(new ReplicaEndpointInput(replicaId,
                        "jdbc:postgresql://replica/appdb?password=<redacted>", "ru", null)),
                null, null, null, null, null));
        assertThat(entity.getReadReplicas().get(0).getJdbcUrl())
                .isEqualTo("jdbc:postgresql://replica/appdb?password=url-secret");

        assertThatThrownBy(() -> service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null,
                List.of(new ReplicaEndpointInput(replicaId,
                                "jdbc:postgresql://replica/appdb?password=<redacted>", "ru", null),
                        new ReplicaEndpointInput(null,
                                "jdbc:postgresql://other/appdb?pwd=x", null, null)),
                null, null, null, null, null)))
                .isInstanceOf(DatasourceUrlCredentialsException.class)
                .satisfies(ex -> assertThat(((DatasourceUrlCredentialsException) ex).field())
                        .isEqualTo("read_replicas[1].jdbc_url"));
    }

    @Test
    void storedUrlForEchoSwapsInTheStoredUrlOnlyForTheMaskedEchoOfTheNamedReplica() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        var stored = "jdbc:postgresql://replica/appdb?password=url-secret";
        var masked = "jdbc:postgresql://replica/appdb?password=<redacted>";
        addReplica(entity, stored, "ru", null);
        var replicaId = entity.getReadReplicas().get(0).getId();

        assertThat(DatasourceAdminServiceImpl.storedUrlForEcho(entity, replicaId, masked))
                .isEqualTo(stored);
        assertThat(DatasourceAdminServiceImpl.storedUrlForEcho(entity, replicaId,
                "jdbc:postgresql://other/appdb")).isEqualTo("jdbc:postgresql://other/appdb");
        assertThat(DatasourceAdminServiceImpl.storedUrlForEcho(entity, UUID.randomUUID(), masked))
                .isEqualTo(masked);
        assertThat(DatasourceAdminServiceImpl.storedUrlForEcho(entity, null, masked))
                .isEqualTo(masked);
        assertThat(DatasourceAdminServiceImpl.storedUrlForEcho(entity, replicaId, null)).isNull();
    }

    @Test
    void updateReplicaEmptyPasswordClearsStoredSecret() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica/appdb", "ru", "ENC(rpw)");
        var replicaId = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        // The endpoint starts using the datasource password, so that password comes with it.
        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, "typed-again", null, null, null, null, null, null,
                null, null, null, null, null,
                List.of(new ReplicaEndpointInput(replicaId,
                        "jdbc:postgresql://replica/appdb", "ru", "")),
                null, null, null, null, null));

        assertThat(entity.getReadReplicas().get(0).getPasswordEncrypted()).isNull();
    }

    @Test
    void updateCacheSettingsPublishesCacheConfigChangedWithoutPoolEviction() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, true, 120));

        assertThat(entity.isResultCacheEnabled()).isTrue();
        assertThat(entity.getResultCacheTtlSeconds()).isEqualTo(120);
        verify(eventPublisher).publishEvent(new DatasourceCacheConfigChangedEvent(datasourceId));
        verify(eventPublisher, never()).publishEvent(any(DatasourceConfigChangedEvent.class));
    }

    @Test
    void testReplicaWithBlankUrlThrowsDatasourceConnectionTestException() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(messageSource.getMessage(eq("error.replica_not_configured"), any(), any()))
                .thenReturn("not configured");

        assertThatThrownBy(() -> service.testReplica(datasourceId, orgId,
                new com.bablsoft.accessflow.core.api.TestReplicaCommand("", "u", "pw")))
                .isInstanceOf(com.bablsoft.accessflow.core.api.DatasourceConnectionTestException.class);
    }

    @Test
    void testReplicaWithoutPasswordAndNoPersistedThrowsDatasourceConnectionTestException() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        // No persisted replica password.
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(messageSource.getMessage(eq("error.replica_not_configured"), any(), any()))
                .thenReturn("not configured");

        assertThatThrownBy(() -> service.testReplica(datasourceId, orgId,
                new com.bablsoft.accessflow.core.api.TestReplicaCommand(
                        "jdbc:postgresql://r/db", "u", null)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.DatasourceConnectionTestException.class);
    }

    @Test
    void testReplicaWithReplicaIdButNoStoredSecretThrowsDatasourceConnectionTestException() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica/appdb", "ru", null);
        var replicaId = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(messageSource.getMessage(eq("error.replica_not_configured"), any(), any()))
                .thenReturn("not configured");

        assertThatThrownBy(() -> service.testReplica(datasourceId, orgId,
                new com.bablsoft.accessflow.core.api.TestReplicaCommand(
                        "jdbc:postgresql://replica/appdb", "ru", null, replicaId)))
                .isInstanceOf(com.bablsoft.accessflow.core.api.DatasourceConnectionTestException.class);
    }

    @Test
    void testReplicaNeverSendsTheStoredPasswordToAChangedUrl() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica:5432/appdb", "ru", "ENC(stored)");
        var replicaId = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        for (var changed : List.of("jdbc:postgresql://attacker.example:5432/appdb",
                "jdbc:postgresql://replica:5433/appdb",
                "jdbc:postgresql://replica:5432/appdb?socksProxyHost=attacker.example")) {
            assertThatThrownBy(() -> service.testReplica(datasourceId, orgId,
                    new com.bablsoft.accessflow.core.api.TestReplicaCommand(changed, "ru", null, replicaId)))
                    .isInstanceOf(com.bablsoft.accessflow.core.api.ReplicaPasswordRequiredException.class);
        }

        verify(secretResolutionService, never()).resolve(any(), any(), any());
        verify(driverCatalog, never()).resolve(any());
    }

    @Test
    void testReplicaUsesTheStoredPasswordForTheStoredUrl() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica:5432/appdb", "ru", "ENC(stored)");
        var replicaId = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(secretResolutionService.resolve("ENC(stored)", datasourceId, orgId))
                .thenThrow(new IllegalStateException("resolved"));

        // Whitespace around the URL does not change the target.
        assertThatThrownBy(() -> service.testReplica(datasourceId, orgId,
                new com.bablsoft.accessflow.core.api.TestReplicaCommand(
                        " jdbc:postgresql://replica:5432/appdb ", "other-user", null, replicaId)))
                .isInstanceOf(IllegalStateException.class).hasMessage("resolved");
    }

    @Test
    void testReplicaWithASubmittedPasswordMayTargetAnyUrl() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        addReplica(entity, "jdbc:postgresql://replica:5432/appdb", "ru", "ENC(stored)");
        var replicaId = entity.getReadReplicas().get(0).getId();
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(driverCatalog.resolve(any())).thenThrow(new IllegalStateException("driver"));

        assertThatThrownBy(() -> service.testReplica(datasourceId, orgId,
                new com.bablsoft.accessflow.core.api.TestReplicaCommand(
                        "jdbc:postgresql://other:5432/appdb", "ru", "typed", replicaId)))
                .isInstanceOf(IllegalStateException.class).hasMessage("driver");

        verify(secretResolutionService, never()).resolve(any(), any(), any());
    }

    @Test
    void updatePublishesDeactivatedWhenActiveFlipsToFalse() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId, new UpdateDatasourceCommand(
                null, "new-host", null, null, null, "typed-again", null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, false));

        verify(eventPublisher).publishEvent(new DatasourceDeactivatedEvent(datasourceId));
        verify(eventPublisher, never()).publishEvent(any(DatasourceConfigChangedEvent.class));
    }

    @Test
    void getForUserWithoutPermissionThrowsNotFound() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(datasourceRepository.existsVisibleToUser(eq(datasourceId), eq(userId), any()))
                .thenReturn(false);

        assertThatThrownBy(() -> service.getForUser(datasourceId, orgId, userId))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void getForUserWithPermissionReturnsView() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(datasourceRepository.existsVisibleToUser(eq(datasourceId), eq(userId), any()))
                .thenReturn(true);

        var view = service.getForUser(datasourceId, orgId, userId);

        assertThat(view.id()).isEqualTo(datasourceId);
    }

    @Test
    void isVisibleToUserAnswersTheSamePredicateWithoutThrowing() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(datasourceRepository.existsVisibleToUser(eq(datasourceId), eq(userId), any()))
                .thenReturn(true);

        assertThat(service.isVisibleToUser(datasourceId, orgId, userId)).isTrue();
    }

    @Test
    void isVisibleToUserIsFalseWithoutAGrant() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(datasourceRepository.existsVisibleToUser(eq(datasourceId), eq(userId), any()))
                .thenReturn(false);

        assertThat(service.isVisibleToUser(datasourceId, orgId, userId)).isFalse();
    }

    @Test
    void isVisibleToUserIsFalseForAnotherOrganizationOrAMissingDatasource() {
        var entity = buildDatasource(datasourceId, UUID.randomUUID(), "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        assertThat(service.isVisibleToUser(datasourceId, orgId, userId)).isFalse();

        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.empty());
        assertThat(service.isVisibleToUser(datasourceId, orgId, userId)).isFalse();
    }

    @Test
    void grantPermissionRejectsUserFromDifferentOrg() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var otherOrg = new OrganizationEntity();
        otherOrg.setId(otherOrgId);
        var user = new UserEntity();
        user.setId(userId);
        user.setOrganization(otherOrg);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        var command = new CreatePermissionCommand(userId, true, false, false, false, null, null, null,
                null, null, null, null, null, List.of(), null, null);
        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId, command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
    }

    @Test
    void grantPermissionRejectsUnknownUser() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        var command = new CreatePermissionCommand(userId, true, false, false, false, null, null, null,
                null, null, null, null, null, List.of(), null, null);
        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId, command))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
    }

    @Test
    void grantPermissionRejectsDuplicate() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var org = new OrganizationEntity();
        org.setId(orgId);
        var user = new UserEntity();
        user.setId(userId);
        user.setOrganization(org);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(permissionRepository.existsByUser_IdAndDatasource_Id(userId, datasourceId))
                .thenReturn(true);

        var command = new CreatePermissionCommand(userId, true, false, false, false, null, null, null,
                null, null, null, null, null, List.of(), null, null);
        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId, command))
                .isInstanceOf(DatasourcePermissionAlreadyExistsException.class);
    }

    @Test
    void grantPermissionPersistsAndReturnsView() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var org = new OrganizationEntity();
        org.setId(orgId);
        var user = new UserEntity();
        user.setId(userId);
        user.setEmail("alice@example.com");
        user.setDisplayName("Alice");
        user.setOrganization(org);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(permissionRepository.existsByUser_IdAndDatasource_Id(userId, datasourceId))
                .thenReturn(false);
        var grantedBy = new UserEntity();
        grantedBy.setId(adminId);
        when(userRepository.getReferenceById(adminId)).thenReturn(grantedBy);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture()))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreatePermissionCommand(userId, true, true, false, true, 500,
                null, List.of("public"), List.of("orders"), List.of("public.orders.ssn"), null, null, null, List.of(), null, null);
        var view = service.grantPermission(datasourceId, orgId, adminId, command);

        // An admin-created row has no originating JIT request (#969).
        assertThat(saved.getValue().getAccessGrantRequestId()).isNull();
        assertThat(view.userId()).isEqualTo(userId);
        assertThat(view.userEmail()).isEqualTo("alice@example.com");
        assertThat(view.canRead()).isTrue();
        assertThat(view.canWrite()).isTrue();
        assertThat(view.canDdl()).isFalse();
        assertThat(view.canBreakGlass()).isTrue();
        assertThat(view.allowedSchemas()).containsExactly("public");
        assertThat(view.allowedTables()).containsExactly("orders");
        assertThat(view.restrictedColumns()).containsExactly("public.orders.ssn");
        assertThat(view.rowLimitOverride()).isEqualTo(500);
        assertThat(view.createdBy()).isEqualTo(adminId);
    }

    @Test
    void grantPermissionStampsTheOriginatingAccessRequest() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var org = new OrganizationEntity();
        org.setId(orgId);
        var user = new UserEntity();
        user.setId(userId);
        user.setOrganization(org);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(permissionRepository.existsByUser_IdAndDatasource_Id(userId, datasourceId))
                .thenReturn(false);
        var grantedBy = new UserEntity();
        grantedBy.setId(adminId);
        when(userRepository.getReferenceById(adminId)).thenReturn(grantedBy);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture()))
                .thenAnswer(inv -> inv.getArgument(0));
        var accessGrantRequestId = UUID.randomUUID();

        service.grantPermission(datasourceId, orgId, adminId, new CreatePermissionCommand(userId,
                true, false, false, false, null, null, null, null, null, null, null, null,
                List.of(),
                Instant.now().plusSeconds(3600), accessGrantRequestId));

        assertThat(saved.getValue().getAccessGrantRequestId()).isEqualTo(accessGrantRequestId);
    }

    @Test
    void grantPermissionPersistsNormalizedDeniedColumns() {
        stubGrantableUser(DbType.POSTGRESQL);
        var grantedBy = new UserEntity();
        grantedBy.setId(adminId);
        when(userRepository.getReferenceById(adminId)).thenReturn(grantedBy);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantPermission(datasourceId, orgId, adminId, deniedCommand(
                List.of(" \"Public\".Customer.National_ID ", "orders.card", "orders.card")));

        assertThat(saved.getValue().getDeniedColumns())
                .containsExactly("public.customer.national_id", "orders.card");
        assertThat(view.deniedColumns()).containsExactly("public.customer.national_id", "orders.card");
    }

    @Test
    void grantPermissionStoresNoDeniedColumnsWhenAllBlank() {
        stubGrantableUser(DbType.POSTGRESQL);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        service.grantPermission(datasourceId, orgId, adminId, deniedCommand(List.of(" ")));

        assertThat(saved.getValue().getDeniedColumns()).isNull();
    }

    @Test
    void grantPermissionRejectsAnUnqualifiedDeniedColumn() {
        stubGrantableUser(DbType.POSTGRESQL);

        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId,
                deniedCommand(List.of("ssn"))))
                .isInstanceOf(IllegalDatasourcePermissionException.class);
        verify(permissionRepository, never()).save(any());
    }

    @Test
    void grantPermissionRejectsDeniedColumnsOnAnEngineManagedDatasource() {
        stubGrantableUser(DbType.MONGODB);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);

        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId,
                deniedCommand(List.of("customers.ssn"))))
                .isInstanceOf(com.bablsoft.accessflow.core.api.DeniedColumnsNotSupportedException.class)
                .satisfies(ex -> assertThat(((com.bablsoft.accessflow.core.api
                        .DeniedColumnsNotSupportedException) ex).dbType()).isEqualTo(DbType.MONGODB));
        verify(permissionRepository, never()).save(any());
    }

    @Test
    void grantPermissionPersistsNormalizedDeniedSchemasAndTables() {
        stubGrantableUser(DbType.POSTGRESQL);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantPermission(datasourceId, orgId, adminId,
                new CreatePermissionCommand(userId, true, false, false, false, null,
                        null, List.of("crm"), null, null, null, List.of(" \"HR\" ", "hr"),
                        List.of("CRM.Salary", "`crm`.`salary`", "bonus"), List.of(), null, null));

        assertThat(saved.getValue().getDeniedSchemas()).containsExactly("hr");
        assertThat(saved.getValue().getDeniedTables()).containsExactly("crm.salary", "bonus");
        assertThat(view.deniedSchemas()).containsExactly("hr");
        assertThat(view.deniedTables()).containsExactly("crm.salary", "bonus");
    }

    @Test
    void grantPermissionRefusesADeniedEntryThatCouldNeverMatch() {
        stubGrantableUser(DbType.POSTGRESQL);

        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId,
                new CreatePermissionCommand(userId, true, false, false, false, null, null, null, null,
                        null, null, List.of("analytics.hr"), null, List.of(), null, null)))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("denied_schemas");
        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId,
                new CreatePermissionCommand(userId, true, false, false, false, null, null, null, null,
                        null, null, null, List.of("sal*"), List.of(), null, null)))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("denied_tables");
        verify(permissionRepository, never()).save(any());
    }

    @Test
    void grantPermissionStoresNoDeniedSchemasOrTablesWhenEmptyOrBlank() {
        stubGrantableUser(DbType.POSTGRESQL);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantPermission(datasourceId, orgId, adminId,
                new CreatePermissionCommand(userId, true, false, false, false, null, null, null, null,
                        null, null, List.of(), List.of(" "), List.of(), null, null));

        assertThat(saved.getValue().getDeniedSchemas()).isNull();
        assertThat(saved.getValue().getDeniedTables()).isNull();
        assertThat(view.deniedSchemas()).isNullOrEmpty();
        assertThat(view.deniedTables()).isNullOrEmpty();
    }

    @Test
    void grantPermissionPersistsDeniedShapesInDeclarationOrder() {
        stubGrantableUser(DbType.POSTGRESQL);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantPermission(datasourceId, orgId, adminId,
                shapesCommand(List.of(QueryShape.SUBQUERY, QueryShape.JOIN, QueryShape.JOIN)));

        assertThat(saved.getValue().getDeniedShapes()).containsExactly("JOIN", "SUBQUERY");
        assertThat(view.deniedShapes()).containsExactly(QueryShape.JOIN, QueryShape.SUBQUERY);
    }

    @Test
    void grantPermissionStoresNoDeniedShapesWhenEmpty() {
        stubGrantableUser(DbType.MONGODB);
        var saved = ArgumentCaptor.forClass(DatasourceUserPermissionEntity.class);
        when(permissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantPermission(datasourceId, orgId, adminId, shapesCommand(List.of()));

        assertThat(saved.getValue().getDeniedShapes()).isNull();
        assertThat(view.deniedShapes()).isEmpty();
    }

    @Test
    void grantPermissionRejectsDeniedShapesOnAnEngineManagedDatasource() {
        stubGrantableUser(DbType.MONGODB);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);

        assertThatThrownBy(() -> service.grantPermission(datasourceId, orgId, adminId,
                shapesCommand(List.of(QueryShape.JOIN))))
                .isInstanceOf(DeniedShapesNotSupportedException.class)
                .satisfies(ex -> assertThat(((DeniedShapesNotSupportedException) ex).dbType())
                        .isEqualTo(DbType.MONGODB));
        verify(permissionRepository, never()).save(any());
    }

    private CreatePermissionCommand shapesCommand(List<QueryShape> deniedShapes) {
        return new CreatePermissionCommand(userId, true, false, false, false, null, null, null, null,
                null, null, null, null, deniedShapes, null, null);
    }

    private void stubGrantableUser(DbType dbType) {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setDbType(dbType);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var org = new OrganizationEntity();
        org.setId(orgId);
        var user = new UserEntity();
        user.setId(userId);
        user.setOrganization(org);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(permissionRepository.existsByUser_IdAndDatasource_Id(userId, datasourceId))
                .thenReturn(false);
    }

    private CreatePermissionCommand deniedCommand(List<String> deniedColumns) {
        return new CreatePermissionCommand(userId, true, false, false, false, null, null, null, null,
                null, deniedColumns, null, null, List.of(), null, null);
    }

    @Test
    void revokePermissionDeletesWhenFound() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var permId = UUID.randomUUID();
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(permId);
        permission.setDatasource(entity);
        when(permissionRepository.findById(permId)).thenReturn(Optional.of(permission));

        service.revokePermission(datasourceId, orgId, permId);

        verify(permissionRepository).delete(permission);
    }

    @Test
    void revokePermissionThrowsWhenMissing() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var permId = UUID.randomUUID();
        when(permissionRepository.findById(permId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.revokePermission(datasourceId, orgId, permId))
                .isInstanceOf(DatasourcePermissionNotFoundException.class);
    }

    @Test
    void revokePermissionIfPresentDeletesWhenFound() {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(buildDatasource(datasourceId, orgId, "Prod"));
        when(permissionRepository.findById(permission.getId())).thenReturn(Optional.of(permission));

        assertThat(service.revokePermissionIfPresent(datasourceId, orgId, permission.getId()))
                .isTrue();

        verify(permissionRepository).delete(permission);
    }

    @Test
    void revokePermissionIfPresentAnswersFalseWhenMissing() {
        var permId = UUID.randomUUID();
        when(permissionRepository.findById(permId)).thenReturn(Optional.empty());

        assertThat(service.revokePermissionIfPresent(datasourceId, orgId, permId)).isFalse();

        verify(permissionRepository, never()).delete(any());
    }

    @Test
    void revokePermissionIfPresentIgnoresAnotherDatasourceOrOrganization() {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(buildDatasource(datasourceId, orgId, "Prod"));
        when(permissionRepository.findById(permission.getId())).thenReturn(Optional.of(permission));

        assertThat(service.revokePermissionIfPresent(UUID.randomUUID(), orgId, permission.getId()))
                .isFalse();
        assertThat(service.revokePermissionIfPresent(datasourceId, UUID.randomUUID(),
                permission.getId())).isFalse();

        verify(permissionRepository, never()).delete(any());
    }

    @Test
    void revokePermissionThrowsWhenPermissionBelongsToOtherDatasource() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        var otherDatasource = buildDatasource(UUID.randomUUID(), orgId, "Other");
        var permission = new DatasourceUserPermissionEntity();
        var permId = UUID.randomUUID();
        permission.setId(permId);
        permission.setDatasource(otherDatasource);
        when(permissionRepository.findById(permId)).thenReturn(Optional.of(permission));

        assertThatThrownBy(() -> service.revokePermission(datasourceId, orgId, permId))
                .isInstanceOf(DatasourcePermissionNotFoundException.class);
    }

    @Test
    void grantGroupPermissionPersistsAndReturnsView() {
        var groupId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 4, java.time.Instant.now(), java.time.Instant.now()));
        when(groupPermissionRepository.existsByGroup_IdAndDatasource_Id(groupId, datasourceId))
                .thenReturn(false);
        var group = new com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity();
        group.setId(groupId);
        group.setName("Analysts");
        when(userGroupRepository.getReferenceById(groupId)).thenReturn(group);
        var grantedBy = new UserEntity();
        grantedBy.setId(adminId);
        when(userRepository.getReferenceById(adminId)).thenReturn(grantedBy);
        when(groupMembershipRepository.countByGroup_Id(groupId)).thenReturn(4L);
        when(groupPermissionRepository.save(any(
                com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand(
                groupId, true, true, false, false, null, null, List.of("public"), null, null, null, null, null, List.of(), null);
        var view = service.grantGroupPermission(datasourceId, orgId, adminId, command);

        assertThat(view.groupId()).isEqualTo(groupId);
        assertThat(view.groupName()).isEqualTo("Analysts");
        assertThat(view.memberCount()).isEqualTo(4);
        assertThat(view.canRead()).isTrue();
        assertThat(view.canWrite()).isTrue();
        assertThat(view.allowedSchemas()).containsExactly("public");
        assertThat(view.createdBy()).isEqualTo(adminId);
    }

    @Test
    void grantGroupPermissionPersistsNormalizedDeniedSchemasAndTables() {
        var groupId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 4, java.time.Instant.now(), java.time.Instant.now()));
        when(groupPermissionRepository.existsByGroup_IdAndDatasource_Id(groupId, datasourceId))
                .thenReturn(false);
        var group = new com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity();
        group.setId(groupId);
        group.setName("Analysts");
        when(userGroupRepository.getReferenceById(groupId)).thenReturn(group);
        var saved = ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity.class);
        when(groupPermissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantGroupPermission(datasourceId, orgId, adminId,
                new com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand(
                        groupId, true, false, false, false, null, null, null, null, null, null,
                        List.of("Audit"), List.of("CRM.Salary", " "), List.of(), null));

        assertThat(saved.getValue().getDeniedSchemas()).containsExactly("audit");
        assertThat(saved.getValue().getDeniedTables()).containsExactly("crm.salary");
        assertThat(view.deniedSchemas()).containsExactly("audit");
        assertThat(view.deniedTables()).containsExactly("crm.salary");
    }

    @Test
    void grantGroupPermissionPersistsDeniedShapesAndRefusesThemOnAnEngineManagedDatasource() {
        var groupId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 4, java.time.Instant.now(), java.time.Instant.now()));
        when(groupPermissionRepository.existsByGroup_IdAndDatasource_Id(groupId, datasourceId))
                .thenReturn(false);
        var group = new com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity();
        group.setId(groupId);
        when(userGroupRepository.getReferenceById(groupId)).thenReturn(group);
        var saved = ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity.class);
        when(groupPermissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));
        var command = new com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand(
                groupId, true, false, false, false, null, null, null, null, null, null, null, null,
                List.of(QueryShape.HAVING, QueryShape.GROUP_BY), null);

        var view = service.grantGroupPermission(datasourceId, orgId, adminId, command);

        assertThat(saved.getValue().getDeniedShapes()).containsExactly("GROUP_BY", "HAVING");
        assertThat(view.deniedShapes()).containsExactly(QueryShape.GROUP_BY, QueryShape.HAVING);

        entity.setDbType(DbType.REDIS);
        when(engineCatalog.isEngineManaged(DbType.REDIS)).thenReturn(true);
        assertThatThrownBy(() -> service.grantGroupPermission(datasourceId, orgId, adminId, command))
                .isInstanceOf(DeniedShapesNotSupportedException.class);
    }

    @Test
    void grantGroupPermissionStoresNoDeniedSchemasOrTablesWhenAbsent() {
        var groupId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 4, java.time.Instant.now(), java.time.Instant.now()));
        when(groupPermissionRepository.existsByGroup_IdAndDatasource_Id(groupId, datasourceId))
                .thenReturn(false);
        var group = new com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity();
        group.setId(groupId);
        when(userGroupRepository.getReferenceById(groupId)).thenReturn(group);
        var saved = ArgumentCaptor.forClass(
                com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity.class);
        when(groupPermissionRepository.save(saved.capture())).thenAnswer(inv -> inv.getArgument(0));

        var view = service.grantGroupPermission(datasourceId, orgId, adminId,
                new com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand(
                        groupId, true, false, false, false, null, null, null, null, null, null,
                        List.of(), null, List.of(), null));

        assertThat(saved.getValue().getDeniedSchemas()).isNull();
        assertThat(saved.getValue().getDeniedTables()).isNull();
        assertThat(view.deniedSchemas()).isNullOrEmpty();
        assertThat(view.deniedTables()).isNullOrEmpty();
    }

    @Test
    void grantGroupPermissionRejectsDuplicate() {
        var groupId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId)).thenReturn(new com.bablsoft.accessflow.core.api.UserGroupView(
                groupId, orgId, "Analysts", null, 4, java.time.Instant.now(), java.time.Instant.now()));
        when(groupPermissionRepository.existsByGroup_IdAndDatasource_Id(groupId, datasourceId))
                .thenReturn(true);

        var command = new com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand(
                groupId, true, false, false, false, null, null, null, null, null, null, null, null, List.of(), null);
        assertThatThrownBy(() -> service.grantGroupPermission(datasourceId, orgId, adminId, command))
                .isInstanceOf(com.bablsoft.accessflow.core.api.DatasourceGroupPermissionAlreadyExistsException.class);
    }

    @Test
    void grantGroupPermissionRejectsUnknownGroup() {
        var groupId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(userGroupService.getGroup(groupId, orgId))
                .thenThrow(new com.bablsoft.accessflow.core.api.UserGroupNotFoundException(groupId));

        var command = new com.bablsoft.accessflow.core.api.CreateDatasourceGroupPermissionCommand(
                groupId, true, false, false, false, null, null, null, null, null, null, null, null, List.of(), null);
        assertThatThrownBy(() -> service.grantGroupPermission(datasourceId, orgId, adminId, command))
                .isInstanceOf(com.bablsoft.accessflow.core.api.UserGroupNotFoundException.class);
    }

    @Test
    void listGroupPermissionsReturnsViews() {
        var groupId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var group = new com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity();
        group.setId(groupId);
        group.setName("Analysts");
        var perm = new com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity();
        perm.setId(UUID.randomUUID());
        perm.setDatasource(entity);
        perm.setGroup(group);
        perm.setCanRead(true);
        when(groupPermissionRepository.findAllByDatasource_Id(datasourceId)).thenReturn(List.of(perm));
        when(groupMembershipRepository.countByGroup_Id(groupId)).thenReturn(2L);

        var views = service.listGroupPermissions(datasourceId, orgId);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).groupName()).isEqualTo("Analysts");
        assertThat(views.get(0).memberCount()).isEqualTo(2);
    }

    @Test
    void revokeGroupPermissionDeletesWhenFound() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var permId = UUID.randomUUID();
        var perm = new com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity();
        perm.setId(permId);
        perm.setDatasource(entity);
        when(groupPermissionRepository.findById(permId)).thenReturn(Optional.of(perm));

        service.revokeGroupPermission(datasourceId, orgId, permId);

        verify(groupPermissionRepository).delete(perm);
    }

    @Test
    void revokeGroupPermissionThrowsWhenMissing() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var permId = UUID.randomUUID();
        when(groupPermissionRepository.findById(permId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.revokeGroupPermission(datasourceId, orgId, permId))
                .isInstanceOf(DatasourcePermissionNotFoundException.class);
    }

    @Test
    void getForAdminReturnsViewWhenInOrg() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        var view = service.getForAdmin(datasourceId, orgId);

        assertThat(view.id()).isEqualTo(datasourceId);
        assertThat(view.organizationId()).isEqualTo(orgId);
    }

    @Test
    void getForAdminThrowsWhenInOtherOrg() {
        var entity = buildDatasource(datasourceId, otherOrgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.getForAdmin(datasourceId, orgId))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void getForAdminThrowsWhenNotFound() {
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getForAdmin(datasourceId, orgId))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void createMongoDatasourceResolvesEnginePluginBeforePersisting() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Docs"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);

        var command = new CreateDatasourceCommand(orgId, "Docs", DbType.MONGODB,
                "mongo.example.com", 27017, "appdb", "svc", "pw",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null);
        service.create(command);

        var inOrder = inOrder(engineCatalog, datasourceRepository);
        inOrder.verify(engineCatalog).engineFor(DbType.MONGODB);
        inOrder.verify(datasourceRepository).save(any(DatasourceEntity.class));
        verify(driverCatalog, never()).resolve(any());
    }

    @Test
    void createMongoDatasourcePropagatesEngineResolutionFailureAndDoesNotPersist() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Docs"))
                .thenReturn(false);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenThrow(new DriverResolutionException(
                DbType.MONGODB, DriverResolutionException.Reason.OFFLINE_CACHE_MISS, "offline"));

        var command = new CreateDatasourceCommand(orgId, "Docs", DbType.MONGODB,
                "mongo.example.com", 27017, "appdb", "svc", "pw",
                SslMode.REQUIRE, null, null, null, null, null, false, null, null, null, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(DriverResolutionException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void testMongoDatasourceDelegatesToEngineFromCatalog() {
        var entity = buildDatasource(datasourceId, orgId, "Docs");
        entity.setDbType(DbType.MONGODB);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var engine = org.mockito.Mockito.mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        var expected = new com.bablsoft.accessflow.core.api.ConnectionTestResult(true, 5, "ok");
        when(engine.testConnection(any())).thenReturn(expected);

        var result = service.test(datasourceId, orgId);

        assertThat(result).isSameAs(expected);
        verify(engine).testConnection(any());
        verify(driverCatalog, never()).resolve(any());
    }

    @Test
    void introspectMongoDatasourceDelegatesToEngineFromCatalog() {
        var entity = buildDatasource(datasourceId, orgId, "Docs");
        entity.setDbType(DbType.MONGODB);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var engine = org.mockito.Mockito.mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        var schema = new com.bablsoft.accessflow.core.api.DatabaseSchemaView(java.util.List.of());
        when(engine.introspectSchema(any())).thenReturn(schema);

        var result = service.introspectSchema(datasourceId, orgId, UUID.randomUUID(), true);

        assertThat(result).isSameAs(schema);
        verify(driverCatalog, never()).resolve(any());
    }

    private com.bablsoft.accessflow.core.api.QueryEngine stubMongoEngine(String host) {
        var entity = buildDatasource(datasourceId, orgId, "Docs");
        entity.setDbType(DbType.MONGODB);
        entity.setHost(host);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var engine = org.mockito.Mockito.mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        return engine;
    }

    private static org.assertj.core.api.ThrowableAssertAlternative<
            com.bablsoft.accessflow.core.api.DatasourceConnectionTestException> assertConnectionFailure(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return org.assertj.core.api.Assertions.assertThatExceptionOfType(
                com.bablsoft.accessflow.core.api.DatasourceConnectionTestException.class)
                .isThrownBy(call);
    }

    @Test
    void anEngineFailureWithoutAReasonIsClassified() {
        var engine = stubMongoEngine("mongo.example.com");
        when(engine.testConnection(any())).thenThrow(
                new com.bablsoft.accessflow.core.api.DatasourceConnectionTestException(
                        "Connection refused"));

        assertConnectionFailure(() -> service.test(datasourceId, orgId))
                .matches(e -> e.reason() == com.bablsoft.accessflow.core.api.ConnectionFailureReason
                        .HOST_UNREACHABLE)
                .withMessage("Connection refused");
    }

    @Test
    void anEngineFailureForAnUnresolvableHostIsHostNotFound() {
        var engine = stubMongoEngine("nope.invalid");
        when(engine.testConnection(any())).thenThrow(
                new com.bablsoft.accessflow.core.api.DatasourceConnectionTestException(
                        "Search transport error"));

        assertConnectionFailure(() -> service.test(datasourceId, orgId))
                .matches(e -> e.reason() == com.bablsoft.accessflow.core.api.ConnectionFailureReason
                        .HOST_NOT_FOUND);
    }

    @Test
    void anEngineFailureThatAlreadyHasAReasonIsRethrownUntouched() {
        var engine = stubMongoEngine("mongo.example.com");
        var failure = new com.bablsoft.accessflow.core.api.DatasourceConnectionTestException(
                "Connection refused", com.bablsoft.accessflow.core.api.ConnectionFailureReason.SSL);
        when(engine.testConnection(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.test(datasourceId, orgId)).isSameAs(failure);
    }

    @Test
    void anEngineIntrospectionFailureIsClassified() {
        var engine = stubMongoEngine("mongo.example.com");
        when(engine.introspectSchema(any())).thenThrow(
                new com.bablsoft.accessflow.core.api.DatasourceConnectionTestException(
                        "Connection refused"));

        assertConnectionFailure(() -> service.introspectSchema(datasourceId, orgId, userId, true))
                .matches(e -> e.reason() == com.bablsoft.accessflow.core.api.ConnectionFailureReason
                        .HOST_UNREACHABLE);
    }

    private com.bablsoft.accessflow.core.api.QueryEngine stubMongoSchema(
            com.bablsoft.accessflow.core.api.DatabaseSchemaView schema) {
        var entity = buildDatasource(datasourceId, orgId, "Docs");
        entity.setDbType(DbType.MONGODB);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var engine = org.mockito.Mockito.mock(com.bablsoft.accessflow.core.api.QueryEngine.class);
        org.mockito.Mockito.lenient().when(engineCatalog.isEngineManaged(DbType.MONGODB))
                .thenReturn(true);
        org.mockito.Mockito.lenient().when(engineCatalog.engineFor(DbType.MONGODB))
                .thenReturn(engine);
        org.mockito.Mockito.lenient().when(engine.introspectSchema(any())).thenReturn(schema);
        return engine;
    }

    private static com.bablsoft.accessflow.core.api.DatabaseSchemaView fourTableSchema() {
        java.util.function.Function<String, com.bablsoft.accessflow.core.api.DatabaseSchemaView.Table>
                table = name -> new com.bablsoft.accessflow.core.api.DatabaseSchemaView.Table(name,
                        java.util.List.of(new com.bablsoft.accessflow.core.api.DatabaseSchemaView
                                .Column("id", "int", false, true)), java.util.List.of());
        return new com.bablsoft.accessflow.core.api.DatabaseSchemaView(java.util.List.of(
                new com.bablsoft.accessflow.core.api.DatabaseSchemaView.Schema("public",
                        java.util.List.of(table.apply("customer"), table.apply("service"),
                                table.apply("salary"), table.apply("employee")))));
    }

    private com.bablsoft.accessflow.core.api.DatasourceUserPermissionView permission(
            java.util.List<String> tables) {
        return new com.bablsoft.accessflow.core.api.DatasourceUserPermissionView(UUID.randomUUID(),
                userId, datasourceId, true, false, false, false, null, tables, null, null, List.of(), List.of(), List.of(), null,
                null);
    }

    @Test
    void introspectSchemaScopesARestrictedUserToTheirAllowedTables() {
        stubMongoSchema(fourTableSchema());
        when(datasourceRepository.existsVisibleToUser(eq(datasourceId), eq(userId), any()))
                .thenReturn(true);
        when(permissionLookupService.findFor(userId, datasourceId))
                .thenReturn(Optional.of(permission(java.util.List.of("customer", "service"))));

        var result = service.introspectSchema(datasourceId, orgId, userId, false);

        assertThat(result.schemas()).singleElement().satisfies(schema ->
                assertThat(schema.tables())
                        .extracting(com.bablsoft.accessflow.core.api.DatabaseSchemaView.Table::name)
                        .containsExactly("customer", "service"));
    }

    @Test
    void introspectSchemaForAnAdminIsUnfilteredAndSkipsThePermissionLookup() {
        var schema = fourTableSchema();
        stubMongoSchema(schema);

        var result = service.introspectSchema(datasourceId, orgId, userId, true);

        assertThat(result).isSameAs(schema);
        verify(permissionLookupService, never()).findFor(any(), any());
        verify(datasourceRepository, never()).existsVisibleToUser(any(), any(), any());
    }

    @Test
    void introspectSchemaWithoutAnEffectivePermissionIsNotFoundWithoutConnecting() {
        var engine = stubMongoSchema(fourTableSchema());
        when(datasourceRepository.existsVisibleToUser(eq(datasourceId), eq(userId), any()))
                .thenReturn(true);
        when(permissionLookupService.findFor(userId, datasourceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.introspectSchema(datasourceId, orgId, userId, false))
                .isInstanceOf(DatasourceNotFoundException.class);
        verify(engine, never()).introspectSchema(any());
    }

    @Test
    void introspectSchemaForAnInvisibleDatasourceIsNotFound() {
        stubMongoSchema(fourTableSchema());
        when(datasourceRepository.existsVisibleToUser(eq(datasourceId), eq(userId), any()))
                .thenReturn(false);

        assertThatThrownBy(() -> service.introspectSchema(datasourceId, orgId, userId, false))
                .isInstanceOf(DatasourceNotFoundException.class);
        verify(permissionLookupService, never()).findFor(any(), any());
    }

    @Test
    void introspectSchemaForSystemIsNeverFiltered() {
        var schema = fourTableSchema();
        stubMongoSchema(schema);

        var result = service.introspectSchemaForSystem(datasourceId, orgId);

        assertThat(result).isSameAs(schema);
        verify(permissionLookupService, never()).findFor(any(), any());
    }

    private DatasourceEntity buildDatasource(UUID id, UUID organizationId, String name) {
        var org = new OrganizationEntity();
        org.setId(organizationId);
        var entity = new DatasourceEntity();
        entity.setId(id);
        entity.setOrganization(org);
        entity.setName(name);
        entity.setDbType(DbType.POSTGRESQL);
        entity.setHost("db");
        entity.setPort(5432);
        entity.setDatabaseName("appdb");
        entity.setUsername("svc");
        entity.setPasswordEncrypted("ENC(secret)");
        entity.setSslMode(SslMode.DISABLE);
        entity.setConnectionPoolSize(10);
        entity.setMaxRowsPerQuery(1000);
        entity.setRequireReviewReads(false);
        entity.setRequireReviewWrites(true);
        entity.setAiAnalysisEnabled(false);
        entity.setActive(true);
        return entity;
    }

    private static void addReplica(DatasourceEntity entity, String jdbcUrl, String username,
                                   String passwordEncrypted) {
        var replica = new DatasourceReadReplicaEntity();
        replica.setId(UUID.randomUUID());
        replica.setDatasource(entity);
        replica.setJdbcUrl(jdbcUrl);
        replica.setUsername(username);
        replica.setPasswordEncrypted(passwordEncrypted);
        replica.setPosition(entity.getReadReplicas().size());
        entity.getReadReplicas().add(replica);
    }

    @Test
    void createWithAiEnabledButNoConfigThrows() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt(any())).thenReturn("ENC");

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, true, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(MissingAiConfigForDatasourceException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createWithValidAiConfigPersistsBinding() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        var aiConfigId = UUID.randomUUID();

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, true, aiConfigId, null, null, null, null, null, null, null);
        var view = service.create(command);

        assertThat(view.aiConfigId()).isEqualTo(aiConfigId);
        assertThat(view.aiAnalysisEnabled()).isTrue();
        verify(aiBindingPolicy).requireBindable(aiConfigId, orgId);
    }

    @Test
    void createRefusesAnAiConfigTheOrganizationMayNotBind() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt(any())).thenReturn("ENC");
        var aiConfigId = UUID.randomUUID();
        doThrow(new IllegalAiConfigBindingException(aiConfigId))
                .when(aiBindingPolicy).requireBindable(aiConfigId, orgId);

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, true, aiConfigId, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalAiConfigBindingException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createWithoutAnAiConfigDoesNotAskTheBindingPolicy() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service.create(new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, null, null, null, null, null));

        verifyNoInteractions(aiBindingPolicy);
    }

    @Test
    void updateBindsAnAiConfigTheOrganizationMayBind() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var aiConfigId = UUID.randomUUID();

        var view = service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        null, null, null, null, null, true, aiConfigId, null, null, null,
                        null, null, null, null));

        assertThat(view.aiConfigId()).isEqualTo(aiConfigId);
        assertThat(view.aiAnalysisEnabled()).isTrue();
        verify(aiBindingPolicy).requireBindable(aiConfigId, orgId);
    }

    @Test
    void updateRefusesAnAiConfigTheOrganizationMayNotBind() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var aiConfigId = UUID.randomUUID();
        doThrow(new IllegalAiConfigBindingException(aiConfigId))
                .when(aiBindingPolicy).requireBindable(aiConfigId, orgId);

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        null, null, null, null, null, true, aiConfigId, null, null, null,
                        null, null, null, null)))
                .isInstanceOf(IllegalAiConfigBindingException.class);
        assertThat(entity.getAiConfigId()).isNull();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void updateAsksTheBindingPolicyEvenForTheConfigAlreadyBound() {
        // A binding stored before the check existed is refused on the next save that names it.
        var aiConfigId = UUID.randomUUID();
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setAiAnalysisEnabled(true);
        entity.setAiConfigId(aiConfigId);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        doThrow(new IllegalAiConfigBindingException(aiConfigId))
                .when(aiBindingPolicy).requireBindable(aiConfigId, orgId);

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        null, null, null, null, null, null, aiConfigId, null, null, null,
                        null, null, null, null)))
                .isInstanceOf(IllegalAiConfigBindingException.class);
    }

    @Test
    void updateThatLeavesTheAiConfigAloneDoesNotAskTheBindingPolicy() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setAiAnalysisEnabled(true);
        entity.setAiConfigId(UUID.randomUUID());
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        25, null, null, null, null, null, null, null, null, null,
                        null, null, null, null));

        verifyNoInteractions(aiBindingPolicy);
    }

    @Test
    void updateClearingTheAiConfigDoesNotAskTheBindingPolicy() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setAiAnalysisEnabled(true);
        entity.setAiConfigId(UUID.randomUUID());
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        var view = service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        null, null, null, null, null, false, null, null, true, null,
                        null, null, null, null));

        assertThat(view.aiConfigId()).isNull();
        verifyNoInteractions(aiBindingPolicy);
    }

    @Test
    void createBindsAReviewPlanOfTheOrganization() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        var plan = reviewPlan(orgId);
        when(reviewPlanRepository.findById(plan.getId())).thenReturn(Optional.of(plan));

        var view = service.create(createCommandWithReviewPlan(plan.getId()));

        assertThat(view.reviewPlanId()).isEqualTo(plan.getId());
    }

    @Test
    void createRefusesAReviewPlanOfAnotherOrganization() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt(any())).thenReturn("ENC");
        var plan = reviewPlan(UUID.randomUUID());
        when(reviewPlanRepository.findById(plan.getId())).thenReturn(Optional.of(plan));

        assertThatThrownBy(() -> service.create(createCommandWithReviewPlan(plan.getId())))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createRefusesAnUnknownReviewPlan() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt(any())).thenReturn("ENC");
        var unknownId = UUID.randomUUID();
        when(reviewPlanRepository.findById(unknownId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(createCommandWithReviewPlan(unknownId)))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createWithoutAReviewPlanLooksNoneUp() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var view = service.create(createCommandWithReviewPlan(null));

        assertThat(view.reviewPlanId()).isNull();
        verifyNoInteractions(reviewPlanRepository);
    }

    @Test
    void updateBindsAReviewPlanOfTheOrganization() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var plan = reviewPlan(orgId);
        when(reviewPlanRepository.findById(plan.getId())).thenReturn(Optional.of(plan));

        var view = service.update(datasourceId, orgId, updateCommandWithReviewPlan(plan.getId()));

        assertThat(view.reviewPlanId()).isEqualTo(plan.getId());
        assertThat(entity.getReviewPlan()).isSameAs(plan);
    }

    @Test
    void updateRefusesAReviewPlanOfAnotherOrganizationAndKeepsTheBoundOne() {
        var bound = reviewPlan(orgId);
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setReviewPlan(bound);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var foreign = reviewPlan(UUID.randomUUID());
        when(reviewPlanRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                updateCommandWithReviewPlan(foreign.getId())))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        assertThat(entity.getReviewPlan()).isSameAs(bound);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void updateRefusesAnUnknownReviewPlan() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        var unknownId = UUID.randomUUID();
        when(reviewPlanRepository.findById(unknownId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                updateCommandWithReviewPlan(unknownId)))
                .isInstanceOf(ReviewPlanNotFoundException.class);
        assertThat(entity.getReviewPlan()).isNull();
    }

    @Test
    void updateChecksEvenTheReviewPlanAlreadyBound() {
        // Whatever is stored, a save that names a plan of another organization is refused.
        var foreign = reviewPlan(UUID.randomUUID());
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setReviewPlan(foreign);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));
        when(reviewPlanRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                updateCommandWithReviewPlan(foreign.getId())))
                .isInstanceOf(ReviewPlanNotFoundException.class);
    }

    @Test
    void updateThatLeavesTheReviewPlanAloneLooksNoneUp() {
        var bound = reviewPlan(orgId);
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setReviewPlan(bound);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        var view = service.update(datasourceId, orgId, updateCommandWithReviewPlan(null));

        assertThat(view.reviewPlanId()).isEqualTo(bound.getId());
        verifyNoInteractions(reviewPlanRepository);
    }

    private static ReviewPlanEntity reviewPlan(UUID organizationId) {
        var organization = new OrganizationEntity();
        organization.setId(organizationId);
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(organization);
        return plan;
    }

    private CreateDatasourceCommand createCommandWithReviewPlan(UUID reviewPlanId) {
        return new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, reviewPlanId, false, null, null, null, null, null, null,
                null, null);
    }

    private static UpdateDatasourceCommand updateCommandWithReviewPlan(UUID reviewPlanId) {
        return new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                null, null, null, null, reviewPlanId, null, null, null, null, null,
                null, null, null, null);
    }

    @Test
    void updateClearAiConfigUnbindsAndRequiresAiDisabled() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setAiAnalysisEnabled(true);
        entity.setAiConfigId(UUID.randomUUID());
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, null, true, null,
                        null, null, null, null)))
                .isInstanceOf(MissingAiConfigForDatasourceException.class);
    }

    @Test
    void createWithTextToSqlEnabledButNoConfigThrows() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt(any())).thenReturn("ENC");

        // ai_analysis disabled, but text-to-SQL enabled with no bound config -> rejected.
        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, true, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(MissingAiConfigForDatasourceException.class);
        verify(datasourceRepository, never()).save(any());
    }

    @Test
    void createWithTextToSqlEnabledAndConfigPersistsFlag() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        var aiConfigId = UUID.randomUUID();

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "db", 5432, "appdb", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, aiConfigId, true, null, null, null, null, null, null);
        var view = service.create(command);

        assertThat(view.textToSqlEnabled()).isTrue();
        assertThat(view.aiAnalysisEnabled()).isFalse();
        assertThat(view.aiConfigId()).isEqualTo(aiConfigId);
    }

    @Test
    void updateEnablingTextToSqlWithoutConfigThrows() {
        var entity = buildDatasource(datasourceId, orgId, "Prod");
        entity.setAiAnalysisEnabled(false);
        entity.setAiConfigId(null);
        when(datasourceRepository.findById(datasourceId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.update(datasourceId, orgId,
                new UpdateDatasourceCommand(null, null, null, null, null, null, null,
                        null, null, null, null, null, null, null, true, null, null,
                        null, null, null, null)))
                .isInstanceOf(MissingAiConfigForDatasourceException.class);
    }


    @Test
    void probeSqlUsesFromDualForOracle() {
        assertThat(DatasourceAdminServiceImpl.probeSql(DbType.ORACLE)).isEqualTo("SELECT 1 FROM DUAL");
    }

    @Test
    void probeSqlUsesPlainSelectOneForOtherDbTypes() {
        assertThat(DatasourceAdminServiceImpl.probeSql(DbType.POSTGRESQL)).isEqualTo("SELECT 1");
        assertThat(DatasourceAdminServiceImpl.probeSql(DbType.MYSQL)).isEqualTo("SELECT 1");
        assertThat(DatasourceAdminServiceImpl.probeSql(DbType.MARIADB)).isEqualTo("SELECT 1");
        assertThat(DatasourceAdminServiceImpl.probeSql(DbType.MSSQL)).isEqualTo("SELECT 1");
    }

    @Test
    void createCustomDatasourcePersistsCustomDriverAndJdbcUrlOverride() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        var customDriverId = UUID.randomUUID();
        var customDriverEntity = sampleCustomDriverEntity(customDriverId, org, DbType.CUSTOM);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Snowflake"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(customJdbcDriverRepository.findByIdAndOrganization_Id(customDriverId, orgId))
                .thenReturn(Optional.of(customDriverEntity));
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateDatasourceCommand(orgId, "Snowflake", DbType.CUSTOM,
                null, null, null, "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, customDriverId, null,
                "jdbc:snowflake://acme.snowflakecomputing.com/?db=PROD",
                null, null, null);

        var view = service.create(command);

        assertThat(view.dbType()).isEqualTo(DbType.CUSTOM);
        assertThat(view.customDriverId()).isEqualTo(customDriverId);
        assertThat(view.jdbcUrlOverride()).startsWith("jdbc:snowflake://");
        assertThat(view.host()).isNull();
        // The bundled driver catalog must not be queried for a custom datasource.
        verify(driverCatalog, never()).resolve(any());
    }

    @Test
    void createCustomDatasourceRequiresCustomDriverId() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Snowflake"))
                .thenReturn(false);

        var command = new CreateDatasourceCommand(orgId, "Snowflake", DbType.CUSTOM,
                null, null, null, "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, null,
                "jdbc:snowflake://acme.snowflakecomputing.com/", null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("custom_driver_id");
    }

    @Test
    void createCustomDatasourceRequiresJdbcUrlOverride() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        var customDriverId = UUID.randomUUID();
        var customDriverEntity = sampleCustomDriverEntity(customDriverId, org, DbType.CUSTOM);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Snowflake"))
                .thenReturn(false);
        when(customJdbcDriverRepository.findByIdAndOrganization_Id(customDriverId, orgId))
                .thenReturn(Optional.of(customDriverEntity));

        var command = new CreateDatasourceCommand(orgId, "Snowflake", DbType.CUSTOM,
                null, null, null, "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, customDriverId, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("jdbc_url_override");
    }

    @Test
    void createCustomDatasourceRejectsHostPortDatabase() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        var customDriverId = UUID.randomUUID();
        var customDriverEntity = sampleCustomDriverEntity(customDriverId, org, DbType.CUSTOM);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Snowflake"))
                .thenReturn(false);
        when(customJdbcDriverRepository.findByIdAndOrganization_Id(customDriverId, orgId))
                .thenReturn(Optional.of(customDriverEntity));

        var command = new CreateDatasourceCommand(orgId, "Snowflake", DbType.CUSTOM,
                "host.example.com", 1234, null, "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, customDriverId, null,
                "jdbc:snowflake://x/", null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("must not set host/port");
    }

    @Test
    void createBundledDatasourceWithJdbcUrlOverrideIsRejected() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Bundled"))
                .thenReturn(false);

        var command = new CreateDatasourceCommand(orgId, "Bundled", DbType.POSTGRESQL,
                "h", 5432, "db", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, null,
                "jdbc:postgresql://h:5432/db", null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("jdbc_url_override is only allowed");
    }

    @Test
    void createBundledDatasourceWithMismatchedCustomDriverIsRejected() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        var customDriverId = UUID.randomUUID();
        var oracleDriver = sampleCustomDriverEntity(customDriverId, org, DbType.ORACLE);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        when(customJdbcDriverRepository.findByIdAndOrganization_Id(customDriverId, orgId))
                .thenReturn(Optional.of(oracleDriver));

        // PostgreSQL datasource binding to an Oracle-target uploaded driver — refused.
        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "h", 5432, "db", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, customDriverId, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("target_db_type");
    }

    @Test
    void createWithUnknownCustomDriverIdThrowsCustomDriverNotFound() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);
        var customDriverId = UUID.randomUUID();
        when(customJdbcDriverRepository.findByIdAndOrganization_Id(customDriverId, orgId))
                .thenReturn(Optional.empty());

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "h", 5432, "db", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, customDriverId, null, null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(com.bablsoft.accessflow.core.api.CustomDriverNotFoundException.class);
    }

    @Test
    void readForeignKeysParsesImportedKeysIntoForeignKeyRecords() throws Exception {
        var md = org.mockito.Mockito.mock(java.sql.DatabaseMetaData.class);
        var rs = org.mockito.Mockito.mock(java.sql.ResultSet.class);
        when(md.getImportedKeys(null, "public", "child")).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getString("PKTABLE_SCHEM")).thenReturn("public", "public");
        when(rs.getString("FKCOLUMN_NAME")).thenReturn("parent_id", "owner_id");
        when(rs.getString("PKTABLE_NAME")).thenReturn("parent", "users");
        when(rs.getString("PKCOLUMN_NAME")).thenReturn("id", "id");

        var result = invokeReadForeignKeys(md, "public", "child",
                java.util.Set.of("pg_catalog", "information_schema"));

        assertThat(result).hasSize(2);
        assertThat(result.get(0).fromColumn()).isEqualTo("parent_id");
        assertThat(result.get(0).toTable()).isEqualTo("parent");
        assertThat(result.get(0).toColumn()).isEqualTo("id");
        assertThat(result.get(1).fromColumn()).isEqualTo("owner_id");
        assertThat(result.get(1).toTable()).isEqualTo("users");
    }

    @Test
    void readForeignKeysSkipsRowsReferencingSystemSchemas() throws Exception {
        var md = org.mockito.Mockito.mock(java.sql.DatabaseMetaData.class);
        var rs = org.mockito.Mockito.mock(java.sql.ResultSet.class);
        when(md.getImportedKeys(null, "public", "child")).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getString("PKTABLE_SCHEM")).thenReturn("pg_catalog", "public");
        when(rs.getString("FKCOLUMN_NAME")).thenReturn("parent_id");
        when(rs.getString("PKTABLE_NAME")).thenReturn("parent");
        when(rs.getString("PKCOLUMN_NAME")).thenReturn("id");

        var result = invokeReadForeignKeys(md, "public", "child",
                java.util.Set.of("pg_catalog", "information_schema"));

        assertThat(result).hasSize(1);
        assertThat(result.get(0).fromColumn()).isEqualTo("parent_id");
    }

    @Test
    void readForeignKeysReturnsEmptyWhenDriverThrows() throws Exception {
        var md = org.mockito.Mockito.mock(java.sql.DatabaseMetaData.class);
        when(md.getImportedKeys(null, "public", "child"))
                .thenThrow(new java.sql.SQLFeatureNotSupportedException("not supported"));

        var result = invokeReadForeignKeys(md, "public", "child", java.util.Set.of());

        assertThat(result).isEmpty();
    }

    @Test
    void readForeignKeysSkipsRowsWithMissingColumnInformation() throws Exception {
        var md = org.mockito.Mockito.mock(java.sql.DatabaseMetaData.class);
        var rs = org.mockito.Mockito.mock(java.sql.ResultSet.class);
        when(md.getImportedKeys(null, "public", "child")).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getString("PKTABLE_SCHEM")).thenReturn("public", "public");
        when(rs.getString("FKCOLUMN_NAME")).thenReturn(null, "parent_id");
        when(rs.getString("PKTABLE_NAME")).thenReturn("parent", "parent");
        when(rs.getString("PKCOLUMN_NAME")).thenReturn("id", "id");

        var result = invokeReadForeignKeys(md, "public", "child", java.util.Set.of());

        assertThat(result).hasSize(1);
        assertThat(result.get(0).fromColumn()).isEqualTo("parent_id");
    }

    @SuppressWarnings("unchecked")
    private java.util.List<com.bablsoft.accessflow.core.api.DatabaseSchemaView.ForeignKey>
            invokeReadForeignKeys(java.sql.DatabaseMetaData md, String schema, String table,
                                  java.util.Set<String> systemSchemas) throws Exception {
        var method = DatasourceAdminServiceImpl.class.getDeclaredMethod(
                "readForeignKeys", java.sql.DatabaseMetaData.class, String.class, String.class,
                String.class, java.util.Set.class);
        method.setAccessible(true);
        return (java.util.List<com.bablsoft.accessflow.core.api.DatabaseSchemaView.ForeignKey>)
                method.invoke(service, md, null, schema, table, systemSchemas);
    }

    private com.bablsoft.accessflow.core.internal.persistence.entity.CustomJdbcDriverEntity
            sampleCustomDriverEntity(UUID id, OrganizationEntity org, DbType targetDbType) {
        var entity = new com.bablsoft.accessflow.core.internal.persistence.entity
                .CustomJdbcDriverEntity();
        entity.setId(id);
        entity.setOrganization(org);
        entity.setTargetDbType(targetDbType);
        entity.setVendorName("Acme");
        entity.setDriverClass("com.acme.JdbcDriver");
        entity.setJarFilename("acme.jar");
        entity.setJarSha256("a".repeat(64));
        entity.setJarSizeBytes(1024);
        entity.setStoragePath("custom/x.jar");
        return entity;
    }

    @Test
    void createConnectorDatasourceResolvesConnectorAndPersists() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Analytics"))
                .thenReturn(false);
        when(organizationRepository.getReferenceById(orgId)).thenReturn(org);
        when(encryptionService.encrypt("pw")).thenReturn("ENC(pw)");
        when(datasourceRepository.save(any(DatasourceEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        var command = new CreateDatasourceCommand(orgId, "Analytics", DbType.CUSTOM,
                "ch.example.com", 8123, "analytics", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, "clickhouse", null,
                null, null, null);

        var view = service.create(command);

        assertThat(view.dbType()).isEqualTo(DbType.CUSTOM);
        assertThat(view.connectorId()).isEqualTo("clickhouse");
        assertThat(view.host()).isEqualTo("ch.example.com");
        verify(driverCatalog).resolveConnector("clickhouse");
        verify(driverCatalog, never()).resolve(any());
    }

    @Test
    void createConnectorDatasourceRejectsBothConnectorAndCustomDriver() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        var customDriverId = UUID.randomUUID();
        var customDriverEntity = sampleCustomDriverEntity(customDriverId, org, DbType.CUSTOM);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Analytics"))
                .thenReturn(false);
        when(customJdbcDriverRepository.findByIdAndOrganization_Id(customDriverId, orgId))
                .thenReturn(Optional.of(customDriverEntity));

        var command = new CreateDatasourceCommand(orgId, "Analytics", DbType.CUSTOM,
                "ch.example.com", 8123, "analytics", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, customDriverId, "clickhouse",
                null, null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("exactly one");
    }

    @Test
    void createConnectorDatasourceRequiresHostPortDatabase() {
        var org = new OrganizationEntity();
        org.setId(orgId);
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Analytics"))
                .thenReturn(false);

        var command = new CreateDatasourceCommand(orgId, "Analytics", DbType.CUSTOM,
                null, 8123, "analytics", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, "clickhouse", null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("host is required");
    }

    @Test
    void createBundledDatasourceWithConnectorIdIsRejected() {
        when(datasourceRepository.existsByOrganization_IdAndNameIgnoreCase(orgId, "Prod"))
                .thenReturn(false);

        var command = new CreateDatasourceCommand(orgId, "Prod", DbType.POSTGRESQL,
                "h", 5432, "db", "svc", "pw", SslMode.DISABLE,
                null, null, null, null, null, false, null, null, null, "clickhouse", null,
                null, null, null);

        assertThatThrownBy(() -> service.create(command))
                .isInstanceOf(IllegalDatasourcePermissionException.class)
                .hasMessageContaining("connector_id is only allowed");
    }
}
