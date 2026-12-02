package com.bablsoft.accessflow.ai.internal.help;

import com.bablsoft.accessflow.ai.api.AiRateLimiterUnavailableException;
import com.bablsoft.accessflow.ai.api.HelpChatRateLimitExceededException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HelpChatRateLimiterTest {

    @Mock StringRedisTemplate redisTemplate;
    @Mock ValueOperations<String, String> valueOps;

    private final Clock clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC);
    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    private HelpChatRateLimiter limiter() {
        return new HelpChatRateLimiter(redisTemplate, clock);
    }

    @Test
    void disabledLimitIsNoOp() {
        limiter().enforce(orgId, userId, 0);
        verifyNoInteractions(redisTemplate);
    }

    @Test
    void missingOrganizationOrUserIsNoOp() {
        limiter().enforce(null, userId, 6);
        limiter().enforce(orgId, null, 6);
        verifyNoInteractions(redisTemplate);
    }

    @Test
    void laterTurnUnderLimitPassesWithoutResettingExpiry() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(anyString())).thenReturn(3L);

        limiter().enforce(orgId, userId, 6);

        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    void firstTurnInWindowSetsExpiry() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(anyString())).thenReturn(1L);

        limiter().enforce(orgId, userId, 6);

        verify(redisTemplate).expire(anyString(), eq(Duration.ofMinutes(1)));
    }

    @Test
    void turnOverLimitThrows() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(anyString())).thenReturn(7L);

        assertThatThrownBy(() -> limiter().enforce(orgId, userId, 6))
                .isInstanceOf(HelpChatRateLimitExceededException.class);
    }

    @Test
    void redisFailureIsReportedAsLimiterUnavailable() {
        var down = new RedisConnectionFailureException("Unable to connect to Redis");
        when(redisTemplate.opsForValue()).thenThrow(down);

        assertThatThrownBy(() -> limiter().enforce(orgId, userId, 6))
                .isInstanceOf(AiRateLimiterUnavailableException.class)
                .hasCause(down);
    }
}
