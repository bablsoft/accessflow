package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationAdminService;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationView;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationSource;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.bablsoft.accessflow.apigov.api.ResolvedApiPagination;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ApiOperationPaginationControllerTest {

    private static final String OPERATION = "GET /users/{id}";
    private static final ApiPaginationConfig CONFIG = new ApiPaginationConfig(ApiPaginationStrategy.CURSOR,
            "meta.next", "cursor", null, null, null, "data", 20);

    private final ApiOperationPaginationAdminService paginationService =
            mock(ApiOperationPaginationAdminService.class);
    private final ApiConnectorAdminService connectorService = mock(ApiConnectorAdminService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final ApiOperationPaginationController controller = new ApiOperationPaginationController(
            paginationService, connectorService, new ApiGovAuditWriter(auditLogService),
            new StaticMessageSource());

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("203.0.113.9", "ua/1");

    private Authentication auth(UserRoleType role) {
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(JwtClaims.forSystemRole(userId, "a@acme.test", role, orgId));
        return authentication;
    }

    private ApiOperationPaginationView view(boolean orphaned) {
        return new ApiOperationPaginationView(UUID.randomUUID(), connectorId, OPERATION, CONFIG, orphaned,
                Instant.EPOCH, Instant.EPOCH);
    }

    private AuditEntry audited() {
        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        return entry.getValue();
    }

    @Test
    void getReturnsTheResolvedConfigAndItsSource() {
        when(paginationService.resolve(connectorId, orgId, OPERATION))
                .thenReturn(new ResolvedApiPagination(CONFIG, ApiPaginationSource.OPERATION));

        var response = controller.get(connectorId, OPERATION, auth(UserRoleType.ADMIN));

        assertThat(response.operationId()).isEqualTo(OPERATION);
        assertThat(response.source()).isEqualTo(ApiPaginationSource.OPERATION);
        assertThat(response.config().cursorPath()).isEqualTo("meta.next");
        verifyNoInteractions(connectorService);
    }

    @Test
    void getForNonAdminNeedsAGrantOnTheConnector() {
        when(paginationService.resolve(connectorId, orgId, OPERATION)).thenReturn(ResolvedApiPagination.NONE);

        assertThat(controller.get(connectorId, OPERATION, auth(UserRoleType.ANALYST)).config()).isNull();
        verify(connectorService).getForUser(connectorId, orgId, userId);

        when(connectorService.getForUser(connectorId, orgId, userId))
                .thenThrow(new ApiConnectorNotFoundException(connectorId));
        assertThatThrownBy(() -> controller.get(connectorId, OPERATION, auth(UserRoleType.ANALYST)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void putStoresTheConfigAndAudits() {
        when(paginationService.upsert(connectorId, orgId, OPERATION, CONFIG)).thenReturn(view(false));

        var response = controller.put(connectorId, OPERATION,
                new ApiPaginationConfigRequest(ApiPaginationStrategy.CURSOR, "meta.next", "cursor", null, null,
                        null, "data", 20, Map.of()), auth(UserRoleType.ADMIN), auditContext);

        assertThat(response.config().maxPages()).isEqualTo(20);
        var entry = audited();
        assertThat(entry.action()).isEqualTo(AuditAction.API_CONNECTOR_PAGINATION_UPDATED);
        assertThat(entry.resourceType()).isEqualTo(AuditResourceType.API_CONNECTOR);
        assertThat(entry.resourceId()).isEqualTo(connectorId);
        assertThat(entry.metadata()).containsEntry("operation_id", OPERATION).containsEntry("strategy", "CURSOR")
                .containsEntry("items_path", "data").containsEntry("max_pages", 20);
    }

    @Test
    void deleteAuditsOnlyWhenAConfigWasRemoved() {
        controller.delete(connectorId, OPERATION, auth(UserRoleType.ADMIN), auditContext);
        verifyNoInteractions(auditLogService);

        when(paginationService.delete(connectorId, orgId, OPERATION)).thenReturn(true);
        controller.delete(connectorId, OPERATION, auth(UserRoleType.ADMIN), auditContext);

        assertThat(audited().action()).isEqualTo(AuditAction.API_CONNECTOR_PAGINATION_DELETED);
    }

    @Test
    void listReturnsOrphanedConfigsToo() {
        when(paginationService.list(connectorId, orgId)).thenReturn(List.of(view(true)));

        assertThat(controller.list(connectorId, auth(UserRoleType.ADMIN)))
                .singleElement().satisfies(r -> assertThat(r.orphaned()).isTrue());
    }
}
