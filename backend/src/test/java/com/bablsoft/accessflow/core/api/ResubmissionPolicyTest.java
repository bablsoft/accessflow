package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ResubmissionPolicyTest {

    @ParameterizedTest
    @EnumSource(value = QueryStatus.class, names = {"REJECTED", "TIMED_OUT", "FAILED", "CANCELLED"})
    void aDeclinedRequestMayBeResubmitted(QueryStatus status) {
        assertThatCode(() -> ResubmissionPolicy.requireResubmittable(status, null))
                .doesNotThrowAnyException();
    }

    // EXCLUDE, so a status added later is refused until someone decides otherwise.
    @ParameterizedTest
    @EnumSource(value = QueryStatus.class, mode = EnumSource.Mode.EXCLUDE,
            names = {"REJECTED", "TIMED_OUT", "FAILED", "CANCELLED"})
    void anyOtherStatusIsRefusedAndNamed(QueryStatus status) {
        assertThatExceptionOfType(ResubmissionSourceInvalidException.class)
                .isThrownBy(() -> ResubmissionPolicy.requireResubmittable(status, null))
                .satisfies(ex -> assertThat(ex.reason())
                        .isEqualTo(status.name()));
    }

    @ParameterizedTest
    @EnumSource(QueryStatus.class)
    void anOccurrenceIsRefusedWhateverItsStatus(QueryStatus status) {
        assertThatExceptionOfType(ResubmissionSourceInvalidException.class)
                .isThrownBy(() -> ResubmissionPolicy.requireResubmittable(status, UUID.randomUUID()))
                .satisfies(ex -> assertThat(ex.reason())
                        .isEqualTo("RECURRING_OCCURRENCE"));
    }
}
