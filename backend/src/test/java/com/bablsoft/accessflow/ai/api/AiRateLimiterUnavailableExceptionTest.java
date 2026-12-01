package com.bablsoft.accessflow.ai.api;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AiRateLimiterUnavailableExceptionTest {

    @Test
    void keepsTheCauseAndAFixedMessage() {
        var cause = new IllegalStateException("redis-host:6379 refused");
        var ex = new AiRateLimiterUnavailableException(cause);

        assertThat(ex.getCause()).isSameAs(cause);
        assertThat(ex.getMessage()).isEqualTo("AI rate limiter unavailable");
    }

    @Test
    void isAnAiAnalysisExceptionButNotARateLimitExceeded() {
        var ex = new AiRateLimiterUnavailableException(new IllegalStateException());

        assertThat(ex).isInstanceOf(AiAnalysisException.class);
        assertThat(ex).isNotInstanceOf(AiRateLimitExceededException.class);
    }
}
