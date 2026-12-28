package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.access.api.AccessGrantLookupService;
import com.bablsoft.accessflow.access.api.AccessGrantView;
import com.bablsoft.accessflow.core.api.ByteSizeFormat;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.core.api.AiOutcome;
import com.bablsoft.accessflow.workflow.api.ConditionContext;
import com.bablsoft.accessflow.workflow.api.QueryDecisionStepKind;
import com.bablsoft.accessflow.core.api.DecisionTrace;
import com.bablsoft.accessflow.core.api.DecisionTraceStep;
import com.bablsoft.accessflow.core.api.StepOutcome;
import com.bablsoft.accessflow.workflow.api.DecisionHookOutcome;
import com.bablsoft.accessflow.workflow.internal.hook.DecisionHookConsultation;
import com.bablsoft.accessflow.workflow.internal.hook.DecisionHookInvoker;
import com.bablsoft.accessflow.workflow.internal.routing.ConditionContextFactory;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingMatch;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.bablsoft.accessflow.workflow.internal.SqlReviewSuppression.SuppressedAutoApproval;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingPolicyEngine;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides what should happen to a query leaving {@code PENDING_AI}, and records why — without doing
 * any of it (issue AF-859).
 *
 * <p>The chain is the one production has always run: routing policies first (first enabled policy by
 * ascending priority whose condition matches wins), then the grant-covered fast path (#582), then the
 * datasource's review plan. What changed is that deciding and applying are no longer interleaved.
 * {@link QueryReviewStateMachine} applies the {@link QueryDecision}; the access simulator replays a
 * hypothetical request through this same method. A simulator with its own copy of these rules would
 * disagree with enforcement the first time either side changed, which would make it worse than
 * useless.
 *
 * <p>A {@code BLOCK} SQL review finding (#864) is an input, not a lookup: the live listener reads the
 * findings persisted at submission, the simulator evaluates its hypothetical SQL read-only. Either
 * way a block suppresses every path out of {@code PENDING_AI} that ends in {@code APPROVED} without a
 * person — routing {@code AUTO_APPROVE}, the grant fast path and the plan's own approvals — and never
 * touches {@code AUTO_REJECT}: a block escalates, it does not reject.
 *
 * <p>This class reads, and only reads: no transition, no persistence, no published event, no AI call,
 * and no connection to a customer database. The one outbound call — the external decision hook
 * (#945) — goes through the {@link DecisionHookInvoker} the caller passes in, so the live state
 * machine decides whether one is made and the simulators pass an invoker that never calls out.
 */
@Component
@RequiredArgsConstructor
class QueryDecisionEvaluator {

    private static final Logger log = LoggerFactory.getLogger(QueryDecisionEvaluator.class);

    private final ReviewPlanLookupService reviewPlanLookupService;
    private final ConditionContextFactory conditionContextFactory;
    // The grant fast path re-parses on its own: it must fail CLOSED on a parse failure, whereas the
    // context builder degrades to empty table signals, which here would read as "no tables" and
    // wrongly satisfy the grant's table scope. It parses with the datasource's own engine, as
    // submission did: the SQL parser alone can read fewer tables than the gate checked.
    private final QueryParser queryParser;
    private final DatasourceLookupService datasourceLookupService;
    private final RoutingPolicyEngine routingPolicyEngine;
    private final AccessGrantLookupService accessGrantLookupService;

    /** {@link #evaluate(QueryRequestSnapshot, AiOutcome, RiskLevel, int, List, BytesCapCheck, Clock)} with no bytes cap. */
    QueryDecision evaluate(QueryRequestSnapshot query, AiOutcome aiOutcome, RiskLevel riskLevel,
                           int riskScore, List<String> blockingRuleIds, Clock clock) {
        return evaluate(query, aiOutcome, riskLevel, riskScore, blockingRuleIds, null, clock);
    }

    /** {@link #evaluate(QueryRequestSnapshot, AiOutcome, RiskLevel, int, List, BytesCapCheck, DataBudgetCheck, Clock)} with no data budget. */
    QueryDecision evaluate(QueryRequestSnapshot query, AiOutcome aiOutcome, RiskLevel riskLevel,
                           int riskScore, List<String> blockingRuleIds, BytesCapCheck bytesCap,
                           Clock clock) {
        return evaluate(query, aiOutcome, riskLevel, riskScore, blockingRuleIds, bytesCap, null,
                clock);
    }

    /**
     * @param riskScore       the AI's numeric score, or {@code -1} when there is none — the same
     *                        "absent" sentinel the live completion event uses
     * @param blockingRuleIds the distinct SQL review rule ids that fired at {@code BLOCK} for this
     *                        request, empty when none did (#864)
     * @param bytesCap        the bytes-scanned cap that applies (#941), {@code null} when none does
     * @param dataBudget      the submitter's data-budget standing (#942), {@code null} when no budget
     *                        applies or the statement is not a SELECT
     */
    QueryDecision evaluate(QueryRequestSnapshot query, AiOutcome aiOutcome, RiskLevel riskLevel,
                           int riskScore, List<String> blockingRuleIds, BytesCapCheck bytesCap,
                           DataBudgetCheck dataBudget, Clock clock) {
        return evaluate(query, aiOutcome, riskLevel, riskScore, blockingRuleIds, bytesCap,
                dataBudget, DecisionHookInvoker.NONE, clock);
    }

    /**
     * @param hook how to reach the external decision hook (#945): the live state machine passes one
     *             that calls out, the simulators one that only reports which hook would apply
     */
    QueryDecision evaluate(QueryRequestSnapshot query, AiOutcome aiOutcome, RiskLevel riskLevel,
                           int riskScore, List<String> blockingRuleIds, BytesCapCheck bytesCap,
                           DataBudgetCheck dataBudget, DecisionHookInvoker hook, Clock clock) {
        var block = blockingRuleIds == null ? List.<String>of() : List.copyOf(blockingRuleIds);
        var guard = new Guard(block, bytesCap, dataBudget, false);
        // A hard cap is a refusal, not a routing signal: it decides before routing and before the
        // AI-failure fallback, so no policy or plan can approve a query the cap has refused.
        if (bytesCap != null && bytesCap.rejects()) {
            return bytesCapRejected(block, bytesCap, dataBudget);
        }
        // An exhausted budget under REJECT is the same kind of refusal, decided just after the cap.
        if (dataBudget != null && dataBudget.rejects()) {
            return dataBudgetRejected(block, bytesCap, dataBudget);
        }
        if (aiOutcome == AiOutcome.FAILED) {
            return aiFailed(block, bytesCap, dataBudget);
        }
        // Only a COMPLETED analysis carries a risk signal. Normalising here rather than trusting the
        // caller keeps the SKIPPED branch identical to production, where the listener passes no risk
        // at all, and stops a simulated verdict from leaking into a branch that never sees one.
        var effectiveRisk = aiOutcome == AiOutcome.COMPLETED ? riskLevel : null;
        var effectiveScore = aiOutcome == AiOutcome.COMPLETED ? riskScore : -1;
        var plan = reviewPlanLookupService.findForDatasource(query.datasourceId()).orElse(null);
        var context = conditionContextFactory.forLiveQuery(query, effectiveRisk, effectiveScore,
                clock);
        var steps = new ArrayList<DecisionTraceStep>(5);
        steps.add(sqlReviewStep(block));
        steps.add(bytesCapStep(bytesCap));
        steps.add(dataBudgetStep(dataBudget));

        var match = routingPolicyEngine.evaluate(query.organizationId(), query.datasourceId(),
                context).orElse(null);
        if (match != null) {
            return routed(match, plan, context, steps, guard);
        }
        steps.add(DecisionTraceStep.of(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.NO_MATCH,
                "workflow.decision.routing.no_match"));

        // #945: the external hook runs only when no local policy matched, so it can never weaken an
        // explicit policy, and before the grant fast path, so it can hold back a grant approval.
        var consultation = hook.consult(query, context, aiOutcome).orElse(null);
        if (consultation != null && isDecisive(consultation)) {
            return hooked(consultation, plan, context, steps, guard);
        }
        steps.add(hookStep(consultation, null));
        if (consultation != null && consultation.isFailure()) {
            guard = guard.withHookFailed();
        }

        var suppressed = new ArrayList<SuppressedAutoApproval>(2);
        var grant = findCoveringGrant(query, context, steps, guard, suppressed);
        if (grant != null) {
            steps.add(DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.SKIP,
                    "workflow.decision.plan.skipped_grant_covered", planDetails(plan)));
            return new QueryDecision(QueryDecisionKind.GRANT_FAST_PATH, QueryStatus.APPROVED, null,
                    null, grant.id(), grant.approverEmail(), context,
                    new DecisionTrace(steps, QueryStatus.APPROVED), null, bytesCap, false,
                    dataBudget, false, consultation);
        }

        return planned(query, plan, aiOutcome, effectiveRisk, context, steps, guard, suppressed)
                .withHook(consultation);
    }

    /** A hook answer that decides on its own: escalate, require approvals or reject. */
    private static boolean isDecisive(DecisionHookConsultation consultation) {
        var outcome = consultation.outcome();
        return outcome == DecisionHookOutcome.REJECT
                || outcome == DecisionHookOutcome.ESCALATE
                || outcome == DecisionHookOutcome.REQUIRE_APPROVALS;
    }

    /**
     * The hook escalated, required approvals or rejected (#945). It decides like a matched routing
     * policy — the grant fast path and the plan's own approvals do not run — except that it can only
     * ever add friction: {@code REQUIRE_APPROVALS} is clamped to the plan's minimum, so a hook can
     * raise the bar but never lower it.
     */
    private QueryDecision hooked(DecisionHookConsultation consultation, ReviewPlanSnapshot plan,
                                 ConditionContext context, List<DecisionTraceStep> steps,
                                 Guard guard) {
        int basis = plan != null ? plan.minApprovalsRequired() : 1;
        int requested = consultation.requestedApprovals() != null
                ? consultation.requestedApprovals() : 1;
        var effect = switch (consultation.outcome()) {
            case REJECT -> new RoutedEffect(QueryDecisionKind.DECISION_HOOK_REJECT,
                    QueryStatus.REJECTED, null);
            case ESCALATE -> new RoutedEffect(QueryDecisionKind.DECISION_HOOK_ESCALATE,
                    QueryStatus.PENDING_REVIEW, basis + requested);
            case REQUIRE_APPROVALS -> new RoutedEffect(
                    QueryDecisionKind.DECISION_HOOK_REQUIRE_APPROVALS, QueryStatus.PENDING_REVIEW,
                    Math.max(basis, requested));
            case ALLOW, FAILED -> throw new IllegalStateException(
                    "Not a deciding hook outcome: " + consultation.outcome());
        };
        steps.add(hookStep(consultation, effect.effectiveApprovals()));
        steps.add(DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.SKIP,
                "workflow.decision.grant.skipped_hook_decided"));
        steps.add(DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.SKIP,
                "workflow.decision.plan.skipped_hook_decided", planDetails(plan)));
        return new QueryDecision(effect.kind(), effect.nextStatus(), null,
                effect.effectiveApprovals(), null, null, context,
                new DecisionTrace(steps, effect.nextStatus()), null, guard.bytesCap(), false,
                guard.dataBudget(), false, consultation);
    }

    /** The hook step when the chain reached it; {@link #hookSkipped()} when an earlier stage decided. */
    private static DecisionTraceStep hookStep(DecisionHookConsultation consultation,
                                              Integer effectiveApprovals) {
        if (consultation == null) {
            return DecisionTraceStep.of(QueryDecisionStepKind.DECISION_HOOK, StepOutcome.NO_MATCH,
                    "workflow.decision.hook.none");
        }
        var name = String.valueOf(consultation.hookName());
        var details = new LinkedHashMap<String, Object>();
        details.put("decision_hook_id", consultation.hookId());
        details.put("decision_hook_name", consultation.hookName());
        if (consultation.isSimulated()) {
            return new DecisionTraceStep(QueryDecisionStepKind.DECISION_HOOK, StepOutcome.SKIP,
                    "workflow.decision.hook.simulation", List.of(name), details);
        }
        details.put("outcome", consultation.outcome().name());
        details.put("failure", consultation.failure() == null ? null : consultation.failure().name());
        details.put("requested_approvals", consultation.requestedApprovals());
        details.put("effective_min_approvals", effectiveApprovals);
        details.put("reason", consultation.reason());
        details.put("http_status", consultation.httpStatus());
        details.put("latency_ms", consultation.latencyMs());
        return switch (consultation.outcome()) {
            case ALLOW -> new DecisionTraceStep(QueryDecisionStepKind.DECISION_HOOK,
                    StepOutcome.ALLOW, "workflow.decision.hook.allow", List.of(name), details);
            case REJECT -> new DecisionTraceStep(QueryDecisionStepKind.DECISION_HOOK,
                    StepOutcome.DENY, "workflow.decision.hook.reject", List.of(name), details);
            case ESCALATE -> new DecisionTraceStep(QueryDecisionStepKind.DECISION_HOOK,
                    StepOutcome.MATCH, "workflow.decision.hook.escalate",
                    List.of(name, String.valueOf(effectiveApprovals)), details);
            case REQUIRE_APPROVALS -> new DecisionTraceStep(QueryDecisionStepKind.DECISION_HOOK,
                    StepOutcome.MATCH, "workflow.decision.hook.require_approvals",
                    List.of(name, String.valueOf(effectiveApprovals)), details);
            case FAILED -> new DecisionTraceStep(QueryDecisionStepKind.DECISION_HOOK,
                    StepOutcome.MATCH, "workflow.decision.hook.failed",
                    List.of(name, consultation.failure().name()), details);
        };
    }

    /** An earlier stage decided, so the hook was not consulted. */
    private static DecisionTraceStep hookSkipped() {
        return DecisionTraceStep.of(QueryDecisionStepKind.DECISION_HOOK, StepOutcome.SKIP,
                "workflow.decision.hook.skipped");
    }

    /**
     * What may turn an automatic approval into human review: a {@code BLOCK} SQL review finding
     * (#864), a bytes-scanned cap with no estimate to compare against (#941), and an exhausted data
     * budget under {@code REQUIRE_REVIEW} (#942), and a failed external decision hook (#945). The
     * trace names them in that order of precedence.
     */
    private record Guard(List<String> block, BytesCapCheck bytesCap, DataBudgetCheck dataBudget,
                         boolean hookFailed) {

        boolean suppresses() {
            return !block.isEmpty() || capForcesReview() || budgetForcesReview() || hookFailed;
        }

        Guard withHookFailed() {
            return new Guard(block, bytesCap, dataBudget, true);
        }

        boolean capForcesReview() {
            return bytesCap != null && bytesCap.forcesReview();
        }

        boolean budgetForcesReview() {
            return dataBudget != null && dataBudget.forcesReview();
        }

        String reasonSuffix() {
            if (!block.isEmpty()) {
                return "sql_review";
            }
            if (capForcesReview()) {
                return "bytes_cap";
            }
            return budgetForcesReview() ? "data_budget" : "decision_hook";
        }
    }

    /** The budget step is always present so the trace keeps one entry per stage. */
    private static DecisionTraceStep dataBudgetStep(DataBudgetCheck budget) {
        if (budget == null) {
            return DecisionTraceStep.of(QueryDecisionStepKind.DATA_BUDGET, StepOutcome.NO_MATCH,
                    "workflow.decision.data_budget.none");
        }
        var percent = String.valueOf((long) Math.floor(budget.usedPercent()));
        var details = new LinkedHashMap<String, Object>();
        details.put("data_budget_used_percent", Math.floor(budget.usedPercent()));
        details.put("data_budget_remaining_rows", budget.remainingRows());
        details.put("data_budget_remaining_bytes", budget.remainingBytes());
        details.put("data_budget_action", budget.action() == null ? null : budget.action().name());
        if (budget.deciding() != null) {
            details.put("data_budget_id", budget.deciding().budgetId());
            details.put("data_budget_name", budget.deciding().name());
        }
        if (budget.rejects()) {
            return new DecisionTraceStep(QueryDecisionStepKind.DATA_BUDGET, StepOutcome.DENY,
                    "workflow.decision.data_budget.exhausted_rejected",
                    List.of(String.valueOf(budget.deciding().name())), details);
        }
        if (budget.forcesReview()) {
            return new DecisionTraceStep(QueryDecisionStepKind.DATA_BUDGET, StepOutcome.MATCH,
                    "workflow.decision.data_budget.exhausted_review",
                    List.of(String.valueOf(budget.deciding().name())), details);
        }
        return new DecisionTraceStep(QueryDecisionStepKind.DATA_BUDGET, StepOutcome.ALLOW,
                "workflow.decision.data_budget.within", List.of(percent), details);
    }

    /**
     * An exhausted budget refused the query (#942). Like the cap, nothing downstream runs.
     */
    private static QueryDecision dataBudgetRejected(List<String> block, BytesCapCheck cap,
                                                    DataBudgetCheck budget) {
        var steps = List.of(
                sqlReviewStep(block),
                bytesCapStep(cap),
                dataBudgetStep(budget),
                DecisionTraceStep.of(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.SKIP,
                        "workflow.decision.routing.skipped_data_budget"),
                hookSkipped(),
                DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.SKIP,
                        "workflow.decision.grant.skipped_data_budget"),
                DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.SKIP,
                        "workflow.decision.plan.skipped_data_budget"));
        return new QueryDecision(QueryDecisionKind.DATA_BUDGET_REJECTED, QueryStatus.REJECTED, null,
                null, null, null, null, new DecisionTrace(steps, QueryStatus.REJECTED), null, cap,
                false, budget, true);
    }

    /** The cap step is always present so the trace keeps one entry per stage. */
    private static DecisionTraceStep bytesCapStep(BytesCapCheck cap) {
        if (cap == null) {
            return DecisionTraceStep.of(QueryDecisionStepKind.BYTES_SCANNED_CAP,
                    StepOutcome.NO_MATCH, "workflow.decision.bytes_cap.none");
        }
        var details = new LinkedHashMap<String, Object>();
        details.put("bytes_scanned_cap", cap.limit());
        details.put("bytes_scanned_cap_source", cap.source().name());
        details.put("estimated_bytes_scanned", cap.estimatedBytes());
        details.put("bytes_scanned_cap_outcome", cap.outcome() == null ? null : cap.outcome().name());
        var limit = ByteSizeFormat.format(cap.limit());
        if (cap.outcome() == null) {
            return new DecisionTraceStep(QueryDecisionStepKind.BYTES_SCANNED_CAP, StepOutcome.SKIP,
                    "workflow.decision.bytes_cap.unevaluated", List.of(limit), details);
        }
        return switch (cap.outcome()) {
            case WITHIN -> new DecisionTraceStep(QueryDecisionStepKind.BYTES_SCANNED_CAP,
                    StepOutcome.ALLOW, "workflow.decision.bytes_cap.within",
                    List.of(ByteSizeFormat.format(cap.estimatedBytes()), limit), details);
            case EXCEEDED -> new DecisionTraceStep(QueryDecisionStepKind.BYTES_SCANNED_CAP,
                    StepOutcome.DENY, "workflow.decision.bytes_cap.exceeded",
                    List.of(ByteSizeFormat.format(cap.estimatedBytes()), limit), details);
            case NO_ESTIMATE_REVIEW -> new DecisionTraceStep(QueryDecisionStepKind.BYTES_SCANNED_CAP,
                    StepOutcome.MATCH, "workflow.decision.bytes_cap.no_estimate_review",
                    List.of(limit), details);
            case NO_ESTIMATE_REJECTED -> new DecisionTraceStep(
                    QueryDecisionStepKind.BYTES_SCANNED_CAP, StepOutcome.DENY,
                    "workflow.decision.bytes_cap.no_estimate_rejected", List.of(limit), details);
        };
    }

    /**
     * The cap refused the query (#941). Nothing downstream runs — there is no routing decision to
     * record and no plan to consult — which is why the context is not even built.
     */
    private static QueryDecision bytesCapRejected(List<String> block, BytesCapCheck cap,
                                                  DataBudgetCheck budget) {
        var steps = List.of(
                sqlReviewStep(block),
                bytesCapStep(cap),
                dataBudgetStep(budget),
                DecisionTraceStep.of(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.SKIP,
                        "workflow.decision.routing.skipped_bytes_cap"),
                hookSkipped(),
                DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.SKIP,
                        "workflow.decision.grant.skipped_bytes_cap"),
                DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.SKIP,
                        "workflow.decision.plan.skipped_bytes_cap"));
        return new QueryDecision(QueryDecisionKind.BYTES_CAP_REJECTED, QueryStatus.REJECTED, null,
                null, null, null, null, new DecisionTrace(steps, QueryStatus.REJECTED), null, cap,
                true, budget, false);
    }

    /**
     * The findings are recorded on the trace whether or not they end up changing anything, so a
     * reader can tell "no block" from "a block that the plan made moot".
     */
    private static DecisionTraceStep sqlReviewStep(List<String> block) {
        if (block.isEmpty()) {
            return DecisionTraceStep.of(QueryDecisionStepKind.SQL_REVIEW, StepOutcome.NO_MATCH,
                    "workflow.decision.sql_review.clear");
        }
        var details = new LinkedHashMap<String, Object>();
        details.put("blocking_rule_ids", block);
        details.put("blocking_count", block.size());
        return new DecisionTraceStep(QueryDecisionStepKind.SQL_REVIEW, StepOutcome.MATCH,
                "workflow.decision.sql_review.blocking", List.of(String.valueOf(block.size())),
                details);
    }

    private static SqlReviewSuppression suppression(List<String> block,
                                                    List<SuppressedAutoApproval> paths) {
        return paths.isEmpty() || block.isEmpty() ? null : new SqlReviewSuppression(block, paths);
    }

    /**
     * AI failure lands in {@code PENDING_REVIEW} unconditionally so a human can inspect the query.
     * Routing does not run — there is no risk signal, and a failed analysis is not a positive
     * auto-decision signal — and neither does the grant fast path or the review plan. Decided before
     * any lookup, mirroring the live listener, which builds no context at all.
     */
    private static QueryDecision aiFailed(List<String> block, BytesCapCheck bytesCap,
                                          DataBudgetCheck budget) {
        var steps = List.of(
                sqlReviewStep(block),
                bytesCapStep(bytesCap),
                dataBudgetStep(budget),
                DecisionTraceStep.of(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.SKIP,
                        "workflow.decision.routing.skipped_ai_failed"),
                hookSkipped(),
                DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.SKIP,
                        "workflow.decision.grant.skipped_ai_failed"),
                DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.SKIP,
                        "workflow.decision.plan.skipped_ai_failed"));
        return new QueryDecision(QueryDecisionKind.AI_FAILED_PENDING_REVIEW,
                QueryStatus.PENDING_REVIEW, null, null, null, null, null,
                new DecisionTrace(steps, QueryStatus.PENDING_REVIEW), null, bytesCap, false,
                budget, false);
    }

    /**
     * The one routing outcome a block touches is {@code AUTO_APPROVE}: the policy still wins and is
     * still recorded, but its effect becomes human review at the plan's default threshold. An
     * {@code AUTO_REJECT} rejects regardless — a block never softens a rejection into a review.
     */
    private QueryDecision routed(RoutingMatch match, ReviewPlanSnapshot plan,
                                 ConditionContext context, List<DecisionTraceStep> steps,
                                 Guard guard) {
        var block = guard.block();
        boolean suppressedApprove = match.action() == RoutingAction.AUTO_APPROVE
                && guard.suppresses();
        var effect = switch (match.action()) {
            case AUTO_APPROVE -> suppressedApprove
                    ? new RoutedEffect(QueryDecisionKind.ROUTING_AUTO_APPROVE_SUPPRESSED,
                            QueryStatus.PENDING_REVIEW, null)
                    : new RoutedEffect(QueryDecisionKind.ROUTING_AUTO_APPROVE,
                            QueryStatus.APPROVED, null);
            case AUTO_REJECT -> new RoutedEffect(QueryDecisionKind.ROUTING_AUTO_REJECT,
                    QueryStatus.REJECTED, null);
            case REQUIRE_APPROVALS -> new RoutedEffect(QueryDecisionKind.ROUTING_REQUIRE_APPROVALS,
                    QueryStatus.PENDING_REVIEW, effectiveForRequire(match));
            case ESCALATE -> new RoutedEffect(QueryDecisionKind.ROUTING_ESCALATE,
                    QueryStatus.PENDING_REVIEW, effectiveForEscalate(match, plan));
        };
        var kind = effect.kind();
        var nextStatus = effect.nextStatus();
        var effective = effect.effectiveApprovals();
        var details = new LinkedHashMap<String, Object>();
        details.put("matched_policy_id", match.policyId());
        details.put("matched_policy_name", match.policyName());
        details.put("action", match.action().name());
        details.put("effective_min_approvals", effective);
        details.put("sql_review_suppressed", suppressedApprove && !block.isEmpty());
        details.put("bytes_cap_suppressed", suppressedApprove && guard.capForcesReview());
        details.put("data_budget_suppressed", suppressedApprove && guard.budgetForcesReview());
        steps.add(suppressedApprove
                ? new DecisionTraceStep(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.MATCH,
                        block.isEmpty()
                                ? "workflow.decision.routing.matched_auto_approve_suppressed_"
                                        + guard.reasonSuffix()
                                : "workflow.decision.routing.matched_auto_approve_suppressed",
                        List.of(String.valueOf(match.policyName())), details)
                : new DecisionTraceStep(QueryDecisionStepKind.ROUTING_POLICIES, StepOutcome.MATCH,
                        "workflow.decision.routing.matched",
                        List.of(String.valueOf(match.policyName()), match.action().name()), details));
        steps.add(hookSkipped());
        steps.add(DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.SKIP,
                "workflow.decision.grant.skipped_routing_decided"));
        steps.add(DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN, StepOutcome.SKIP,
                "workflow.decision.plan.skipped_routing_decided", planDetails(plan)));
        return new QueryDecision(kind, nextStatus, match, effective, null, null, context,
                new DecisionTrace(steps, nextStatus),
                suppressedApprove && !block.isEmpty()
                        ? new SqlReviewSuppression(block, List.of(SuppressedAutoApproval.ROUTING_AUTO_APPROVE))
                        : null,
                guard.bytesCap(), suppressedApprove && guard.capForcesReview(),
                guard.dataBudget(), suppressedApprove && guard.budgetForcesReview());
    }

    /**
     * Grant-covered auto-approval (#582): an active APPROVED JIT grant with
     * {@code pre_approve_queries=true} whose scope covers the query (capability + table allow-list,
     * the same semantics as the submission gate) approves it outright. Runs only after routing found
     * no match — an AUTO_REJECT / REQUIRE_APPROVALS / ESCALATE policy always wins. Suppressed on an
     * open behavioural anomaly and on HIGH/CRITICAL AI risk; the AI-skipped path (no risk signal) is
     * allowed. A {@code BLOCK} SQL review finding (#864) is checked last, only once a grant would
     * actually have approved: the suppression is then a fact about this request, not a hypothetical.
     *
     * @param suppressed receives {@link SuppressedAutoApproval#GRANT_FAST_PATH} when a covering
     *                   grant was found but a block kept it from approving
     * @return the first covering grant, or {@code null} to fall through to the review plan
     */
    private AccessGrantView findCoveringGrant(QueryRequestSnapshot query, ConditionContext context,
                                              List<DecisionTraceStep> steps, Guard guard,
                                              List<SuppressedAutoApproval> suppressed) {
        if (context.anomalyActive()) {
            steps.add(DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.NO_MATCH,
                    QueryDecisionReasonKeys.GRANT_SUPPRESSED_ANOMALY));
            return null;
        }
        // Gate on the risk level alone (not hasRiskSignal(), which also requires a score) so a
        // HIGH/CRITICAL verdict suppresses the fast-path even when no numeric score was reported.
        if (context.riskLevel() != null
                && context.riskLevel() != RiskLevel.LOW
                && context.riskLevel() != RiskLevel.MEDIUM) {
            steps.add(new DecisionTraceStep(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.NO_MATCH,
                    QueryDecisionReasonKeys.GRANT_SUPPRESSED_RISK,
                    List.of(context.riskLevel().name()), Map.of()));
            return null;
        }
        var grants = accessGrantLookupService.findActivePreApprovedGrants(
                query.organizationId(), query.submittedByUserId(), query.datasourceId());
        if (grants.isEmpty()) {
            steps.add(DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.NO_MATCH,
                    "workflow.decision.grant.none_active"));
            return null;
        }
        Set<String> referencedTables;
        try {
            var dbType = datasourceLookupService.findById(query.datasourceId()).orElseThrow()
                    .dbType();
            referencedTables = queryParser.parse(query.sqlText(), dbType).referencedTables();
        } catch (RuntimeException ex) {
            log.warn("Grant fast-path: failed to re-parse SQL for query {}; failing closed",
                    query.id());
            steps.add(DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.NO_MATCH,
                    "workflow.decision.grant.parse_failed", consideredGrants(grants)));
            return null;
        }
        for (var grant : grants) {
            if (grantCovers(grant, query.queryType(), referencedTables)) {
                var details = consideredGrants(grants);
                details.put("grant_id", grant.id());
                details.put("approver_email", grant.approverEmail());
                if (guard.suppresses()) {
                    suppressed.add(SuppressedAutoApproval.GRANT_FAST_PATH);
                    steps.add(new DecisionTraceStep(QueryDecisionStepKind.GRANT_FAST_PATH,
                            StepOutcome.NO_MATCH,
                            "workflow.decision.grant.suppressed_" + guard.reasonSuffix(),
                            List.of(String.valueOf(grant.id())), details));
                    return null;
                }
                steps.add(new DecisionTraceStep(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.MATCH,
                        "workflow.decision.grant.covered", List.of(String.valueOf(grant.id())),
                        details));
                return grant;
            }
        }
        steps.add(DecisionTraceStep.of(QueryDecisionStepKind.GRANT_FAST_PATH, StepOutcome.NO_MATCH,
                QueryDecisionReasonKeys.GRANT_NOT_COVERING, consideredGrants(grants)));
        return null;
    }

    /** The effect of one matched routing action, so the switch stays an exhaustive expression. */
    private record RoutedEffect(QueryDecisionKind kind, QueryStatus nextStatus,
                                Integer effectiveApprovals) {
    }

    private QueryDecision planned(QueryRequestSnapshot query, ReviewPlanSnapshot plan,
                                  AiOutcome aiOutcome, RiskLevel riskLevel, ConditionContext context,
                                  List<DecisionTraceStep> steps, Guard guard,
                                  List<SuppressedAutoApproval> suppressed) {
        var block = guard.block();
        var details = planDetails(plan);
        details.put("ai_outcome", aiOutcome.name());
        QueryStatus nextStatus;
        String reasonKey;
        if (plan == null) {
            log.debug("Query {} has no review plan; routing to PENDING_REVIEW", query.id());
            nextStatus = QueryStatus.PENDING_REVIEW;
            reasonKey = QueryDecisionReasonKeys.PLAN_ABSENT;
        } else if (!plan.requiresHumanApproval()) {
            nextStatus = QueryStatus.APPROVED;
            reasonKey = "workflow.decision.plan.no_human_approval";
        } else if (canFastPathApprove(plan, query.queryType(), aiOutcome, riskLevel)) {
            nextStatus = QueryStatus.APPROVED;
            reasonKey = aiOutcome == AiOutcome.SKIPPED
                    ? "workflow.decision.plan.auto_approve_reads_no_ai"
                    : "workflow.decision.plan.auto_approve_reads";
        } else if (aiOutcome == AiOutcome.SKIPPED && plan.requiresAiReview()
                && plan.autoApproveReads() && query.queryType() == QueryType.SELECT) {
            // #1518: say why the reads shortcut held back, rather than a generic "requires review".
            nextStatus = QueryStatus.PENDING_REVIEW;
            reasonKey = "workflow.decision.plan.requires_ai_review";
        } else {
            nextStatus = QueryStatus.PENDING_REVIEW;
            reasonKey = "workflow.decision.plan.requires_review";
        }
        // Decided un-guarded first so the trace says which plan rule WOULD have approved; the block
        // then overrides the status alone (#864).
        if (nextStatus == QueryStatus.APPROVED && guard.suppresses()) {
            suppressed.add(SuppressedAutoApproval.REVIEW_PLAN);
            nextStatus = QueryStatus.PENDING_REVIEW;
            reasonKey = "workflow.decision.plan.suppressed_" + guard.reasonSuffix();
        }
        boolean planSuppressed = suppressed.contains(SuppressedAutoApproval.REVIEW_PLAN);
        details.put("sql_review_suppressed", planSuppressed && !block.isEmpty());
        details.put("bytes_cap_suppressed", planSuppressed && guard.capForcesReview());
        details.put("data_budget_suppressed", planSuppressed && guard.budgetForcesReview());
        details.put("decision_hook_suppressed", planSuppressed && guard.hookFailed());
        steps.add(DecisionTraceStep.of(QueryDecisionStepKind.REVIEW_PLAN,
                nextStatus == QueryStatus.APPROVED ? StepOutcome.ALLOW : StepOutcome.DENY,
                reasonKey, details));
        var kind = nextStatus == QueryStatus.APPROVED
                ? QueryDecisionKind.PLAN_APPROVED
                : QueryDecisionKind.PLAN_PENDING_REVIEW;
        return new QueryDecision(kind, nextStatus, null, null, null, null, context,
                new DecisionTrace(steps, nextStatus), suppression(block, suppressed),
                guard.bytesCap(), guard.capForcesReview() && !suppressed.isEmpty(),
                guard.dataBudget(), guard.budgetForcesReview() && !suppressed.isEmpty());
    }

    private static LinkedHashMap<String, Object> consideredGrants(List<AccessGrantView> grants) {
        var details = new LinkedHashMap<String, Object>();
        details.put("considered_grant_ids", grants.stream().map(AccessGrantView::id).toList());
        return details;
    }

    private static Map<String, Object> planDetails(ReviewPlanSnapshot plan) {
        var details = new LinkedHashMap<String, Object>();
        details.put("review_plan_id", plan == null ? null : plan.id());
        details.put("requires_ai_review", plan != null && plan.requiresAiReview());
        details.put("requires_human_approval", plan != null && plan.requiresHumanApproval());
        details.put("auto_approve_reads", plan != null && plan.autoApproveReads());
        details.put("min_approvals_required", plan == null ? null : plan.minApprovalsRequired());
        return details;
    }

    private static boolean grantCovers(AccessGrantView grant, QueryType queryType,
                                       Set<String> referencedTables) {
        return DatasourcePermissionChecker.hasCapability(grant.canRead(), grant.canWrite(),
                        grant.canDdl(), queryType)
                && DatasourcePermissionChecker.rejectedTables(grant.allowedSchemas(),
                        grant.allowedTables(), referencedTables).isEmpty();
    }

    private static int effectiveForRequire(RoutingMatch match) {
        return match.requiredApprovals() != null ? match.requiredApprovals() : 1;
    }

    private static int effectiveForEscalate(RoutingMatch match, ReviewPlanSnapshot plan) {
        int basis = plan != null ? plan.minApprovalsRequired() : 1;
        int delta = match.requiredApprovals() != null ? match.requiredApprovals() : 1;
        return basis + delta;
    }

    /**
     * A skipped analysis carries no risk signal, and no signal is not a high risk (#1518): it is
     * eligible unless the plan requires AI review. {@code requires_ai_review} gates only this
     * shortcut — gating {@code requires_human_approval=false} too would strand queries on plans
     * that legally have no approvers.
     */
    private static boolean canFastPathApprove(ReviewPlanSnapshot plan, QueryType queryType,
                                              AiOutcome aiOutcome, RiskLevel riskLevel) {
        if (!plan.autoApproveReads() || queryType != QueryType.SELECT) {
            return false;
        }
        return aiOutcome == AiOutcome.SKIPPED
                ? !plan.requiresAiReview()
                : riskLevel == RiskLevel.LOW || riskLevel == RiskLevel.MEDIUM;
    }
}
