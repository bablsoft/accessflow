package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.SubmissionReason;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public record SubmitQueryRequestBody(
        @NotNull(message = "{validation.datasource_id.required}") UUID datasourceId,
        @NotBlank(message = "{validation.sql.required}")
        @Size(max = 100_000, message = "{validation.sql.max}") String sql,
        @Size(max = 4000, message = "{validation.justification.max}") String justification,
        @Future(message = "{validation.scheduled_for.future}") Instant scheduledFor,
        SubmissionReason submissionReason,
        // #627: 6-field Spring cron (UTC) or ISO-8601 duration; cross-field rules (mandatory
        // expiry, exclusivity with scheduledFor, minimum interval) live in the submission service.
        @Size(max = 255, message = "{validation.recurrence_rule.max}") String recurrenceRule,
        @Future(message = "{validation.recurrence_until.future}") Instant recurrenceUntil,
        // #1456: the caller's own declined query that this one replaces; checked by the service.
        UUID resubmissionOf) {
}
