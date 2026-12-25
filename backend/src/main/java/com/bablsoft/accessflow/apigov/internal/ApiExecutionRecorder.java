package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestExecutionInProgressException;
import com.bablsoft.accessflow.apigov.api.ApiUsageOutcome;
import com.bablsoft.accessflow.apigov.api.IllegalApiRequestStateException;
import com.bablsoft.accessflow.apigov.events.ApiRequestDecidedEvent;
import com.bablsoft.accessflow.apigov.internal.client.PaginatedCallResult;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The writes around one run of an API request. Each is its own short transaction under the request's row
 * lock, so {@link ApiExecutionService} holds neither a lock nor a database connection while it waits for
 * the upstream. {@link #claim} commits before the first call goes out; from then on no path sends the
 * request again, and exactly one of the {@code record*} methods ends it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
class ApiExecutionRecorder {

    private final ApiRequestStateService stateService;
    private final ApiRequestRepository requestRepository;
    private final ApiConnectorRepository connectorRepository;
    private final ApiConnectorRateLimiter rateLimiter;
    private final ApiConnectorUsageService usageService;
    private final ApplicationEventPublisher eventPublisher;
    private final UserQueryService userQueryService;
    private final Clock clock;

    sealed interface Admission permits Claimed, Deferred, Refused {
    }

    /** Why a run must not start although the request is approved. */
    enum RefusalReason {
        CONNECTOR_INACTIVE("apigov.execution.connector_inactive"),
        SUBMITTER_INACTIVE("apigov.execution.submitter_inactive");

        private final String messageKey;

        RefusalReason(String messageKey) {
            this.messageKey = messageKey;
        }

        String messageKey() {
            return messageKey;
        }
    }

    /**
     * The request was approved while its connector was active and its submitter's account was; one of
     * them no longer is. Nothing is claimed and no rate-limit slot is spent; the caller ends the
     * request with {@link #recordNotSent}.
     */
    record Refused(ApiRequestEntity request, RefusalReason reason) implements Admission {
    }

    /** The caller, and only the caller, may now send the request. */
    record Claimed(ApiRequestEntity request, ApiConnectorEntity connector) implements Admission {
    }

    /** A connector rate limit refused the run; the request stays {@code APPROVED} and unclaimed. */
    record Deferred(ApiRequestEntity request, ApiConnectorRateLimiter.Throttled limit,
                    long retryAfterSeconds, boolean first) implements Admission {
    }

    /** {@code recorded} is false when the request had already been ended by someone else. */
    record Outcome(ApiRequestEntity request, boolean recorded) {
    }

    /**
     * Takes the rate-limit slot and the claim together, so a caller that loses the race spends no slot.
     *
     * @return {@link Refused} when the connector or the submitter's account is no longer active
     * @throws ApiRequestExecutionInProgressException another run holds the request
     * @throws IllegalApiRequestStateException        the request is not {@code APPROVED}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Admission claim(UUID apiRequestId) {
        var request = stateService.requireForUpdate(apiRequestId);
        if (request.getStatus() != QueryStatus.APPROVED) {
            throw new IllegalApiRequestStateException(request.getStatus(),
                    "API request must be APPROVED to execute");
        }
        if (request.getExecutionStartedAt() != null) {
            throw new ApiRequestExecutionInProgressException(apiRequestId);
        }
        var connector = connectorRepository.findById(request.getConnectorId())
                .orElseThrow(() -> new ApiExecutionException("Connector no longer exists"));
        // A deferred request can wait for days. The recurring recheck applies the same two rules.
        if (!connector.isActive()) {
            return new Refused(request, RefusalReason.CONNECTOR_INACTIVE);
        }
        if (userQueryService.findById(request.getSubmittedBy()).filter(UserView::active).isEmpty()) {
            return new Refused(request, RefusalReason.SUBMITTER_INACTIVE);
        }
        if (rateLimiter.tryAcquire(connector, request.getSubmittedBy())
                instanceof ApiConnectorRateLimiter.Throttled throttled) {
            return defer(request, throttled);
        }
        // Past the limiter: the deferral is over (throttle_count stays as history).
        request.setThrottledUntil(null);
        request.setExecutionStartedAt(clock.instant());
        requestRepository.save(request);
        return new Claimed(request, connector);
    }

    private Deferred defer(ApiRequestEntity request, ApiConnectorRateLimiter.Throttled throttled) {
        var retryAfter = Math.max(1, throttled.retryAfterSeconds());
        boolean first = request.getThrottleCount() == 0;
        request.setThrottledUntil(clock.instant().plusSeconds(retryAfter));
        request.setThrottleCount(request.getThrottleCount() + 1);
        requestRepository.save(request);
        usageService.accrue(request.getConnectorId(), request.getOrganizationId(), request.getSubmittedBy(),
                ApiUsageOutcome.THROTTLED, 1);
        return new Deferred(request, throttled, retryAfter, first);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Outcome recordExecuted(UUID apiRequestId, PaginatedCallResult fetched, String maskedBody,
                           List<UUID> maskingPolicyIds) {
        var request = stateService.requireForUpdate(apiRequestId);
        accrue(request, ApiUsageOutcome.EXECUTED, fetched.pagesFetched());
        if (!isClaimed(request)) {
            return tooLate(request);
        }
        var result = fetched.merged();
        request.setAppliedMaskingPolicyIds(maskingPolicyIds);
        request.setResponseStatusCode(result.statusCode());
        request.setResponseDurationMs(result.durationMs());
        request.setResponseBytes(result.bytes());
        request.setResponseTruncated(result.truncated());
        request.setResponseSnapshot(maskedBody);
        request.setResponseContentType(result.contentType());
        request.setPagesFetched(fetched.reason() == null ? null : fetched.pagesFetched());
        request.setPaginationStopReason(fetched.reason());
        request.setErrorMessage(null);
        end(request, QueryStatus.EXECUTED, null);
        return new Outcome(request, true);
    }

    /**
     * {@code units} is the number of upstream calls to charge. Only the run that holds the claim can make a
     * request {@code EXECUTED}, so finding it so means that run's {@link #recordExecuted} did commit
     * although the caller saw an error: that outcome stands and is not charged twice.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Outcome recordFailed(UUID apiRequestId, String message, int units) {
        var request = stateService.requireForUpdate(apiRequestId);
        if (request.getStatus() == QueryStatus.EXECUTED) {
            return new Outcome(request, true);
        }
        accrue(request, ApiUsageOutcome.FAILED, units);
        if (!isClaimed(request)) {
            return tooLate(request);
        }
        return fail(request, message);
    }

    /**
     * Ends an occurrence of a recurring series that could not be claimed (#979). A claimed one is left to
     * the run that holds it, and any other request stays due.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Outcome recordOccurrenceNotStarted(UUID apiRequestId, String message) {
        var request = stateService.requireForUpdate(apiRequestId);
        if (request.getRecurringParentId() == null || request.getStatus() != QueryStatus.APPROVED
                || request.getExecutionStartedAt() != null) {
            return new Outcome(request, false);
        }
        return fail(request, message);
    }

    /**
     * Ends a request that {@link #claim} refused: nothing was sent, so nothing is charged. A no-op when
     * a run has claimed it or it has ended since, both of which mean the refusal no longer holds.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Outcome recordNotSent(UUID apiRequestId, String message) {
        var request = stateService.requireForUpdate(apiRequestId);
        if (request.getStatus() != QueryStatus.APPROVED || request.getExecutionStartedAt() != null) {
            return new Outcome(request, false);
        }
        return fail(request, message);
    }

    /**
     * Ends a request whose run died: claimed before {@code cutoff}, or an occurrence recorded before it
     * and never claimed, which no job would pick up. Re-checked under the row lock, because the run may
     * have finished since the scan.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Outcome recordStranded(UUID apiRequestId, Instant cutoff, String message) {
        var request = stateService.requireForUpdate(apiRequestId);
        boolean unclaimedOccurrence = request.getRecurringParentId() != null
                && request.getExecutionStartedAt() == null && request.getThrottledUntil() == null;
        var since = unclaimedOccurrence ? request.getCreatedAt() : request.getExecutionStartedAt();
        if (request.getStatus() != QueryStatus.APPROVED || since == null || !since.isBefore(cutoff)) {
            return new Outcome(request, false);
        }
        return fail(request, message);
    }

    private Outcome fail(ApiRequestEntity request, String message) {
        request.setThrottledUntil(null);
        request.setErrorMessage(message);
        end(request, QueryStatus.FAILED, message);
        return new Outcome(request, true);
    }

    private void end(ApiRequestEntity request, QueryStatus status, String reason) {
        stateService.apply(request, status);
        eventPublisher.publishEvent(new ApiRequestDecidedEvent(request.getId(), status, reason));
    }

    private static boolean isClaimed(ApiRequestEntity request) {
        return request.getStatus() == QueryStatus.APPROVED && request.getExecutionStartedAt() != null;
    }

    /** The run outlived its claim. Its calls are still charged, but a terminal request is not rewritten. */
    private static Outcome tooLate(ApiRequestEntity request) {
        log.error("A run of API request {} ended after the request was recorded {}; its result is dropped",
                request.getId(), request.getStatus());
        return new Outcome(request, false);
    }

    /**
     * Snapshots the charge on the request (a later price change never rewrites it) and accrues. A connector
     * deleted during the run has no price and no rollup; the outcome must still be recorded.
     */
    private void accrue(ApiRequestEntity request, ApiUsageOutcome outcome, int units) {
        var price = connectorRepository.findById(request.getConnectorId())
                .map(ApiConnectorEntity::getCostPerCallMicros).orElse(null);
        request.setCostMicros(price != null && price > 0 ? Math.multiplyExact(price, (long) units) : null);
        usageService.accrue(request.getConnectorId(), request.getOrganizationId(), request.getSubmittedBy(),
                outcome, units);
    }
}
