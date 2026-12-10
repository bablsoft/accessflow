package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.bablsoft.accessflow.proxy.internal.dryrun.BoundValueRedactor.MARKER;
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

    // ---- withBoundValuesRedacted (#1094) -------------------------------------------------------

    @Test
    void masksEachValueAndKeepsTheFigures() {
        var policyId = UUID.randomUUID();
        var result = rowSecuredPlan(policyId);

        var redacted = PlanRedaction.withBoundValuesRedacted(result, List.of("dana@acme.example"),
                ValueConversions.NONE);

        assertThat(redacted.plan().detail()).isEqualTo("(a.id = b.id)");
        assertThat(redacted.plan().children()).singleElement().satisfies(child -> {
            assertThat(child.detail()).isEqualTo("((email)::text = '" + MARKER + "'::text)");
            assertThat(child.operation()).isEqualTo("Index Scan");
            assertThat(child.target()).isEqualTo("users");
            assertThat(child.estimatedRows()).isEqualTo(1.0);
            assertThat(child.estimatedCost()).isEqualTo(2.5);
        });
        assertThat(redacted.rawPlan()).isEqualTo("[{\"Index Cond\": \"" + MARKER + "\"}]");
        assertThat(redacted.estimatedRows()).isEqualTo(10L);
        assertThat(redacted.estimatedBytesScanned()).isEqualTo(512L);
        assertThat(redacted.appliedRowSecurityPolicyIds()).containsExactly(policyId);
        assertThat(redacted.duration()).isEqualTo(Duration.ofMillis(7));
        assertThat(redacted.engineId()).isEqualTo("postgresql");
        assertThat(redacted.toString()).doesNotContain("dana");
    }

    @Test
    void dropsOnlyTheTextThatMayStillShowAValue() {
        var leaf = new QueryPlanNode("Filter", "users", 1.0, 2.0, "email:dana email:acme.example");
        var root = new QueryPlanNode("Seq Scan", "users", 1.0, 3.0,
                "((email)::text = 'dana@acme.example'::text)", List.of(leaf));
        var result = QueryDryRunResult.of("postgresql", QueryType.SELECT, 1L, root,
                "email:dana", Set.of(), Duration.ZERO);

        var redacted = PlanRedaction.withBoundValuesRedacted(result, List.of("dana@acme.example"),
                ValueConversions.NONE);

        assertThat(redacted.plan().detail()).isEqualTo("((email)::text = '" + MARKER + "'::text)");
        assertThat(redacted.plan().children().getFirst().detail()).isNull();
        assertThat(redacted.rawPlan()).isNull();
    }

    @Test
    void dropsAllTheTextWhenAValueCannotBeMasked() {
        var redacted = PlanRedaction.withBoundValuesRedacted(rowSecuredPlan(UUID.randomUUID()),
                List.of(true), ValueConversions.NONE);

        assertThat(redacted.plan().detail()).isNull();
        assertThat(redacted.plan().children().getFirst().detail()).isNull();
        assertThat(redacted.rawPlan()).isNull();
    }

    @Test
    void returnsTheResultUnchangedWithNothingToMask() {
        var result = rowSecuredPlan(UUID.randomUUID());
        var unsupported = QueryDryRunResult.unsupported("mysql", "no plan");

        assertThat(PlanRedaction.withBoundValuesRedacted(result, List.of(), ValueConversions.NONE))
                .isSameAs(result);
        assertThat(PlanRedaction.withBoundValuesRedacted(unsupported, List.of("x"),
                ValueConversions.NONE))
                .isSameAs(unsupported);
    }

    // ---- forEngine (#1094) --------------------------------------------------------------------

    @Test
    void masksAMongoPlan() {
        var policyId = UUID.randomUUID();
        var leaf = new QueryPlanNode("COLLSCAN", "orders", 3.0, null,
                "filter: {\"team\": {\"$eq\": \"sales\"}}");
        var result = QueryDryRunResult.of("mongodb", QueryType.SELECT, 3L, leaf,
                "{\"filter\": {\"team\": {\"$eq\": \"sales\"}}}", Set.of(policyId),
                Duration.ZERO);

        var redacted = PlanRedaction.forEngine(DbType.MONGODB,
                List.of(directive(policyId, "sales")), result);

        assertThat(redacted.plan().detail())
                .isEqualTo("filter: {\"team\": {\"$eq\": \"" + MARKER + "\"}}");
        // The raw explain is dropped: index bounds may carry the value in another form.
        assertThat(redacted.rawPlan()).isNull();
    }

    @Test
    void dropsAMongoRawPlanWhoseIndexBoundsHashTheValue() {
        var policyId = UUID.randomUUID();
        var result = QueryDryRunResult.of("mongodb", QueryType.SELECT, 3L,
                new QueryPlanNode("IXSCAN", "orders", 3.0, null,
                        "keyPattern: {\"team\": \"hashed\"}"),
                "{\"indexBounds\": {\"team\": [\"[-5776344739422278694, -5776344739422278694]\"]}}",
                Set.of(policyId), Duration.ZERO);

        var redacted = PlanRedaction.forEngine(DbType.MONGODB,
                List.of(directive(policyId, "sales")), result);

        assertThat(redacted.plan().detail()).isEqualTo("keyPattern: {\"team\": \"hashed\"}");
        assertThat(redacted.rawPlan()).isNull();
        assertThat(redacted.estimatedRows()).isEqualTo(3L);
    }

    @Test
    void masksAParameterisingEnginesRawPlan() {
        var policyId = UUID.randomUUID();
        var result = QueryDryRunResult.of("couchbase", QueryType.SELECT, 2L,
                new QueryPlanNode("Filter", null, 2.0, null, "((`u`.`team`) = $af_rls_0)"),
                "{plan={spans=[{range=[{low=\"sales\", high=\"sales\"}]}]}}",
                Set.of(policyId), Duration.ZERO);

        var redacted = PlanRedaction.forEngine(DbType.COUCHBASE,
                List.of(directive(policyId, "sales")), result);

        assertThat(redacted.plan().detail()).isEqualTo("((`u`.`team`) = $af_rls_0)");
        assertThat(redacted.rawPlan()).contains("low=\"" + MARKER + "\"").doesNotContain("sales");
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"COUCHBASE", "NEO4J"})
    void keepsTheParameterTextOfAParameterisingEngine(DbType dbType) {
        var policyId = UUID.randomUUID();
        var result = QueryDryRunResult.of("engine", QueryType.SELECT, 1L,
                new QueryPlanNode("Filter", null, 1.0, null, "n.team = $af_rls_0"), null,
                Set.of(policyId), Duration.ZERO);

        var redacted = PlanRedaction.forEngine(dbType, List.of(directive(policyId, "sales")),
                result);

        assertThat(redacted.plan().detail()).isEqualTo("n.team = $af_rls_0");
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"ELASTICSEARCH", "OPENSEARCH", "SNOWFLAKE",
            "DATABRICKS", "BIGQUERY", "REDIS", "CASSANDRA", "SCYLLADB", "DYNAMODB"})
    void dropsTheTextOfAnEngineThatMayReRenderAValue(DbType dbType) {
        var policyId = UUID.randomUUID();
        var result = QueryDryRunResult.of("engine", QueryType.SELECT, 1L,
                new QueryPlanNode("Filter", null, 1.0, null, "+*:* #team:sales"),
                "{\"explanation\": \"#team:sales\"}", Set.of(policyId), Duration.ZERO);

        var redacted = PlanRedaction.forEngine(dbType, List.of(directive(policyId, "sales")),
                result);

        assertThat(redacted.plan().detail()).isNull();
        assertThat(redacted.rawPlan()).isNull();
        assertThat(redacted.plan().operation()).isEqualTo("Filter");
    }

    @Test
    void dropsTheTextWhenTheEngineAppliedAPolicyTheRequestDidNotCarry() {
        var result = QueryDryRunResult.of("mongodb", QueryType.SELECT, 1L,
                new QueryPlanNode("COLLSCAN", "orders", 1.0, null, "filter: {}"), "{}",
                Set.of(UUID.randomUUID()), Duration.ZERO);

        var redacted = PlanRedaction.forEngine(DbType.MONGODB,
                List.of(directive(UUID.randomUUID(), "sales")), result);

        assertThat(redacted.plan().detail()).isNull();
        assertThat(redacted.rawPlan()).isNull();
    }

    @Test
    void keepsAnEnginePlanWhenNoDirectiveBoundAValue() {
        var policyId = UUID.randomUUID();
        var result = QueryDryRunResult.of("mongodb", QueryType.SELECT, 1L,
                new QueryPlanNode("COLLSCAN", "orders", 1.0, null,
                        "filter: {\"deleted_at\": null}"), "{}", Set.of(policyId), Duration.ZERO);
        var isNull = new RowSecurityDirective(policyId, "orders", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());

        assertThat(PlanRedaction.forEngine(DbType.MONGODB, List.of(isNull), result))
                .isSameAs(result);
    }

    private static QueryDryRunResult rowSecuredPlan(UUID policyId) {
        var leaf = new QueryPlanNode("Index Scan", "users", 1.0, 2.5,
                "((email)::text = 'dana@acme.example'::text)");
        var root = new QueryPlanNode("Nested Loop", null, 10.0, 8.0, "(a.id = b.id)",
                List.of(leaf));
        return QueryDryRunResult.of("postgresql", QueryType.SELECT, 10L, root,
                "[{\"Index Cond\": \"dana@acme.example\"}]", Set.of(policyId),
                Duration.ofMillis(7)).withEstimatedBytesScanned(512L);
    }

    private static RowSecurityDirective directive(UUID policyId, String value) {
        return new RowSecurityDirective(policyId, "orders", "team", RowSecurityOperator.EQUALS,
                List.of(value));
    }

    @Test
    void keepsAttributesAndTheTabularPlanUnderBothStrengths() {
        var leaf = new QueryPlanNode("ref", "users", 1.0, 2.5,
                "(`users`.`email` = 'dana@acme.example')", List.of(),
                java.util.Map.of("key", "idx_email"));
        var root = new QueryPlanNode("query_block", null, 1.0, 3.0, null, List.of(leaf),
                java.util.Map.of("select_id", "1"));
        var table = new com.bablsoft.accessflow.core.api.QueryPlanTable(
                List.of("id", "key"), List.of(List.of("1", "idx_email")));
        var result = QueryDryRunResult.of("mysql", QueryType.SELECT, 1L, root, "raw", Set.of(),
                Duration.ZERO).withPlanTable(table);

        var dropped = PlanRedaction.withoutPredicateText(result);
        var masked = PlanRedaction.withBoundValuesRedacted(result,
                List.of("dana@acme.example"), ValueConversions.MYSQL);

        for (var redacted : List.of(dropped, masked)) {
            assertThat(redacted.planTable()).isEqualTo(table);
            assertThat(redacted.plan().attributes()).containsEntry("select_id", "1");
            assertThat(redacted.plan().children().getFirst().attributes())
                    .containsEntry("key", "idx_email");
            assertThat(redacted.toString()).doesNotContain("dana@acme.example");
        }
        assertThat(masked.plan().children().getFirst().detail()).contains(MARKER);
    }

    @Test
    void withoutAttributeDropsItFromEveryNodeAndKeepsTheRest() {
        var leaf = new QueryPlanNode("ref", "users", 1.0, 2.5, "(a = 1)", List.of(),
                java.util.Map.of("partitions", "p_42", "key", "idx"));
        var root = new QueryPlanNode("query_block", null, 1.0, 3.0, null, List.of(leaf),
                java.util.Map.of("partitions", "p_42"));
        var result = QueryDryRunResult.of("mysql", QueryType.SELECT, 1L, root, "raw", Set.of(),
                Duration.ZERO);

        var stripped = PlanRedaction.withoutAttribute(result, "partitions");

        assertThat(stripped.plan().attributes()).isEmpty();
        assertThat(stripped.plan().children().getFirst().attributes())
                .containsOnly(java.util.Map.entry("key", "idx"));
        assertThat(stripped.plan().children().getFirst().detail()).isEqualTo("(a = 1)");
        assertThat(stripped.rawPlan()).isEqualTo("raw");
        var planless = QueryDryRunResult.unsupported("mysql");
        assertThat(PlanRedaction.withoutAttribute(planless, "partitions")).isSameAs(planless);
    }
}
