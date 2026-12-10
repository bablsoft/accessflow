package com.bablsoft.accessflow.core.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An engine's native tabular plan (#1341) — for MySQL / MariaDB the classic {@code EXPLAIN} grid
 * ({@code id}, {@code select_type}, {@code key}, {@code Extra}, …). Column names are the engine's
 * own, verbatim; a cell is {@code null} where the engine reported SQL NULL. Like
 * {@link QueryPlanNode#attributes()} it carries structural facts only, never predicate text.
 */
public record QueryPlanTable(List<String> columns, List<List<String>> rows) {

    public QueryPlanTable {
        columns = columns == null ? List.of() : List.copyOf(columns);
        var copy = new ArrayList<List<String>>();
        if (rows != null) {
            for (List<String> row : rows) {
                copy.add(Collections.unmodifiableList(new ArrayList<>(row)));
            }
        }
        rows = Collections.unmodifiableList(copy);
    }
}
