package com.bablsoft.accessflow.engine.neo4j;

import org.junit.jupiter.api.Test;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;
import org.neo4j.driver.summary.Plan;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Neo4jPlanMapperTest {

    private static Plan plan(String operator, List<String> identifiers,
                             Map<String, Value> arguments, List<Plan> children) {
        var plan = mock(Plan.class);
        when(plan.operatorType()).thenReturn(operator);
        when(plan.identifiers()).thenReturn(identifiers);
        when(plan.arguments()).thenReturn(arguments);
        when(plan.children()).thenAnswer(inv -> children);
        return plan;
    }

    @Test
    void mapsOperatorsAndKeepsPlannerArgumentsAsAttributes() {
        var scan = plan("NodeIndexSeek", List.of("n"), Map.of(
                "EstimatedRows", Values.value(3.0),
                "Details", Values.value("RANGE INDEX n:Person(email) WHERE email = $autostring_0"),
                "Id", Values.value(1)), List.of());
        var root = plan("ProduceResults", List.of("n", "m"), Map.of(
                "planner", Values.value("COST"),
                "runtime", Values.value("PIPELINED"),
                "runtime-version", Values.value("5.26"),
                "batch-size", Values.value(128),
                "Details", Values.NULL), List.of(scan));

        var node = Neo4jPlanMapper.toPlan(root);

        assertThat(node.operation()).isEqualTo("ProduceResults");
        assertThat(node.target()).isEqualTo("n, m");
        assertThat(node.estimatedRows()).isNull();
        assertThat(node.detail()).isNull();
        assertThat(node.attributes()).containsExactly(
                Map.entry("planner", "COST"),
                Map.entry("runtime", "PIPELINED"),
                Map.entry("runtime-version", "5.26"),
                Map.entry("batch-size", "128"));
        var child = node.children().getFirst();
        assertThat(child.estimatedRows()).isEqualTo(3.0);
        assertThat(child.detail()).contains("Person(email)");
        assertThat(child.attributes()).containsExactly(Map.entry("Id", "1"));
    }

    @Test
    void anOperatorWithoutIdentifiersHasNoTarget() {
        var node = Neo4jPlanMapper.toPlan(plan("EmptyResult", List.of(), Map.of(), List.of()));

        assertThat(node.target()).isNull();
        assertThat(node.attributes()).isEmpty();
    }
}
