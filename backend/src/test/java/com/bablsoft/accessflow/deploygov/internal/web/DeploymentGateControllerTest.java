package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateQueryInvalidException;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateService;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateView;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcomeService;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleService;
import org.springframework.http.HttpStatus;
import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;
import com.bablsoft.accessflow.deploygov.api.SubmitVerificationSampleCommand;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleView;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestView;
import com.bablsoft.accessflow.deploygov.api.DeploymentTicketView;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DeploymentGateControllerTest {

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();

    private DeploymentGateService gateService;
    private DeploymentOutcomeService outcomeService;
    private DeploymentVerificationSampleService sampleService;
    private DeploymentGateController controller;

    @BeforeEach
    void setUp() {
        gateService = mock(DeploymentGateService.class);
        outcomeService = mock(DeploymentOutcomeService.class);
        sampleService = mock(DeploymentVerificationSampleService.class);
        controller = new DeploymentGateController(gateService, outcomeService, sampleService);
    }

    @Test
    void gateByTupleDelegatesWithTheCallerContext() {
        when(gateService.gate("payments-api", "production", "2.4.1", orgId, userId, Set.of()))
                .thenReturn(gateView(true));

        var response = controller.gate("payments-api", "2.4.1", "production", null, auth());

        assertThat(response.releasable()).isTrue();
        assertThat(response.approvals().required()).isEqualTo(2);
        assertThat(response.approvals().granted()).isEqualTo(2);
        assertThat(response.aiRiskLevel()).isEqualTo(RiskLevel.LOW);
    }

    @Test
    void gateResponseCarriesTheChangeTicket() {
        var ticket = new DeploymentTicketView(UUID.randomUUID(), orgId, requestId, UUID.randomUUID(),
                "SERVICENOW", "DEPLOYMENT_SUBMITTED", "sys-1", "CHG0012345",
                "https://acme.example/chg", "Implement", null, "APPROVED", null, null, null);
        when(gateService.gateByRequestId(requestId, orgId, userId, Set.of()))
                .thenReturn(gateView(true, true, ticket));

        var response = controller.gate(null, null, null, requestId, auth());

        assertThat(response.changeTicketRequired()).isTrue();
        assertThat(response.changeTicket()).isEqualTo(new DeploymentChangeTicketResponse(
                "SERVICENOW", "CHG0012345", "https://acme.example/chg", "Implement", null,
                "APPROVED"));
    }

    @Test
    void gateWireShapeKeepsThePreTicketFieldsAndAddsTheTicketOnes() {
        // Mirrors spring.jackson: SNAKE_CASE naming, nulls omitted.
        var mapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(
                        JsonInclude.Include.NON_NULL))
                .build();
        when(gateService.gateByRequestId(requestId, orgId, userId, Set.of()))
                .thenReturn(gateView(false, true, null));

        var json = mapper.readTree(mapper.writeValueAsString(
                controller.gate(null, null, null, requestId, auth())));

        assertThat(json.get("request_id").asString()).isEqualTo(requestId.toString());
        assertThat(json.get("status").asString()).isEqualTo("APPROVED");
        assertThat(json.get("releasable").asBoolean()).isFalse();
        assertThat(json.get("approvals").get("required").asInt()).isEqualTo(2);
        assertThat(json.get("approvals").get("granted").asInt()).isEqualTo(2);
        assertThat(json.get("decisions").isArray()).isTrue();
        assertThat(json.get("frozen").asBoolean()).isFalse();
        assertThat(json.get("scheduled_for").asString()).isEqualTo("2026-08-24T12:00:00Z");
        assertThat(json.get("ai_risk_level").asString()).isEqualTo("LOW");
        assertThat(json.get("change_ticket_required").asBoolean()).isTrue();
        assertThat(json.has("change_ticket")).isFalse();
        assertThat(json.get("verification_status").asString()).isEqualTo("RUNNING");
        assertThat(json.has("verification_detail")).isFalse();
    }

    @Test
    void gateByRequestIdDelegates() {
        when(gateService.gateByRequestId(requestId, orgId, userId, Set.of()))
                .thenReturn(gateView(false));

        var response = controller.gate(null, null, null, requestId, auth());

        assertThat(response.releasable()).isFalse();
        assertThat(response.requestId()).isEqualTo(requestId);
    }

    @Test
    void gateRejectsAPartialTuple() {
        assertThatThrownBy(() -> controller.gate("payments-api", null, "production", null, auth()))
                .isInstanceOf(DeploymentGateQueryInvalidException.class);
        verifyNoInteractions(gateService);
    }

    @Test
    void gateRejectsMixingRequestIdWithTupleParams() {
        assertThatThrownBy(() -> controller.gate("payments-api", "2.4.1", "production", requestId,
                auth()))
                .isInstanceOf(DeploymentGateQueryInvalidException.class);
        verifyNoInteractions(gateService);
    }

    @Test
    void gateRejectsNoParamsAtAll() {
        assertThatThrownBy(() -> controller.gate(null, null, null, null, auth()))
                .isInstanceOf(DeploymentGateQueryInvalidException.class);
        verifyNoInteractions(gateService);
    }

    @Test
    void confirmExecutionDelegatesWithTheAuditIp() {
        when(gateService.confirmExecution(requestId, orgId, userId, Set.of(), false, "10.0.0.1"))
                .thenReturn(requestView());

        var response = controller.confirmExecution(requestId, null, auth(),
                new RequestAuditContext("10.0.0.1", "curl"));

        assertThat(response.id()).isEqualTo(requestId);
        verify(gateService).confirmExecution(requestId, orgId, userId, Set.of(), false, "10.0.0.1");
    }

    @Test
    void confirmExecutionPassesTheLinkedQueryFlag() {
        when(gateService.confirmExecution(requestId, orgId, userId, Set.of(), true, null))
                .thenReturn(requestView());

        controller.confirmExecution(requestId, new ConfirmDeploymentExecutionRequest(true), auth(),
                new RequestAuditContext(null, null));

        verify(gateService).confirmExecution(requestId, orgId, userId, Set.of(), true, null);
    }

    @Test
    void confirmExecutionTreatsAnOmittedOrFalseFlagAsOff() {
        when(gateService.confirmExecution(requestId, orgId, userId, Set.of(), false, null))
                .thenReturn(requestView());

        controller.confirmExecution(requestId, new ConfirmDeploymentExecutionRequest(null), auth(),
                new RequestAuditContext(null, null));
        controller.confirmExecution(requestId, new ConfirmDeploymentExecutionRequest(false),
                auth(), new RequestAuditContext(null, null));

        verify(gateService, times(2)).confirmExecution(requestId, orgId, userId, Set.of(), false,
                null);
    }

    @Test
    void reportOutcomeDelegates() {
        when(outcomeService.reportOutcome(requestId, DeploymentOutcome.SUCCEEDED, "green", orgId,
                userId, Set.of(), "10.0.0.1")).thenReturn(requestView());

        var response = controller.reportOutcome(requestId,
                new ReportDeploymentOutcomeRequest(DeploymentOutcome.SUCCEEDED, "green"), auth(),
                new RequestAuditContext("10.0.0.1", "curl"));

        assertThat(response.id()).isEqualTo(requestId);
        verify(outcomeService).reportOutcome(requestId, DeploymentOutcome.SUCCEEDED, "green",
                orgId, userId, Set.of(), "10.0.0.1");
    }

    @Test
    void submitVerificationSampleAnswers201ForANewSampleAnd200ForAReplay() {
        var sample = new DeploymentVerificationSampleView(UUID.randomUUID(), requestId, "canary",
                null, Instant.parse("2026-12-16T12:00:00Z"), false, "step 2 of 4", "5xx spike",
                VerificationSampleSource.PIPELINE, "canary-2");
        var command = new SubmitVerificationSampleCommand(requestId, orgId, userId, Set.of(),
                "canary-2", "canary", false, "step 2 of 4", "5xx spike", "10.0.0.1");
        var body = new SubmitVerificationSampleRequest("canary-2", "canary", false, "step 2 of 4",
                "5xx spike");
        when(sampleService.submit(command)).thenReturn(
                new DeploymentVerificationSampleService.SubmitResult(sample, true,
                        VerificationStatus.FAILED),
                new DeploymentVerificationSampleService.SubmitResult(sample, false,
                        VerificationStatus.FAILED));

        var created = controller.submitVerificationSample(requestId, body, auth(),
                new RequestAuditContext("10.0.0.1", "curl"));
        var replayed = controller.submitVerificationSample(requestId, body, auth(),
                new RequestAuditContext("10.0.0.1", "curl"));

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        assertThat(created.getBody().sample().stepKey()).isEqualTo("canary-2");
        assertThat(created.getBody().sample().source())
                .isEqualTo(VerificationSampleSource.PIPELINE);
        assertThat(replayed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replayed.getBody().sample().id()).isEqualTo(sample.id());
    }

    private Authentication auth() {
        var claims = new JwtClaims(userId, "ci@example.com", UserRoleType.ANALYST,
                UUID.randomUUID(), "ANALYST", Set.<Permission>of(), orgId, false);
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(claims);
        return authentication;
    }

    private DeploymentGateView gateView(boolean releasable) {
        return gateView(releasable, false, null);
    }

    private DeploymentGateView gateView(boolean releasable, boolean ticketRequired,
                                        DeploymentTicketView ticket) {
        return new DeploymentGateView(requestId, QueryStatus.APPROVED, releasable, 2, 2, List.of(),
                false, null, Instant.parse("2026-08-24T12:00:00Z"), RiskLevel.LOW, ticketRequired,
                ticket, VerificationStatus.RUNNING, null, true, List.of());
    }

    private DeploymentRequestView requestView() {
        return new DeploymentRequestView(requestId, UUID.randomUUID(), "payments-api", null,
                UUID.randomUUID(), "production", userId, "ci@example.com", "2.4.1", null, null,
                null, null, Map.of(), QueryStatus.EXECUTED, SubmissionReason.USER_SUBMITTED, null,
                null, null, null, null, 1, null, null, null, null,
                Instant.parse("2026-08-24T12:00:00Z"), List.of());
    }
}
