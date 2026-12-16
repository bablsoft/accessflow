package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiRoutingAction;
import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyService;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyView;
import com.bablsoft.accessflow.apigov.api.CreateApiRoutingPolicyCommand;
import com.bablsoft.accessflow.apigov.api.UpdateApiRoutingPolicyCommand;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminApiRoutingPolicyControllerTest {

    private ApiRoutingPolicyService service;
    private AuditLogService auditLogService;
    private AdminApiRoutingPolicyController controller;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final UUID policyId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("203.0.113.9", "ua/1");

    @BeforeEach
    void setUp() {
        service = mock(ApiRoutingPolicyService.class);
        auditLogService = mock(AuditLogService.class);
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(String.class), any(), any())).thenAnswer(i -> i.getArgument(0));
        controller = new AdminApiRoutingPolicyController(service, new ApiGovAuditWriter(auditLogService),
                messageSource);
        var request = new MockHttpServletRequest("POST", "/api/v1/admin/api-routing-policies");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private Authentication auth() {
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal())
                .thenReturn(JwtClaims.forSystemRole(userId, "a@acme.test", UserRoleType.ADMIN, orgId));
        return authentication;
    }

    private ApiRoutingPolicyView view(UUID connector, ApiRoutingAction action, Integer approvals) {
        return new ApiRoutingPolicyView(policyId, orgId, connector, "Stop on budget",
                new ApiRoutingConditions(true, List.of("POST"), List.of(), RiskLevel.HIGH, true, null),
                List.of("wirte"), action, approvals, 10, true, Instant.now(), Instant.now(), 4);
    }

    private AuditEntry audited() {
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        return captor.getValue();
    }

    @Test
    void listPassesTheConnectorFilterAndMapsTheView() {
        when(service.list(orgId, connectorId))
                .thenReturn(List.of(view(connectorId, ApiRoutingAction.AUTO_REJECT, null)));

        var response = controller.list(connectorId, auth());

        assertThat(response).hasSize(1);
        var policy = response.getFirst();
        assertThat(policy.id()).isEqualTo(policyId);
        assertThat(policy.connectorId()).isEqualTo(connectorId);
        assertThat(policy.conditions().write()).isTrue();
        assertThat(policy.conditions().verbs()).containsExactly("POST");
        assertThat(policy.conditions().minRiskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(policy.conditions().budgetExhausted()).isTrue();
        assertThat(policy.unknownConditionKeys()).containsExactly("wirte");
        assertThat(policy.version()).isEqualTo(4);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void getDelegates() {
        when(service.get(policyId, orgId)).thenReturn(view(null, ApiRoutingAction.AUTO_APPROVE, null));

        assertThat(controller.get(policyId, auth()).name()).isEqualTo("Stop on budget");
    }

    @Test
    void createReturns201WithLocationAndAudits() {
        when(service.create(eq(orgId), any()))
                .thenReturn(view(connectorId, ApiRoutingAction.REQUIRE_APPROVALS, 2));
        var body = new CreateApiRoutingPolicyRequest(connectorId, "Stop on budget", null,
                ApiRoutingAction.REQUIRE_APPROVALS, 2, null, null, null);

        var response = controller.create(body, auth(), auditContext);

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getLocation()).hasPath(
                "/api/v1/admin/api-routing-policies/" + policyId);
        var command = ArgumentCaptor.forClass(CreateApiRoutingPolicyCommand.class);
        verify(service).create(eq(orgId), command.capture());
        assertThat(command.getValue().priority()).isEqualTo(100);
        assertThat(command.getValue().enabled()).isTrue();
        assertThat(command.getValue().conditions()).isEqualTo(ApiRoutingConditions.NONE);
        var entry = audited();
        assertThat(entry.action()).isEqualTo(AuditAction.API_ROUTING_POLICY_CREATED);
        assertThat(entry.resourceType()).isEqualTo(AuditResourceType.API_ROUTING_POLICY);
        assertThat(entry.resourceId()).isEqualTo(policyId);
        assertThat(entry.metadata()).containsEntry("name", "Stop on budget")
                .containsEntry("action", "REQUIRE_APPROVALS")
                .containsEntry("connector_id", connectorId.toString())
                .containsEntry("required_approvals", 2)
                .containsEntry("priority", 10)
                .containsEntry("enabled", true);
    }

    @Test
    void updateDelegatesAndAudits() {
        when(service.update(eq(policyId), eq(orgId), any()))
                .thenReturn(view(null, ApiRoutingAction.AUTO_REJECT, null));
        var body = new UpdateApiRoutingPolicyRequest(null, "Stop on budget",
                new ApiRoutingConditionsRequest(null, List.of("GET"), null, null, false, 50, null),
                ApiRoutingAction.AUTO_REJECT, null, 10, true, 4L, null);

        var response = controller.update(policyId, body, auth(), auditContext);

        assertThat(response.id()).isEqualTo(policyId);
        var command = ArgumentCaptor.forClass(UpdateApiRoutingPolicyCommand.class);
        verify(service).update(eq(policyId), eq(orgId), command.capture());
        assertThat(command.getValue().version()).isEqualTo(4);
        assertThat(command.getValue().conditions().verbs()).containsExactly("GET");
        assertThat(command.getValue().conditions().minBudgetUsedPercent()).isEqualTo(50);
        var entry = audited();
        assertThat(entry.action()).isEqualTo(AuditAction.API_ROUTING_POLICY_UPDATED);
        assertThat(entry.metadata()).doesNotContainKeys("connector_id", "required_approvals");
    }

    @Test
    void deleteAuditsWhatWasDeleted() {
        when(service.delete(policyId, orgId)).thenReturn(view(null, ApiRoutingAction.AUTO_REJECT, null));

        controller.delete(policyId, auth(), auditContext);

        var entry = audited();
        assertThat(entry.action()).isEqualTo(AuditAction.API_ROUTING_POLICY_DELETED);
        assertThat(entry.resourceId()).isEqualTo(policyId);
        assertThat(entry.metadata()).containsEntry("name", "Stop on budget");
    }

    @Test
    void anUnreadableBodyIsA400ValidationError() {
        var problem = controller.handleUnreadableBody(new HttpMessageNotReadableException("bad enum", null));

        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getDetail()).isEqualTo("error.api_routing_policy_body_unreadable");
        assertThat(problem.getProperties()).containsEntry("error", "VALIDATION_ERROR")
                .containsKey("timestamp");
    }

    @Test
    void anUpdateBodyWithoutConditionsClearsThem() {
        var body = new UpdateApiRoutingPolicyRequest(null, "x", null, ApiRoutingAction.AUTO_APPROVE,
                null, 1, false, 0L, null);

        assertThat(body.toCommand().conditions()).isEqualTo(ApiRoutingConditions.NONE);
        assertThat(body.toCommand().enabled()).isFalse();
    }

    @Test
    void aCreateBodyKeepsExplicitPriorityAndEnabled() {
        var body = new CreateApiRoutingPolicyRequest(null, "x",
                new ApiRoutingConditionsRequest(true, null, null, null, null, null, null),
                ApiRoutingAction.AUTO_APPROVE, null, 7, false, null);

        var command = body.toCommand();
        assertThat(command.priority()).isEqualTo(7);
        assertThat(command.enabled()).isFalse();
        assertThat(command.conditions().write()).isTrue();
    }
}
