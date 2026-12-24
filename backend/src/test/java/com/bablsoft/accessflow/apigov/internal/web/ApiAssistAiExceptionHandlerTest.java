package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.ai.api.AiAnalysisDisabledException;
import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiBudgetExceededException;
import com.bablsoft.accessflow.ai.api.AiGuardrailViolationException;
import com.bablsoft.accessflow.ai.api.AiNotConfiguredException;
import com.bablsoft.accessflow.ai.api.AiRateLimitExceededException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiAssistAiExceptionHandlerTest {

    private ApiAssistAiExceptionHandler handler;

    @BeforeEach
    void setUp() {
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(String.class), any(), any())).thenAnswer(i -> i.getArgument(0));
        handler = new ApiAssistAiExceptionHandler(messageSource);
    }

    @Test
    void rateLimitIs429WithLimitAndRetryAfter() {
        var pd = handler.handleRateLimitExceeded(new AiRateLimitExceededException(30, 60));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(pd.getDetail()).isEqualTo("error.ai.rate_limit_exceeded");
        assertThat(pd.getProperties())
                .containsEntry("error", "AI_RATE_LIMIT_EXCEEDED")
                .containsEntry("limit", 30)
                .containsEntry("retryAfterSeconds", 60L)
                .containsKey("timestamp");
    }

    @Test
    void budgetIs429() {
        var pd = handler.handleBudgetExceeded(new AiBudgetExceededException(1_000, 1_200));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(pd.getDetail()).isEqualTo("error.ai.budget_exceeded");
        assertThat(pd.getProperties()).containsEntry("error", "AI_BUDGET_EXCEEDED").containsKey("timestamp");
    }

    @Test
    void guardrailIs422WithoutThePattern() {
        var pd = handler.handleGuardrailViolation(new AiGuardrailViolationException("blocked", "(?i)drop"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("error.ai.guardrail_blocked");
        assertThat(pd.getProperties()).containsEntry("error", "AI_GUARDRAIL_BLOCKED")
                .doesNotContainValue("(?i)drop");
    }

    @Test
    void providerFailureIs503WithoutTheCause() {
        var pd = handler.handleProviderUnavailable(new AiAnalysisException("connect timed out: https://llm.internal"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(pd.getDetail()).isEqualTo("error.ai_provider_unavailable");
        assertThat(pd.getProperties()).containsEntry("error", "AI_PROVIDER_UNAVAILABLE")
                .doesNotContainKey("reason");
    }

    @Test
    void unparseableResponseIs422WithReason() {
        var pd = handler.handleResponseInvalid(new AiAnalysisParseException("AI response text was empty"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("error.ai_response_invalid");
        assertThat(pd.getProperties())
                .containsEntry("error", "AI_RESPONSE_INVALID")
                .containsEntry("reason", "AI response text was empty");
    }

    /** Global, it would take over the ai module's own endpoints; unordered, the 500 catch-all could win. */
    @Test
    void isScopedToTheApiRequestControllerAheadOfTheCatchAll() {
        var advice = ApiAssistAiExceptionHandler.class.getAnnotation(RestControllerAdvice.class);
        assertThat(advice.assignableTypes()).containsExactly(ApiRequestController.class);
        assertThat(advice.basePackages()).isEmpty();
        assertThat(advice.basePackageClasses()).isEmpty();
        assertThat(ApiAssistAiExceptionHandler.class.getAnnotation(Order.class).value())
                .isEqualTo(Ordered.HIGHEST_PRECEDENCE);
    }

    @Test
    void aMissingAiSetupIsAConflictWithItsOwnCode() {
        var notConfigured = handler.handleNotConfigured(new AiNotConfiguredException("internal"));
        var disabled = handler.handleAnalysisDisabled(new AiAnalysisDisabledException("internal"));

        assertThat(notConfigured.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(notConfigured.getDetail()).isEqualTo("error.ai.not_configured");
        assertThat(notConfigured.getProperties()).containsEntry("error", "AI_NOT_CONFIGURED");
        assertThat(disabled.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(disabled.getDetail()).isEqualTo("error.ai.analysis_disabled");
        assertThat(disabled.getProperties()).containsEntry("error", "AI_ANALYSIS_DISABLED");
    }
}
