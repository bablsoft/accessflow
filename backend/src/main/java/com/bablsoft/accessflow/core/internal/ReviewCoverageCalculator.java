package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.PrincipalType;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Counts who could approve at each stage of a review plan (#1463). Mirrors the rule the review
 * service decides by: a {@code QUERY_REVIEW} holder who matches a rule of the stage, by user id or
 * by role name, inside the datasource's reviewer scope when it has one. Out-of-office delegations
 * are left out because they are temporary.
 */
final class ReviewCoverageCalculator {

    private ReviewCoverageCalculator() {
    }

    /** An active user of the organization; {@code roleName} is the effective role name. */
    record Candidate(UUID userId, String roleName, PrincipalType principalType) {
    }

    /** The approvals one stage needs and the people and service accounts who could give them. */
    record StageCoverage(int stage, int required, int eligibleHumans, int eligibleServiceAccounts) {

        int eligible() {
            return eligibleHumans + eligibleServiceAccounts;
        }

        /** Too few approvers for the plan's approval count. */
        boolean isShort() {
            return eligible() < required;
        }

        /** Just enough approvers: one short for a request that one of them submits. */
        boolean hasSelfApprovalGap() {
            return eligible() == required;
        }

        /** Enough approvers, but no person among them. */
        boolean isServiceAccountsOnly() {
            return !isShort() && eligibleServiceAccounts > 0 && eligibleHumans == 0;
        }
    }

    /**
     * One entry per distinct stage, in stage order.
     *
     * <p>A stored count below 1 (only the bootstrap configuration accepts one) makes the review
     * service skip to the last stage and still wait for one approval there, so that is all this counts.
     *
     * @param required  approvals needed at each stage
     * @param reviewers ids of the users who hold {@code QUERY_REVIEW}
     * @param scope     the datasource's assigned reviewers, or empty when it has no assignment
     */
    static List<StageCoverage> coverage(List<ApproverRule> rules, int required,
                                        Collection<Candidate> candidates, Set<UUID> reviewers,
                                        Optional<Set<UUID>> scope) {
        var pool = candidates.stream()
                .filter(candidate -> reviewers.contains(candidate.userId()))
                .filter(candidate -> scope.map(ids -> ids.contains(candidate.userId())).orElse(true))
                .toList();
        var stages = rules.stream().map(ApproverRule::stage).distinct().sorted().toList();
        if (required < 1 && !stages.isEmpty()) {
            return List.of(stageCoverage(stages.getLast(), rules, 1, pool));
        }
        return stages.stream()
                .map(stage -> stageCoverage(stage, rules, required, pool))
                .toList();
    }

    private static StageCoverage stageCoverage(int stage, List<ApproverRule> rules, int required,
                                               List<Candidate> pool) {
        var stageRules = rules.stream().filter(rule -> rule.stage() == stage).toList();
        int humans = 0;
        int serviceAccounts = 0;
        for (var candidate : pool) {
            if (stageRules.stream().noneMatch(rule -> matches(rule, candidate))) {
                continue;
            }
            if (candidate.principalType() == PrincipalType.SERVICE_ACCOUNT) {
                serviceAccounts++;
            } else {
                humans++;
            }
        }
        return new StageCoverage(stage, required, humans, serviceAccounts);
    }

    private static boolean matches(ApproverRule rule, Candidate candidate) {
        return candidate.userId().equals(rule.userId())
                || (rule.role() != null && rule.role().equalsIgnoreCase(candidate.roleName()));
    }
}
