package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewDecisionSnapshot;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.ReviewStages;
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
 * a role is never expanded into its members, and a named user is not checked for datasource scope
 * or {@code QUERY_REVIEW}. Advisory: the review service alone decides who may act.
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
        // The shared definition of "current stage" — the one the review service authorizes against.
        int currentStage = ReviewStages.current(plan, snapshots(query), required);
        var stages = plan.approvers().stream()
                .map(ApproverRule::stage).distinct().sorted()
                .map(stage -> stageProgress(plan, query, stage, currentStage, required))
                .toList();
        return Optional.of(new ReviewProgress(currentStage, required, stages));
    }

    private StageProgress stageProgress(ReviewPlanSnapshot plan, QueryDetailView query, int stage,
                                        int currentStage, int required) {
        var granted = approvalsAt(query, stage);
        StageState state;
        if (granted >= required) {
            state = StageState.COMPLETED;
        } else if (stage == currentStage) {
            state = StageState.CURRENT;
        } else {
            state = StageState.UPCOMING;
        }
        return new StageProgress(stage, granted, state,
                state == StageState.COMPLETED ? List.of() : pendingAt(plan, query, stage));
    }

    private static List<ReviewDecisionSnapshot> snapshots(QueryDetailView query) {
        return query.reviewDecisions().stream()
                .map(d -> new ReviewDecisionSnapshot(d.id(), query.id(), d.reviewer().id(),
                        d.decision(), d.comment(), d.stage(), d.decidedAt()))
                .toList();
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
            // A rule may carry both halves; the review service honours either, so both are listed.
            if (rule.userId() != null
                    && !spent.contains(rule.userId()) && !isSubmitterIdentity(query, rule.userId())
                    && seenUsers.add(rule.userId())) {
                userQueryService.findById(rule.userId())
                        .filter(UserView::active)
                        .ifPresent(user -> pending.add(new PendingApprover(
                                new QueryDetailView.ReviewerRef(user.id(), user.email(),
                                        user.displayName(), user.roleName()), null)));
            }
            if (rule.role() != null && seenRoles.add(rule.role().toLowerCase(Locale.ROOT))) {
                pending.add(new PendingApprover(null, rule.role()));
            }
        }
        return pending;
    }

    /**
     * Users whose vote at this stage is already used — their own or a delegate's, of any decision
     * type: one decision per reviewer per stage, so someone who requested changes cannot approve.
     */
    private static Set<UUID> spentAuthorities(QueryDetailView query, int stage) {
        Set<UUID> spent = new LinkedHashSet<>();
        query.reviewDecisions().stream()
                .filter(d -> d.stage() == stage)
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
