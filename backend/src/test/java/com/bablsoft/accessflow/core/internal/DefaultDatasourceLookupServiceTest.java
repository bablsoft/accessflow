package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DatasourceScope;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultDatasourceLookupServiceTest {

    @Mock DatasourceRepository datasourceRepository;
    @InjectMocks DefaultDatasourceLookupService service;

    private final UUID id = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();

    @Test
    void findByIdMapsAllConnectionFields() {
        var org = new OrganizationEntity();
        org.setId(organizationId);
        var entity = new DatasourceEntity();
        entity.setId(id);
        entity.setOrganization(org);
        entity.setDbType(DbType.POSTGRESQL);
        entity.setHost("h");
        entity.setPort(5432);
        entity.setDatabaseName("appdb");
        entity.setUsername("svc");
        entity.setPasswordEncrypted("ENC(secret)");
        entity.setPrivateKeyPassphraseEncrypted("ENC(hunter2)");
        entity.setSslMode(SslMode.REQUIRE);
        entity.setConnectionPoolSize(15);
        entity.setActive(true);
        when(datasourceRepository.findById(id)).thenReturn(Optional.of(entity));

        var result = service.findById(id);

        assertThat(result).isPresent();
        var descriptor = result.get();
        assertThat(descriptor.id()).isEqualTo(id);
        assertThat(descriptor.organizationId()).isEqualTo(organizationId);
        assertThat(descriptor.dbType()).isEqualTo(DbType.POSTGRESQL);
        assertThat(descriptor.host()).isEqualTo("h");
        assertThat(descriptor.port()).isEqualTo(5432);
        assertThat(descriptor.databaseName()).isEqualTo("appdb");
        assertThat(descriptor.username()).isEqualTo("svc");
        assertThat(descriptor.passwordEncrypted()).isEqualTo("ENC(secret)");
        // The only entity -> descriptor -> engine credential link the engine tests cannot reach.
        assertThat(descriptor.privateKeyPassphraseEncrypted()).isEqualTo("ENC(hunter2)");
        assertThat(descriptor.sslMode()).isEqualTo(SslMode.REQUIRE);
        assertThat(descriptor.connectionPoolSize()).isEqualTo(15);
        assertThat(descriptor.active()).isTrue();
    }

    @Test
    void findScopeCarriesOrganizationAndEnvironment() {
        when(datasourceRepository.findScopeById(id)).thenReturn(Optional.of(new DatasourceScope(
                id, organizationId, DatasourceEnvironment.STAGING)));

        assertThat(service.findScope(id)).contains(new DatasourceScope(
                id, organizationId, DatasourceEnvironment.STAGING));
        assertThat(service.findScope(null)).isEmpty();
    }

    @Test
    void findScopesByOrganizationListsEveryDatasource() {
        var other = UUID.randomUUID();
        when(datasourceRepository.findScopesByOrganizationId(organizationId)).thenReturn(List.of(
                new DatasourceScope(id, organizationId, null),
                new DatasourceScope(other, organizationId, DatasourceEnvironment.PRODUCTION)));

        assertThat(service.findScopesByOrganization(organizationId))
                .extracting(DatasourceScope::id, DatasourceScope::environment)
                .containsExactly(tuple(id, null),
                        tuple(other, DatasourceEnvironment.PRODUCTION));
    }

    @Test
    void findByIdReturnsEmptyWhenMissing() {
        when(datasourceRepository.findById(id)).thenReturn(Optional.empty());

        assertThat(service.findById(id)).isEmpty();
    }

    @Test
    void findRefReturnsIdAndName() {
        var org = new OrganizationEntity();
        org.setId(organizationId);
        var entity = new DatasourceEntity();
        entity.setId(id);
        entity.setOrganization(org);
        entity.setName("analytics");
        when(datasourceRepository.findById(id)).thenReturn(Optional.of(entity));

        var ref = service.findRef(id).orElseThrow();
        assertThat(ref.id()).isEqualTo(id);
        assertThat(ref.name()).isEqualTo("analytics");
    }

    @Test
    void findRefReturnsEmptyForNullId() {
        assertThat(service.findRef(null)).isEmpty();
    }

    @Test
    void findActiveRefsByOrganizationSortsByNameCaseInsensitive() {
        var org = new OrganizationEntity();
        org.setId(organizationId);
        var a = new DatasourceEntity();
        a.setId(UUID.randomUUID());
        a.setOrganization(org);
        a.setName("Zeta");
        var b = new DatasourceEntity();
        b.setId(UUID.randomUUID());
        b.setOrganization(org);
        b.setName("alpha");
        when(datasourceRepository.findAllByOrganization_IdAndActiveTrue(organizationId))
                .thenReturn(List.of(a, b));

        var refs = service.findActiveRefsByOrganization(organizationId);

        assertThat(refs).extracting(DatasourceRef::name)
                .containsExactly("alpha", "Zeta");
    }

    @Test
    void findActiveRefsByOrganizationReturnsEmptyForNull() {
        assertThat(service.findActiveRefsByOrganization(null)).isEmpty();
    }

    @Test
    void findByIdMapsCustomDriverIdAndJdbcUrlOverride() {
        var org = new OrganizationEntity();
        org.setId(organizationId);
        var customDriver = new com.bablsoft.accessflow.core.internal.persistence.entity
                .CustomJdbcDriverEntity();
        var customDriverId = UUID.randomUUID();
        customDriver.setId(customDriverId);
        customDriver.setOrganization(org);
        customDriver.setTargetDbType(DbType.CUSTOM);
        customDriver.setDriverClass("com.acme.JdbcDriver");
        customDriver.setVendorName("Acme");
        customDriver.setJarFilename("acme.jar");
        customDriver.setJarSha256("a".repeat(64));
        customDriver.setJarSizeBytes(1024);
        customDriver.setStoragePath("custom/x.jar");

        var entity = new DatasourceEntity();
        entity.setId(id);
        entity.setOrganization(org);
        entity.setDbType(DbType.CUSTOM);
        entity.setUsername("svc");
        entity.setPasswordEncrypted("ENC(secret)");
        entity.setSslMode(SslMode.DISABLE);
        entity.setConnectionPoolSize(5);
        entity.setActive(true);
        entity.setCustomDriver(customDriver);
        entity.setJdbcUrlOverride("jdbc:vendor://host/db");
        when(datasourceRepository.findById(id)).thenReturn(Optional.of(entity));

        var descriptor = service.findById(id).orElseThrow();

        assertThat(descriptor.customDriverId()).isEqualTo(customDriverId);
        assertThat(descriptor.jdbcUrlOverride()).isEqualTo("jdbc:vendor://host/db");
        assertThat(descriptor.host()).isNull();
        assertThat(descriptor.port()).isNull();
        assertThat(descriptor.databaseName()).isNull();
    }

    @Test
    void findRefsByAiConfigIdReturnsEmptyForNull() {
        assertThat(service.findRefsByAiConfigId(null, organizationId)).isEmpty();
        verifyNoInteractions(datasourceRepository);
    }

    /** "No references" lets a delete through, so a missing organization must not answer it. */
    @Test
    void findRefsByAiConfigIdRefusesAMissingOrganization() {
        assertThatNullPointerException()
                .isThrownBy(() -> service.findRefsByAiConfigId(UUID.randomUUID(), null));
        assertThatNullPointerException().isThrownBy(() -> service.findRefsByAiConfigId(null, null));
        verifyNoInteractions(datasourceRepository);
    }

    /** The organization goes into the query: a datasource of another one is never read. */
    @Test
    void findRefsByAiConfigIdMapsRefsOfTheOrganization() {
        var aiConfigId = UUID.randomUUID();
        var org = new OrganizationEntity();
        org.setId(organizationId);
        var entity = new DatasourceEntity();
        entity.setId(id);
        entity.setOrganization(org);
        entity.setName("metrics");
        when(datasourceRepository.findAllByOrganization_IdAndAiConfigId(organizationId, aiConfigId))
                .thenReturn(List.of(entity));

        var refs = service.findRefsByAiConfigId(aiConfigId, organizationId);

        assertThat(refs).containsExactly(new DatasourceRef(id, "metrics"));
    }

    @Test
    void countsByAiConfigIdsReturnsEmptyForEmptyInput() {
        assertThat(service.countsByAiConfigIds(Set.of(), organizationId)).isEmpty();
        assertThat(service.countsByAiConfigIds(null, organizationId)).isEmpty();
        verifyNoInteractions(datasourceRepository);
    }

    @Test
    void countsByAiConfigIdsRefusesAMissingOrganization() {
        assertThatNullPointerException()
                .isThrownBy(() -> service.countsByAiConfigIds(Set.of(UUID.randomUUID()), null));
        assertThatNullPointerException().isThrownBy(() -> service.countsByAiConfigIds(Set.of(), null));
        verifyNoInteractions(datasourceRepository);
    }

    /** The organization goes into the query: a datasource of another one is never counted. */
    @Test
    void countsByAiConfigIdsAggregatesRowsOfTheOrganization() {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        when(datasourceRepository.countByOrganizationIdAndAiConfigIdIn(organizationId, Set.of(a, b)))
                .thenReturn(List.of(new Object[]{a, 3L}, new Object[]{b, 1L}));

        var counts = service.countsByAiConfigIds(Set.of(a, b), organizationId);

        assertThat(counts).containsOnly(Map.entry(a, 3), Map.entry(b, 1));
    }

    @Test
    void findActiveAiAnalysisAiConfigIdsReturnsEmptyForNull() {
        assertThat(service.findActiveAiAnalysisAiConfigIdsByOrganization(null)).isEmpty();
    }

    @Test
    void findActiveAiAnalysisAiConfigIdsDelegatesToRepository() {
        var configId = UUID.randomUUID();
        when(datasourceRepository.findActiveAiAnalysisAiConfigIdsByOrganization(organizationId))
                .thenReturn(List.of(configId));

        assertThat(service.findActiveAiAnalysisAiConfigIdsByOrganization(organizationId))
                .containsExactly(configId);
    }

    @Test
    void findByCredentialReferenceMapsMatchesToDescriptors() {
        var org = new OrganizationEntity();
        org.setId(organizationId);
        var entity = new DatasourceEntity();
        entity.setId(id);
        entity.setOrganization(org);
        entity.setDbType(DbType.POSTGRESQL);
        entity.setUsername("svc");
        entity.setPasswordEncrypted("vault:secret/prod/db#password");
        entity.setSslMode(SslMode.REQUIRE);
        entity.setConnectionPoolSize(15);
        when(datasourceRepository.findAllByCredentialReference("vault:secret/prod/db#password"))
                .thenReturn(List.of(entity));

        var result = service.findByCredentialReference("vault:secret/prod/db#password");

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().id()).isEqualTo(id);
        assertThat(result.getFirst().organizationId()).isEqualTo(organizationId);
    }

    @Test
    void findByCredentialReferenceReturnsEmptyForNullOrBlank() {
        assertThat(service.findByCredentialReference(null)).isEmpty();
        assertThat(service.findByCredentialReference("  ")).isEmpty();
    }
}
