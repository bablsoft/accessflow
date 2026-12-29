package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.internal.ReviewCoverageCalculator.Candidate;
import com.bablsoft.accessflow.core.internal.ReviewCoverageCalculator.StageCoverage;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewCoverageCalculatorTest {

    private static final Optional<Set<UUID>> NO_SCOPE = Optional.empty();

    private final Candidate alice = human("REVIEWER");
    private final Candidate bob = human("REVIEWER");
    private final Candidate bot = new Candidate(UUID.randomUUID(), "REVIEWER", PrincipalType.SERVICE_ACCOUNT);

    @Test
    void matchesAUserRule() {
        assertThat(coverage(List.of(userRule(alice, 1)), 1, NO_SCOPE, alice, bob))
                .containsExactly(new StageCoverage(1, 1, 1, 0));
    }

    @Test
    void matchesARoleRule() {
        assertThat(coverage(List.of(roleRule("REVIEWER", 1)), 1, NO_SCOPE, alice, bob, human("ADMIN")))
                .containsExactly(new StageCoverage(1, 1, 2, 0));
    }

    @Test
    void matchesACustomRoleNameInAnotherCase() {
        assertThat(coverage(List.of(roleRule("dba on call", 1)), 1, NO_SCOPE, human("DBA On Call")))
                .containsExactly(new StageCoverage(1, 1, 1, 0));
    }

    @Test
    void ignoresACandidateWithoutARole() {
        assertThat(coverage(List.of(roleRule("REVIEWER", 1)), 1, NO_SCOPE, human(null)))
                .containsExactly(new StageCoverage(1, 1, 0, 0));
    }

    /** Only active users are candidates, so an inactive one named by a rule is simply not there. */
    @Test
    void excludesAUserWhoIsNotACandidate() {
        var result = ReviewCoverageCalculator.coverage(List.of(userRule(alice, 1)), 1, List.of(bob),
                Set.of(alice.userId(), bob.userId()), NO_SCOPE);

        assertThat(result).containsExactly(new StageCoverage(1, 1, 0, 0));
    }

    @Test
    void excludesAUserWithoutTheReviewPermission() {
        var result = ReviewCoverageCalculator.coverage(
                List.of(userRule(alice, 1), roleRule("REVIEWER", 1)), 1, List.of(alice, bob),
                Set.of(bob.userId()), NO_SCOPE);

        assertThat(result).containsExactly(new StageCoverage(1, 1, 1, 0));
    }

    @Test
    void countsAUserMatchedByTwoRulesOnce() {
        assertThat(coverage(List.of(userRule(alice, 1), roleRule("REVIEWER", 1)), 2, NO_SCOPE, alice))
                .containsExactly(new StageCoverage(1, 2, 1, 0));
    }

    @Test
    void reportsEachStageOnItsOwnInStageOrder() {
        var rules = List.of(userRule(alice, 3), roleRule("REVIEWER", 1));

        assertThat(coverage(rules, 1, NO_SCOPE, alice, bob)).containsExactly(
                new StageCoverage(1, 1, 2, 0),
                new StageCoverage(3, 1, 1, 0));
    }

    @Test
    void aDatasourceScopeShrinksTheSet() {
        assertThat(coverage(List.of(roleRule("REVIEWER", 1)), 1, Optional.of(Set.of(bob.userId())), alice, bob))
                .containsExactly(new StageCoverage(1, 1, 1, 0));
    }

    @Test
    void aScopeOfNobodyLeavesNobody() {
        assertThat(coverage(List.of(roleRule("REVIEWER", 1)), 1, Optional.of(Set.of()), alice, bob))
                .containsExactly(new StageCoverage(1, 1, 0, 0));
    }

    @Test
    void countsServiceAccountsApart() {
        assertThat(coverage(List.of(roleRule("REVIEWER", 1)), 1, NO_SCOPE, alice, bot))
                .containsExactly(new StageCoverage(1, 1, 1, 1));
    }

    @Test
    void noRulesMeansNoStages() {
        assertThat(coverage(List.of(), 1, NO_SCOPE, alice)).isEmpty();
    }

    /** What ReviewStages does with a stored 0: it waits at the last stage, for one approval. */
    @Test
    void aCountBelowOneStillNeedsOneApprovalAtTheLastStage() {
        var rules = List.of(roleRule("ADMIN", 1), userRule(alice, 2));

        assertThat(coverage(rules, 0, NO_SCOPE, alice)).containsExactly(new StageCoverage(2, 1, 1, 0));
        assertThat(coverage(rules, 0, NO_SCOPE, bob)).containsExactly(new StageCoverage(2, 1, 0, 0));
        assertThat(coverage(List.of(), 0, NO_SCOPE, alice)).isEmpty();
    }

    @Test
    void fewerThanRequiredIsAShortfallOnly() {
        assertProblems(new StageCoverage(1, 2, 1, 0), true, false, false);
        assertProblems(new StageCoverage(1, 1, 0, 0), true, false, false);
        assertProblems(new StageCoverage(1, 2, 0, 1), true, false, false);
    }

    @Test
    void exactlyTheRequiredNumberIsASelfApprovalGap() {
        assertProblems(new StageCoverage(1, 2, 2, 0), false, true, false);
        assertProblems(new StageCoverage(1, 2, 1, 1), false, true, false);
    }

    @Test
    void moreThanRequiredIsFine() {
        assertProblems(new StageCoverage(1, 2, 3, 0), false, false, false);
        assertProblems(new StageCoverage(1, 2, 1, 2), false, false, false);
    }

    @Test
    void aCoveredStageWithoutAPersonIsServiceAccountsOnly() {
        assertProblems(new StageCoverage(1, 1, 0, 2), false, false, true);
        assertProblems(new StageCoverage(1, 1, 0, 1), false, true, true);
    }

    private static void assertProblems(StageCoverage coverage, boolean isShort, boolean gap,
                                       boolean serviceAccountsOnly) {
        assertThat(coverage.isShort()).as("%s short", coverage).isEqualTo(isShort);
        assertThat(coverage.hasSelfApprovalGap()).as("%s gap", coverage).isEqualTo(gap);
        assertThat(coverage.isServiceAccountsOnly()).as("%s service accounts only", coverage)
                .isEqualTo(serviceAccountsOnly);
    }

    /** Every candidate holds the review permission. */
    private static List<StageCoverage> coverage(List<ApproverRule> rules, int required,
                                                Optional<Set<UUID>> scope, Candidate... candidates) {
        var reviewers = Arrays.stream(candidates).map(Candidate::userId).collect(Collectors.toSet());
        return ReviewCoverageCalculator.coverage(rules, required, List.of(candidates), reviewers, scope);
    }

    private static Candidate human(String roleName) {
        return new Candidate(UUID.randomUUID(), roleName, PrincipalType.HUMAN);
    }

    private static ApproverRule userRule(Candidate candidate, int stage) {
        return new ApproverRule(candidate.userId(), null, stage);
    }

    private static ApproverRule roleRule(String role, int stage) {
        return new ApproverRule(null, role, stage);
    }
}
