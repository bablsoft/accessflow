package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/**
 * Decides where a request group goes when it leaves {@code PENDING_AI}: to review when a member plan
 * needs a human, when a member's analysis failed or when a member has a BLOCK SQL review finding,
 * else to {@code APPROVED}. Shared by {@link GroupAiAnalysisListener} and
 * {@link StrandedGroupAnalysisReconciler}, so a recovered group passes the same checks.
 */
@Component
@RequiredArgsConstructor
class GroupAnalysisRouter {

    private static final Logger log = LoggerFactory.getLogger(GroupAnalysisRouter.class);

    private final RequestGroupRepository groupRepository;
    private final DatasourceLookupService datasourceLookupService;
    private final ApiConnectorAdminService apiConnectorAdminService;
    private final GroupReviewPlanResolver reviewPlanResolver;
    private final RequestGroupStateService stateService;
    private final SqlReviewFindingService sqlReviewFindingService;
    private final AuditLogService auditLogService;
    private final PlatformTransactionManager transactionManager;

    /**
     * Runs a call with the caller's transaction suspended. The services behind it are
     * {@code @Transactional} and would otherwise join that transaction: one that throws marks it
     * rollback-only, so catching the exception is not enough — the commit still fails and the group
     * stays in {@code PENDING_AI}. Not {@code REQUIRES_NEW}, because a failure swallowed inside the
     * call (the best-effort cost estimate) would then roll back an analysis that succeeded. The
     * suspended transaction keeps its connection, so a call needs a second one from the pool.
     */
    TransactionTemplate outsideTransaction() {
        var template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        return template;
    }

    /**
     * Whether the member's target has no AI analysis to run, by the rule its standalone request
     * follows: a datasource must have it disabled, a connector may also just have no AI
     * configuration bound. Unknown counts as "no", so the group goes to review.
     */
    boolean isAiSwitchedOff(RequestGroupEntity group, RequestGroupItemEntity item) {
        try {
            if (item.getTargetKind() == RequestGroupTargetKind.QUERY) {
                return datasourceLookupService.findById(item.getDatasourceId())
                        .map(datasource -> !datasource.aiAnalysisEnabled())
                        .orElse(false);
            }
            var connector = apiConnectorAdminService.getForAdmin(item.getApiConnectorId(),
                    group.getOrganizationId());
            return !connector.aiAnalysisEnabled() || connector.aiConfigId() == null;
        } catch (RuntimeException ex) {
            log.warn("AI settings lookup failed for group {} member {}: {}", group.getId(),
                    item.getId(), ex.getMessage());
            return false;
        }
    }

    /**
     * Resolves the group's review requirement and moves it out of {@code PENDING_AI}. Must run in
     * the caller's transaction.
     *
     * @param analysisFailed whether a member that should have been analyzed was not; it forces a
     *                       human review whatever the members' plans say
     */
    void route(RequestGroupEntity group, List<RequestGroupItemEntity> items,
                       boolean analysisFailed) {
        boolean requiresReview;
        int requiredApprovals;
        try {
            var resolution = outsideTransaction().execute(
                    status -> reviewPlanResolver.resolve(group, items));
            requiresReview = resolution.requiresHumanApproval() || analysisFailed;
            requiredApprovals = Math.max(1, resolution.requiredApprovals());
        } catch (RuntimeException ex) {
            // Fail closed toward review when plan resolution is impossible.
            log.warn("Group {} review-plan resolution failed; routing to review: {}", group.getId(),
                    ex.getMessage());
            requiresReview = true;
            requiredApprovals = 1;
        }
        // A BLOCK SQL review finding on any query member forces the whole group to a human (#864).
        // Read from what submit() persisted, never re-evaluated here. Audited only when it changed
        // the outcome — a group the plans already sent to review owes no SQL_REVIEW_BLOCKED row.
        var blocking = blockingFindings(items);
        boolean suppressedGroupApproval = !requiresReview && !blocking.isEmpty();
        if (suppressedGroupApproval) {
            requiresReview = true;
        }
        if (requiresReview) {
            group.setRequiredApprovals(requiredApprovals);
            groupRepository.save(group);
            stateService.apply(group, RequestGroupStatus.PENDING_REVIEW);
            if (suppressedGroupApproval) {
                auditSqlReviewBlocked(group, blocking);
            }
        } else {
            stateService.apply(group, RequestGroupStatus.APPROVED);
        }
    }

    /** BLOCK findings keyed by member id, in member order; members without one are absent. */
    private LinkedHashMap<UUID, List<String>> blockingFindings(List<RequestGroupItemEntity> items) {
        var byItem = sqlReviewFindingService.findByGroupItems(
                items.stream().map(RequestGroupItemEntity::getId).toList());
        var blocking = new LinkedHashMap<UUID, List<String>>();
        for (var item : items) {
            var ruleIds = byItem.getOrDefault(item.getId(), List.of()).stream()
                    .filter(SqlReviewFinding::isBlocking)
                    .map(SqlReviewFinding::ruleId)
                    .distinct()
                    .sorted()
                    .toList();
            if (!ruleIds.isEmpty()) {
                blocking.put(item.getId(), ruleIds);
            }
        }
        return blocking;
    }

    private void auditSqlReviewBlocked(RequestGroupEntity group, LinkedHashMap<UUID, List<String>> blocking) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("trigger", "sql_review");
        metadata.put("blocking_rule_ids",
                blocking.values().stream().flatMap(List::stream).distinct().sorted().toList());
        metadata.put("blocking_item_ids", List.copyOf(blocking.keySet()));
        metadata.put("suppressed_paths", List.of("GROUP_REVIEW_PLAN"));
        try {
            auditLogService.record(new AuditEntry(AuditAction.SQL_REVIEW_BLOCKED,
                    AuditResourceType.REQUEST_GROUP, group.getId(), group.getOrganizationId(), null,
                    metadata, null, null));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for SQL_REVIEW_BLOCKED on group {}", group.getId(), ex);
        }
    }
}
