package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.lifecycle.api.LifecycleAction;
import com.bablsoft.accessflow.lifecycle.api.LifecycleDirectiveResolutionService;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunKind;
import com.bablsoft.accessflow.lifecycle.api.LifecycleRunStatus;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.LifecycleRunEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.RetentionPolicyEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.LifecycleRunRepository;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.RetentionPolicyRepository;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Executes STAGED retention-policy {@code lifecycle_runs} (AF-519 — previously runs were staged but
 * never executed). For each drained run it loads the policy, compiles the age window + structured
 * conditions + raw WHERE via {@link ErasurePredicateCompiler}, and applies the action through the
 * proxy {@link QueryExecutor}:
 *
 * <ul>
 *   <li>{@code HARD_DELETE} → a governed {@code DELETE FROM <table> WHERE …} (physical removal);</li>
 *   <li>{@code SOFT_DELETE} → the same DELETE, which the datasource's soft-delete directives rewrite
 *       into a marker {@code UPDATE};</li>
 *   <li>{@code PSEUDONYMIZE} → no destructive batch write: pseudonymization is enforced continuously
 *       at read time by {@link LifecycleDirectiveResolutionService}, so the run is recorded as
 *       completed (read-time-enforced) for the audit ledger.</li>
 * </ul>
 *
 * The policy is read when the run is picked up, up to one tick after it was staged, and the run
 * row takes the action and method of the policy as stored then: that is what is executed. A run
 * whose policy has been deleted or switched off does nothing and ends {@code FAILED}. Writes a
 * {@code lifecycle_runs} outcome and one audit row: {@code RETENTION_POLICY_EXECUTED} for a run
 * that ended {@code COMPLETED}, {@code RETENTION_POLICY_FAILED} for one that ended {@code FAILED}.
 * Structured condition values are bound as JDBC parameters — never string-concatenated. Mirrors
 * {@link ErasureExecutionService}.
 */
@Service
@RequiredArgsConstructor
public class RetentionPolicyExecutionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionPolicyExecutionService.class);
    private static final Pattern IDENTIFIER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    /** Why a run ended {@code FAILED}, as its audit row says it. */
    private enum FailureReason { POLICY_MISSING, POLICY_DISABLED, EXECUTION_FAILED }

    private final LifecycleRunRepository runRepository;
    private final RetentionPolicyRepository policyRepository;
    private final ErasurePredicateCompiler predicateCompiler;
    private final ErasureConditionCodec conditionCodec;
    private final LifecycleDirectiveResolutionService directiveResolutionService;
    private final QueryExecutor queryExecutor;
    private final LifecycleDatasourceGuard datasourceGuard;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** @return ids of {@code STAGED} runs of kind {@code RETENTION_POLICY}, awaiting execution. */
    @Transactional(readOnly = true)
    public List<UUID> findStagedRunIds() {
        return runRepository.findIdsByStatusAndKind(
                LifecycleRunStatus.STAGED, LifecycleRunKind.RETENTION_POLICY);
    }

    /**
     * @return {@code true} if the run was picked up and ended {@code COMPLETED} or {@code FAILED};
     *     {@code false} if it was no longer STAGED
     */
    @Transactional
    public boolean execute(UUID runId) {
        var run = runRepository.findByIdForUpdate(runId).orElse(null);
        if (run == null || run.getStatus() != LifecycleRunStatus.STAGED
                || run.getKind() != LifecycleRunKind.RETENTION_POLICY) {
            return false;
        }
        var policy = run.getPolicyId() == null ? null
                : policyRepository.findById(run.getPolicyId()).orElse(null);
        if (policy == null) {
            log.info("Retention run {} not executed: policy {} no longer exists", runId,
                    run.getPolicyId());
            fail(run, "policy no longer exists", 0);
            writeFailureAudit(run, null, FailureReason.POLICY_MISSING);
            return true;
        }
        // The run acts on the policy as it is stored now, so its row names that policy's action
        // and method, not the ones it was staged with.
        run.setAction(policy.getAction());
        run.setMethod(LifecyclePreviewCalculator.methodLabel(policy.getAction(),
                policy.getTransformType(), policy.getSoftDeleteColumn()));
        // Staged while the policy was enabled, and switched off since: nothing is deleted, marked
        // or recorded as enforced for a policy that is off.
        if (!policy.isEnabled()) {
            log.info("Retention run {} not executed: policy {} is disabled", runId, policy.getId());
            fail(run, "policy is disabled", 0);
            writeFailureAudit(run, policy, FailureReason.POLICY_DISABLED);
            return true;
        }

        try {
            if (policy.getAction() == LifecycleAction.PSEUDONYMIZE) {
                // Pseudonymization is read-time enforced; no destructive batch write is issued.
                complete(run, 0, policy.getTargetTable(), "PSEUDONYMIZE(read-time)");
                writeAudit(run, policy, 0, "PSEUDONYMIZE(read-time)");
                return true;
            }
            long affected = eraseByPolicy(policy);
            complete(run, affected, policy.getTargetTable(), run.getMethod());
            writeAudit(run, policy, affected, run.getMethod());
        } catch (RuntimeException ex) {
            log.error("Retention run {} (policy {}) failed", runId, policy.getId(), ex);
            fail(run, ex.getMessage(), 0);
            writeFailureAudit(run, policy, FailureReason.EXECUTION_FAILED);
        }
        return true;
    }

    private long eraseByPolicy(RetentionPolicyEntity policy) {
        var table = policy.getTargetTable();
        if (table == null || table.isBlank() || !IDENTIFIER.matcher(table).matches()) {
            throw new IllegalStateException("retention policy has no executable target table");
        }
        // A policy written before the create-time check may name another organization's
        // datasource; nothing is deleted there.
        datasourceGuard.requireInOrganization(policy.getDatasourceId(), policy.getOrganizationId());
        ZonedDateTime cutoff = RetentionWindow.parse(policy.getRetentionWindow())
                .cutoffFrom(ZonedDateTime.now(clock));
        var compiled = predicateCompiler.compile(policy.getId(), table, null, null,
                conditionCodec.fromJson(policy.getConditions()), policy.getRawWhere(),
                policy.getTimestampColumn(), cutoff);
        String sql = "DELETE FROM " + table
                + (compiled.whereClause() == null ? "" : " WHERE " + compiled.whereClause());
        List<SoftDeleteDirective> softDeletes = List.of();
        var directives = compiled.directives();
        if (policy.getAction() == LifecycleAction.SOFT_DELETE) {
            // The rewrite into a marker update and the live-rows filter each come from a separate
            // read of the enabled policies, not from this policy, and the proxy matches them to the
            // statement by table.
            softDeletes = directiveResolutionService.resolveSoftDeletes(
                    policy.getOrganizationId(), policy.getDatasourceId());
            var liveRows = directiveResolutionService.resolveSoftDeleteFilters(
                    policy.getOrganizationId(), policy.getDatasourceId());
            // Without its own rewrite the statement would run as written: a physical delete of the
            // rows the policy keeps. Without its own filter every run would stamp the marker again
            // on the rows an earlier run already deleted.
            boolean rewritten = softDeletes.stream().anyMatch(directive ->
                    isOwn(policy, table, directive.policyId(), directive.tableRef()));
            boolean liveRowsOnly = liveRows.stream().anyMatch(filter ->
                    isOwn(policy, table, filter.policyId(), filter.tableRef()));
            if (!rewritten || !liveRowsOnly) {
                throw new IllegalStateException(
                        "soft-delete rewrite is not in force for this policy");
            }
            directives = Stream.concat(compiled.directives().stream(), liveRows.stream()).toList();
        }
        // referencedTables drives SELECT result-cache invalidation (AF-457) — retention-expired
        // rows must not survive in cached reads.
        var request = new QueryExecutionRequest(policy.getDatasourceId(), sql, QueryType.DELETE,
                null, null, List.of(), List.of(), directives, false, null, softDeletes,
                Set.of(table.toLowerCase(Locale.ROOT)));
        var result = queryExecutor.execute(request);
        return result instanceof UpdateExecutionResult u ? u.rowsAffected() : 0;
    }

    private static boolean isOwn(RetentionPolicyEntity policy, String table, UUID policyId,
                                 String tableRef) {
        return policy.getId().equals(policyId) && table.equals(tableRef);
    }

    private void complete(LifecycleRunEntity run, long affected, String table, String method) {
        run.setStatus(LifecycleRunStatus.COMPLETED);
        run.setAffectedRows(affected);
        run.setMethod(method);
        run.setMatchedTables(matchedTables(table, affected));
        var now = clock.instant();
        run.setStartedAt(run.getStartedAt() == null ? now : run.getStartedAt());
        run.setFinishedAt(now);
        run.setUpdatedAt(now);
        runRepository.save(run);
    }

    private void fail(LifecycleRunEntity run, String reason, long affected) {
        run.setStatus(LifecycleRunStatus.FAILED);
        run.setAffectedRows(affected);
        run.setFailureReason(reason);
        var now = clock.instant();
        run.setStartedAt(run.getStartedAt() == null ? now : run.getStartedAt());
        run.setFinishedAt(now);
        run.setUpdatedAt(now);
        runRepository.save(run);
    }

    private String matchedTables(String table, long affected) {
        var arr = objectMapper.createArrayNode();
        arr.add(objectMapper.createObjectNode().put("table", table).put("affected_rows", affected));
        return objectMapper.writeValueAsString(arr);
    }

    private void writeAudit(LifecycleRunEntity run, RetentionPolicyEntity policy, long affected,
                            String method) {
        record(AuditAction.RETENTION_POLICY_EXECUTED, run, policy.getId(),
                policy.getOrganizationId(),
                Map.of("affected_rows", affected, "table",
                        policy.getTargetTable() == null ? "" : policy.getTargetTable(),
                        "method", method == null ? "" : method,
                        "action", policy.getAction().name()));
    }

    /**
     * The audit row of a run that ended {@code FAILED}. Nothing of the error is copied: an
     * error's message can quote the values of a row. What is known of the error stays in the
     * run's {@code failure_reason} and in the log; {@code run_id} is the key to both.
     */
    private void writeFailureAudit(LifecycleRunEntity run, RetentionPolicyEntity policy,
                                   FailureReason reason) {
        var metadata = new HashMap<String, Object>();
        metadata.put("reason", reason.name().toLowerCase(Locale.ROOT));
        metadata.put("run_id", run.getId().toString());
        metadata.put("action", (policy == null ? run.getAction() : policy.getAction()).name());
        if (policy != null && policy.getTargetTable() != null) {
            metadata.put("table", policy.getTargetTable());
        }
        record(AuditAction.RETENTION_POLICY_FAILED, run, run.getPolicyId(),
                run.getOrganizationId(), metadata);
    }

    private void record(AuditAction action, LifecycleRunEntity run, UUID policyId,
                        UUID organizationId, Map<String, Object> metadata) {
        try {
            auditLogService.record(new AuditEntry(action, AuditResourceType.RETENTION_POLICY,
                    policyId, organizationId, null, metadata, null, null));
        } catch (RuntimeException ex) {
            log.error("Audit write failed: {} for retention run {} (policy {})", action,
                    run.getId(), policyId, ex);
        }
    }
}
