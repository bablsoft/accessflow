package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.access.api.AccessGrantLookupService;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import com.bablsoft.accessflow.core.api.QueryTicketService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingRenderer;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.workflow.api.QueryCsvExportService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QueryReadAccessService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.CancelQueryCommand;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecuteQueryCommand;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.NudgeQueryCommand;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ReanalyzeQueryCommand;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotView;
import com.bablsoft.accessflow.workflow.internal.QueryDecisionExplanationService;
import com.bablsoft.accessflow.workflow.internal.ReviewProgressService;
import com.bablsoft.accessflow.workflow.internal.hook.DecisionHookResultService;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingDecisionService;
import org.springframework.security.access.prepost.PreAuthorize;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/queries")
@Tag(name = "Queries", description = "Query lifecycle read & control endpoints")
@RequiredArgsConstructor
@Slf4j
class QueryReadController {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_RESULT_PAGE_SIZE = 500;

    private final QueryRequestLookupService queryRequestLookupService;
    private final QueryLifecycleService queryLifecycleService;
    private final QueryReadAccessService queryReadAccessService;
    private final QueryResultPersistenceService queryResultPersistenceService;
    private final QueryCsvExportService queryCsvExportService;
    private final RoutingDecisionService routingDecisionService;
    private final DecisionHookResultService decisionHookResultService;
    private final ReviewProgressService reviewProgressService;
    private final QueryDecisionExplanationService queryDecisionExplanationService;
    private final AccessGrantLookupService accessGrantLookupService;
    private final QueryTicketService queryTicketService;
    private final SqlReviewFindingService sqlReviewFindingService;
    private final SqlReviewFindingRenderer sqlReviewFindingRenderer;
    private final QuerySnapshotService querySnapshotService;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final MessageSource messageSource;
    private final ManualNudgePolicy manualNudgePolicy;

    @GetMapping
    @Operation(summary = "List query requests in the caller's organization")
    @ApiResponse(responseCode = "200", description = "Page of query requests, ordered by createdAt DESC, then id")
    @ApiResponse(responseCode = "400", description = "q is longer than 100 characters, or the page size is over 100")
    QueryListPageResponse list(
            @Parameter(description = "Filter by status enum value")
            @RequestParam(required = false) QueryStatus status,
            @Parameter(description = "Filter by datasource id")
            @RequestParam(name = "datasource_id", required = false) UUID datasourceId,
            @Parameter(description = "Filter by submitter user id (admin-only override)")
            @RequestParam(name = "submitted_by", required = false) UUID submittedBy,
            @Parameter(description = "Inclusive lower bound on createdAt")
            @RequestParam(required = false) Instant from,
            @Parameter(description = "Exclusive upper bound on createdAt")
            @RequestParam(required = false) Instant to,
            @Parameter(description = "Filter by query type")
            @RequestParam(name = "query_type", required = false) QueryType queryType,
            @Parameter(description = "Filter by the recorded calling application (exact match)")
            @RequestParam(name = "application_name", required = false) String applicationName,
            @Parameter(description = "Leave out the runs of recurring series; the series itself stays")
            @RequestParam(name = "exclude_occurrences", defaultValue = "false") boolean excludeOccurrences,
            @Parameter(description = "Keep only queries whose id starts with this text, or whose SQL contains it "
                    + "(case-insensitive); the SQL is searched only on queries the caller could open")
            @RequestParam(required = false)
            @Size(max = 100, message = "{validation.search_query_size}") String q,
            @Parameter(hidden = true)
            @RequestParam(name = "datasourceId", required = false) UUID legacyDatasourceId,
            @Parameter(hidden = true)
            @RequestParam(name = "submittedBy", required = false) UUID legacySubmittedBy,
            @Parameter(hidden = true)
            @RequestParam(name = "queryType", required = false) QueryType legacyQueryType,
            Authentication authentication,
            Pageable pageable) {
        if (pageable.getPageSize() > MAX_PAGE_SIZE) {
            throw new BadQueryListException(
                    "Page size cannot exceed " + MAX_PAGE_SIZE);
        }
        var caller = (JwtClaims) authentication.getPrincipal();
        var filter = buildFilter(caller, status,
                firstNonNull(datasourceId, legacyDatasourceId),
                firstNonNull(submittedBy, legacySubmittedBy),
                firstNonNull(queryType, legacyQueryType), from, to, applicationName,
                excludeOccurrences, q);
        var page = queryRequestLookupService.findForOrganization(filter,
                        SpringPageableAdapter.toPageRequest(pageable))
                .map(QueryListItem::from);
        return QueryListPageResponse.from(page);
    }

    @GetMapping(value = "/export.csv", produces = "text/csv")
    @Operation(summary = "Export query requests as CSV (the filters of GET /queries, without q)")
    @ApiResponse(responseCode = "200", description = "CSV body of query rows")
    ResponseEntity<byte[]> exportCsv(
            @Parameter(description = "Filter by status enum value")
            @RequestParam(required = false) QueryStatus status,
            @Parameter(description = "Filter by datasource id")
            @RequestParam(name = "datasource_id", required = false) UUID datasourceId,
            @Parameter(description = "Filter by submitter user id (admin-only override)")
            @RequestParam(name = "submitted_by", required = false) UUID submittedBy,
            @Parameter(description = "Inclusive lower bound on createdAt")
            @RequestParam(required = false) Instant from,
            @Parameter(description = "Exclusive upper bound on createdAt")
            @RequestParam(required = false) Instant to,
            @Parameter(description = "Filter by query type")
            @RequestParam(name = "query_type", required = false) QueryType queryType,
            @Parameter(description = "Filter by the recorded calling application (exact match)")
            @RequestParam(name = "application_name", required = false) String applicationName,
            @Parameter(description = "Leave out the runs of recurring series; the series itself stays")
            @RequestParam(name = "exclude_occurrences", defaultValue = "false") boolean excludeOccurrences,
            @Parameter(hidden = true)
            @RequestParam(name = "datasourceId", required = false) UUID legacyDatasourceId,
            @Parameter(hidden = true)
            @RequestParam(name = "submittedBy", required = false) UUID legacySubmittedBy,
            @Parameter(hidden = true)
            @RequestParam(name = "queryType", required = false) QueryType legacyQueryType,
            Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var filter = buildFilter(caller, status,
                firstNonNull(datasourceId, legacyDatasourceId),
                firstNonNull(submittedBy, legacySubmittedBy),
                firstNonNull(queryType, legacyQueryType), from, to, applicationName,
                excludeOccurrences, null);
        var export = queryCsvExportService.exportQueries(filter);

        var headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.add(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + export.filename() + "\"");
        if (export.truncated()) {
            headers.add("X-AccessFlow-Export-Truncated", "true");
        }
        return ResponseEntity.ok().headers(headers).body(export.body());
    }

    private static QueryListFilter buildFilter(JwtClaims caller, QueryStatus status,
                                               UUID datasourceId, UUID submittedBy,
                                               QueryType queryType, Instant from, Instant to,
                                               String applicationName,
                                               boolean excludeOccurrences, String search) {
        var effectiveSubmitter = caller.has(Permission.QUERY_ADMIN) ? submittedBy : caller.userId();
        // QUERY_ADMIN lists every query, but only QUERY_VIEW_ALL opens someone else's
        // (QueryReadAccessService), so anyone else searches the SQL of their own queries only.
        var sqlSearchSubmitter = caller.has(Permission.QUERY_VIEW_ALL) ? null : caller.userId();
        return new QueryListFilter(caller.organizationId(), effectiveSubmitter, datasourceId,
                status, queryType, from, to, applicationName, null, excludeOccurrences, search,
                sqlSearchSubmitter);
    }

    // The camelCase names are the original bindings, kept as deprecated aliases so existing
    // clients keep filtering; the documented snake_case name wins when both are sent.
    private static <T> T firstNonNull(T documented, T legacy) {
        return documented != null ? documented : legacy;
    }

    @GetMapping("/{id}")
    @Operation(summary = "Fetch one query request, including its AI analysis",
            description = "The `approval_prediction` block (AF-645) is omitted for callers without "
                    + "QUERY_REVIEW and for the query's own submitter; every other field is "
                    + "caller-independent, except `nudge_available_at` (#1455): only the submitter "
                    + "sees it. It and `review_progress` are present only while the query is "
                    + "PENDING_REVIEW.")
    @ApiResponse(responseCode = "200", description = "Query detail")
    @ApiResponse(responseCode = "403", description = "Caller is not the submitter, a reviewer, or an admin")
    @ApiResponse(responseCode = "404", description = "Query not found in caller's organization")
    QueryDetailResponse get(@PathVariable UUID id, Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var detail = queryRequestLookupService.findDetailById(id, caller.organizationId())
                .orElseThrow(() -> new QueryRequestNotFoundException(id));
        // Per docs/07-security.md, QUERY_VIEW_ALL holders (system REVIEWER/ADMIN) may read
        // any query; everyone else only their own rows.
        if (!queryReadAccessService.isReadableBy(detail.submittedByUserId(), caller.userId(),
                caller.permissions())) {
            throw new QueryRequestNotFoundException(id);
        }
        var matchedPolicy = routingDecisionService.findMatchedPolicy(id).orElse(null);
        var approvingGrant = detail.approvedByGrantId() == null ? null
                : accessGrantLookupService.findGrant(detail.approvedByGrantId()).orElse(null);
        var tickets = queryTicketService.listByQueryRequest(id, caller.organizationId());
        // AF-645: the advisory approval-outcome prediction is a triage aid for whoever decides.
        // Withhold it from the submitter — including a reviewer reading their own request — so the
        // likely verdict on your own query is never something you can read and then game by
        // cancelling and resubmitting. Mirrored by the card's gate in QueryDetailPage.tsx.
        //
        // QUERY_REVIEW, not QUERY_VIEW_ALL: for the system roles the two are indistinguishable here
        // (REVIEWER and ADMIN hold both; nobody else clears the QUERY_VIEW_ALL guard above for
        // someone else's query), so this term only bites for a custom role granted QUERY_VIEW_ALL
        // alone — an auditor-shaped role that may read the queue but decides nothing, and therefore
        // has no use for a triage signal.
        var includeApprovalPrediction = caller.has(Permission.QUERY_REVIEW)
                && !detail.submittedByUserId().equals(caller.userId());
        var locale = LocaleContextHolder.getLocale();
        var findings = SqlReviewFindingDetail.from(sqlReviewFindingService.findByQueryRequest(id),
                finding -> sqlReviewFindingRenderer.message(finding, locale));
        var effectiveSql = querySnapshotService.find(id, caller.organizationId())
                .map(QuerySnapshotView::effectiveSql).orElse(null);
        var decisionHook = decisionHookResultService.findForQuery(id).orElse(null);
        var reviewProgress = reviewProgressService.forQuery(detail).orElse(null);
        var explanation = queryDecisionExplanationService.findForQuery(id).orElse(null);
        return QueryDetailResponse.from(detail, matchedPolicy, approvingGrant, tickets,
                includeApprovalPrediction, findings, effectiveSql, decisionHook, reviewProgress,
                explanation,
                manualNudgePolicy.availableAtFor(caller.userId(), detail.submittedByUserId(),
                        detail.status(), detail.createdAt(), detail.lastNudgedAt()));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel a pending query (submitter only; for a recurring series also "
            + "any QUERY_REVIEW holder — the #627 kill-switch)")
    @ApiResponse(responseCode = "204", description = "Query cancelled")
    @ApiResponse(responseCode = "403", description = "Caller is not the submitter (nor, for a "
            + "recurring series, a reviewer)")
    @ApiResponse(responseCode = "404", description = "Query not found")
    @ApiResponse(responseCode = "409", description = "Query is no longer cancellable")
    ResponseEntity<Void> cancel(@PathVariable UUID id, Authentication authentication,
                                RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var submitterId = queryRequestLookupService
                .findDetailById(id, caller.organizationId())
                .map(detail -> detail.submittedByUserId())
                .orElse(null);
        queryLifecycleService.cancel(new CancelQueryCommand(id, caller.userId(),
                caller.organizationId(), caller.has(Permission.QUERY_REVIEW)));
        recordCancelAudit(caller, id, submitterId, auditContext);
        return ResponseEntity.noContent().build();
    }

    private void recordCancelAudit(JwtClaims caller, UUID queryId, UUID submitterId,
                                   RequestAuditContext auditContext) {
        try {
            var metadata = new HashMap<String, Object>();
            if (submitterId != null && !submitterId.equals(caller.userId())) {
                metadata.put("cancelled_by_reviewer", true);
            }
            auditLogService.record(new AuditEntry(
                    AuditAction.QUERY_CANCELLED,
                    AuditResourceType.QUERY_REQUEST,
                    queryId,
                    caller.organizationId(),
                    caller.userId(),
                    metadata,
                    auditContext.ipAddress(),
                    auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for QUERY_CANCELLED on query {}", queryId, ex);
        }
    }

    @PostMapping("/{id}/nudge")
    @Operation(summary = "Remind the reviewers of your own query in review",
            description = "Sends the same reminder as the review plan's nudge cadence, at most once "
                    + "per cooldown counted from the submission or the last reminder.")
    @ApiResponse(responseCode = "204", description = "Reviewers reminded")
    @ApiResponse(responseCode = "403", description = "Caller may read the query but did not submit it")
    @ApiResponse(responseCode = "404", description = "Query not found, or not readable by the caller")
    @ApiResponse(responseCode = "409", description = "Query is not in review "
            + "(REVIEW_NUDGE_NOT_PENDING)")
    @ApiResponse(responseCode = "429", description = "Cooldown not over (REVIEW_NUDGE_TOO_SOON); "
            + "see Retry-After and nudge_available_at")
    ResponseEntity<Void> nudge(@PathVariable UUID id, Authentication authentication,
                               RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        queryLifecycleService.nudge(new NudgeQueryCommand(id, caller.userId(),
                caller.organizationId(), caller.permissions()));
        recordNudgeAudit(caller, id, auditContext);
        return ResponseEntity.noContent().build();
    }

    private void recordNudgeAudit(JwtClaims caller, UUID queryId, RequestAuditContext auditContext) {
        try {
            auditLogService.record(new AuditEntry(
                    AuditAction.QUERY_REVIEW_NUDGED,
                    AuditResourceType.QUERY_REQUEST,
                    queryId,
                    caller.organizationId(),
                    caller.userId(),
                    Map.of("trigger", "manual"),
                    auditContext.ipAddress(),
                    auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for QUERY_REVIEW_NUDGED on query {}", queryId, ex);
        }
    }

    @GetMapping("/{id}/occurrences")
    @Operation(summary = "List the executed occurrences of a recurring query series (#627), "
            + "newest first")
    @ApiResponse(responseCode = "200", description = "Page of occurrence rows (empty for a "
            + "non-recurring query)")
    @ApiResponse(responseCode = "404", description = "Query not found in caller's organization, "
            + "or the caller may not read it")
    QueryOccurrencePageResponse occurrences(@PathVariable UUID id,
                                            Authentication authentication,
                                            Pageable pageable) {
        if (pageable.getPageSize() > MAX_PAGE_SIZE) {
            throw new BadQueryListException("Page size cannot exceed " + MAX_PAGE_SIZE);
        }
        var caller = (JwtClaims) authentication.getPrincipal();
        var detail = queryRequestLookupService.findDetailById(id, caller.organizationId())
                .orElseThrow(() -> new QueryRequestNotFoundException(id));
        // Same read gate as GET /{id}: QUERY_VIEW_ALL holders read any series, everyone else
        // only their own (404, not 403, so ids cannot be probed).
        if (!queryReadAccessService.isReadableBy(detail.submittedByUserId(), caller.userId(),
                caller.permissions())) {
            throw new QueryRequestNotFoundException(id);
        }
        var page = queryRequestLookupService.findOccurrences(id, caller.organizationId(),
                SpringPageableAdapter.toPageRequest(pageable));
        return QueryOccurrencePageResponse.from(page.map(QueryOccurrenceItem::from));
    }

    @PostMapping("/{id}/reanalyze")
    @PreAuthorize("hasAuthority('PERM_QUERY_REVIEW')")
    @Operation(summary = "Re-run AI analysis on a query whose previous AI analysis failed")
    @ApiResponse(responseCode = "202", description = "Re-analysis accepted; runs asynchronously")
    @ApiResponse(responseCode = "403", description = "Caller is not a reviewer or admin")
    @ApiResponse(responseCode = "404", description = "Query not found in caller's organization")
    @ApiResponse(responseCode = "409", description = "Query is not eligible for re-analysis "
            + "(wrong status or previous analysis did not fail)")
    ResponseEntity<Void> reanalyze(@PathVariable UUID id, Authentication authentication,
                                   RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        queryLifecycleService.reanalyze(new ReanalyzeQueryCommand(id, caller.userId(),
                caller.organizationId()));
        recordReanalyzeAudit(caller, id, auditContext);
        return ResponseEntity.accepted().build();
    }

    private void recordReanalyzeAudit(JwtClaims caller, UUID queryId,
                                      RequestAuditContext auditContext) {
        try {
            auditLogService.record(new AuditEntry(
                    AuditAction.QUERY_AI_REANALYZE_REQUESTED,
                    AuditResourceType.QUERY_REQUEST,
                    queryId,
                    caller.organizationId(),
                    caller.userId(),
                    new HashMap<>(),
                    auditContext.ipAddress(),
                    auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for QUERY_AI_REANALYZE_REQUESTED on query {}",
                    queryId, ex);
        }
    }

    @PostMapping("/{id}/execute")
    @Operation(summary = "Manually execute an approved query")
    @ApiResponse(responseCode = "202", description = "Execution accepted; status is EXECUTED or FAILED")
    @ApiResponse(responseCode = "403", description = "Caller is not the submitter and not an admin")
    @ApiResponse(responseCode = "404", description = "Query not found")
    @ApiResponse(responseCode = "409", description = "Query is not in APPROVED status")
    ResponseEntity<ExecuteQueryResponse> execute(@PathVariable UUID id,
                                                 Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var outcome = queryLifecycleService.execute(new ExecuteQueryCommand(id, caller.userId(),
                caller.organizationId(), caller.has(Permission.QUERY_ADMIN)));
        return ResponseEntity.accepted().body(new ExecuteQueryResponse(
                outcome.queryRequestId(), outcome.status(), outcome.rowsAffected(),
                outcome.durationMs()));
    }

    @GetMapping("/{id}/results")
    @Operation(summary = "Paginated SELECT results (only available after a successful EXECUTED transition)")
    @ApiResponse(responseCode = "200", description = "Page of result rows")
    @ApiResponse(responseCode = "404", description = "Query not found, or no stored results yet")
    @ApiResponse(responseCode = "422", description = "Query is not a SELECT")
    QueryResultsPageResponse results(@PathVariable UUID id,
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "100") int size,
                                     Authentication authentication) {
        if (size <= 0 || size > MAX_RESULT_PAGE_SIZE) {
            throw new BadQueryListException("size must be between 1 and " + MAX_RESULT_PAGE_SIZE);
        }
        if (page < 0) {
            throw new BadQueryListException("page must be >= 0");
        }
        var caller = (JwtClaims) authentication.getPrincipal();
        var detail = queryRequestLookupService.findDetailById(id, caller.organizationId())
                .orElseThrow(() -> new QueryRequestNotFoundException(id));
        if (!caller.has(Permission.QUERY_ADMIN)
                && !detail.submittedByUserId().equals(caller.userId())) {
            throw new QueryRequestNotFoundException(id);
        }
        if (detail.queryType() != QueryType.SELECT) {
            throw new ResultsNotAvailableException(id, "Query is not a SELECT");
        }
        var snapshot = queryResultPersistenceService.find(id)
                .orElseThrow(() -> new QueryRequestNotFoundException(id));
        return slice(snapshot, page, size);
    }

    @GetMapping("/{id}/diff")
    @Operation(summary = "Compare this query's execution outcome to its previous successful run "
            + "(rows affected, execution duration, result row count)")
    @ApiResponse(responseCode = "200", description = "Delta against the linked previous run")
    @ApiResponse(responseCode = "403", description = "Caller is not the submitter, a reviewer, or an admin")
    @ApiResponse(responseCode = "404", description = "Query not found, or no previous run is linked")
    QueryDiffResponse diff(@PathVariable UUID id, Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var current = queryRequestLookupService.findDetailById(id, caller.organizationId())
                .orElseThrow(() -> new QueryRequestNotFoundException(id));
        if (!queryReadAccessService.isReadableBy(current.submittedByUserId(), caller.userId(),
                caller.permissions())) {
            throw new QueryRequestNotFoundException(id);
        }
        if (current.previousRunId() == null) {
            throw new QueryDiffNotAvailableException(id);
        }
        var previous = queryRequestLookupService
                .findDetailById(current.previousRunId(), caller.organizationId())
                .orElseThrow(() -> new QueryDiffNotAvailableException(id));

        Long rowsAffectedDelta = subtract(current.rowsAffected(), previous.rowsAffected());
        Integer executionMsDelta = subtract(current.durationMs(), previous.durationMs());
        Long rowCountDelta = null;
        if (current.queryType() == QueryType.SELECT && previous.queryType() == QueryType.SELECT) {
            var currentSnapshot = queryResultPersistenceService.find(current.id());
            var previousSnapshot = queryResultPersistenceService.find(previous.id());
            if (currentSnapshot.isPresent() && previousSnapshot.isPresent()) {
                rowCountDelta = currentSnapshot.get().rowCount() - previousSnapshot.get().rowCount();
            }
        }
        return new QueryDiffResponse(current.id(), previous.id(), rowsAffectedDelta,
                executionMsDelta, rowCountDelta);
    }

    private static Long subtract(Long a, Long b) {
        if (a == null || b == null) {
            return null;
        }
        return a - b;
    }

    private static Integer subtract(Integer a, Integer b) {
        if (a == null || b == null) {
            return null;
        }
        return a - b;
    }

    private QueryResultsPageResponse slice(
            QueryResultPersistenceService.QueryResultSnapshot snapshot, int page, int size) {
        try {
            var rowsArray = objectMapper.readTree(snapshot.rowsJson());
            int total = rowsArray.size();
            int from = Math.min(page * size, total);
            int to = Math.min(from + size, total);
            var sliced = objectMapper.createArrayNode();
            for (int i = from; i < to; i++) {
                sliced.add(rowsArray.get(i));
            }
            return new QueryResultsPageResponse(
                    snapshot.columnsJson(),
                    sliced.toString(),
                    snapshot.rowCount(),
                    snapshot.truncated(),
                    snapshot.truncatedReason(),
                    page,
                    size);
        } catch (RuntimeException ex) {
            log.error("Failed to slice stored results for query {}", snapshot.queryRequestId(), ex);
            throw ex;
        }
    }

    static final class BadQueryListException extends RuntimeException {
        BadQueryListException(String message) {
            super(message);
        }
    }

    static final class ResultsNotAvailableException extends RuntimeException {
        private final UUID queryRequestId;

        ResultsNotAvailableException(UUID queryRequestId, String reason) {
            super(reason);
            this.queryRequestId = queryRequestId;
        }

        UUID queryRequestId() {
            return queryRequestId;
        }
    }

    static final class QueryDiffNotAvailableException extends RuntimeException {
        private final UUID queryRequestId;

        QueryDiffNotAvailableException(UUID queryRequestId) {
            super("No previous run is linked to query " + queryRequestId);
            this.queryRequestId = queryRequestId;
        }

        UUID queryRequestId() {
            return queryRequestId;
        }
    }

    @ExceptionHandler(BadQueryListException.class)
    ResponseEntity<ProblemDetail> handleBadList(BadQueryListException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        pd.setProperty("error", "BAD_QUERY_LIST");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(pd);
    }

    @ExceptionHandler(ResultsNotAvailableException.class)
    ResponseEntity<ProblemDetail> handleResultsUnavailable(ResultsNotAvailableException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "RESULTS_NOT_AVAILABLE");
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(pd);
    }

    @ExceptionHandler(QueryDiffNotAvailableException.class)
    ResponseEntity<ProblemDetail> handleDiffUnavailable(QueryDiffNotAvailableException ex) {
        var detail = messageSource.getMessage("error.query_diff_no_previous_run", null,
                LocaleContextHolder.getLocale());
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, detail);
        pd.setProperty("error", "QUERY_DIFF_NOT_AVAILABLE");
        pd.setProperty("queryRequestId", ex.queryRequestId().toString());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(pd);
    }
}
