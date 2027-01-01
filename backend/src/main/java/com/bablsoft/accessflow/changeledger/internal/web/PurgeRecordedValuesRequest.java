package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.RecordedValuesFilter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An omitted filter does not narrow the purge, and the application's mapper ignores unknown
 * properties. So {@code unrecognized} must stay empty: without it a misspelled filter would delete
 * everything recorded for the datasource. An empty {@code tables} and a blank
 * filter value are refused for the same reason.
 */
record PurgeRecordedValuesRequest(
        @Size(min = 1, max = 1000, message = "{validation.change_ledger.purge_tables.size}")
        List<@NotBlank(message = "{validation.change_ledger.purge_table.size}")
             @Size(max = 1000, message = "{validation.change_ledger.purge_table.size}") String> tables,
        @JsonDeserialize(using = PurgeFilterDeserializer.OfInstant.class) Instant from,
        @JsonDeserialize(using = PurgeFilterDeserializer.OfInstant.class) Instant to,
        @JsonDeserialize(using = PurgeFilterDeserializer.OfUuid.class) UUID queryRequestId,
        @NotBlank(message = "{validation.change_ledger.purge_reason.required}")
        @Size(max = 500, message = "{validation.change_ledger.purge_reason.size}")
        String reason,

        @JsonAnySetter
        @Schema(hidden = true)
        @Size(max = 0, message = "{validation.change_ledger.purge_unknown_field}")
        Map<String, Object> unrecognized) {

    RecordedValuesFilter toFilter() {
        return new RecordedValuesFilter(tables, from, to, queryRequestId);
    }
}
