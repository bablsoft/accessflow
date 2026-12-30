package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.apigov.api.ApiAssistService;
import com.bablsoft.accessflow.apigov.api.ApiRequestListFilter;
import com.bablsoft.accessflow.apigov.api.ApiRequestReplayService;
import com.bablsoft.accessflow.apigov.api.ApiRequestService;
import com.bablsoft.accessflow.apigov.api.ApiResponseDiffCommand;
import com.bablsoft.accessflow.apigov.api.ApiResponseDiffService;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.security.api.ApiKeyAuthentication;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.serviceaccounts.api.OnBehalfOfPrincipalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/api-requests")
@Tag(name = "API Requests", description = "Submit and track governed API calls")
@RequiredArgsConstructor
class ApiRequestController {

    private static final String PREVIOUS = "previous";

    private final ApiRequestService requestService;
    private final ApiAssistService assistService;
    private final OnBehalfOfPrincipalService onBehalfOfPrincipalService;
    private final ApiRequestReplayService replayService;
    private final ApiResponseDiffService diffService;

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Submit a governed API call (runs through AI → routing → review)")
    @ApiResponse(responseCode = "202", description = "Accepted for governance")
    @ApiResponse(responseCode = "400", description = "Validation error, or an unusable recurrence "
            + "(API_RECURRENCE_INVALID)")
    @ApiResponse(responseCode = "403", description = "No permission on the connector")
    @ApiResponse(responseCode = "404", description = "Connector not found, or resubmission_of is not one "
            + "of the caller's requests (RESUBMISSION_SOURCE_NOT_FOUND)")
    @ApiResponse(responseCode = "422", description = "Schema validation failed, or the original cannot be "
            + "resubmitted (RESUBMISSION_SOURCE_INVALID)")
    ApiRequestResponse submit(@Valid @RequestBody SubmitApiRequestRequest body,
                              Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var result = requestService.submit(body.toCommand(caller.organizationId(), caller.userId(),
                isAdmin(caller), auditContext.ipAddress(), auditContext.userAgent(),
                onBehalfOfPrincipalService.current().orElse(null)));
        return ApiRequestResponse.from(requestService.get(result.id(), caller.organizationId(),
                caller.userId(), caller.permissions()));
    }

    @GetMapping
    @Operation(summary = "List API requests (admins see all; others see their own)",
            description = "Occurrences of a recurring series are left out; list them with "
                    + "GET /api-requests/{id}/occurrences.")
    @ApiResponse(responseCode = "200", description = "Page of requests")
    ApiRequestPageResponse list(Authentication authentication, Pageable pageable,
                                @RequestParam(required = false) QueryStatus status,
                                @RequestParam(name = "connector_id", required = false) UUID connectorId,
                                @RequestParam(required = false) String verb,
                                @RequestParam(name = "submitted_by", required = false) UUID submittedByParam,
                                @RequestParam(name = "trace_id", required = false) String traceId,
                                @RequestParam(name = "span_id", required = false) String spanId,
                                @RequestParam(required = false) Instant from,
                                @RequestParam(required = false) Instant to) {
        var caller = claims(authentication);
        var pageRequest = SpringPageableAdapter.toPageRequest(pageable);
        // Non-admins are hard-scoped to their own requests; the submitted_by filter is admin-only.
        var submittedBy = isAdmin(caller) ? submittedByParam : caller.userId();
        var filter = new ApiRequestListFilter(caller.organizationId(), submittedBy, connectorId, status,
                normalizeVerb(verb), blankToNull(traceId), blankToNull(spanId), from, to);
        return ApiRequestPageResponse.from(requestService.list(filter, pageRequest));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get an API request with its response snapshot and review decisions",
            description = "Each decision names its reviewer (name, email, and the role held when "
                    + "deciding — the current role for a decision older than the stored role). While the "
                    + "request is PENDING_REVIEW the response also carries review_progress: approvals "
                    + "granted against the number required, and the approver rules still awaited.")
    @ApiResponse(responseCode = "200", description = "Request")
    @ApiResponse(responseCode = "404",
            description = "Not found in caller's org, or caller is not the submitter, a reviewer, or an admin")
    ApiRequestResponse get(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return ApiRequestResponse.from(requestService.get(id, caller.organizationId(), caller.userId(),
                caller.permissions()));
    }

    @GetMapping("/{id}/composition")
    @Operation(summary = "Read back the headers, parameters and body of your own API request",
            description = "Submitter only, in any status, so a declined request can be edited and "
                    + "resubmitted. Needs a signed-in session: an API key is refused. Values are returned exactly as typed and may include credentials.")
    @ApiResponse(responseCode = "200", description = "The stored call")
    @ApiResponse(responseCode = "403", description = "The request was authenticated with an API key")
    @ApiResponse(responseCode = "404",
            description = "Not found in caller's org, or the caller is not its submitter (admins included)")
    ApiRequestCompositionResponse composition(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return ApiRequestCompositionResponse.from(requestService.getComposition(id,
                caller.organizationId(), caller.userId(), authentication instanceof ApiKeyAuthentication));
    }

    @GetMapping("/{id}/occurrences")
    @Operation(summary = "List the occurrences of a recurring API request, newest first")
    @ApiResponse(responseCode = "200", description = "Page of occurrences; empty when not recurring")
    @ApiResponse(responseCode = "404",
            description = "Not found in caller's org, or caller is not the submitter, a reviewer, or an admin")
    ApiRequestPageResponse occurrences(@PathVariable UUID id, Authentication authentication,
                                       Pageable pageable) {
        var caller = claims(authentication);
        return ApiRequestPageResponse.from(requestService.listOccurrences(id, caller.organizationId(),
                caller.userId(), caller.permissions(), SpringPageableAdapter.toPageRequest(pageable)));
    }

    @GetMapping("/{id}/response")
    @Operation(summary = "Download the full stored response snapshot in its original content type")
    @ApiResponse(responseCode = "200", description = "Response body as an attachment")
    @ApiResponse(responseCode = "404", description = "Request not found")
    @ApiResponse(responseCode = "409", description = "Request has no stored response")
    ResponseEntity<byte[]> downloadResponse(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        var payload = requestService.downloadResponse(id, caller.organizationId(), caller.userId(),
                caller.permissions());
        var disposition = ContentDisposition.attachment().filename(payload.filename()).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(parseMediaType(payload.contentType()))
                .body(payload.content());
    }

    @GetMapping("/{id}/diff")
    @Operation(summary = "Structural diff of this request's stored response against the previous run or another run")
    @ApiResponse(responseCode = "200", description = "Diff")
    @ApiResponse(responseCode = "400", description = "against is neither 'previous' nor a UUID")
    @ApiResponse(responseCode = "404",
            description = "A side is not found or not visible, or there is nothing to compare")
    @ApiResponse(responseCode = "422", description = "Incomparable runs, or a response that is not JSON / XML")
    ApiResponseDiffResponse diff(@PathVariable UUID id,
                                 @RequestParam(defaultValue = PREVIOUS) String against,
                                 Authentication authentication) {
        var caller = claims(authentication);
        return ApiResponseDiffResponse.from(diffService.diff(new ApiResponseDiffCommand(id,
                parseAgainst(against), caller.organizationId(), caller.userId(), caller.permissions())));
    }

    @PostMapping("/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Cancel a pending (or approved and not yet run) API request",
            description = "Submitter only, except that any API reviewer may stop an approved "
                    + "recurring series.")
    @ApiResponse(responseCode = "204", description = "Cancelled")
    @ApiResponse(responseCode = "403", description = "Caller may not cancel this request")
    @ApiResponse(responseCode = "404", description = "Request not found")
    @ApiResponse(responseCode = "409", description = "Request is not cancellable, or a run is already "
            + "sending it (API_REQUEST_EXECUTION_IN_PROGRESS)")
    void cancel(@PathVariable UUID id, Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        requestService.cancel(new ApiRequestService.CancelCommand(id, caller.organizationId(),
                caller.userId(), caller.permissions(), auditContext.ipAddress(), auditContext.userAgent()));
    }

    @PostMapping("/{id}/nudge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remind the reviewers of your own API request in review",
            description = "Sends the same reminder as the review plan's nudge cadence, at most once "
                    + "per cooldown counted from the submission or the last reminder.")
    @ApiResponse(responseCode = "204", description = "Reviewers reminded")
    @ApiResponse(responseCode = "403", description = "Caller may read the request but did not submit it")
    @ApiResponse(responseCode = "404", description = "Request not found, or not readable by the caller")
    @ApiResponse(responseCode = "409", description = "Request is not in review (REVIEW_NUDGE_NOT_PENDING)")
    @ApiResponse(responseCode = "429", description = "Cooldown not over (REVIEW_NUDGE_TOO_SOON); see "
            + "Retry-After and nudge_available_at")
    void nudge(@PathVariable UUID id, Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        requestService.nudge(new ApiRequestService.NudgeCommand(id, caller.organizationId(),
                caller.userId(), caller.permissions(), auditContext.ipAddress(), auditContext.userAgent()));
    }

    @PostMapping("/{id}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Replay a terminal API request as a new governed submission")
    @ApiResponse(responseCode = "202", description = "New request accepted for governance")
    @ApiResponse(responseCode = "403", description = "No permission on the connector")
    @ApiResponse(responseCode = "404", description = "Request not found, or the caller is not its submitter")
    @ApiResponse(responseCode = "409", description = "Request is not terminal")
    @ApiResponse(responseCode = "422", description = "Operation no longer available, or validation failed")
    ApiRequestReplayResponse replay(@PathVariable UUID id, Authentication authentication,
                                    RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var result = replayService.replay(new ApiRequestReplayService.ReplayCommand(id,
                caller.organizationId(), caller.userId(), isAdmin(caller), auditContext.ipAddress(), auditContext.userAgent(),
                onBehalfOfPrincipalService.current().orElse(null)));
        return ApiRequestReplayResponse.from(requestService.get(result.newApiRequestId(),
                caller.organizationId(), caller.userId(), caller.permissions()),
                result.droppedVariableOverrideCount());
    }

    @PostMapping("/{id}/execute")
    @Operation(summary = "Execute an APPROVED API request against the upstream target")
    @ApiResponse(responseCode = "200", description = "Executed (status reflects success/failure)")
    @ApiResponse(responseCode = "409", description = "Request is not APPROVED, belongs to a recurring series, or "
            + "another run is already sending it (API_REQUEST_EXECUTION_IN_PROGRESS)")
    @ApiResponse(responseCode = "429", description = "Connector rate limit used up; the request stays "
            + "APPROVED and is retried automatically (API_CONNECTOR_QUOTA_EXCEEDED)")
    ApiRequestResponse execute(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return ApiRequestResponse.from(requestService.execute(id, caller.organizationId(),
                caller.userId(), isAdmin(caller)));
    }

    @PostMapping("/analyze")
    @Operation(summary = "Debounced AI risk preview of a draft API call")
    @ApiResponse(responseCode = "200", description = "Risk preview")
    @ApiResponse(responseCode = "409", description = "AI analysis is off for the connector "
            + "(AI_ANALYSIS_DISABLED) or no usable AI configuration is bound (AI_NOT_CONFIGURED)")
    @ApiResponse(responseCode = "422", description = "Unparseable AI response (AI_RESPONSE_INVALID) or a "
            + "guardrail pattern matched (AI_GUARDRAIL_BLOCKED)")
    @ApiResponse(responseCode = "429", description = "AI per-minute limit (AI_RATE_LIMIT_EXCEEDED) or monthly "
            + "token budget (AI_BUDGET_EXCEEDED) used up")
    @ApiResponse(responseCode = "503", description = "AI provider call failed (AI_PROVIDER_UNAVAILABLE)")
    ApiAiPreviewResponse analyze(@Valid @RequestBody AnalyzeApiCallRequest body,
                                 Authentication authentication) {
        var caller = claims(authentication);
        var preview = assistService.analyze(body.connectorId(), caller.organizationId(), caller.userId(),
                isAdmin(caller), new ApiAssistService.AnalyzeInput(body.operationId(), body.verb(),
                        body.requestPath(), body.requestBody(), body.language()));
        return ApiAiPreviewResponse.from(preview);
    }

    @PostMapping("/generate")
    @Operation(summary = "Text-to-API: turn plain English into a draft call (schema connectors only)")
    @ApiResponse(responseCode = "200", description = "Draft call")
    @ApiResponse(responseCode = "409", description = "No usable AI configuration is bound (AI_NOT_CONFIGURED)")
    @ApiResponse(responseCode = "422", description = "Text-to-API disabled or no schema, unparseable AI "
            + "response (AI_RESPONSE_INVALID) or a guardrail pattern matched (AI_GUARDRAIL_BLOCKED)")
    @ApiResponse(responseCode = "429", description = "AI per-minute limit (AI_RATE_LIMIT_EXCEEDED) or monthly "
            + "token budget (AI_BUDGET_EXCEEDED) used up")
    @ApiResponse(responseCode = "503", description = "AI provider call failed (AI_PROVIDER_UNAVAILABLE)")
    GeneratedApiCallResponse generate(@Valid @RequestBody GenerateApiCallRequest body,
                                      Authentication authentication) {
        var caller = claims(authentication);
        var draft = assistService.generate(body.connectorId(), caller.organizationId(), caller.userId(),
                isAdmin(caller), body.prompt(), body.language());
        return GeneratedApiCallResponse.from(draft);
    }

    private static String normalizeVerb(String verb) {
        return verb == null || verb.isBlank() ? null : verb.trim().toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static MediaType parseMediaType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType);
        } catch (RuntimeException ex) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static UUID parseAgainst(String against) {
        if (PREVIOUS.equals(against)) {
            return null;
        }
        try {
            return UUID.fromString(against);
        } catch (IllegalArgumentException ex) {
            throw new InvalidDiffAgainstException(against);
        }
    }

    private static JwtClaims claims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }

    private static boolean isAdmin(JwtClaims caller) {
        return caller.has(Permission.QUERY_ADMIN);
    }
}
