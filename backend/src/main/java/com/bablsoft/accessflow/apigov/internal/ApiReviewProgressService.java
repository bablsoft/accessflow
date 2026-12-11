package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView.PendingApprover;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView.Stage;
import com.bablsoft.accessflow.apigov.api.ApiReviewProgressView.StageState;
import com.bablsoft.accessflow.apigov.api.ApiReviewerRef;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiReviewDecisionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Builds the approval progress shown on the API request detail page (#1360) — the apigov
 * counterpart of the query timeline's progress. Pending approvers are reported at rule level: a
 * rule naming a user yields that user, a role rule yields the role, never its members. A request
 * whose plan yields no stage-1 rule still reports its counts, with nobody named. That covers two
 * cases the block does not tell apart: no plan (or a plan with no approver rules), where any
 * {@code API_REQUEST_REVIEW} holder may decide, and a plan whose rules all sit at later stages,
 * where only {@code REVIEW_OVERRIDE} holders can. Advisory: the review service alone decides who
 * may act.
 */
@Service
@RequiredArgsConstructor
class ApiReviewProgressService {

    /** API review is single-stage — the stage {@link DefaultApiReviewService} decides at. */
    private static final int STAGE = 1;

    private final ApiConnectorRepository connectorRepository;
    private final ReviewPlanLookupService reviewPlanLookupService;
    private final UserQueryService userQueryService;

    @Transactional(readOnly = true)
    Optional<ApiReviewProgressView> forRequest(ApiRequestEntity request,
                                               List<ApiReviewDecisionEntity> decisions) {
        if (request.getStatus() != QueryStatus.PENDING_REVIEW) {
            return Optional.empty();
        }
        var atStage = decisions.stream().filter(d -> d.getStage() == STAGE).toList();
        int required = request.getRequiredApprovals();
        int granted = (int) atStage.stream()
                .filter(d -> d.getDecision() == DecisionType.APPROVED).count();
        var state = granted >= required ? StageState.COMPLETED : StageState.CURRENT;
        var pending = state == StageState.COMPLETED
                ? List.<PendingApprover>of() : pendingApprovers(request, atStage);
        return Optional.of(new ApiReviewProgressView(STAGE, required,
                List.of(new Stage(STAGE, granted, state, pending))));
    }

    private List<PendingApprover> pendingApprovers(ApiRequestEntity request,
                                                   List<ApiReviewDecisionEntity> atStage) {
        var plan = resolvePlan(request.getConnectorId());
        if (plan == null || plan.approvers() == null) {
            return List.of();
        }
        var spent = spentAuthorities(atStage);
        Set<UUID> seenUsers = new LinkedHashSet<>();
        Set<String> seenRoles = new LinkedHashSet<>();
        var pending = new ArrayList<PendingApprover>();
        for (ApproverRule rule : plan.approvers()) {
            if (rule.stage() != STAGE) {
                continue;
            }
            // A rule may carry both halves; the review service honours either, so both are listed.
            if (rule.userId() != null
                    && !spent.contains(rule.userId())
                    && !DefaultApiReviewService.isSubmitterIdentity(request, rule.userId())
                    && seenUsers.add(rule.userId())) {
                userQueryService.findById(rule.userId())
                        .filter(UserView::active)
                        .ifPresent(user -> pending.add(new PendingApprover(
                                new ApiReviewerRef(user.id(), user.email(), user.displayName(),
                                        user.roleName()), null)));
            }
            if (rule.role() != null && seenRoles.add(rule.role().toLowerCase(Locale.ROOT))) {
                pending.add(new PendingApprover(null, rule.role()));
            }
        }
        return pending;
    }

    private ReviewPlanSnapshot resolvePlan(UUID connectorId) {
        return connectorRepository.findById(connectorId)
                .map(ApiConnectorEntity::getReviewPlanId)
                .flatMap(reviewPlanLookupService::findById)
                .orElse(null);
    }

    /**
     * Users whose vote is already used — their own or a delegate's, of any decision type: one
     * authority, one vote.
     */
    private static Set<UUID> spentAuthorities(List<ApiReviewDecisionEntity> atStage) {
        Set<UUID> spent = new LinkedHashSet<>();
        for (var decision : atStage) {
            spent.add(decision.getReviewerId());
            if (decision.getOnBehalfOfUserId() != null) {
                spent.add(decision.getOnBehalfOfUserId());
            }
        }
        return spent;
    }
}
