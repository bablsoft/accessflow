package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView.PendingApprover;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView.Stage;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView.StageState;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewerRef;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.GroupReviewDecisionEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Builds the approval progress shown on the request-group detail page (#1362) — the group
 * counterpart of the query, API request and deployment progress. Pending approvers are reported
 * at rule level over the union of every member plan: a rule naming a user yields that user, a role
 * rule yields the role, never its members. Rules count whatever their {@code stage}, because the
 * group's single review stage pools them all ({@link GroupReviewPlanResolver}). Datasource reviewer
 * assignments are eligible but are not plan rules, so they are not listed. Advisory: the review
 * service alone decides who may act — in particular a named user is not checked for
 * {@code QUERY_REVIEW}, so a plan can name someone who cannot decide.
 */
@Service
@RequiredArgsConstructor
class GroupReviewProgressService {

    private static final Logger log = LoggerFactory.getLogger(GroupReviewProgressService.class);

    private final GroupReviewPlanResolver reviewPlanResolver;
    private final UserQueryService userQueryService;

    @Transactional(readOnly = true)
    Optional<GroupReviewProgressView> forGroup(RequestGroupEntity group,
                                               List<RequestGroupItemEntity> items,
                                               List<GroupReviewDecisionEntity> decisions) {
        if (group.getStatus() != RequestGroupStatus.PENDING_REVIEW) {
            return Optional.empty();
        }
        int stage = group.getCurrentReviewStage();
        var atStage = decisions.stream().filter(d -> d.getStage() == stage).toList();
        int required = group.getRequiredApprovals();
        int granted = (int) atStage.stream()
                .filter(d -> d.getDecision() == DecisionType.APPROVED).count();
        var state = granted >= required ? StageState.COMPLETED : StageState.CURRENT;
        var pending = state == StageState.COMPLETED
                ? List.<PendingApprover>of() : pendingApprovers(group, items, atStage);
        return Optional.of(new GroupReviewProgressView(stage, required,
                List.of(new Stage(stage, granted, state, pending))));
    }

    private List<PendingApprover> pendingApprovers(RequestGroupEntity group,
                                                   List<RequestGroupItemEntity> items,
                                                   List<GroupReviewDecisionEntity> atStage) {
        // One authority, one vote: whoever decided — or was decided for — has no vote left.
        Set<UUID> spent = new HashSet<>();
        for (GroupReviewDecisionEntity decision : atStage) {
            spent.add(decision.getReviewerId());
            if (decision.getOnBehalfOfUserId() != null) {
                spent.add(decision.getOnBehalfOfUserId());
            }
        }
        Set<UUID> seenUsers = new HashSet<>();
        Set<String> seenRoles = new HashSet<>();
        var pending = new ArrayList<PendingApprover>();
        for (ReviewPlanSnapshot plan : memberPlans(group, items)) {
            if (plan.approvers() == null) {
                continue;
            }
            for (ApproverRule rule : plan.approvers()) {
                // A rule may carry both halves; the review service honours either, so both are listed.
                if (rule.userId() != null
                        && !spent.contains(rule.userId())
                        && !DefaultGroupReviewService.isSubmitterIdentity(group, rule.userId())
                        && seenUsers.add(rule.userId())) {
                    userQueryService.findById(rule.userId())
                            .filter(UserView::active)
                            .ifPresent(user -> pending.add(new PendingApprover(
                                    new GroupReviewerRef(user.id(), user.email(),
                                            user.displayName(), user.roleName()), null)));
                }
                if (rule.role() != null && seenRoles.add(rule.role().toLowerCase(Locale.ROOT))) {
                    pending.add(new PendingApprover(null, rule.role()));
                }
            }
        }
        return pending;
    }

    /** A plan that cannot be resolved names nobody; the counts are still reported. */
    private List<ReviewPlanSnapshot> memberPlans(RequestGroupEntity group,
                                                 List<RequestGroupItemEntity> items) {
        try {
            return reviewPlanResolver.memberPlans(group, items);
        } catch (RuntimeException ex) {
            log.warn("Could not resolve review plans for group {} progress: {}",
                    group.getId(), ex.getMessage());
            return List.of();
        }
    }
}
