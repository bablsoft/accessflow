package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallAccessPolicy.ApiCallAccessCheck;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** The guard is real: the point of the policy is that a member meets the rules a request meets. */
@ExtendWith(MockitoExtension.class)
class DefaultApiCallAccessPolicyTest {

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private EffectiveApiConnectorPermissionResolver permissionResolver;
    @Mock private ApiSchemaService schemaService;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private ApiConnectorEntity connector;
    private DefaultApiCallAccessPolicy policy;

    @BeforeEach
    void setUp() {
        policy = new DefaultApiCallAccessPolicy(connectorRepository,
                new ApiRequestAccessGuard(permissionResolver, schemaService), new ObjectMapper(), schemaService);
        connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(orgId);
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.example.com");
        connector.setActive(true);
        lenient().when(connectorRepository.findByIdAndOrganizationId(connector.getId(), orgId))
                .thenReturn(Optional.of(connector));
        lenient().when(schemaService.listOperations(connector.getId(), orgId)).thenReturn(List.of(
                new ApiOperation("listUsers", "GET", "/users", null, false, null, null),
                new ApiOperation("export", "GET", "/export", null, true, null, null),
                new ApiOperation("deleteUser", "DELETE", "/users/{id}", null, true, null, null)));
        lenient().when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.empty());
    }

    private void grant(boolean read, boolean write, boolean breakGlass, String... operations) {
        when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.of(
                new ResolvedApiConnectorPermission(connector.getId(), userId, read, write, breakGlass, false,
                        List.of(operations), List.of(), null)));
    }

    private ApiCallAccessCheck call(boolean admin, boolean breakGlass, String operationId, String verb,
                                    String path) {
        return new ApiCallAccessCheck(connector.getId(), orgId, userId, admin, breakGlass, operationId, verb,
                path, "{}", "{}", ApiBodyType.NONE, null, null);
    }

    private void assertForbidden(ApiCallAccessCheck call) {
        assertThatThrownBy(() -> policy.requireAllowed(call)).isInstanceOf(ApiRequestPermissionException.class);
    }

    private void assertInvalid(ApiCallAccessCheck call) {
        assertThatThrownBy(() -> policy.requireAllowed(call)).isInstanceOf(ApiRequestValidationException.class);
    }

    @Test
    void aReaderMayBundleAReadItCouldSubmit() {
        grant(true, false, false);

        assertThatCode(() -> policy.requireAllowed(call(false, false, "listUsers", "GET", "/users")))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.requireAllowed(call(false, false, null, "GET", "/anything")))
                .doesNotThrowAnyException();
    }

    @Test
    void aConnectorOutsideTheOrganizationIsNotFound() {
        var other = new ApiCallAccessCheck(UUID.randomUUID(), orgId, userId, true, false, null, "GET", "/x",
                null, null, null, null, null);
        when(connectorRepository.findByIdAndOrganizationId(other.connectorId(), orgId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> policy.requireAllowed(other)).isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void anInactiveConnectorIsRefusedForAdminsToo() {
        connector.setActive(false);

        assertInvalid(call(true, false, null, "GET", "/users"));
    }

    @Test
    void theCatalogOperationDecidesWriteNotTheVerb() {
        grant(true, false, false);

        // A GET the catalog marks as a write needs write access.
        assertForbidden(call(false, false, "export", "GET", "/export"));
    }

    @Test
    void aFreeFormCallIsClassifiedFromItsVerb() {
        grant(true, false, false);

        assertForbidden(call(false, false, null, "DELETE", "/users/7"));
        assertForbidden(call(false, false, null, "PURGE", "/cache"));
    }

    @Test
    void anOperationAllowListBindsAMember() {
        grant(true, true, false, "listUsers");

        assertThatCode(() -> policy.requireAllowed(call(false, false, "listUsers", "GET", "/users")))
                .doesNotThrowAnyException();
        assertForbidden(call(false, false, "deleteUser", "DELETE", "/users/7"));
        // Naming no operation must not step around the list.
        assertForbidden(call(false, false, null, "GET", "/users"));
    }

    @Test
    void aNamedOperationMustBeInTheCatalog() {
        grant(true, true, false);

        assertInvalid(call(false, false, "dropEverything", "GET", "/users"));
    }

    @Test
    void aMemberMustSendTheOperationItNames() {
        grant(true, true, false);

        assertInvalid(call(false, false, "listUsers", "DELETE", "/users/7"));
        assertInvalid(call(false, false, "listUsers", "GET", "/export"));
    }

    @Test
    void aRetargetingHeaderStoredOnTheMemberIsRead() {
        grant(true, true, false);
        var call = new ApiCallAccessCheck(connector.getId(), orgId, userId, false, false, "listUsers", "GET",
                "/users", "{\"X-HTTP-Method-Override\":\"DELETE\"}", "{}", ApiBodyType.NONE, null, null);

        assertInvalid(call);
    }

    @Test
    void anAdminNeedsNoGrantButStillSendsWhatItNames() {
        assertThatCode(() -> policy.requireAllowed(call(true, false, "deleteUser", "DELETE", "/users/7")))
                .doesNotThrowAnyException();
        assertInvalid(call(true, false, "listUsers", "DELETE", "/users/7"));
    }

    @Test
    void breakGlassNeedsItsOwnCapabilityFromEveryone() {
        assertForbidden(call(true, true, null, "GET", "/users"));

        grant(true, true, false);
        assertForbidden(call(true, true, null, "GET", "/users"));
    }

    @Test
    void breakGlassSkipsTheAllowListButNotTheOperationMatch() {
        grant(false, false, true, "listUsers");

        assertThatCode(() -> policy.requireAllowed(call(false, true, "deleteUser", "DELETE", "/users/7")))
                .doesNotThrowAnyException();
        assertInvalid(call(false, true, "listUsers", "DELETE", "/users/7"));
    }

    @Test
    void aRefusedVerbIsRefused() {
        grant(true, true, false);

        assertInvalid(call(false, false, null, "TRACE", "/users"));
    }

    @Test
    void theReviewNeedFollowsTheConnectorsFlagForTheKindOfCall() {
        var planId = UUID.randomUUID();
        connector.setReviewPlanId(planId);
        connector.setRequireReviewReads(false);
        connector.setRequireReviewWrites(true);

        var read = policy.reviewNeed(connector.getId(), orgId, "listUsers", "GET").orElseThrow();
        var write = policy.reviewNeed(connector.getId(), orgId, "deleteUser", "DELETE").orElseThrow();
        // "export" is a GET the catalog classifies as a write.
        var catalogWrite = policy.reviewNeed(connector.getId(), orgId, "export", "GET").orElseThrow();

        assertThat(read.requiredByConnector()).isFalse();
        assertThat(write.requiredByConnector()).isTrue();
        assertThat(catalogWrite.requiredByConnector()).isTrue();
        assertThat(read.reviewPlanId()).isEqualTo(planId);
        assertThat(read.namesNoCatalogOperation()).isFalse();
    }

    @Test
    void aCallNamingNoCatalogOperationIsReportedOnlyWhereThereIsACatalog() {
        assertThat(policy.reviewNeed(connector.getId(), orgId, null, "GET").orElseThrow()
                .namesNoCatalogOperation()).isTrue();
        assertThat(policy.reviewNeed(connector.getId(), orgId, "gone", "GET").orElseThrow()
                .namesNoCatalogOperation()).isTrue();

        when(schemaService.listOperations(connector.getId(), orgId)).thenReturn(List.of());

        assertThat(policy.reviewNeed(connector.getId(), orgId, null, "GET").orElseThrow()
                .namesNoCatalogOperation()).isFalse();
    }

    @Test
    void aConnectorOutsideTheOrganizationHasNoReviewNeed() {
        assertThat(policy.reviewNeed(UUID.randomUUID(), orgId, "listUsers", "GET")).isEmpty();
    }
}
