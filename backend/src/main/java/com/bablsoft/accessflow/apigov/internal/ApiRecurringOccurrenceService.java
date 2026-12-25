package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiConnectorQuotaExceededException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.internal.ApiExecutionService.ExecutionTrigger;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.OrganizationLookupService;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RecurrenceRuleService;
import com.bablsoft.accessflow.core.api.RolePermissionResolver;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Runs the occurrences of an approved recurring API request (#979). The parent's approval covers the
 * whole series and routing is not evaluated again, so {@link #recheck} is the only gate between that
 * approval and each call. It uses the state current at that moment and fails closed.
 *
 * <p>Deliberately not transactional: the occurrence row must be committed before the upstream call.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ApiRecurringOccurrenceService {

    /** Why a series was halted; the name is stored as {@code recurrence_halted_reason}. */
    enum HaltReason {
        ORGANIZATION_DISABLED,
        SUBMITTER_INACTIVE,
        CONNECTOR_INACTIVE,
        PERMISSION_LOST,
        PERMISSION_EXPIRED,
        OPERATION_REMOVED,
        OPERATION_MISMATCH,
        BUDGET_EXHAUSTED,
        RULE_INVALID
    }

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final ApiConnectorRepository connectorRepository;
    private final ApiRequestStateService stateService;
    private final ApiExecutionService executionService;
    private final ApiRequestAccessGuard accessGuard;
    private final ApiConnectorUsageService usageService;
    private final OrganizationLookupService organizationLookupService;
    private final UserQueryService userQueryService;
    private final RolePermissionResolver rolePermissionResolver;
    private final RecurrenceRuleService recurrenceRuleService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * Runs the due occurrence of one series, or halts or completes it. Only a deterministic failure
     * halts. Any other error before the occurrence is recorded propagates with the cursor still due, so
     * the next tick tries again; after that, the occurrence is recorded as failed.
     */
    public void executeRecurringOccurrence(UUID parentId) {
        var parent = stateService.require(parentId);
        var now = clock.instant();
        var due = parent.getRecurrenceNextRunAt();
        if (parent.getStatus() != QueryStatus.APPROVED || parent.getRecurrenceRule() == null
                || due == null || due.isAfter(now)) {
            log.debug("Skipping recurring API request {}: status={}, nextRunAt={}", parentId,
                    parent.getStatus(), due);
            return;
        }
        if (parent.getRecurrenceUntil() != null && now.isAfter(parent.getRecurrenceUntil())) {
            stateService.endRecurrence(parentId, due, null);
            return;
        }
        var refusal = recheck(parent);
        if (refusal.isPresent()) {
            halt(parent, refusal.get());
            return;
        }
        Instant next;
        try {
            next = nextRunOrNull(parent, now);
        } catch (IllegalArgumentException | DateTimeException | ArithmeticException ex) {
            log.warn("Recurring API request {} has an unusable rule: {}", parentId, ex.getMessage());
            halt(parent, HaltReason.RULE_INVALID);
            return;
        }
        var childId = stateService.createRecurringOccurrence(parentId, due, next).orElse(null);
        if (childId == null) {
            log.debug("Recurring API request {} skipped: its cursor moved, or an earlier occurrence is still "
                    + "waiting on a rate limit", parentId);
            return;
        }
        try {
            executionService.execute(childId, ExecutionTrigger.RECURRING);
        } catch (ApiConnectorQuotaExceededException ex) {
            // The occurrence stays APPROVED and ApiRequestRunJob retries it, through admitRetry.
            log.debug("Occurrence {} of recurring API request {} throttled ({}), retry at {}", childId,
                    parentId, ex.limitKind(), ex.throttledUntil());
        } catch (RuntimeException ex) {
            log.error("Occurrence {} of recurring API request {} failed unexpectedly", childId, parentId, ex);
            executionService.failOccurrence(childId, ExecutionTrigger.RECURRING);
        }
    }

    /**
     * Whether a rate-limited request may be retried now. Always true for an ordinary one. An
     * occurrence was cleared to run at its slot, which can be a day ago, so it is checked again: if
     * its series was cancelled or halted meanwhile, or the recheck fails, it is cancelled instead.
     * A series that merely completed still lets its last occurrence run.
     */
    public boolean admitRetry(UUID requestId) {
        var request = stateService.require(requestId);
        if (request.getRecurringParentId() == null) {
            return true;
        }
        var refusal = retryRefusal(request);
        if (refusal.isEmpty()) {
            return true;
        }
        if (stateService.cancelThrottledOccurrence(requestId)) {
            log.warn("Cancelled throttled occurrence {}: {}", requestId, refusal.get());
            var metadata = metadataFor(request, refusal.get());
            metadata.put("trigger", ExecutionTrigger.QUOTA_RETRY.auditValue());
            metadata.put("recurring_parent_id", request.getRecurringParentId().toString());
            audit(AuditAction.API_REQUEST_CANCELLED, request, metadata);
        }
        return false;
    }

    private Optional<String> retryRefusal(ApiRequestEntity occurrence) {
        var parent = stateService.require(occurrence.getRecurringParentId());
        if (parent.getStatus() != QueryStatus.APPROVED) {
            return Optional.of("SERIES_" + parent.getStatus().name());
        }
        if (parent.getRecurrenceHaltedReason() != null) {
            return Optional.of(parent.getRecurrenceHaltedReason());
        }
        return recheck(occurrence).map(HaltReason::name);
    }

    private Optional<HaltReason> recheck(ApiRequestEntity request) {
        if (organizationLookupService.isDisabled(request.getOrganizationId())) {
            return Optional.of(HaltReason.ORGANIZATION_DISABLED);
        }
        var submitter = userQueryService.findById(request.getSubmittedBy())
                .filter(UserView::active).orElse(null);
        if (submitter == null) {
            return Optional.of(HaltReason.SUBMITTER_INACTIVE);
        }
        var connector = connectorRepository
                .findByIdAndOrganizationId(request.getConnectorId(), request.getOrganizationId())
                .filter(ApiConnectorEntity::isActive).orElse(null);
        if (connector == null) {
            return Optional.of(HaltReason.CONNECTOR_INACTIVE);
        }
        try {
            accessGuard.requireOperationInCatalog(connector, request.getOperationId());
        } catch (ApiRequestValidationException ex) {
            return Optional.of(HaltReason.OPERATION_REMOVED);
        }
        // The executor would refuse it on every tick; the series could never run again.
        if (!accessGuard.sendsWhatItNames(connector, request.getOperationId(), storedCall(connector, request))) {
            return Optional.of(HaltReason.OPERATION_MISMATCH);
        }
        // Resolved from the role held now: a demoted admin needs a grant like anyone else.
        boolean admin = rolePermissionResolver.resolve(submitter.roleId(), submitter.role())
                .contains(Permission.QUERY_ADMIN);
        // A call approved as a write stays one, even if the catalog has since reclassified it.
        boolean write = request.isWrite()
                || accessGuard.classifyWrite(connector, request.getOperationId(), request.getVerb());
        try {
            var permission = accessGuard.requirePermission(connector, submitter.id(), admin,
                    request.getOperationId(), write, false);
            if (hasOverrides(request)) {
                accessGuard.requireOverrideCapability(permission);
            }
        } catch (ApiRequestPermissionException ex) {
            return Optional.of(accessGuard.hasOnlyExpiredGrants(connector.getId(), submitter.id())
                    ? HaltReason.PERMISSION_EXPIRED : HaltReason.PERMISSION_LOST);
        }
        // The one place a budget stops a call: elsewhere it is a routing fact a reviewer can weigh,
        // but nobody decides on an individual occurrence.
        var budgetUsed = usageService.budgetUsedPercent(connector.getId());
        if (budgetUsed != null && budgetUsed >= 100) {
            return Optional.of(HaltReason.BUDGET_EXHAUSTED);
        }
        return Optional.empty();
    }

    /** The call as stored, before variables are substituted: what submission compared. */
    private ApiOperationMatcher.SentCall storedCall(ApiConnectorEntity connector, ApiRequestEntity request) {
        return new ApiOperationMatcher.SentCall(connector.getBaseUrl(), request.getVerb(),
                request.getRequestPath(), readMap(request.getRequestHeaders()),
                readMap(request.getQueryParams()),
                request.getBodyType() == null ? ApiBodyType.RAW : request.getBodyType(),
                request.getRequestContentType(), request.getRequestBody());
    }

    /** Read as the executor reads a stored request: what does not parse is not sent. */
    private Map<String, String> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }

    private static boolean hasOverrides(ApiRequestEntity request) {
        var overrides = request.getVariableOverrides();
        return overrides != null && !overrides.isBlank() && !"{}".equals(overrides.trim());
    }

    /** Counted from now, never backfilled; null when this is the last occurrence. */
    private Instant nextRunOrNull(ApiRequestEntity parent, Instant now) {
        var next = recurrenceRuleService.firstAfter(parent.getRecurrenceRule(), now);
        var until = parent.getRecurrenceUntil();
        return next == null || (until != null && next.isAfter(until)) ? null : next;
    }

    private void halt(ApiRequestEntity parent, HaltReason reason) {
        if (!stateService.endRecurrence(parent.getId(), parent.getRecurrenceNextRunAt(), reason.name())) {
            log.debug("Recurring API request {} not halted: its cursor moved", parent.getId());
            return;
        }
        log.warn("Halted recurring API request {}: {}", parent.getId(), reason);
        var metadata = metadataFor(parent, reason.name());
        metadata.put("recurrence_rule", parent.getRecurrenceRule());
        if (parent.getRecurrenceUntil() != null) {
            metadata.put("recurrence_until", parent.getRecurrenceUntil().toString());
        }
        audit(AuditAction.RECURRING_API_SERIES_HALTED, parent, metadata);
    }

    private static Map<String, Object> metadataFor(ApiRequestEntity request, String reason) {
        var metadata = new HashMap<String, Object>();
        metadata.put("reason", reason);
        metadata.put("connector_id", request.getConnectorId().toString());
        return metadata;
    }

    private void audit(AuditAction action, ApiRequestEntity request, Map<String, Object> metadata) {
        try {
            auditLogService.record(new AuditEntry(action, AuditResourceType.API_REQUEST, request.getId(),
                    request.getOrganizationId(), null, metadata, null, null));
        } catch (RuntimeException ex) {
            log.error("Failed to audit {} for API request {}", action, request.getId(), ex);
        }
    }
}
