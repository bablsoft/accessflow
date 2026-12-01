package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PlanRedactionTest {

    @Test
    void dropsEveryNodesDetailAndTheRawPlanButKeepsTheFigures() {
        var policyId = UUID.randomUUID();
        var leaf = new QueryPlanNode("Index Scan", "users", 1.0, 2.5,
                "((email)::text = 'dana@acme.example'::text)");
        var root = new QueryPlanNode("Nested Loop", null, 10.0, 8.0, "(a.id = b.id)",
                List.of(leaf));
        var result = QueryDryRunResult.of("postgresql", QueryType.SELECT, 10L, root,
                "[{\"Index Cond\": \"dana@acme.example\"}]", Set.of(policyId),
                Duration.ofMillis(7)).withEstimatedBytesScanned(512L);

        var redacted = PlanRedaction.withoutPredicateText(result);

        assertThat(redacted.rawPlan()).isNull();
        assertThat(redacted.plan().detail()).isNull();
        assertThat(redacted.plan().children()).singleElement().satisfies(child -> {
            assertThat(child.detail()).isNull();
            assertThat(child.operation()).isEqualTo("Index Scan");
            assertThat(child.target()).isEqualTo("users");
            assertThat(child.estimatedRows()).isEqualTo(1.0);
            assertThat(child.estimatedCost()).isEqualTo(2.5);
        });
        assertThat(redacted.plan().operation()).isEqualTo("Nested Loop");
        assertThat(redacted.estimatedRows()).isEqualTo(10L);
        assertThat(redacted.estimatedBytesScanned()).isEqualTo(512L);
        assertThat(redacted.appliedRowSecurityPolicyIds()).containsExactly(policyId);
        assertThat(redacted.duration()).isEqualTo(Duration.ofMillis(7));
        assertThat(redacted.supported()).isTrue();
        assertThat(redacted.engineId()).isEqualTo("postgresql");
        assertThat(redacted.queryType()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void dropsARawOnlyPlan() {
        var result = QueryDryRunResult.of("databricks", QueryType.SELECT, null, null,
                "== Physical Plan == Filter (email = dana@acme.example)", Set.of(), Duration.ZERO);

        var redacted = PlanRedaction.withoutPredicateText(result);

        assertThat(redacted.rawPlan()).isNull();
        assertThat(redacted.plan()).isNull();
    }

    @Test
    void returnsAResultWithNothingToDropUnchanged() {
        var unsupported = QueryDryRunResult.unsupported("redis", "no plan");

        assertThat(PlanRedaction.withoutPredicateText(unsupported)).isSameAs(unsupported);
    }
}
