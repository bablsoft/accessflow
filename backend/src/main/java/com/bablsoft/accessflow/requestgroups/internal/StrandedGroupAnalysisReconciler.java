package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupItemRepository;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Moves on a request group whose analysis event was lost, so no analysis will ever finish. It never
 * calls a model: a member that should have been analyzed counts as a failed analysis and sends the
 * group to review; with AI off for every member the plans decide as usual.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StrandedGroupAnalysisReconciler {

    private final RequestGroupRepository groupRepository;
    private final RequestGroupItemRepository itemRepository;
    private final GroupAnalysisRouter router;
    private final Clock clock;

    /** @return whether the group was moved out of {@code PENDING_AI} */
    @Transactional
    public boolean reconcile(UUID requestGroupId) {
        var group = groupRepository.findByIdForUpdate(requestGroupId).orElse(null);
        if (group == null || group.getStatus() != RequestGroupStatus.PENDING_AI) {
            return false;
        }
        var items = itemRepository.findByGroupIdOrderBySequenceOrderAsc(requestGroupId);
        // Outside this transaction: a lookup that throws would otherwise mark it rollback-only.
        var allSwitchedOff = Boolean.TRUE.equals(router.outsideTransaction().execute(
                status -> items.stream().allMatch(item -> router.isAiSwitchedOff(group, item))));
        // An automatic approval would run an overdue group at once, at a time nobody chose.
        var overdue = group.getScheduledFor() != null && group.getScheduledFor().isBefore(clock.instant());
        if (allSwitchedOff && overdue) {
            log.warn("Stranded request group {} missed its scheduled time; sending it to human review",
                    requestGroupId);
        } else if (allSwitchedOff) {
            log.info("AI analysis skipped for stranded request group {} — AI is off for its members",
                    requestGroupId);
        } else {
            log.warn("Request group {} never got an AI analysis outcome; sending it to human review",
                    requestGroupId);
        }
        router.route(group, items, !allSwitchedOff || overdue);
        return true;
    }
}
