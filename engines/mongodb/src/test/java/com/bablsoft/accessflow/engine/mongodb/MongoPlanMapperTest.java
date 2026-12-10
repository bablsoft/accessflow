package com.bablsoft.accessflow.engine.mongodb;

import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MongoPlanMapperTest {

    @Test
    void mapsTheWinningPlanStagesWithStructuralAttributes() {
        var explain = Document.parse("""
                { "queryPlanner": { "winningPlan": {
                    "stage": "SORT", "sortPattern": { "placed": -1 }, "memLimit": 104857600,
                    "type": "simple",
                    "inputStage": { "stage": "FETCH", "filter": { "tenant": "acme" },
                        "inputStage": { "stage": "IXSCAN", "indexName": "customer_1",
                            "keyPattern": { "customer": 1 }, "direction": "forward",
                            "isMultiKey": false, "isUnique": true,
                            "indexBounds": { "customer": ["[\\"dana\\", \\"dana\\"]"] } } }
                } } }""");

        var sort = MongoPlanMapper.toPlan(explain, "orders");

        assertThat(sort.operation()).isEqualTo("SORT");
        assertThat(sort.attributes()).containsExactly(
                Map.entry("type", "simple"),
                Map.entry("memLimit", "104857600"),
                Map.entry("sortPattern", "{\"placed\": -1}"));
        var fetch = sort.children().getFirst();
        assertThat(fetch.detail()).contains("acme");
        assertThat(fetch.attributes()).isEmpty();
        var scan = fetch.children().getFirst();
        assertThat(scan.target()).isEqualTo("customer_1");
        assertThat(scan.attributes()).containsExactly(
                Map.entry("indexName", "customer_1"),
                Map.entry("direction", "forward"),
                Map.entry("isMultiKey", "false"),
                Map.entry("isUnique", "true"));
        assertThat(scan.attributes().toString()).doesNotContain("dana");
    }

    @Test
    void mapsEveryInputStageOfABranchingPlan() {
        var explain = Document.parse("""
                { "stages": [ { "$cursor": { "queryPlanner": { "winningPlan": {
                    "stage": "OR", "inputStages": [
                        { "stage": "IXSCAN", "indexName": "a_1" },
                        { "stage": "IXSCAN", "indexName": "b_1" } ] } } } } ] }""");

        var plan = MongoPlanMapper.toPlan(explain, "orders");

        assertThat(plan.operation()).isEqualTo("OR");
        assertThat(plan.target()).isEqualTo("orders");
        assertThat(plan.children()).extracting(node -> node.target())
                .containsExactly("a_1", "b_1");
    }

    @Test
    void returnsNullWithoutAWinningPlan() {
        assertThat(MongoPlanMapper.toPlan(Document.parse("{ \"ok\": 1 }"), "orders")).isNull();
    }
}
