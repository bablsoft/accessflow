package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.workflow.internal.ReviewProgress.PendingApprover;
import com.bablsoft.accessflow.workflow.internal.ReviewProgress.StageProgress;
import com.bablsoft.accessflow.workflow.internal.ReviewProgress.StageState;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingDecisionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Builds the approval progress shown on the query detail timeline (#1312). Pending approvers are
 * reported at rule level: a rule naming a user yields that user, a role rule yields the role —
 * a role is never expanded into its members.
 */
@Service
@RequiredArgsConstructor
public class ReviewProgressService {

    private final ReviewPlanLookupService reviewPlanLookupService;
    private final RoutingDecisionService routingDecisionService;
    private final UserQueryService userQueryService;

    @Transactional(readOnly = true)
    public Optional<ReviewProgress> forQuery(QueryDetailView query) {
        if (query.status() != QueryStatus.PENDING_REVIEW) {
            return Optional.empty();
        }
        var plan = reviewPlanLookupService.findForDatasource(query.datasourceId()).orElse(null);
        if (plan == null || plan.approvers() == null || plan.approvers().isEmpty()) {
            return Optional.empty();
        }
        // Same rule as DefaultReviewService: a routing override wins over the plan's value.
        int required = routingDecisionService.findEffectiveMinApprovals(query.id())
                .orElseGet(plan::minApprovalsRequired);
        var stageNumbers = plan.approvers().stream()
                .map(ApproverRule::stage).distinct().sorted().toList();
        var stages = new ArrayList<StageProgress>();
        Integer currentStage = null;
        for (int stage : stageNumbers) {
            var granted = approvalsAt(query, stage);
            StageState state;
            if (granted >= required) {
                state = StageState.COMPLETED;
            } else if (currentStage == null) {
                state = StageState.CURRENT;
                currentStage = stage;
            } else {
                state = StageState.UPCOMING;
            }
            stages.add(new StageProgress(stage, granted, state,
                    state == StageState.COMPLETED ? List.of() : pendingAt(plan, query, stage)));
        }
        return Optional.of(new ReviewProgress(
                currentStage != null ? currentStage : plan.maxStage(), required, stages));
    }

    private static int approvalsAt(QueryDetailView query, int stage) {
        return (int) query.reviewDecisions().stream()
                .filter(d -> d.stage() == stage && d.decision() == DecisionType.APPROVED)
                .count();
    }

    private List<PendingApprover> pendingAt(ReviewPlanSnapshot plan, QueryDetailView query,
                                            int stage) {
        var spent = spentAuthorities(query, stage);
        Set<UUID> seenUsers = new LinkedHashSet<>();
        Set<String> seenRoles = new LinkedHashSet<>();
        var pending = new ArrayList<PendingApprover>();
        for (ApproverRule rule : plan.approvers()) {
            if (rule.stage() != stage) {
                continue;
            }
            if (rule.userId() != null) {
                if (!spent.contains(rule.userId()) && !isSubmitterIdentity(query, rule.userId())
                        && seenUsers.add(rule.userId())) {
                    userQueryService.findById(rule.userId())
                            .filter(UserView::active)
                            .ifPresent(user -> pending.add(new PendingApprover(
                                    new QueryDetailView.ReviewerRef(user.id(), user.email(),
                                            user.displayName(), user.roleName()), null)));
                }
            } else if (rule.role() != null && seenRoles.add(rule.role().toLowerCase(Locale.ROOT))) {
                pending.add(new PendingApprover(null, rule.role()));
            }
        }
        return pending;
    }

    /** Users whose approval at this stage is already used — their own vote or a delegate's. */
    private static Set<UUID> spentAuthorities(QueryDetailView query, int stage) {
        Set<UUID> spent = new LinkedHashSet<>();
        query.reviewDecisions().stream()
                .filter(d -> d.stage() == stage && d.decision() == DecisionType.APPROVED)
                .forEach(d -> {
                    spent.add(d.reviewer().id());
                    if (d.onBehalfOf() != null) {
                        spent.add(d.onBehalfOf().id());
                    }
                });
        return spent;
    }

    private static boolean isSubmitterIdentity(QueryDetailView query, UUID userId) {
        return userId.equals(query.submittedByUserId())
                || Objects.equals(userId, query.onBehalfOfUserId());
    }
}
