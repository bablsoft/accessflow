package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiRequestAccessGuardTest {

    @Mock private EffectiveApiConnectorPermissionResolver permissionResolver;
    @Mock private ApiSchemaService schemaService;

    private final UUID userId = UUID.randomUUID();
    private ApiConnectorEntity connector;
    private ApiRequestAccessGuard guard;

    @BeforeEach
    void setUp() {
        guard = new ApiRequestAccessGuard(permissionResolver, schemaService);
        connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(UUID.randomUUID());
        connector.setProtocol(ApiProtocol.REST);
        lenient().when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("search", "POST", "/search", null, false, null, null),
                new ApiOperation("purge", "GET", "/purge", null, true, null, null)));
        lenient().when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.empty());
    }

    private ResolvedApiConnectorPermission grant(boolean read, boolean write, boolean override,
                                                 String... operations) {
        var permission = new ResolvedApiConnectorPermission(connector.getId(), userId, read, write, false,
                override, List.of(operations), List.of(), null);
        lenient().when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.of(permission));
        return permission;
    }

    @Test
    void theCatalogDecidesWhetherACallWrites() {
        assertThat(guard.classifyWrite(connector, "search", "POST")).isFalse();
        assertThat(guard.classifyWrite(connector, "purge", "GET")).isTrue();
    }

    @Test
    void withoutACatalogMatchRestUsesTheVerbAndOtherProtocolsAreWrites() {
        assertThat(guard.classifyWrite(connector, null, "get")).isFalse();
        assertThat(guard.classifyWrite(connector, null, "patch")).isTrue();
        assertThat(guard.classifyWrite(connector, "unknown", "GET")).isFalse();
        assertThat(guard.classifyWrite(connector, null, null)).isFalse();

        connector.setProtocol(ApiProtocol.GRAPHQL);
        assertThat(guard.classifyWrite(connector, null, "query")).isTrue();
    }

    @Test
    void aNonAdminNeedsAGrantForTheKindOfCallAndTheOperation() {
        assertRefused(false, false, null);

        grant(true, false, false, "search");
        assertThat(guard.requirePermission(connector, userId, false, "search", false, false)).isNotNull();
        assertThat(guard.requirePermission(connector, userId, false, null, false, false)).isNotNull();
        assertRefused(false, true, "search");
        assertRefused(false, false, "purge");

        grant(false, true, false);
        assertThat(guard.requirePermission(connector, userId, false, "purge", true, false)).isNotNull();
        assertRefused(false, false, "search");
    }

    @Test
    void anAdminNeedsNoGrantExceptForBreakGlass() {
        assertThat(guard.requirePermission(connector, userId, true, "purge", true, false)).isNull();
        assertRefused(true, true, "purge", true);

        var permission = grant(false, false, false);
        assertThat(guard.requirePermission(connector, userId, true, "purge", true, true)).isSameAs(permission);
    }

    @Test
    void overridesNeedTheirOwnCapability() {
        assertThatThrownBy(() -> guard.requireOverrideCapability(null))
                .isInstanceOf(ApiRequestPermissionException.class);
        assertThatThrownBy(() -> guard.requireOverrideCapability(grant(true, true, false)))
                .isInstanceOf(ApiRequestPermissionException.class);
        assertThatCode(() -> guard.requireOverrideCapability(grant(true, true, true))).doesNotThrowAnyException();
    }

    @Test
    void anOperationMustBeInTheCatalogWhenThereIsOne() {
        assertThatCode(() -> guard.requireOperationInCatalog(connector, null)).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireOperationInCatalog(connector, "search")).doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.requireOperationInCatalog(connector, "removed"))
                .isInstanceOf(ApiRequestValidationException.class);
    }

    @Test
    void expiredGrantsAreReportedByTheResolver() {
        when(permissionResolver.hasOnlyExpiredGrants(connector.getId(), userId)).thenReturn(true);

        assertThat(guard.hasOnlyExpiredGrants(connector.getId(), userId)).isTrue();
    }

    private void assertRefused(boolean admin, boolean write, String operationId) {
        assertRefused(admin, write, operationId, false);
    }

    private void assertRefused(boolean admin, boolean write, String operationId, boolean breakGlass) {
        assertThatThrownBy(() -> guard.requirePermission(connector, userId, admin, operationId, write, breakGlass))
                .isInstanceOf(ApiRequestPermissionException.class);
    }
}
