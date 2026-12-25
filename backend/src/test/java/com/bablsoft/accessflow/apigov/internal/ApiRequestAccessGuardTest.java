package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.ApiOperationMatcher.SentCall;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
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
        // Limited to listed operations, so a call naming none is refused, not let through.
        assertRefused(false, false, null);
        assertRefused(false, true, "search");
        assertRefused(false, false, "purge");

        grant(false, true, false);
        assertThat(guard.requirePermission(connector, userId, false, "purge", true, false)).isNotNull();
        assertRefused(false, false, "search");
    }

    @Test
    void aLimitedGrantCannotAdmitAnOperationTheCatalogDoesNotHold() {
        grant(true, false, false, "ghost");

        // Listed, but with nothing in the catalog to compare the call with, the name proves nothing.
        assertRefused(false, false, "ghost");
    }

    @Test
    void aSiblingOperationTheCatalogHoldsIsNotReachedUnderAnotherName() {
        lenient().when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("getCustomer", "GET", "/customers/{id}", null, false, null, null),
                new ApiOperation("exportCustomers", "GET", "/customers/export", null, false, null, null)));

        assertThat(guard.sendsWhatItNames(connector, "getCustomer", call("GET", "/customers/export"))).isFalse();
        assertThat(guard.sendsWhatItNames(connector, "getCustomer", call("GET", "/customers/42"))).isTrue();
    }

    @Test
    void anUnlimitedGrantAdmitsACallThatNamesNoOperation() {
        grant(true, false, false);

        assertThat(guard.requirePermission(connector, userId, false, null, false, false)).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"MERGE", "PURGE", "PROPPATCH", "MOVE", "COPY", "TRACE", "frob", " delete "})
    void onlyTheSafeVerbsAreReads(String verb) {
        assertThat(guard.classifyWrite(connector, null, verb)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "head", " Options "})
    void theSafeVerbsAreReads(String verb) {
        assertThat(guard.classifyWrite(connector, null, verb)).isFalse();
    }

    private static SentCall call(String verb, String path) {
        return new SentCall("https://api.test", verb, path, Map.of(), Map.of(), ApiBodyType.NONE, null, null);
    }

    @Test
    void aRequestMustSendTheOperationItNames() {
        assertThatCode(() -> guard.requireSendsWhatItNames(connector, "purge", call("GET", "/purge")))
                .doesNotThrowAnyException();
        assertThat(guard.sendsWhatItNames(connector, "purge", call("GET", "/purge"))).isTrue();

        // Named as the read-classified "search", sent as something else.
        assertThatThrownBy(() -> guard.requireSendsWhatItNames(connector, "search", call("DELETE", "/search")))
                .isInstanceOf(ApiRequestValidationException.class).hasMessageContaining("search");
        assertThatThrownBy(() -> guard.requireSendsWhatItNames(connector, "search", call("POST", "/users/42")))
                .isInstanceOf(ApiRequestValidationException.class);
        assertThat(guard.sendsWhatItNames(connector, "search", call("POST", "/users/42"))).isFalse();
    }

    @Test
    void aRequestNamingNoOperationOrAnUnknownOneHasNothingToMatch() {
        assertThatCode(() -> guard.requireSendsWhatItNames(connector, null, call("DELETE", "/anything")))
                .doesNotThrowAnyException();
        assertThat(guard.sendsWhatItNames(connector, "gone", call("DELETE", "/anything"))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRACE", "connect"})
    void restRefusesVerbsThatAreNeverACall(String verb) {
        assertThatThrownBy(() -> guard.requireSendsWhatItNames(connector, null, call(verb, "/x")))
                .isInstanceOf(ApiRequestValidationException.class);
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
