package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.ai.api.AiAnalysisDisabledException;
import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiBudgetExceededException;
import com.bablsoft.accessflow.ai.api.AiGuardrailViolationException;
import com.bablsoft.accessflow.ai.api.AiNotConfiguredException;
import com.bablsoft.accessflow.ai.api.AiRateLimitExceededException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/**
 * AI failures of the API composer's risk preview and text-to-API endpoints (#1313), answered with the
 * same status, {@code error} code, properties and detail as the ai module's own endpoints. That
 * module's advice only covers its own web package. Scoped to {@link ApiRequestController} because
 * {@link ApiGovExceptionHandler} is global: AI mappings there would also take over the ai module's
 * endpoints, which map some of these differently.
 */
@RestControllerAdvice(assignableTypes = ApiRequestController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
class ApiAssistAiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiAssistAiExceptionHandler.class);

    private final MessageSource messageSource;

    @ExceptionHandler(AiRateLimitExceededException.class)
    ProblemDetail handleRateLimitExceeded(AiRateLimitExceededException ex) {
        log.warn("AI rate limit exceeded: {}", ex.getMessage());
        var pd = problem(HttpStatus.TOO_MANY_REQUESTS, "error.ai.rate_limit_exceeded", "AI_RATE_LIMIT_EXCEEDED");
        pd.setProperty("limit", ex.limit());
        pd.setProperty("retryAfterSeconds", ex.retryAfterSeconds());
        return pd;
    }

    @ExceptionHandler(AiBudgetExceededException.class)
    ProblemDetail handleBudgetExceeded(AiBudgetExceededException ex) {
        log.warn("AI monthly token budget exhausted: {}", ex.getMessage());
        return problem(HttpStatus.TOO_MANY_REQUESTS, "error.ai.budget_exceeded", "AI_BUDGET_EXCEEDED");
    }

    // An AiAnalysisException too; the closer match wins, so a guardrail block is never a 503.
    @ExceptionHandler(AiGuardrailViolationException.class)
    ProblemDetail handleGuardrailViolation(AiGuardrailViolationException ex) {
        log.warn("AI guardrail blocked an API-call prompt before the model call");
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "error.ai.guardrail_blocked", "AI_GUARDRAIL_BLOCKED");
    }

    // AI is optional, so the next two are ordinary answers and are not logged as provider failures.
    @ExceptionHandler(AiNotConfiguredException.class)
    ProblemDetail handleNotConfigured(AiNotConfiguredException ex) {
        return problem(HttpStatus.CONFLICT, "error.ai.not_configured", "AI_NOT_CONFIGURED");
    }

    @ExceptionHandler(AiAnalysisDisabledException.class)
    ProblemDetail handleAnalysisDisabled(AiAnalysisDisabledException ex) {
        return problem(HttpStatus.CONFLICT, "error.ai.analysis_disabled", "AI_ANALYSIS_DISABLED");
    }

    @ExceptionHandler(AiAnalysisException.class)
    ProblemDetail handleProviderUnavailable(AiAnalysisException ex) {
        // The message may carry endpoint detail, so it is logged and never returned.
        log.warn("AI provider call failed: {}", ex.getMessage(), ex);
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "error.ai_provider_unavailable", "AI_PROVIDER_UNAVAILABLE");
    }

    @ExceptionHandler(AiAnalysisParseException.class)
    ProblemDetail handleResponseInvalid(AiAnalysisParseException ex) {
        log.warn("AI response could not be parsed: {}", ex.getMessage(), ex);
        var pd = problem(HttpStatus.UNPROCESSABLE_CONTENT, "error.ai_response_invalid", "AI_RESPONSE_INVALID");
        pd.setProperty("reason", ex.getMessage());
        return pd;
    }

    private ProblemDetail problem(HttpStatus status, String detailKey, String error) {
        var pd = ProblemDetail.forStatusAndDetail(status,
                messageSource.getMessage(detailKey, null, LocaleContextHolder.getLocale()));
        pd.setProperty("error", error);
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }
}
