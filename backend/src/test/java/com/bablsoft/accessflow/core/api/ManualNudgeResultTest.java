package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ManualNudgeResultTest {

    private static final Instant NOW = Instant.parse("2026-12-01T08:00:00Z");

    @Test
    void aSentNudgeThrowsNothing() {
        assertThat(ManualNudgeResult.nudged().wasNudged()).isTrue();
        assertThatCode(() -> ManualNudgeResult.nudged().orThrow()).doesNotThrowAnyException();
    }

    @Test
    void notPendingThrowsItsOwnException() {
        assertThat(ManualNudgeResult.notPending().wasNudged()).isFalse();
        assertThatThrownBy(() -> ManualNudgeResult.notPending().orThrow())
                .isInstanceOf(ReviewNudgeNotPendingException.class);
    }

    @Test
    void tooSoonCarriesTheInstantAndTheSecondsRoundedUp() {
        var availableAt = NOW.plusMillis(90_001);

        assertThatExceptionOfType(ReviewNudgeTooSoonException.class)
                .isThrownBy(() -> ManualNudgeResult.tooSoon(availableAt, NOW).orThrow())
                .satisfies(ex -> {
                    assertThat(ex.availableAt()).isEqualTo(availableAt);
                    assertThat(ex.retryAfterSeconds()).isEqualTo(91);
                });
        assertThat(ManualNudgeResult.tooSoon(NOW.plusSeconds(90), NOW).retryAfterSeconds()).isEqualTo(90);
        assertThat(ManualNudgeResult.tooSoon(NOW, NOW).retryAfterSeconds()).isEqualTo(1);
    }
}
