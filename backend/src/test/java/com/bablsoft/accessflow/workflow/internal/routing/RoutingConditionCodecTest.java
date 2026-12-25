package com.bablsoft.accessflow.workflow.internal.routing;

import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.workflow.api.ComparisonOperator;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import com.bablsoft.accessflow.workflow.api.IllegalRoutingPolicyException;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.DayOfWeek;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingConditionCodecTest {

    private final RoutingConditionCodec codec = new RoutingConditionCodec(
            JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build(),
            messageSource());

    private static StaticMessageSource messageSource() {
        var ms = new StaticMessageSource();
        ms.setUseCodeAsDefaultMessage(true);
        return ms;
    }

    @Test
    void roundTripsEveryLeafAndCombinator() {
        ConditionNode tree = new ConditionNode.And(List.of(
                new ConditionNode.Or(List.of(
                        new ConditionNode.QueryTypeIn(Set.of(QueryType.DELETE, QueryType.UPDATE)),
                        new ConditionNode.Not(new ConditionNode.HasWhereClause(true)))),
                new ConditionNode.ReferencedTableMatches(List.of("payroll.*")),
                new ConditionNode.RiskLevelIn(Set.of(RiskLevel.HIGH)),
                new ConditionNode.RiskScore(ComparisonOperator.GTE, 80),
                new ConditionNode.RequesterRoleIn(Set.of("ANALYST")),
                new ConditionNode.RequesterInGroup(Set.of(UUID.randomUUID())),
                new ConditionNode.TimeOfDay(1320, 360),
                new ConditionNode.DayOfWeekIn(Set.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)),
                new ConditionNode.HasLimitClause(false),
                new ConditionNode.Transactional(true),
                new ConditionNode.QueryShapeIn(Set.of(QueryShape.JOIN, QueryShape.WINDOW_FUNCTION)),
                new ConditionNode.SourceIpMatches(List.of("203.0.113.0/24", "2001:db8::/32")),
                new ConditionNode.UserAgentMatches(List.of("*curl*", "*GitHubActions*")),
                new ConditionNode.TimeSinceLastApproval(ComparisonOperator.GT, 1440),
                new ConditionNode.CiCdOrigin(true),
                new ConditionNode.EstimatedRows(ComparisonOperator.GT, 100_000L),
                new ConditionNode.EstimatedBytesScanned(ComparisonOperator.GT, 1_000_000_000L),
                new ConditionNode.DataBudgetUsedPercent(ComparisonOperator.GTE, 80),
                new ConditionNode.ScanTypeMatches(List.of("Seq*", "COLLSCAN"))));

        var json = codec.encode(tree);
        var decoded = codec.decode(json);

        assertThat(decoded).isEqualTo(tree);
    }

    @Test
    void estimatedRowsAndScanTypeUseSnakeCaseDiscriminators() {
        var json = codec.encode(new ConditionNode.And(List.of(
                new ConditionNode.EstimatedRows(ComparisonOperator.GTE, 500_000L),
                new ConditionNode.ScanTypeMatches(List.of("Seq Scan")))));

        assertThat(json).contains("\"type\":\"estimated_rows\"")
                .contains("\"type\":\"scan_type\"");
    }

    @Test
    void estimatedBytesScannedUsesItsSnakeCaseDiscriminator() {
        var json = codec.encode(
                new ConditionNode.EstimatedBytesScanned(ComparisonOperator.GTE, 1_000L));

        assertThat(json).contains("\"type\":\"estimated_bytes_scanned\"");
        assertThat(codec.decode(
                "{\"type\":\"estimated_bytes_scanned\",\"operator\":\"GT\",\"value\":5}"))
                .isEqualTo(new ConditionNode.EstimatedBytesScanned(ComparisonOperator.GT, 5L));
    }

    @Test
    void dataBudgetUsedPercentUsesItsSnakeCaseDiscriminator() {
        var json = codec.encode(new ConditionNode.DataBudgetUsedPercent(ComparisonOperator.GTE, 80));

        assertThat(json).contains("\"type\":\"data_budget_used_percent\"");
        assertThat(codec.decode(
                "{\"type\":\"data_budget_used_percent\",\"operator\":\"GT\",\"value\":50}"))
                .isEqualTo(new ConditionNode.DataBudgetUsedPercent(ComparisonOperator.GT, 50));
    }

    @Test
    void queryShapeUsesItsDiscriminatorAndUpperCaseShapeNames() {
        var json = codec.encode(new ConditionNode.QueryShapeIn(Set.of(QueryShape.GROUP_BY)));

        assertThat(json).contains("\"type\":\"query_shape\"").contains("\"any_of\":[\"GROUP_BY\"]");
        assertThat(codec.decode("{\"type\":\"query_shape\",\"any_of\":[\"JOIN\",\"CTE\"]}"))
                .isEqualTo(new ConditionNode.QueryShapeIn(Set.of(QueryShape.JOIN, QueryShape.CTE)));
    }

    @Test
    void wireShapeForClientContextLeaves() {
        assertThat(codec.encode(new ConditionNode.SourceIpMatches(List.of("10.0.0.0/8"))))
                .contains("\"type\":\"source_ip\"").contains("\"cidrs\":[\"10.0.0.0/8\"]");
        assertThat(codec.encode(new ConditionNode.UserAgentMatches(List.of("*curl*"))))
                .contains("\"type\":\"user_agent\"").contains("\"patterns\":[\"*curl*\"]");
        assertThat(codec.encode(new ConditionNode.TimeSinceLastApproval(ComparisonOperator.GT, 60)))
                .contains("\"type\":\"time_since_last_approval\"").contains("\"minutes\":60");
        assertThat(codec.encode(new ConditionNode.CiCdOrigin(true)))
                .contains("\"type\":\"cicd_origin\"").contains("\"expected\":true");
    }

    @Test
    void wireShapeUsesTypeDiscriminator() {
        var json = codec.encode(new ConditionNode.RiskScore(ComparisonOperator.GTE, 80));
        assertThat(json).contains("\"type\":\"risk_score\"").contains("\"value\":80");
    }

    @Test
    void decodeRejectsBlankJson() {
        assertThatThrownBy(() -> codec.decode("  "))
                .isInstanceOf(IllegalRoutingPolicyException.class);
    }

    @Test
    void decodeRejectsNullJson() {
        assertThatThrownBy(() -> codec.decode(null))
                .isInstanceOf(IllegalRoutingPolicyException.class);
    }

    @Test
    void decodeRejectsMalformedJson() {
        assertThatThrownBy(() -> codec.decode("{\"type\":\"nope\"}"))
                .isInstanceOf(IllegalRoutingPolicyException.class);
    }

    @Test
    void fromJsonRejectsEmptyTree() {
        var empty = JsonMapper.builder().build().createObjectNode();
        assertThatThrownBy(() -> codec.fromJson(empty))
                .isInstanceOf(IllegalRoutingPolicyException.class);
    }

    @Test
    void fromJsonRejectsNull() {
        assertThatThrownBy(() -> codec.fromJson(null))
                .isInstanceOf(IllegalRoutingPolicyException.class);
    }

    @Test
    void fromJsonRejectsNullNode() {
        var nullNode = JsonMapper.builder().build().nullNode();
        assertThatThrownBy(() -> codec.fromJson(nullNode))
                .isInstanceOf(IllegalRoutingPolicyException.class);
    }

    @Test
    void fromJsonRejectsMalformedNonEmptyTree() {
        var bad = JsonMapper.builder().build().createObjectNode().put("type", "garbage");
        assertThatThrownBy(() -> codec.fromJson(bad))
                .isInstanceOf(IllegalRoutingPolicyException.class);
    }

    /** A misspelled key must not leave an AND with no children, which matches every query. */
    @Test
    void fromJsonRejectsAKeyItDoesNotKnow() {
        var mapper = JsonMapper.builder().build();
        for (var json : List.of(
                "{\"type\":\"and\",\"childs\":[{\"type\":\"has_where\",\"expected\":false}]}",
                "{\"type\":\"and\",\"children\":[],\"childs\":[]}",
                "{\"type\":\"query_type\",\"anyOf\":[\"DELETE\"]}",
                "{\"type\":\"and\",\"children\":[{\"type\":\"referenced_table\","
                        + "\"glob\":[\"payroll.*\"]}]}")) {
            assertThatThrownBy(() -> codec.fromJson(mapper.readTree(json))).as(json)
                    .isInstanceOf(IllegalRoutingPolicyException.class)
                    .hasMessage("error.routing_policy_condition_invalid");
        }
    }

    @Test
    void fromJsonRejectsACombinatorWithoutItsChildrenList() {
        var mapper = JsonMapper.builder().build();
        for (var json : List.of("{\"type\":\"and\"}", "{\"type\":\"or\"}",
                "{\"type\":\"not\",\"child\":{\"type\":\"and\"}}",
                "{\"type\":\"and\",\"children\":{}}")) {
            assertThatThrownBy(() -> codec.fromJson(mapper.readTree(json))).as(json)
                    .isInstanceOf(IllegalRoutingPolicyException.class)
                    .hasMessage("error.routing_policy_condition_invalid");
        }
    }

    /** The builder's "any query" condition: an AND that says it has no children. */
    @Test
    void fromJsonKeepsTheDeliberateEmptyAnd() {
        var json = JsonMapper.builder().build().readTree("{\"type\":\"and\",\"children\":[]}");

        assertThat(codec.fromJson(json)).isEqualTo(new ConditionNode.And(List.of()));
    }

    /** A stored row is read leniently: a key a later version wrote must not break this one. */
    @Test
    void decodeOfAStoredConditionIgnoresAKeyItDoesNotKnow() {
        var lenient = new RoutingConditionCodec(JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build(), messageSource());

        assertThat(lenient.decode("{\"type\":\"has_where\",\"expected\":true,\"added_later\":1}"))
                .isEqualTo(new ConditionNode.HasWhereClause(true));
    }

    @Test
    void toJsonAndFromJsonRoundTrip() {
        ConditionNode node = new ConditionNode.QueryTypeIn(Set.of(QueryType.SELECT));
        var json = codec.toJson(node);
        assertThat(codec.fromJson(json)).isEqualTo(node);
    }
}
