package com.bablsoft.accessflow.changeledger.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Which recorded values of a datasource are meant. Every part is optional and narrows the rest; with
 * none set it is all of them.
 *
 * @param tables         table names exactly as recorded; empty means every table
 * @param from           captured at or after
 * @param to             captured at or before
 * @param queryRequestId the query that changed the rows
 */
public record RecordedValuesFilter(List<String> tables, Instant from, Instant to, UUID queryRequestId) {

    public RecordedValuesFilter {
        tables = tables == null ? List.of() : List.copyOf(tables);
    }
}
