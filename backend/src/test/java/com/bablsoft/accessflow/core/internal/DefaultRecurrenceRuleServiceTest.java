package com.bablsoft.accessflow.core.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultRecurrenceRuleServiceTest {

    private static final Instant MONDAY_0700_UTC = Instant.parse("2026-08-10T07:00:00Z");

    private final DefaultRecurrenceRuleService service = new DefaultRecurrenceRuleService();

    @ParameterizedTest
    @ValueSource(strings = {"PT6H", "p1d", "0 0 8 * * MON"})
    void validateAcceptsDurationsAndCron(String rule) {
        assertThatCode(() -> service.validate(rule)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {" ", "PT0S", "PT-5M", "Pxyz", "every monday", "0 8 * * MON"})
    void everyMethodRejectsAnUnusableRule(String rule) {
        assertThatThrownBy(() -> service.validate(rule)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.firstAfter(rule, MONDAY_0700_UTC))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.minGap(rule, MONDAY_0700_UTC))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void malformedDurationKeepsTheParserMessage() {
        assertThatThrownBy(() -> service.validate("Pxyz"))
                .hasCauseInstanceOf(DateTimeParseException.class)
                .hasMessage("Text cannot be parsed to a Duration");
    }

    @Test
    void firstAfterEvaluatesCronInUtc() {
        assertThat(service.firstAfter("0 0 8 * * MON", MONDAY_0700_UTC))
                .isEqualTo(Instant.parse("2026-08-10T08:00:00Z"));
        assertThat(service.firstAfter("PT6H", MONDAY_0700_UTC))
                .isEqualTo(Instant.parse("2026-08-10T13:00:00Z"));
    }

    @Test
    void neverMatchingCronYieldsNull() {
        assertThat(service.firstAfter("0 0 0 30 2 *", MONDAY_0700_UTC)).isNull();
        assertThat(service.minGap("0 0 0 30 2 *", MONDAY_0700_UTC)).isNull();
    }

    @Test
    void minGapReturnsTheTightestGap() {
        assertThat(service.minGap("0 0,1 8 * * *", MONDAY_0700_UTC)).isEqualTo(Duration.ofMinutes(1));
        assertThat(service.minGap("PT10M", MONDAY_0700_UTC)).isEqualTo(Duration.ofMinutes(10));
    }
}
