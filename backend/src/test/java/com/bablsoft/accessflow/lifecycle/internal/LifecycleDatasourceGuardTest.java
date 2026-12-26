package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.lifecycle.api.InvalidRetentionPolicyException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LifecycleDatasourceGuardTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DS = UUID.randomUUID();

    @Mock
    private DatasourceLookupService datasourceLookupService;
    @InjectMocks
    private LifecycleDatasourceGuard guard;

    private void datasourceOwnedBy(UUID organizationId) {
        var descriptor = mock(DatasourceConnectionDescriptor.class);
        when(descriptor.organizationId()).thenReturn(organizationId);
        when(datasourceLookupService.findById(DS)).thenReturn(Optional.of(descriptor));
    }

    @Test
    void passesADatasourceOfTheSameOrganization() {
        datasourceOwnedBy(ORG);

        assertThatCode(() -> guard.requireInOrganization(DS, ORG)).doesNotThrowAnyException();
    }

    @Test
    void refusesAnotherOrganizationsDatasourceAsNotFound() {
        datasourceOwnedBy(UUID.randomUUID());

        assertThatThrownBy(() -> guard.requireInOrganization(DS, ORG))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void refusesADatasourceThatDoesNotExist() {
        when(datasourceLookupService.findById(DS)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.requireInOrganization(DS, ORG))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void refusesAMissingIdWithoutALookup() {
        assertThatThrownBy(() -> guard.requireInOrganization(null, ORG))
                .isInstanceOf(DatasourceNotFoundException.class);
        assertThatThrownBy(() -> guard.requireInOrganization(DS, null))
                .isInstanceOf(DatasourceNotFoundException.class);
        verifyNoInteractions(datasourceLookupService);
    }

    private void datasourceOfType(DbType dbType) {
        var descriptor = mock(DatasourceConnectionDescriptor.class);
        when(descriptor.dbType()).thenReturn(dbType);
        when(datasourceLookupService.findById(DS)).thenReturn(Optional.of(descriptor));
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class,
            names = {"POSTGRESQL", "MYSQL", "MARIADB", "ORACLE", "MSSQL", "CUSTOM"})
    void softDeleteIsSupportedWhereTheProxyRewritesTheStatement(DbType dbType) {
        datasourceOfType(dbType);

        assertThatCode(() -> guard.requireSoftDeleteSupported(DS)).doesNotThrowAnyException();
    }

    /** Every other type, one added later included: an engine runs the delete as it was written. */
    @ParameterizedTest
    @EnumSource(value = DbType.class, mode = EnumSource.Mode.EXCLUDE,
            names = {"POSTGRESQL", "MYSQL", "MARIADB", "ORACLE", "MSSQL", "CUSTOM"})
    void softDeleteIsRefusedOnAnEngineDatasource(DbType dbType) {
        datasourceOfType(dbType);

        assertThatThrownBy(() -> guard.requireSoftDeleteSupported(DS))
                .isInstanceOf(InvalidRetentionPolicyException.class)
                .extracting(e -> ((InvalidRetentionPolicyException) e).reason())
                .isEqualTo(InvalidRetentionPolicyException.Reason.SOFT_DELETE_UNSUPPORTED_DATASOURCE);
    }

    @Test
    void softDeleteIsRefusedForADatasourceThatCannotBeRead() {
        when(datasourceLookupService.findById(DS)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.requireSoftDeleteSupported(DS))
                .isInstanceOf(InvalidRetentionPolicyException.class);
    }

    @Test
    void aTypeThatIsNotKnownIsNotSqlFamily() {
        assertThat(LifecycleDatasourceGuard.isSqlFamily(null)).isFalse();
        assertThat(LifecycleDatasourceGuard.isSqlFamily(DbType.POSTGRESQL)).isTrue();
        assertThat(LifecycleDatasourceGuard.isSqlFamily(DbType.MONGODB)).isFalse();
    }
}
