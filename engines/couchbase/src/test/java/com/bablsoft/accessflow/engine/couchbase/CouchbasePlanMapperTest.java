package com.bablsoft.accessflow.engine.couchbase;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CouchbasePlanMapperTest {

    private static final Map<String, Object> SCAN = Map.of(
            "#operator", "IndexScan3",
            "index", "idx_tenant", "index_id", "9f2c", "keyspace", "orders",
            "namespace", "default", "bucket", "shop", "scope", "_default", "using", "gsi",
            "spans", List.of(Map.of("range", List.of(Map.of("low", "\"acme\"")))),
            "optimizer_estimates", Map.of("cardinality", 12.5, "cost", 40, "size", 320));

    private static final Map<String, Object> ROW = Map.of(
            "plan", Map.of(
                    "#operator", "Sequence",
                    "cardinality", 12.4,
                    "~children", List.of(
                            SCAN,
                            Map.of("#operator", "Filter", "condition", "(`o`.`tenant` = $t)"))),
            "text", "SELECT 1");

    @Test
    void mapsOperatorsWithNamingFieldsAndEstimatesAsAttributes() {
        var plan = CouchbasePlanMapper.toPlan(ROW);

        assertThat(plan.operation()).isEqualTo("Sequence");
        assertThat(plan.estimatedRows()).isEqualTo(12.4);
        assertThat(plan.attributes()).isEmpty();
        var scan = plan.children().getFirst();
        assertThat(scan.target()).isEqualTo("orders");
        assertThat(scan.attributes()).containsExactly(
                Map.entry("namespace", "default"),
                Map.entry("bucket", "shop"),
                Map.entry("scope", "_default"),
                Map.entry("keyspace", "orders"),
                Map.entry("index", "idx_tenant"),
                Map.entry("index_id", "9f2c"),
                Map.entry("using", "gsi"),
                Map.entry("cardinality", "12.5"),
                Map.entry("cost", "40"),
                Map.entry("size", "320"));
        assertThat(scan.attributes().toString()).doesNotContain("acme");
        var filter = plan.children().get(1);
        assertThat(filter.detail()).isEqualTo("(`o`.`tenant` = $t)");
        assertThat(filter.attributes()).isEmpty();
    }

    @Test
    void acceptsABareOperatorRowAndRejectsAnythingElse() {
        assertThat(CouchbasePlanMapper.toPlan(SCAN).operation()).isEqualTo("IndexScan3");
        assertThat(CouchbasePlanMapper.toPlan(Map.of("text", "x"))).isNull();
        assertThat(CouchbasePlanMapper.toPlan("not a map")).isNull();
    }

    @Test
    void readsTheRootCardinalityAsTheEstimate() {
        assertThat(CouchbasePlanMapper.estimatedRows(ROW)).isEqualTo(12L);
        assertThat(CouchbasePlanMapper.estimatedRows(Map.of("plan", Map.of()))).isNull();
        assertThat(CouchbasePlanMapper.estimatedRows("x")).isNull();
    }
}
