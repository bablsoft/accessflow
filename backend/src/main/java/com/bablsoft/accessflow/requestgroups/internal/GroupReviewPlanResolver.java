package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallAccessPolicy;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.ReviewerEligibilityService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Aggregates the {@link ReviewPlanSnapshot} of every distinct member target into a single group-level
 * review resolution. The eligible approvers are the <strong>union</strong> across all member plans;
 * the group requires human approval if <em>any</em> member plan does, and the per-stage threshold is
 * the maximum across member plans so that <em>every</em> member plan is satisfied — no member's
 * policy is weakened by bundling. A query member whose datasource has no review plan makes the group
 * require review, as the same query would on its own (#1517), and so does an API member whose
 * connector was deleted: its plan is unknown, so it must not be read as "no review needed". An API
 * member also carries its connector's own review settings into the group: the require-review flag
 * for its kind of call when the connector has no plan, and the rule that a call naming no catalog
 * operation is always reviewed.
 */
@Component
@RequiredArgsConstructor
public class GroupReviewPlanResolver {

    private static final Logger log = LoggerFactory.getLogger(GroupReviewPlanResolver.class);

    private final ReviewPlanLookupService reviewPlanLookupService;
    private final ReviewerEligibilityService reviewerEligibilityService;
    private final ApiCallAccessPolicy apiCallAccessPolicy;

    /**
     * The aggregated review requirement for a group (single approval stage = 1).
     * {@code eligibleRoleNames} are role NAMES (system or custom), matched case-insensitively.
     */
    public record GroupReviewResolution(
            boolean requiresHumanApproval,
            int requiredApprovals,
            Set<UUID> eligibleUserIds,
            Set<String> eligibleRoleNames) {
    }

    public GroupReviewResolution resolve(RequestGroupEntity group, List<RequestGroupItemEntity> items) {
        boolean requiresHuman = false;
        int requiredApprovals = 0;
        Set<UUID> eligibleUserIds = new HashSet<>();
        Set<String> eligibleRoleNames = new HashSet<>();

        for (RequestGroupItemEntity item : items) {
            var memberPlan = planFor(group, item);
            var plan = memberPlan.plan();
            if (plan.isEmpty()) {
                // Adds no approvers of its own, so only REVIEW_OVERRIDE holders can decide a group
                // made only of such members.
                if (memberPlan.reviewWithoutPlan()) {
                    requiresHuman = true;
                    requiredApprovals = Math.max(requiredApprovals, 1);
                }
                continue;
            }
            var snapshot = plan.get();
            if (snapshot.requiresHumanApproval() || memberPlan.reviewWhateverThePlanSays()) {
                requiresHuman = true;
                requiredApprovals = Math.max(requiredApprovals, snapshot.minApprovalsRequired());
            }
            for (ApproverRule rule : snapshot.approvers()) {
                if (rule.userId() != null) {
                    eligibleUserIds.add(rule.userId());
                }
                if (rule.role() != null) {
                    eligibleRoleNames.add(rule.role());
                }
            }
            if (item.getTargetKind() == RequestGroupTargetKind.QUERY && item.getDatasourceId() != null) {
                reviewerEligibilityService.findEligibleReviewerIds(item.getDatasourceId())
                        .ifPresent(eligibleUserIds::addAll);
            }
        }
        return new GroupReviewResolution(requiresHuman, Math.max(requiredApprovals, requiresHuman ? 1 : 0),
                Set.copyOf(eligibleUserIds), Set.copyOf(eligibleRoleNames));
    }

    /**
     * The distinct review plans of the group's members, in member order — the plans whose approver
     * rules {@link #resolve} unions. Propagates a plan lookup failure, like {@link #resolve}.
     */
    public List<ReviewPlanSnapshot> memberPlans(RequestGroupEntity group,
                                                List<RequestGroupItemEntity> items) {
        Map<UUID, ReviewPlanSnapshot> plans = new LinkedHashMap<>();
        for (RequestGroupItemEntity item : items) {
            planFor(group, item).plan().ifPresent(plan -> plans.putIfAbsent(plan.id(), plan));
        }
        return List.copyOf(plans.values());
    }

    /**
     * A member's plan, whether the member needs a human when it has none, and whether it needs one
     * even under a plan that waives approval.
     */
    private record MemberPlan(Optional<ReviewPlanSnapshot> plan, boolean reviewWithoutPlan,
                              boolean reviewWhateverThePlanSays) {
    }

    private MemberPlan planFor(RequestGroupEntity group, RequestGroupItemEntity item) {
        try {
            if (item.getTargetKind() == RequestGroupTargetKind.QUERY) {
                // A query on a datasource with no review plan goes to review on its own (#1517), so
                // bundling must not auto-approve it.
                return new MemberPlan(
                        reviewPlanLookupService.findForDatasource(item.getDatasourceId()), true, false);
            }
            var need = apiCallAccessPolicy.reviewNeed(item.getApiConnectorId(), group.getOrganizationId(),
                    item.getOperationId(), item.getVerb());
            if (need.isEmpty()) {
                return new MemberPlan(Optional.empty(), true, false);
            }
            // As ApiDecisionEvaluator decides the same call on its own: without a plan the
            // connector's flag for this kind of call decides, and a call that names no catalog
            // operation is reviewed whatever the flags and the plan say.
            boolean unnamed = need.get().namesNoCatalogOperation();
            return new MemberPlan(Optional.ofNullable(need.get().reviewPlanId())
                    .flatMap(reviewPlanLookupService::findById),
                    need.get().requiredByConnector() || unnamed, unnamed);
        } catch (RuntimeException ex) {
            // Resolution must fail safe toward review: an unresolvable plan should never silently
            // drop the human-approval requirement, so we treat it as "needs review" upstream.
            log.warn("Failed to resolve review plan for group {} item {}: {}",
                    group.getId(), item.getId(), ex.getMessage());
            throw ex;
        }
    }
}
