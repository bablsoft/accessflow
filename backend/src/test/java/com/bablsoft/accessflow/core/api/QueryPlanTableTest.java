package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryPlanTableTest {

    @Test
    void nullsBecomeEmpty() {
        var table = new QueryPlanTable(null, null);

        assertThat(table.columns()).isEmpty();
        assertThat(table.rows()).isEmpty();
    }

    @Test
    void copiesDefensivelyAndKeepsNullCells() {
        var row = new ArrayList<>(Arrays.asList("1", null));
        var rows = new ArrayList<List<String>>(List.of(row));
        var table = new QueryPlanTable(List.of("id", "key"), rows);
        row.set(0, "changed");
        rows.clear();

        assertThat(table.rows()).containsExactly(Arrays.asList("1", null));
        assertThatThrownBy(() -> table.rows().getFirst().set(0, "x"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> table.rows().add(List.of()))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
