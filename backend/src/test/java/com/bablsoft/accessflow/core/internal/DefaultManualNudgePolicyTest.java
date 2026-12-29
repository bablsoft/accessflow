package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.core.api.ManualNudgeResult.Outcome;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.internal.config.ManualNudgeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultManualNudgePolicyTest {

    private static final Instant CREATED = Instant.parse("2026-12-01T08:00:00Z");
    private static final Duration COOLDOWN = Duration.ofHours(4);

    private final ManualNudgePolicy policy =
            new DefaultManualNudgePolicy(new ManualNudgeProperties(COOLDOWN));
    private final UUID submitter = UUID.randomUUID();

    @Test
    void theCooldownRunsFromTheSubmissionUntilAReminderWentOut() {
        assertThat(policy.availableAt(CREATED, null)).isEqualTo(CREATED.plus(COOLDOWN));

        var reminded = CREATED.plusSeconds(90);
        assertThat(policy.availableAt(CREATED, reminded)).isEqualTo(reminded.plus(COOLDOWN));
    }

    @Test
    void evaluateAllowsTheNudgeFromTheFirstAvailableInstantOn() {
        var available = CREATED.plus(COOLDOWN);

        assertThat(policy.evaluate(QueryStatus.PENDING_REVIEW, CREATED, null, available).outcome())
                .isEqualTo(Outcome.NUDGED);
        var early = policy.evaluate(QueryStatus.PENDING_REVIEW, CREATED, null, available.minusMillis(1));
        assertThat(early.outcome()).isEqualTo(Outcome.TOO_SOON);
        assertThat(early.availableAt()).isEqualTo(available);
        assertThat(early.retryAfterSeconds()).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(value = QueryStatus.class, names = "PENDING_REVIEW", mode = EnumSource.Mode.EXCLUDE)
    void evaluateRefusesEveryOtherStatusWhateverTheCooldownSays(QueryStatus status) {
        assertThat(policy.evaluate(status, CREATED, null, CREATED).outcome())
                .isEqualTo(Outcome.NOT_PENDING);
        assertThat(policy.evaluate(status, CREATED, null, CREATED.plus(COOLDOWN)).outcome())
                .isEqualTo(Outcome.NOT_PENDING);
        assertThat(policy.availableAtFor(submitter, submitter, status, CREATED, null)).isNull();
    }

    @Test
    void onlyTheSubmitterIsToldWhenTheNextNudgeIsAllowed() {
        assertThat(policy.availableAtFor(submitter, submitter, QueryStatus.PENDING_REVIEW, CREATED, null))
                .isEqualTo(CREATED.plus(COOLDOWN));
        assertThat(policy.availableAtFor(UUID.randomUUID(), submitter, QueryStatus.PENDING_REVIEW,
                CREATED, null)).isNull();
        assertThat(policy.availableAtFor(null, null, QueryStatus.PENDING_REVIEW, CREATED, null)).isNull();
    }
}
