package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.workflow.api.BulkReviewCommentRequiredException;
import com.bablsoft.accessflow.workflow.api.InvalidRecurrenceRuleException;
import com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException;
import com.bablsoft.accessflow.workflow.api.QueryNotCancellableException;
import com.bablsoft.accessflow.workflow.api.QueryNotExecutableException;
import com.bablsoft.accessflow.workflow.api.QueryNotPendingReviewException;
import com.bablsoft.accessflow.workflow.api.QueryNotReanalyzableException;
import com.bablsoft.accessflow.workflow.api.ReviewerNotEligibleException;
import com.bablsoft.accessflow.workflow.internal.DatasourceAccessDeniedException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

// Higher precedence than the security module's GlobalExceptionHandler, whose Exception.class
// catch-all would otherwise win the resolution race for these specific workflow exceptions.
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
class ReviewExceptionHandler {

    private final MessageSource messageSource;

    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, args, LocaleContextHolder.getLocale());
    }

    @ExceptionHandler(QueryNotPendingReviewException.class)
    ProblemDetail handleQueryNotPendingReview(QueryNotPendingReviewException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.query_not_pending_review"));
        pd.setProperty("error", "QUERY_NOT_PENDING_REVIEW");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ReviewerNotEligibleException.class)
    ProblemDetail handleReviewerNotEligible(ReviewerNotEligibleException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, msg("error.reviewer_not_eligible"));
        pd.setProperty("error", "REVIEWER_NOT_ELIGIBLE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(QueryNotCancellableException.class)
    ProblemDetail handleQueryNotCancellable(QueryNotCancellableException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.query_not_cancellable"));
        pd.setProperty("error", "QUERY_NOT_CANCELLABLE");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("currentStatus", ex.currentStatus().name());
        return pd;
    }

    @ExceptionHandler(QueryNotExecutableException.class)
    ProblemDetail handleQueryNotExecutable(QueryNotExecutableException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.query_not_executable"));
        pd.setProperty("error", "QUERY_NOT_EXECUTABLE");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("currentStatus", ex.currentStatus().name());
        return pd;
    }

    @ExceptionHandler(QueryExecutionInProgressException.class)
    ProblemDetail handleQueryExecutionInProgress(QueryExecutionInProgressException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.query_execution_in_progress"));
        pd.setProperty("error", "QUERY_EXECUTION_IN_PROGRESS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(QueryNotReanalyzableException.class)
    ProblemDetail handleQueryNotReanalyzable(QueryNotReanalyzableException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.query_not_reanalyzable"));
        pd.setProperty("error", "QUERY_NOT_REANALYZABLE");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("currentStatus", ex.currentStatus().name());
        return pd;
    }

    @ExceptionHandler(BulkReviewCommentRequiredException.class)
    ProblemDetail handleBulkReviewCommentRequired(BulkReviewCommentRequiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                msg("error.bulk_review.comment_required", ex.decision().name()));
        pd.setProperty("error", "VALIDATION_ERROR");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvalidRecurrenceRuleException.class)
    ProblemDetail handleInvalidRecurrenceRule(InvalidRecurrenceRuleException ex) {
        // Message resolved at throw site via MessageSource — see DefaultQuerySubmissionService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        pd.setProperty("error", "RECURRENCE_INVALID");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceAccessDeniedException.class)
    ProblemDetail handleDatasourceAccessDenied(DatasourceAccessDeniedException ex) {
        // Message resolved at throw site via MessageSource — see DatasourcePermissionVerifier.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        pd.setProperty("error", "DATASOURCE_ACCESS_DENIED");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("reason", ex.reason().name());
        pd.setProperty("datasource_id", ex.datasourceId());
        pd.setProperty("capability", ex.capability().name());
        pd.setProperty("objects", ex.objects());
        pd.setProperty("requestable", ex.requestable());
        return pd;
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail handleAccessDenied(AccessDeniedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
                ex.getMessage() != null ? ex.getMessage() : msg("error.forbidden"));
        pd.setProperty("error", "FORBIDDEN");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }
}
