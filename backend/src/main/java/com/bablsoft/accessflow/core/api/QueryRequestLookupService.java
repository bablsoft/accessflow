package com.bablsoft.accessflow.core.api;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

public interface QueryRequestLookupService {

    Optional<QueryRequestSnapshot> findById(UUID queryRequestId);

    /**
     * Returns the {@code created_at} (submission) timestamp of the query request, or empty when no
     * such query exists. Used by the workflow metrics listener to derive the submission&rarr;approval
     * latency for the approval-SLA dashboard (AF-454).
     */
    Optional<Instant> findCreatedAt(UUID queryRequestId);

    Optional<PendingReviewView> findPendingReview(UUID queryRequestId);

    /**
     * Returns the approval time of the requester's most recent {@code APPROVED} / {@code EXECUTED}
     * query on the given datasource (excluding {@code excludingQueryId}), or empty when the
     * requester has no prior approval there. Used by the time-since-last-approval routing condition.
     */
    Optional<Instant> findLastApprovalInstant(UUID organizationId, UUID userId, UUID datasourceId,
                                              UUID excludingQueryId);

    /**
     * Returns the ids of {@code PENDING_REVIEW} queries whose {@code created_at + plan
     * approval_timeout_hours} is earlier than {@code now}. A query on a datasource with no review
     * plan uses {@code defaultTimeout} instead, so it can never wait forever (#1517). The caller
     * (workflow's timeout job) iterates these and calls {@code QueryRequestStateService.markTimedOut}
     * per id.
     */
    List<UUID> findTimedOutPendingReviewIds(Instant now, Duration defaultTimeout);

    /** Requests past their plan's escalation window that have not been escalated yet (#622). */
    List<UUID> findEscalationDueIds(Instant now);

    /** Requests due a reminder on their plan's nudge cadence (#622). */
    List<UUID> findNudgeDueIds(Instant now);

    /**
     * Returns the ids of {@code APPROVED} queries that carry a non-null {@code scheduled_for}
     * value at or before {@code now}. The caller (workflow's {@code ScheduledQueryRunJob})
     * iterates these and triggers execution via {@code QueryLifecycleService.executeScheduled}.
     * A query already sent to the target ({@code execution_started_at} set, #1398) is never
     * returned.
     */
    List<UUID> findScheduledDueIds(Instant now);

    /**
     * Returns the ids of {@code APPROVED} queries that were sent to the target but whose outcome
     * was never recorded ({@code execution_started_at} set, #1398) — in flight, or stranded.
     */
    List<UUID> findStrandedExecutionIds();

    /**
     * Returns the ids of queries submitted before {@code cutoff} that are still {@code PENDING_AI}:
     * their analysis event was lost, so nothing else will ever move them on (#580).
     */
    List<UUID> findStrandedAnalysisIds(Instant cutoff);

    /**
     * Returns the ids of {@code APPROVED} recurring-series parents (#627) whose
     * {@code recurrence_next_run_at} cursor is at or before {@code now}. The caller (workflow's
     * {@code RecurringQueryRunJob}) iterates these and triggers occurrence execution via
     * {@code QueryLifecycleService.executeRecurringOccurrence}.
     */
    List<UUID> findRecurringDueIds(Instant now);

    /**
     * Returns the occurrence rows of a recurring series (#627) — the child query requests whose
     * {@code recurring_parent_id} equals {@code parentId} — org-scoped, newest first.
     */
    PageResponse<QueryOccurrenceView> findOccurrences(UUID parentId, UUID organizationId,
                                                      PageRequest pageRequest);

    /**
     * Returns queries in {@code PENDING_REVIEW} where the reviewer is listed (by user id or
     * role) on the datasource's review plan, scoped to their organization, excluding queries
     * the reviewer themselves submitted. The current-stage filter is applied by the caller
     * (workflow module) using the embedded review-plan and decision data.
     */
    /**
     * Rows the reviewer may plausibly act on. Deliberately an <strong>over-approximation</strong>:
     * {@code principalIds} and {@code lowerRoleNames} flatten the caller's own identity together
     * with any borrowed through an out-of-office delegation (#622), so this cannot tell which
     * identity matched the approver rule and which matched the datasource-reviewer scope. The
     * caller re-checks each row per-identity before showing it. Never under-broad; sometimes
     * over-broad; exact where it counts.
     *
     * <p>{@code reviewerUserId} still excludes only the caller's own submissions. It must
     * <em>not</em> be widened to exclude their delegators too — that would hide requests the
     * reviewer is eligible for in their own right. The delegator-is-submitter rule is per-identity
     * and belongs in the caller's re-check.
     *
     * @param principalIds    the caller's id plus every active delegator's; never empty
     * @param lowerRoleNames  the same set of identities' role names, already lower-cased
     * @param includePlanless also return requests on datasources with no review plan, which only a
     *                        {@code REVIEW_OVERRIDE} holder may decide (#1517)
     */
    default PageResponse<PendingReviewView> findPendingForReviewer(UUID organizationId,
                                                                   UUID reviewerUserId,
                                                                   List<UUID> principalIds,
                                                                   List<String> lowerRoleNames,
                                                                   boolean includePlanless,
                                                                   PageRequest pageRequest) {
        return findPendingForReviewer(organizationId, reviewerUserId, principalIds, lowerRoleNames,
                includePlanless, null, pageRequest);
    }

    /**
     * As above, keeping only queries against {@code datasourceIds} when it is not {@code null}
     * (#1423 — network zones narrow the queue in the query, not after paging). Without a sort the
     * order is newest first, then by id.
     */
    PageResponse<PendingReviewView> findPendingForReviewer(UUID organizationId,
                                                           UUID reviewerUserId,
                                                           List<UUID> principalIds,
                                                           List<String> lowerRoleNames,
                                                           boolean includePlanless,
                                                           Set<UUID> datasourceIds,
                                                           PageRequest pageRequest);

    /**
     * Returns queries in the caller's organization matching the supplied filter, ordered by
     * {@code created_at DESC}.
     */
    PageResponse<QueryListItemView> findForOrganization(QueryListFilter filter,
                                                        PageRequest pageRequest);

    /**
     * Returns the total number of queries matching the supplied filter, scoped to the caller's
     * organization. Used by the CSV export endpoint to decide whether the safety-capped stream
     * will truncate the result set.
     */
    long countForOrganization(QueryListFilter filter);

    /**
     * Streams queries matching the supplied filter to {@code consumer} in {@code created_at DESC}
     * order, stopping once {@code maxRows} have been emitted. The implementation paginates
     * internally so the JPA session is bounded and memory stays flat regardless of result size.
     */
    void streamForOrganization(QueryListFilter filter, int maxRows,
                               Consumer<QueryListItemView> consumer);

    /**
     * Streams the policy simulator's corpus (issue AF-630) — the same filter and the same bounded,
     * internally paginated read as {@link #streamForOrganization}, but emitting the fuller
     * {@link QueryCorpusRow} a simulation needs (SQL text, client context, AI verdict) so replaying
     * a window costs one pass rather than a lookup per row.
     *
     * @return the number of rows emitted; compare it with {@code maxRows} to detect truncation.
     */
    int streamCorpusForOrganization(QueryListFilter filter, int maxRows,
                                    Consumer<QueryCorpusRow> consumer);

    /**
     * Returns the full read-side view of a single query request, including its AI analysis.
     * The query must belong to {@code organizationId} (org-scoped) — otherwise empty.
     */
    Optional<QueryDetailView> findDetailById(UUID queryRequestId, UUID organizationId);

    /**
     * Returns the id of the most recent {@link QueryStatus#EXECUTED} query request matching
     * {@code (submitterId, datasourceId, canonicalSql)}, excluding {@code excludeQueryId}.
     * Used by the workflow lifecycle to link successive runs of the same query (AF-361 —
     * query result diffing). Returns empty when {@code canonicalSql} is {@code null} or no
     * prior run matches.
     */
    Optional<UUID> findPreviousRunId(UUID submitterId, UUID datasourceId,
                                     String canonicalSql, UUID excludeQueryId);
}
