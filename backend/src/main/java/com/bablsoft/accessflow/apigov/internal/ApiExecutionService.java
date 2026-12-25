package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiConnectorQuotaExceededException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorMaskingResolutionService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorVariableResolutionService;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiInlineExecutionService;
import com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationAdminService;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationSource;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiUsageOutcome;
import com.bablsoft.accessflow.apigov.api.ApiVariableRequestContext;
import com.bablsoft.accessflow.apigov.api.ResolvedApiMask;
import com.bablsoft.accessflow.apigov.api.ResolvedApiVariables;
import com.bablsoft.accessflow.apigov.internal.client.ApiCallExecutor;
import com.bablsoft.accessflow.apigov.internal.client.ApiCallRequest;
import com.bablsoft.accessflow.apigov.internal.client.ApiCallResult;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorAuthApplier;
import com.bablsoft.accessflow.apigov.internal.client.ApiPaginationFollower;
import com.bablsoft.accessflow.apigov.internal.client.PaginatedCallResult;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorSslContextProvider;
import com.bablsoft.accessflow.apigov.internal.client.ApiConnectorTlsMaterialException;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Executes an APPROVED API request against the upstream target: injects connector auth + default
 * headers, caps the response, masks the caller's {@code restricted_response_fields} recursively by
 * dot-path, stores an immutable (masked) response snapshot, and records the EXECUTED / FAILED
 * outcome. Used by the submitter-triggered execute endpoint, the scheduled-run job, and break-glass.
 * Every non-break-glass execution first passes the connector rate limits (#972); a throttled request
 * stays APPROVED with {@code throttled_until} stamped and is retried by the run job.
 * The request is claimed and its outcome recorded by {@link ApiExecutionRecorder}, in short transactions
 * on either side of the upstream calls, so two overlapping runs can never both send it. Every outcome —
 * break-glass included — accrues into the connector's usage rollup in the transaction that records it,
 * and an executed or failed request snapshots the price in {@code cost_micros} (#973).
 * An operation with a pagination config is fetched page by page and merged before masking (#980); each
 * merged page counts as one call for the rate limits, the rollup and the price.
 */
@Service
@RequiredArgsConstructor
public class ApiExecutionService implements ApiInlineExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ApiExecutionService.class);
    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<ApiFormField>> FORM_FIELDS_TYPE = new TypeReference<>() {
    };

    private final ApiExecutionRecorder recorder;
    private final ApiConnectorRepository connectorRepository;
    private final EffectiveApiConnectorPermissionResolver permissionResolver;
    private final CredentialEncryptionService encryptionService;
    private final ApiConnectorAuthApplier authApplier;
    private final ConnectorOAuth2TokenService oauth2TokenService;
    private final ApiCallExecutor executor;
    private final ApiResponseMasker responseMasker;
    private final ApiConnectorMaskingResolutionService maskingResolutionService;
    private final ObjectMapper objectMapper;
    private final ApiConnectorVariableResolutionService variableResolutionService;
    private final ApigovRequestProperties requestProperties;
    private final ApiConnectorRateLimiter rateLimiter;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final ApiConnectorUsageService usageService;
    private final ApiConnectorSslContextProvider sslContextProvider;
    private final MessageSource messageSource;
    private final SecretResolutionService secretResolutionService;
    private final ApiOperationPaginationAdminService paginationService;
    private final ApiPaginationFollower paginationFollower;
    private final ApiRequestAccessGuard accessGuard;

    /** What started an execution — selects who writes the outcome audit row and its trigger. */
    public enum ExecutionTrigger {
        /** The synchronous execute endpoint or break-glass; the caller audits the outcome. */
        EXECUTE("execute"),
        /** {@code ApiRequestRunJob} firing a request at its {@code scheduled_for}. */
        SCHEDULED("scheduled"),
        /** {@code ApiRequestRunJob} retrying a request once its {@code throttled_until} passed. */
        QUOTA_RETRY("quota_retry"),
        /** {@code RecurringApiRequestRunJob} running an occurrence of a series (#979). */
        RECURRING("recurring");

        private final String auditValue;

        ExecutionTrigger(String auditValue) {
            this.auditValue = auditValue;
        }

        String auditValue() {
            return auditValue;
        }
    }

    /**
     * Runs an {@code APPROVED} request. Deliberately not transactional: the claim is committed before the
     * first upstream call, and no database connection is held while the calls run.
     *
     * @throws ApiRequestExecutionInProgressException another run holds the request
     * @throws ApiConnectorQuotaExceededException     a rate limit deferred it
     */
    public ApiRequestEntity execute(UUID apiRequestId) {
        return execute(apiRequestId, ExecutionTrigger.EXECUTE);
    }

    /** As {@link #execute(UUID)}, for a run that something other than the execute endpoint started. */
    public ApiRequestEntity execute(UUID apiRequestId, ExecutionTrigger trigger) {
        return switch (recorder.claim(apiRequestId)) {
            case ApiExecutionRecorder.Claimed claimed -> run(claimed.request(), claimed.connector(), trigger);
            case ApiExecutionRecorder.Deferred deferred -> throw deferral(deferred, trigger);
            case ApiExecutionRecorder.Refused refused -> notSent(refused, trigger);
        };
    }

    /**
     * Runs a break-glass request, which is committed already claimed so that nothing else can ever send
     * it. It skips the rate limiter.
     */
    public ApiRequestEntity executeBreakGlass(ApiRequestEntity claimed, ApiConnectorEntity connector) {
        return run(claimed, connector, ExecutionTrigger.EXECUTE);
    }

    private ApiRequestEntity run(ApiRequestEntity request, ApiConnectorEntity connector,
                                 ExecutionTrigger trigger) {
        var id = request.getId();
        PaginatedCallResult fetched;
        try {
            fetched = invoke(connector, request,
                    request.getSubmissionReason() != SubmissionReason.EMERGENCY_ACCESS);
        } catch (ApiExecutionException ex) {
            log.warn("API request {} execution failed: {}", id, ex.getMessage());
            return ended(recorder.recordFailed(id, ex.getMessage(), 1), trigger);
        } catch (RuntimeException ex) {
            // The call may have gone out, so the request ends here instead of being tried again. It is
            // charged as one call, like every failed attempt past the limiter.
            log.error("API request {} failed unexpectedly", id, ex);
            return ended(recorder.recordFailed(id, message("apigov.execution.unexpected_error"), 1), trigger);
        }
        ApiExecutionRecorder.Outcome outcome;
        try {
            var result = fetched.merged();
            var masks = resolveMasks(connector, request.getSubmittedBy());
            var masked = mask(result, masks, fetched.itemsPath());
            // Only the policies that changed the body: one that found nothing did not mask anything.
            outcome = recorder.recordExecuted(id, fetched, masked.body(), masked.matchedPolicyIds());
        } catch (RuntimeException ex) {
            // If this write fails too, the request stays claimed and StrandedApiExecutionJob ends it.
            log.error("API request {} was answered, but its response could not be recorded", id, ex);
            outcome = recorder.recordFailed(id, message("apigov.execution.outcome_not_recorded"),
                    fetched.pagesFetched());
        }
        return ended(outcome, trigger);
    }

    /** The connector or the submitter was switched off after approval: the request ends without a call. */
    private ApiRequestEntity notSent(ApiExecutionRecorder.Refused refused, ExecutionTrigger trigger) {
        log.warn("API request {} not sent: {}", refused.request().getId(), refused.reason());
        return ended(recorder.recordNotSent(refused.request().getId(), message(refused.reason().messageKey())),
                trigger);
    }

    private ApiRequestEntity ended(ApiExecutionRecorder.Outcome outcome, ExecutionTrigger trigger) {
        if (outcome.recorded()) {
            auditSystemOutcome(outcome.request(), trigger);
        }
        return outcome.request();
    }

    /**
     * Records an occurrence of a recurring series as {@code FAILED} after an error kept it from being
     * claimed (#979): no job picks the row up again, and it can be neither executed nor cancelled by
     * hand. A no-op for any other request, and for an occurrence that a run has claimed.
     */
    public void failOccurrence(UUID apiRequestId, ExecutionTrigger trigger) {
        ended(recorder.recordOccurrenceNotStarted(apiRequestId, message("apigov.execution.unexpected_error")),
                trigger);
    }

    private ApiConnectorQuotaExceededException deferral(ApiExecutionRecorder.Deferred deferred,
                                                        ExecutionTrigger trigger) {
        var request = deferred.request();
        var limitKind = deferred.limit().kind();
        if (deferred.first()) {
            var metadata = new HashMap<String, Object>();
            metadata.put("connector_id", request.getConnectorId().toString());
            metadata.put("limit_kind", limitKind.name());
            metadata.put("retry_at", request.getThrottledUntil().toString());
            metadata.put("trigger", trigger.auditValue());
            var actor = trigger == ExecutionTrigger.EXECUTE ? request.getSubmittedBy() : null;
            audit(AuditAction.API_QUOTA_EXCEEDED, request, actor, metadata);
        } else {
            log.debug("API request {} throttled again ({} limit), retry at {}", request.getId(), limitKind,
                    request.getThrottledUntil());
        }
        return new ApiConnectorQuotaExceededException(request.getConnectorId(), limitKind,
                deferred.retryAfterSeconds(), request.getThrottledUntil());
    }

    private String message(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    /**
     * The jobs have no caller to audit for them, so a scheduled / quota-retry / recurring run writes its own
     * outcome row ({@code trigger} names the mechanism). The submitter is the actor — the
     * {@code DefaultQueryLifecycleService} scheduled-run precedent — because grant-usage intelligence
     * attributes {@code API_REQUEST_EXECUTED} rows by actor, and a null actor would make a request
     * that ran after a 429 never count as use of the submitter's grant.
     */
    private void auditSystemOutcome(ApiRequestEntity request, ExecutionTrigger trigger) {
        if (trigger == ExecutionTrigger.EXECUTE) {
            return;
        }
        var action = request.getStatus() == QueryStatus.EXECUTED
                ? AuditAction.API_REQUEST_EXECUTED : AuditAction.API_REQUEST_FAILED;
        var metadata = new HashMap<String, Object>();
        metadata.put("connector_id", request.getConnectorId().toString());
        metadata.put("path", request.getRequestPath());
        metadata.put("status", request.getStatus().name());
        metadata.put("trigger", trigger.auditValue());
        if (request.getOperationId() != null && !request.getOperationId().isBlank()) {
            metadata.put("operation_id", request.getOperationId());
        }
        if (request.getRecurringParentId() != null) {
            metadata.put("recurring_parent_id", request.getRecurringParentId().toString());
        }
        addPaginationMetadata(metadata, request);
        audit(action, request, request.getSubmittedBy(), metadata);
    }

    /** Page count and stop reason of a paginated run (#980); nothing for a single call. */
    static void addPaginationMetadata(Map<String, Object> metadata, ApiRequestEntity request) {
        if (request.getPagesFetched() != null) {
            metadata.put("pages_fetched", request.getPagesFetched());
        }
        if (request.getPaginationStopReason() != null) {
            metadata.put("pagination_stop_reason", request.getPaginationStopReason().name());
        }
    }

    private void audit(AuditAction action, ApiRequestEntity request, UUID actorId, Map<String, Object> metadata) {
        try {
            auditLogService.record(new AuditEntry(action, AuditResourceType.API_REQUEST, request.getId(),
                    request.getOrganizationId(), actorId, metadata, null, null));
        } catch (RuntimeException ex) {
            // Audit must never fail the execution flow.
            log.warn("Failed to audit {} for API request {}: {}", action, request.getId(), ex.getMessage());
        }
    }

    @Override
    public ApiInlineExecutionResult executeInline(ApiInlineExecutionCommand command) {
        var connector = connectorRepository
                .findByIdAndOrganizationId(command.connectorId(), command.organizationId())
                .orElseThrow(() -> new ApiExecutionException("Connector no longer exists"));
        if (!connector.isActive()) {
            // Switched off after the group was approved: the member fails, nothing is sent or charged.
            return new ApiInlineExecutionResult(false, 0, null, null, false, null, null, null, null,
                    message(ApiExecutionRecorder.RefusalReason.CONNECTOR_INACTIVE.messageKey()));
        }
        // A detached (never-persisted) request entity reuses the full invoke() plumbing — connector
        // auth, default + per-call headers, response cap — without touching the api_requests table.
        var transient_ = new ApiRequestEntity();
        transient_.setConnectorId(connector.getId());
        transient_.setOrganizationId(command.organizationId());
        transient_.setSubmittedBy(command.userId());
        transient_.setOperationId(command.operationId());
        transient_.setVerb(command.verb());
        transient_.setRequestPath(command.requestPath());
        transient_.setRequestHeaders(blankToJsonObject(command.requestHeadersJson()));
        transient_.setQueryParams(blankToJsonObject(command.queryParamsJson()));
        transient_.setBodyType(command.bodyType() == null ? ApiBodyType.RAW : command.bodyType());
        transient_.setRequestContentType(command.requestContentType());
        transient_.setRequestBody(command.requestBody());
        transient_.setFormFields(command.formFieldsJson() == null || command.formFieldsJson().isBlank()
                ? "[]" : command.formFieldsJson());
        transient_.setBinaryFilename(command.binaryFilename());
        // A request-group member has no retry loop: a throttled member is reported as a failed one.
        // A break-glass group skips the limiter, like a break-glass request.
        if (!command.breakGlass() && rateLimiter.tryAcquire(connector, command.userId())
                instanceof ApiConnectorRateLimiter.Throttled throttled) {
            var message = "Connector " + throttled.kind() + " rate limit exceeded; retry after "
                    + throttled.retryAfterSeconds() + "s";
            log.debug("Inline API call to connector {} throttled: {}", connector.getId(), message);
            accrueInline(connector, command, ApiUsageOutcome.THROTTLED, 1);
            return new ApiInlineExecutionResult(false, 0, null, null, false, null, null, null, null,
                    message);
        }
        try {
            var fetched = invoke(connector, transient_, !command.breakGlass());
            var result = fetched.merged();
            var masked = mask(result, resolveMasks(connector, command.userId()), fetched.itemsPath()).body();
            accrueInline(connector, command, ApiUsageOutcome.EXECUTED, fetched.pagesFetched());
            return new ApiInlineExecutionResult(result.statusCode() < 400, result.statusCode(),
                    result.durationMs(), result.bytes(), result.truncated(),
                    fetched.reason() == null ? null : fetched.pagesFetched(), fetched.reason(), masked,
                    result.contentType(), null);
        } catch (ApiExecutionException ex) {
            log.warn("Inline API call to connector {} failed: {}", connector.getId(), ex.getMessage());
            accrueInline(connector, command, ApiUsageOutcome.FAILED, 1);
            return new ApiInlineExecutionResult(false, 0, null, null, false, null, null, null, null,
                    ex.getMessage());
        }
    }

    /**
     * An inline call has no enclosing transaction and its upstream call has already run, so a failed
     * accrual must not turn a delivered request-group member into a failed one — spend accounting
     * never blocks execution. The {@code execute} path accrues in the transaction that records the
     * outcome instead (epic #970 decision 5), so the two cannot disagree.
     */
    private void accrueInline(ApiConnectorEntity connector, ApiInlineExecutionCommand command,
                              ApiUsageOutcome outcome, int units) {
        try {
            usageService.accrue(connector.getId(), command.organizationId(), command.userId(), outcome,
                    units);
        } catch (RuntimeException ex) {
            log.warn("Failed to accrue {} usage for inline call to connector {}: {}", outcome,
                    connector.getId(), ex.getMessage());
        }
    }

    private static String blankToJsonObject(String json) {
        return json == null || json.isBlank() ? "{}" : json;
    }

    private PaginatedCallResult invoke(ApiConnectorEntity connector, ApiRequestEntity request,
                                       boolean rateLimited) {
        var pagination = paginationConfig(connector, request);
        var deadline = clock.instant().plus(requestProperties.paginationMaxDuration());
        var sent = invokeOnce(connector, request, pagination);
        if (pagination == null) {
            return PaginatedCallResult.single(sent.result());
        }
        // Variables resolved once, for page one: the substituted headers and body are reused, so a
        // signature that covers the query string cannot paginate (docs/17 §4).
        return paginationFollower.follow(pagination, sent.request(), sent.result(),
                next -> send(next, sent.variables()),
                () -> beforeNextPage(connector, request, rateLimited, deadline),
                maxPages(pagination), responseCap(connector));
    }

    /** Null when the call runs as a single one. A free-form call has no operation, so it never paginates. */
    private ApiPaginationConfig paginationConfig(ApiConnectorEntity connector, ApiRequestEntity request) {
        if (request.getOperationId() == null || request.getOperationId().isBlank()) {
            return null;
        }
        var resolved = paginationService.resolve(connector.getId(), connector.getOrganizationId(),
                request.getOperationId());
        // The operation id is the submitter's claim. A request that names a read but sends a POST must
        // not be repeated because of a default; an operation's own config was a decision about it.
        if (resolved.source() == ApiPaginationSource.CONNECTOR && !sendsGet(request)) {
            return null;
        }
        return resolved.config();
    }

    private static boolean sendsGet(ApiRequestEntity request) {
        return request.getVerb() == null || request.getVerb().isBlank()
                || "GET".equalsIgnoreCase(request.getVerb().strip());
    }

    private int maxPages(ApiPaginationConfig pagination) {
        var ceiling = requestProperties.paginationMaxPages();
        return pagination.maxPages() == null ? ceiling : Math.min(pagination.maxPages(), ceiling);
    }

    /** Every further page is one more upstream call, so it needs its own rate-limit slot. */
    private Optional<ApiPaginationStopReason> beforeNextPage(ApiConnectorEntity connector,
                                                             ApiRequestEntity request, boolean rateLimited,
                                                             Instant deadline) {
        if (!clock.instant().isBefore(deadline)) {
            return Optional.of(ApiPaginationStopReason.TIME_LIMIT);
        }
        if (rateLimited && rateLimiter.tryAcquire(connector, request.getSubmittedBy())
                instanceof ApiConnectorRateLimiter.Throttled) {
            return Optional.of(ApiPaginationStopReason.RATE_LIMIT);
        }
        return Optional.empty();
    }

    private SentCall invokeOnce(ApiConnectorEntity connector, ApiRequestEntity request,
                                ApiPaginationConfig pagination) {
        var oauth2 = connector.getAuthMethod() == ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS;
        var bearer = oauth2 ? oauth2TokenService.accessToken(connector) : null;
        var sent = executeCall(connector, request, buildHeaders(connector, request, bearer), pagination);
        // Outbound 401 on an OAuth2 connector likely means a stale cached token — evict, refresh, and
        // retry exactly once. Static-credential methods surface a 401 as-is (it's a real auth error).
        if (oauth2 && sent.result().statusCode() == 401) {
            oauth2TokenService.evict(connector.getId());
            var refreshed = oauth2TokenService.fetchFresh(connector);
            return executeCall(connector, request, buildHeaders(connector, request, refreshed), pagination);
        }
        return sent;
    }

    private Map<String, String> buildHeaders(ApiConnectorEntity connector, ApiRequestEntity request,
                                             String bearerToken) {
        var headers = new LinkedHashMap<String, String>();
        headers.putAll(readMap(connector.getDefaultHeaders()));
        headers.putAll(readMap(request.getRequestHeaders()));
        applyTraceHeaders(headers, connector, request);
        if (bearerToken != null) {
            headers.put("Authorization", "Bearer " + bearerToken);
        } else {
            headers.putAll(authApplier.authHeaders(connector.getAuthMethod(),
                    decryptCredentials(connector), connector.getTimeoutMs()));
        }
        return headers;
    }

    private void applyTraceHeaders(Map<String, String> headers, ApiConnectorEntity connector,
                                   ApiRequestEntity request) {
        if (request.getTraceId() == null || request.getSpanId() == null) {
            return;
        }
        var mapping = readMap(connector.getTraceHeaderMapping());
        var traceparentHeader = mapping.getOrDefault("traceparent", "traceparent");
        if (traceparentHeader != null && !traceparentHeader.isBlank()) {
            headers.put(traceparentHeader, TraceContext.traceparent(request.getTraceId(), request.getSpanId()));
        }
    }

    /** A call as it went out, with the variables substituted into it. */
    private record SentCall(ApiCallRequest request, ApiCallResult result, ResolvedApiVariables variables) {
    }

    private long responseCap(ApiConnectorEntity connector) {
        return Math.min(connector.getMaxResponseBytes(), requestProperties.maxResponseBytes());
    }

    private SentCall executeCall(ApiConnectorEntity connector, ApiRequestEntity request,
                                 Map<String, String> headers, ApiPaginationConfig pagination) {
        var sslContext = sslContext(connector);
        var composed = new ApiCallRequest(connector.getProtocol(), connector.getBaseUrl(),
                request.getVerb(), request.getRequestPath(), headers, readMap(request.getQueryParams()),
                request.getBodyType() == null ? ApiBodyType.RAW : request.getBodyType(),
                request.getRequestBody(), request.getRequestContentType(), readFormFields(request.getFormFields()),
                request.getBinaryFilename(), connector.getTimeoutMs(), responseCap(connector),
                request.getOperationId(), sslContext);
        // Before variables resolve, so an expression over {{request.query}} sees page one's parameters.
        var raw = pagination == null ? composed : paginationFollower.firstPage(pagination, composed);

        // AF-613. Variables resolve here rather than earlier because `headers` is already final at
        // this point — connector defaults, per-request headers, trace headers and the auth header the
        // applier just computed — so an expression may sign the finished Authorization value, which
        // is what the motivating vendor scheme requires. The context deliberately describes the
        // pre-substitution request: a body being signed must still contain its {{signature}}
        // placeholder when the digest is taken.
        var context = new ApiVariableRequestContext(raw.verb(), raw.path(),
                ApiRequestVariableSubstitution.canonicalQuery(raw.queryParams()),
                ApiRequestVariableSubstitution.bodyForContext(raw), raw.headers());
        var resolved = variableResolutionService.resolve(connector.getOrganizationId(),
                connector.getId(), context, readMap(request.getVariableOverrides()));
        var substituted = ApiRequestVariableSubstitution.apply(raw, resolved);
        // The request matched its operation when it was submitted. A substituted variable must not
        // turn it into another call. The submitter's own headers are read as stored: the rules on
        // them refuse a placeholder at submission, so substitution has nothing to change there.
        if (accessGuard.isRefusedVerb(connector, substituted.verb())) {
            throw new ApiExecutionException(messageSource.getMessage("apigov.execution.verb_refused",
                    new Object[]{substituted.verb().strip()}, LocaleContextHolder.getLocale()));
        }
        if (!accessGuard.sendsWhatItNames(connector, request.getOperationId(),
                new ApiOperationMatcher.SentCall(substituted.baseUrl(), substituted.verb(), substituted.path(),
                        readMap(request.getRequestHeaders()), substituted.queryParams(),
                        substituted.bodyType(), substituted.contentType(), substituted.body()))) {
            throw new ApiExecutionException(messageSource.getMessage("apigov.execution.operation_mismatch",
                    new Object[]{request.getOperationId()}, LocaleContextHolder.getLocale()));
        }
        requireNoMaskedFieldRenamed(connector, request, substituted);
        return new SentCall(substituted, send(substituted, resolved), resolved);
    }

    /**
     * A GraphQL caller names the keys of the response, and a dot-path mask finds its field by them.
     * A call that renames a masked field is refused before it goes out, never masked on a guess.
     */
    private void requireNoMaskedFieldRenamed(ApiConnectorEntity connector, ApiRequestEntity request,
                                             ApiCallRequest call) {
        if (connector.getProtocol() != ApiProtocol.GRAPHQL) {
            return;
        }
        var violation = GraphQlAliasGuard.check(new ApiOperationMatcher.SentCall(call.baseUrl(), call.verb(),
                        call.path(), readMap(request.getRequestHeaders()), call.queryParams(), call.bodyType(),
                        call.contentType(), call.body()),
                resolveMasks(connector, request.getSubmittedBy())).orElse(null);
        if (violation == null) {
            return;
        }
        throw new ApiExecutionException(violation.field() == null
                ? messageSource.getMessage("apigov.execution.graphql_unreadable_masked", null,
                        LocaleContextHolder.getLocale())
                : messageSource.getMessage("apigov.execution.graphql_alias_masked",
                        new Object[]{violation.field()}, LocaleContextHolder.getLocale()));
    }

    private ApiCallResult send(ApiCallRequest call, ResolvedApiVariables resolved) {
        try {
            return executor.execute(call);
        } catch (ApiExecutionException ex) {
            // The upstream failure message can embed the substituted URI (the JDK's IOException does
            // exactly that), and api_requests.error_message is persisted and shown to reviewers. Scrub
            // every resolved value before it can escape — the resolver cannot tell a harmless
            // signature from a CONSTANT holding a shared secret, so all of them are redacted.
            throw new ApiExecutionException(redact(ex.getMessage(), resolved));
        }
    }

    /**
     * Fails closed (#1017): an {@code MTLS} connector without usable client material never reaches the
     * upstream — the call fails rather than going out without the certificate.
     */
    private SSLContext sslContext(ApiConnectorEntity connector) {
        try {
            return sslContextProvider.forConnector(connector);
        } catch (ApiConnectorTlsMaterialException ex) {
            log.warn("API connector {} TLS context unavailable: {}", connector.getId(), ex.getMessage());
            throw new ApiExecutionException(messageSource.getMessage("apigov.execution.mtls_material_missing",
                    null, LocaleContextHolder.getLocale()));
        }
    }

    /** Replaces every resolved variable value in {@code message} with {@code ***}. */
    static String redact(String message, ResolvedApiVariables resolved) {
        if (message == null || resolved == null) {
            return message;
        }
        var scrubbed = message;
        for (var value : resolved.secretValues()) {
            if (value != null && !value.isBlank()) {
                scrubbed = scrubbed.replace(value, "***");
            }
        }
        return scrubbed;
    }

    private List<ApiFormField> readFormFields(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, FORM_FIELDS_TYPE);
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private Map<String, String> decryptCredentials(ApiConnectorEntity connector) {
        var enc = connector.getAuthCredentialsEncrypted();
        if (enc == null || enc.isBlank()) {
            return Map.of();
        }
        var credentials = new LinkedHashMap<>(readMap(encryptionService.decrypt(enc)));
        // A value may be a secret-store reference (#1018): resolved on every call, never cached.
        for (var entry : credentials.entrySet()) {
            if (secretResolutionService.isReference(entry.getValue())) {
                entry.setValue(resolveSecret(connector, entry.getValue()));
            }
        }
        return credentials;
    }

    private String resolveSecret(ApiConnectorEntity connector, String reference) {
        try {
            return secretResolutionService.resolveForApiConnector(reference, connector.getId(),
                    connector.getOrganizationId());
        } catch (SecretResolutionException ex) {
            throw new ApiExecutionException(messageSource.getMessage(
                    "apigov.execution.secret_resolution_failed", new Object[]{ex.provider()},
                    LocaleContextHolder.getLocale()));
        }
    }

    /**
     * Resolves the masks applied to this caller's response: connector-level masking policies (AF-518)
     * merged with the caller's legacy per-permission {@code restricted_response_fields} (FULL masks,
     * kept for back-compat). Masked once; the raw body never persists.
     */
    private List<ResolvedApiMask> resolveMasks(ApiConnectorEntity connector, UUID userId) {
        var masks = new ArrayList<>(maskingResolutionService.resolveApplicable(
                connector.getOrganizationId(), connector.getId(), userId));
        for (var field : restrictedFields(connector.getId(), userId)) {
            masks.add(ResolvedApiMask.legacyRestrictedField(field));
        }
        return masks;
    }

    /**
     * Partial content — a {@code 206}, or byte ranges in a multipart body — is a slice of the document
     * the masks were written for, chosen by whoever set the {@code Range} header. No mask can find its
     * field in a slice, so with any mask in force the whole body is redacted.
     */
    private ApiResponseMasker.Masked mask(ApiCallResult result, List<ResolvedApiMask> masks, String itemsPath) {
        if (!masks.isEmpty() && isPartialContent(result)) {
            log.warn("API response fully redacted: masks apply and the upstream answered with partial content "
                    + "(status {})", result.statusCode());
            return responseMasker.redactWhole(masks);
        }
        return responseMasker.maskAndReport(result.body(), result.contentType(), masks, itemsPath);
    }

    private static boolean isPartialContent(ApiCallResult result) {
        return result.statusCode() == 206 || (result.contentType() != null
                && result.contentType().strip().toLowerCase(Locale.ROOT).startsWith("multipart/byteranges"));
    }

    private List<String> restrictedFields(UUID connectorId, UUID userId) {
        // Effective restricted fields = intersection across the user's direct + group grants (AF-530).
        return permissionResolver.resolve(connectorId, userId)
                .map(EffectiveApiConnectorPermissionResolver.ResolvedApiConnectorPermission::restrictedResponseFields)
                .orElseGet(List::of);
    }

    private Map<String, String> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }
}
