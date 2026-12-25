package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorLimitKind;
import com.bablsoft.accessflow.apigov.api.ApiConnectorQuotaExceededException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService.ExecutionTrigger;
import com.bablsoft.accessflow.apigov.internal.EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.OrganizationLookupService;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RolePermissionResolver;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.DefaultRecurrenceRuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiRecurringOccurrenceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T09:00:00Z");
    private static final Instant DUE = NOW.minusSeconds(30);
    private static final Instant UNTIL = NOW.plus(Duration.ofDays(10));

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private ApiRequestStateService stateService;
    @Mock private ApiExecutionService executionService;
    @Mock private EffectiveApiConnectorPermissionResolver permissionResolver;
    @Mock private ApiSchemaService schemaService;
    @Mock private ApiConnectorUsageService usageService;
    @Mock private OrganizationLookupService organizationLookupService;
    @Mock private UserQueryService userQueryService;
    @Mock private RolePermissionResolver rolePermissionResolver;
    @Mock private AuditLogService auditLogService;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID childId = UUID.randomUUID();

    private ApiRecurringOccurrenceService service;
    private ApiConnectorEntity connector;
    private ApiRequestEntity parent;

    @BeforeEach
    void setUp() {
        service = new ApiRecurringOccurrenceService(connectorRepository, stateService, executionService,
                new ApiRequestAccessGuard(permissionResolver, schemaService), usageService,
                organizationLookupService, userQueryService, rolePermissionResolver, new DefaultRecurrenceRuleService(), auditLogService,
                new tools.jackson.databind.ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(orgId);
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.example.com");
        parent = request();
        parent.setRecurrenceRule("P1D");
        parent.setRecurrenceUntil(UNTIL);
        parent.setRecurrenceNextRunAt(DUE);

        lenient().when(connectorRepository.findByIdAndOrganizationId(connector.getId(), orgId))
                .thenReturn(Optional.of(connector));
        lenient().when(schemaService.listOperations(any(), any())).thenReturn(List.of());
        givenSubmitter(true);
        givenGrant(true, false, false);
        lenient().when(rolePermissionResolver.resolve(any(), any())).thenReturn(Set.of());
        lenient().when(stateService.createRecurringOccurrence(any(), any(), any())).thenReturn(Optional.of(childId));
        lenient().when(stateService.endRecurrence(any(), any(), any())).thenReturn(true);
        lenient().when(stateService.cancelThrottledOccurrence(any())).thenReturn(true);
    }

    private ApiRequestEntity request() {
        var entity = new ApiRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(orgId);
        entity.setConnectorId(connector.getId());
        entity.setSubmittedBy(userId);
        entity.setVerb("GET");
        entity.setRequestPath("/charges");
        entity.setStatus(QueryStatus.APPROVED);
        lenient().when(stateService.require(entity.getId())).thenReturn(entity);
        return entity;
    }

    private void givenSubmitter(boolean active) {
        lenient().when(userQueryService.findById(userId)).thenReturn(Optional.of(new UserView(userId, "a@example.com",
                "Ada", UserRoleType.ANALYST, orgId, active, AuthProviderType.LOCAL, null, null, null, false, NOW)));
    }

    private void givenGrant(boolean read, boolean write, boolean override) {
        lenient().when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.of(
                new ResolvedApiConnectorPermission(connector.getId(), userId, read, write, false, override,
                        List.of(), List.of(), null)));
    }

    private void run() {
        service.executeRecurringOccurrence(parent.getId());
    }

    private void assertRuns() {
        run();
        verify(executionService).execute(childId, ExecutionTrigger.RECURRING);
        verify(stateService, never()).endRecurrence(any(), any(), any());
        verify(auditLogService, never()).record(any());
    }

    private AuditEntry assertHalts(String reason) {
        run();
        verify(stateService).endRecurrence(parent.getId(), DUE, reason);
        assertNothingRan();
        var entry = auditEntry();
        assertThat(entry.action()).isEqualTo(AuditAction.RECURRING_API_SERIES_HALTED);
        assertThat(entry.resourceType()).isEqualTo(AuditResourceType.API_REQUEST);
        assertThat(entry.resourceId()).isEqualTo(parent.getId());
        assertThat(entry.actorId()).isNull();
        assertThat(entry.metadata()).containsEntry("reason", reason)
                .containsEntry("connector_id", connector.getId().toString());
        return entry;
    }

    private AuditEntry auditEntry() {
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        return captor.getValue();
    }

    private void assertNothingRan() {
        verify(stateService, never()).createRecurringOccurrence(any(), any(), any());
        verify(executionService, never()).execute(any(), any());
    }

    @Test
    void runsTheDueOccurrenceAndCountsTheNextFromNow() {
        assertRuns();
        verify(stateService).createRecurringOccurrence(parent.getId(), DUE, NOW.plus(Duration.ofDays(1)));
    }

    @Test
    void theLastOccurrenceLeavesNoNextRun() {
        parent.setRecurrenceUntil(NOW.plus(Duration.ofHours(23)));

        assertRuns();
        verify(stateService).createRecurringOccurrence(parent.getId(), DUE, null);
    }

    @Test
    void aRuleWithNoFurtherMatchLeavesNoNextRun() {
        parent.setRecurrenceRule("0 0 0 30 2 *");
        parent.setRecurrenceUntil(null);

        assertRuns();
        verify(stateService).createRecurringOccurrence(parent.getId(), DUE, null);
    }

    @Test
    void anythingButADueApprovedSeriesIsSkipped() {
        parent.setRecurrenceNextRunAt(NOW.plusSeconds(1));
        run();
        parent.setRecurrenceNextRunAt(null);
        run();
        parent.setRecurrenceNextRunAt(DUE);
        parent.setStatus(QueryStatus.CANCELLED);
        run();
        parent.setStatus(QueryStatus.APPROVED);
        parent.setRecurrenceRule(null);
        run();

        assertNothingRan();
        verify(stateService, never()).endRecurrence(any(), any(), any());
    }

    @Test
    void aSeriesPastItsEndCompletesWithoutAReasonOrAnAuditRow() {
        parent.setRecurrenceUntil(NOW.minusSeconds(1));

        run();

        verify(stateService).endRecurrence(parent.getId(), DUE, null);
        verify(auditLogService, never()).record(any());
        assertNothingRan();
    }

    @Test
    void haltsWhenTheOrganizationIsDisabled() {
        when(organizationLookupService.isDisabled(orgId)).thenReturn(true);
        assertHalts("ORGANIZATION_DISABLED");
    }

    @Test
    void haltsWhenTheSubmitterIsInactive() {
        givenSubmitter(false);
        assertHalts("SUBMITTER_INACTIVE");
    }

    @Test
    void haltsWhenTheSubmitterNoLongerExists() {
        when(userQueryService.findById(userId)).thenReturn(Optional.empty());
        assertHalts("SUBMITTER_INACTIVE");
    }

    @Test
    void haltsWhenTheConnectorIsInactive() {
        connector.setActive(false);
        assertHalts("CONNECTOR_INACTIVE");
    }

    @Test
    void haltsWhenTheOperationLeftTheCatalog() {
        parent.setOperationId("listCharges");
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("other", "GET", "/other", null, false, null, null)));
        assertHalts("OPERATION_REMOVED");
    }

    @Test
    void haltsWhenTheStoredCallIsNoLongerTheOperationItNames() {
        parent.setOperationId("listCharges");
        // A new schema revision moved the operation: the stored call would now reach something else.
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("listCharges", "GET", "/v2/charges", null, false, null, null)));
        assertHalts("OPERATION_MISMATCH");
    }

    @Test
    void haltsOnAStoredHeaderThatRetargetsTheCall() {
        parent.setOperationId("listCharges");
        parent.setRequestHeaders("{\"X-HTTP-Method-Override\":\"DELETE\"}");
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("listCharges", "GET", "/charges", null, false, null, null)));
        assertHalts("OPERATION_MISMATCH");
    }

    @Test
    void runsWhileTheStoredCallIsStillItsOperation() {
        parent.setOperationId("listCharges");
        parent.setRequestHeaders("{\"Accept\":\"application/json\"}");
        parent.setQueryParams("{\"limit\":\"10\"}");
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("listCharges", "GET", "/charges", null, false, null, null)));
        assertRuns();
    }

    @Test
    void haltsWhenTheGrantIsGone() {
        when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.empty());

        var entry = assertHalts("PERMISSION_LOST");

        assertThat(entry.metadata()).containsEntry("recurrence_rule", "P1D")
                .containsEntry("recurrence_until", UNTIL.toString());
    }

    @Test
    void haltsWhenTheGrantHasExpired() {
        when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.empty());
        when(permissionResolver.hasOnlyExpiredGrants(connector.getId(), userId)).thenReturn(true);
        parent.setRecurrenceUntil(null);

        assertThat(assertHalts("PERMISSION_EXPIRED").metadata()).doesNotContainKey("recurrence_until");
    }

    @Test
    void aCallApprovedAsAWriteStaysOneAfterTheCatalogReclassifiesIt() {
        parent.setOperationId("search");
        parent.setRequestPath("/search");
        parent.setWrite(true);
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("search", "GET", "/search", null, false, null, null)));
        assertHalts("PERMISSION_LOST");
    }

    @Test
    void aCallTheCatalogNowCallsAWriteNeedsWriteAccess() {
        parent.setOperationId("search");
        parent.setRequestPath("/search");
        when(schemaService.listOperations(any(), any())).thenReturn(List.of(
                new ApiOperation("search", "GET", "/search", null, true, null, null)));
        assertHalts("PERMISSION_LOST");
    }

    @Test
    void variableOverridesNeedTheOverrideCapability() {
        parent.setVariableOverrides("{\"tenant\":\"eu\"}");
        assertHalts("PERMISSION_LOST");
    }

    @Test
    void variableOverridesRunWithTheOverrideCapability() {
        parent.setVariableOverrides("{\"tenant\":\"eu\"}");
        givenGrant(true, false, true);
        assertRuns();
    }

    @Test
    void aCurrentAdminNeedsNoGrant() {
        when(permissionResolver.resolve(connector.getId(), userId)).thenReturn(Optional.empty());
        when(rolePermissionResolver.resolve(any(), eq(UserRoleType.ANALYST)))
                .thenReturn(Set.of(Permission.QUERY_ADMIN));
        assertRuns();
    }

    @Test
    void haltsWhenTheMonthlyBudgetIsUsedUp() {
        when(usageService.budgetUsedPercent(connector.getId())).thenReturn(100);
        assertHalts("BUDGET_EXHAUSTED");
    }

    @Test
    void runsWhileSomeBudgetIsLeft() {
        when(usageService.budgetUsedPercent(connector.getId())).thenReturn(99);
        assertRuns();
    }

    @Test
    void haltsOnAStoredRuleThatNoLongerParses() {
        parent.setRecurrenceRule("nonsense");
        assertHalts("RULE_INVALID");
    }

    @Test
    void haltsOnAStoredRuleThatOverflows() {
        parent.setRecurrenceRule("P106751991167300D");
        assertHalts("RULE_INVALID");
    }

    @Test
    void aHaltThatLostTheRaceIsNotAudited() {
        givenSubmitter(false);
        when(stateService.endRecurrence(any(), any(), any())).thenReturn(false);

        run();

        verify(auditLogService, never()).record(any());
        assertNothingRan();
    }

    @Test
    void aFailedAuditWriteDoesNotUndoTheHalt() {
        givenSubmitter(false);
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());

        run();

        verify(stateService).endRecurrence(parent.getId(), DUE, "SUBMITTER_INACTIVE");
    }

    @Test
    void anotherReplicaWinningTheSlotMeansNoCall() {
        when(stateService.createRecurringOccurrence(any(), any(), any())).thenReturn(Optional.empty());

        run();

        verify(executionService, never()).execute(any(), any());
    }

    @Test
    void aThrottledOccurrenceIsLeftForTheRetryJob() {
        when(executionService.execute(childId, ExecutionTrigger.RECURRING)).thenThrow(
                new ApiConnectorQuotaExceededException(connector.getId(), ApiConnectorLimitKind.MINUTE, 20,
                        NOW.plusSeconds(20)));

        assertRuns();
    }

    @Test
    void aTransientErrorPropagatesInsteadOfHalting() {
        when(userQueryService.findById(userId)).thenThrow(new IllegalStateException("database unavailable"));

        assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class);
        verify(stateService, never()).endRecurrence(any(), any(), any());
        assertNothingRan();
    }

    @Test
    void anUnexpectedErrorDuringTheCallFailsTheOccurrence() {
        when(executionService.execute(childId, ExecutionTrigger.RECURRING))
                .thenThrow(new IllegalStateException("credentials cannot be decrypted"));

        assertRuns();

        verify(executionService).failOccurrence(childId, ExecutionTrigger.RECURRING);
    }

    private ApiRequestEntity occurrence() {
        var occurrence = request();
        occurrence.setRecurringParentId(parent.getId());
        return occurrence;
    }

    @Test
    void anOrdinaryThrottledRequestIsRetriedWithoutARecheck() {
        var ordinary = request();
        givenSubmitter(false);

        assertThat(service.admitRetry(ordinary.getId())).isTrue();
    }

    @Test
    void anOccurrenceThatStillPassesIsRetried() {
        assertThat(service.admitRetry(occurrence().getId())).isTrue();
        verify(stateService, never()).cancelThrottledOccurrence(any());
    }

    @Test
    void theLastOccurrenceOfACompletedSeriesIsStillRetried() {
        parent.setRecurrenceNextRunAt(null);

        assertThat(service.admitRetry(occurrence().getId())).isTrue();
    }

    @Test
    void aCancelledSeriesCancelsItsThrottledOccurrence() {
        parent.setStatus(QueryStatus.CANCELLED);
        assertRetryCancelled("SERIES_CANCELLED");
    }

    @Test
    void aHaltedSeriesCancelsItsThrottledOccurrence() {
        parent.setRecurrenceHaltedReason("PERMISSION_LOST");
        assertRetryCancelled("PERMISSION_LOST");
    }

    @Test
    void aFailedRecheckCancelsTheThrottledOccurrenceButNotTheSeries() {
        connector.setActive(false);
        assertRetryCancelled("CONNECTOR_INACTIVE");
        verify(stateService, never()).endRecurrence(any(), any(), any());
    }

    @Test
    void anOccurrenceThatMovedOnMeanwhileIsNotAuditedAsCancelled() {
        parent.setStatus(QueryStatus.CANCELLED);
        when(stateService.cancelThrottledOccurrence(any())).thenReturn(false);

        assertThat(service.admitRetry(occurrence().getId())).isFalse();
        verify(auditLogService, never()).record(any());
    }

    private void assertRetryCancelled(String reason) {
        var occurrence = occurrence();

        assertThat(service.admitRetry(occurrence.getId())).isFalse();

        verify(stateService).cancelThrottledOccurrence(occurrence.getId());
        var entry = auditEntry();
        assertThat(entry.action()).isEqualTo(AuditAction.API_REQUEST_CANCELLED);
        assertThat(entry.resourceId()).isEqualTo(occurrence.getId());
        assertThat(entry.actorId()).isNull();
        assertThat(entry.metadata()).containsEntry("reason", reason).containsEntry("trigger", "quota_retry")
                .containsEntry("recurring_parent_id", parent.getId().toString());
    }
}
