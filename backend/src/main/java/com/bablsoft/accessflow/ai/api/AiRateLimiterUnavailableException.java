package com.bablsoft.accessflow.ai.api;

/**
 * Thrown when an AI rate limit cannot be checked because its Redis counter is unreachable. The AI
 * call is refused (the guardrail fails closed), but as an {@link AiAnalysisException}: every async
 * analysis path already turns that into a failed analysis, so the query, API request or deployment
 * moves on to human review instead of waiting in {@code PENDING_AI} for an analysis that never ran.
 * The {@code ai} module's synchronous endpoints answer HTTP 503.
 */
public class AiRateLimiterUnavailableException extends AiAnalysisException {

    public AiRateLimiterUnavailableException(Throwable cause) {
        super("AI rate limiter unavailable", cause);
    }
}
