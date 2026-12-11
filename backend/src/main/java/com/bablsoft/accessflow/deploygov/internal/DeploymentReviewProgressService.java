package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView.PendingApprover;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView.Stage;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView.StageState;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewerRef;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentReviewDecisionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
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
import java.util.stream.Collectors;

/**
 * Builds the approval progress shown on the deployment detail page (#1361) — the deploygov
 * counterpart of the query and API request progress. Pending approvers are reported at rule
 * level: a rule naming a user yields that user, a role rule yields the role, never its members.
 * A request whose resolved plan yields no stage-1 rule still reports its counts, with nobody
 * named. That covers two cases the block does not tell apart: no plan (or a plan with no approver
 * rules), where any {@code DEPLOYMENT_REVIEW} holder may decide, and a plan whose rules all sit
 * at later stages, where only {@code REVIEW_OVERRIDE} holders can. Advisory: the review service
 * alone decides who may act. In particular a named user is not checked for
 * {@code DEPLOYMENT_REVIEW} — review plans are shared with queries and API requests, so a plan can
 * name someone who cannot decide a deployment.
 */
@Service
@RequiredArgsConstructor
class DeploymentReviewProgressService {

    /** Deployment review is single-stage — the stage {@link DefaultDeploymentReviewService} decides at. */
    private static final int STAGE = 1;

    private final DeploymentPipelineRepository pipelineRepository;
    private final DeploymentEnvironmentRepository environmentRepository;
    private final ReviewPlanLookupService reviewPlanLookupService;
    private final UserQueryService userQueryService;

    @Transactional(readOnly = true)
    Optional<DeploymentReviewProgressView> forRequest(DeploymentRequestEntity request,
                                                      List<DeploymentReviewDecisionEntity> decisions) {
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
        return Optional.of(new DeploymentReviewProgressView(STAGE, required,
                List.of(new Stage(STAGE, granted, state, pending))));
    }

    private List<PendingApprover> pendingApprovers(DeploymentRequestEntity request,
                                                   List<DeploymentReviewDecisionEntity> atStage) {
        var plan = resolvePlan(request);
        if (plan == null || plan.approvers() == null) {
            return List.of();
        }
        // One reviewer, one decision of any type: whoever decided has no vote left.
        Set<UUID> spent = atStage.stream().map(DeploymentReviewDecisionEntity::getReviewerId)
                .collect(Collectors.toSet());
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
                    && !DefaultDeploymentReviewService.isSubmitterIdentity(request, rule.userId())
                    && seenUsers.add(rule.userId())) {
                userQueryService.findById(rule.userId())
                        .filter(UserView::active)
                        .ifPresent(user -> pending.add(new PendingApprover(
                                new DeploymentReviewerRef(user.id(), user.email(),
                                        user.displayName(), user.roleName()), null)));
            }
            if (rule.role() != null && seenRoles.add(rule.role().toLowerCase(Locale.ROOT))) {
                pending.add(new PendingApprover(null, rule.role()));
            }
        }
        return pending;
    }

    /** The plan the review service authorizes against: the environment's override, else the pipeline's. */
    private ReviewPlanSnapshot resolvePlan(DeploymentRequestEntity request) {
        var pipeline = pipelineRepository.findById(request.getPipelineId()).orElse(null);
        var environment = environmentRepository.findById(request.getEnvironmentId()).orElse(null);
        if (pipeline == null || environment == null) {
            return null;
        }
        var planId = DefaultDeploymentReviewService.resolvePlanId(pipeline, environment);
        return planId == null ? null : reviewPlanLookupService.findById(planId).orElse(null);
    }
}
