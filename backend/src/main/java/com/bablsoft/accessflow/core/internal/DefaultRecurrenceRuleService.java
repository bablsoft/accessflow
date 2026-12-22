package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.RecurrenceRuleService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

@Service
public class DefaultRecurrenceRuleService implements RecurrenceRuleService {

    @Override
    public void validate(String rule) {
        parse(rule);
    }

    @Override
    public Instant firstAfter(String rule, Instant base) {
        return parse(rule).nextAfter(base);
    }

    @Override
    public Duration minGap(String rule, Instant from) {
        return parse(rule).minGap(from);
    }

    private static RecurrenceRule parse(String rule) {
        try {
            return RecurrenceRule.parse(rule);
        } catch (DateTimeParseException ex) {
            // Same message: a halted query series stores it as its halt reason.
            throw new IllegalArgumentException(ex.getMessage(), ex);
        }
    }
}
