package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QueryPlanNodeTest {

    @Test
    void nullChildrenBecomesEmptyList() {
        var node = new QueryPlanNode("Seq Scan", "users", 100.0, 12.5, "Filter: age > 21", null);
        assertThat(node.children()).isEmpty();
    }

    @Test
    void leafConstructorDefaultsChildrenToEmpty() {
        var node = new QueryPlanNode("Index Scan", "orders", 5.0, 8.0, "Index Cond: id = 1");
        assertThat(node.children()).isEmpty();
        assertThat(node.operation()).isEqualTo("Index Scan");
        assertThat(node.target()).isEqualTo("orders");
        assertThat(node.estimatedRows()).isEqualTo(5.0);
        assertThat(node.estimatedCost()).isEqualTo(8.0);
        assertThat(node.detail()).isEqualTo("Index Cond: id = 1");
    }

    @Test
    void retainsChildrenAndIsImmutable() {
        var child = new QueryPlanNode("Seq Scan", "users", 100.0, 12.5, null);
        var root = new QueryPlanNode("Nested Loop", null, 100.0, 25.0, null, List.of(child));
        assertThat(root.children()).containsExactly(child);
    }

    @Test
    void nullableNumericFieldsAreAllowed() {
        var node = new QueryPlanNode("VALIDATE", null, null, null, "explanation", null);
        assertThat(node.estimatedRows()).isNull();
        assertThat(node.estimatedCost()).isNull();
    }

    @Test
    void attributesDefaultToEmptyAndKeepTheirOrder() {
        assertThat(new QueryPlanNode("Seq Scan", "users", 1.0, 2.0, null).attributes()).isEmpty();
        assertThat(new QueryPlanNode("Seq Scan", "users", 1.0, 2.0, null,
                java.util.List.of()).attributes()).isEmpty();
        assertThat(new QueryPlanNode("Seq Scan", "users", 1.0, 2.0, null, null, null).attributes())
                .isEmpty();

        var source = new java.util.LinkedHashMap<String, String>();
        source.put("key", "idx_b");
        source.put("access_type", "ref");
        var node = new QueryPlanNode("ref", "users", 1.0, 2.0, null, null, source);
        source.put("later", "ignored");

        assertThat(node.attributes()).containsExactly(
                java.util.Map.entry("key", "idx_b"), java.util.Map.entry("access_type", "ref"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> node.attributes().put("x", "y"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void withDetailKeepsEverythingElse() {
        var child = new QueryPlanNode("Seq Scan", "b", null, null, null);
        var node = new QueryPlanNode("ref", "users", 1.0, 2.0, "(a = 1)", java.util.List.of(),
                java.util.Map.of("key", "idx"));

        var copy = node.withDetail(null, java.util.List.of(child));

        assertThat(copy.detail()).isNull();
        assertThat(copy.children()).containsExactly(child);
        assertThat(copy.attributes()).containsEntry("key", "idx");
        assertThat(copy.operation()).isEqualTo("ref");
        assertThat(copy.target()).isEqualTo("users");
        assertThat(copy.estimatedRows()).isEqualTo(1.0);
        assertThat(copy.estimatedCost()).isEqualTo(2.0);
    }
}
