package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EsResultMapperTest {

    private final EsResultMapper mapper = new EsResultMapper();

    private static JsonNode hits(String json) {
        return EsJson.parse(json);
    }

    private static List<String> columnNames(List<ResultColumn> columns) {
        return columns.stream().map(ResultColumn::name).toList();
    }

    @Test
    void buildsMetaFirstColumnsThenSourceFieldUnion() {
        var result = mapper.materializeSearch(hits(
                        "[{\"_id\":\"1\",\"_index\":\"logs\",\"_score\":1.0,\"_source\":{\"a\":1}},"
                                + "{\"_id\":\"2\",\"_index\":\"logs\",\"_score\":0.5,\"_source\":{\"b\":2}}]"),
                false, 100, Duration.ofMillis(1), List.of(), List.of());
        assertThat(columnNames(result.columns())).containsExactly("_id", "_index", "_score", "a", "b");
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void omitsScoreColumnWhenSortIsPresent() {
        var result = mapper.materializeSearch(hits(
                        "[{\"_id\":\"1\",\"_index\":\"logs\",\"_source\":{\"a\":1}}]"),
                true, 100, Duration.ofMillis(1), List.of(), List.of());
        assertThat(columnNames(result.columns())).containsExactly("_id", "_index", "a");
    }

    @Test
    void flagsTruncationWhenMoreThanMaxRowsFetched() {
        var result = mapper.materializeSearch(hits(
                        "[{\"_id\":\"1\",\"_index\":\"logs\",\"_source\":{}},"
                                + "{\"_id\":\"2\",\"_index\":\"logs\",\"_source\":{}}]"),
                false, 1, Duration.ofMillis(1), List.of(), List.of());
        assertThat(result.truncated()).isTrue();
        assertThat(result.rowCount()).isEqualTo(1);
    }

    @Test
    void masksNestedSourceFieldByDotPathAndRecordsPolicyId() {
        var policyId = UUID.randomUUID();
        var mask = new ColumnMaskDirective("user.email", MaskingStrategy.EMAIL, Map.of(), policyId);
        var result = mapper.materializeSearch(hits(
                        "[{\"_id\":\"1\",\"_index\":\"logs\","
                                + "\"_source\":{\"name\":\"Bob\",\"user\":{\"email\":\"bob@x.io\",\"id\":7}}}]"),
                true, 100, Duration.ofMillis(1), List.of(), List.of(mask));
        int userCol = columnNames(result.columns()).indexOf("user");
        @SuppressWarnings("unchecked")
        var user = (Map<String, Object>) result.rows().get(0).get(userCol);
        assertThat(user.get("email")).isEqualTo("b***@x.io");
        assertThat(user.get("id")).isEqualTo(7);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
        assertThat(result.columns().get(userCol).restricted()).isTrue();
    }

    @Test
    void appliesFullMaskToATopLevelField() {
        var mask = new ColumnMaskDirective("ssn", MaskingStrategy.FULL, Map.of(), UUID.randomUUID());
        var result = mapper.materializeSearch(hits(
                        "[{\"_id\":\"1\",\"_index\":\"logs\",\"_source\":{\"ssn\":\"123\"}}]"),
                true, 100, Duration.ofMillis(1), List.of(), List.of(mask));
        int col = columnNames(result.columns()).indexOf("ssn");
        assertThat(result.rows().get(0).get(col)).isEqualTo("***");
    }

    @Test
    void returnsNothingOfAHitButItsMetaFieldsAndItsSource() {
        // Every other part of a hit can carry a field's value under a name no mask matches.
        var result = mapper.materializeSearch(hits("[{\"_id\":\"1\",\"_index\":\"people\",\"_score\":1.5,"
                        + "\"_source\":{\"name\":\"Ada\"},"
                        + "\"sort\":[\"123-45-6789\"],"
                        + "\"fields\":{\"ssn\":[\"123-45-6789\"],\"ssn.raw\":[\"123-45-6789\"]},"
                        + "\"highlight\":{\"ssn\":[\"<em>123-45-6789</em>\"]},"
                        + "\"inner_hits\":{\"contacts\":{\"hits\":{\"hits\":[{\"_source\":{\"ssn\":\"123-45-6789\"}}]}}},"
                        + "\"matched_queries\":[\"123-45-6789\"],"
                        + "\"_explanation\":{\"description\":\"weight(ssn:123-45-6789)\"},"
                        + "\"_ignored\":[\"ssn\"],\"_routing\":\"123-45-6789\"}]"),
                false, 100, Duration.ofMillis(1), List.of(), List.of());
        assertThat(columnNames(result.columns())).containsExactly("_id", "_index", "_score", "name");
        assertThat(String.valueOf(result.rows())).doesNotContain("123-45");
    }

    @Test
    void masksADottedKeyUnderAMaskedObjectAndASubFieldOfAMaskedField() {
        var policyId = UUID.randomUUID();
        var result = mapper.materializeSearch(hits("[{\"_id\":\"1\",\"_index\":\"people\","
                        + "\"_source\":{\"profile.ssn\":\"777-88-9999\",\"ssn.raw\":\"123-45-6789\","
                        + "\"name\":\"Cy\"}}]"),
                true, 100, Duration.ofMillis(1), List.of("ssn"),
                List.of(new ColumnMaskDirective("profile", MaskingStrategy.FULL, Map.of(), policyId)));
        assertThat(result.rows().get(0)).containsExactly("1", "people", "***", "***", "Cy");
        assertThat(result.columns()).extracting(ResultColumn::restricted)
                .containsExactly(false, false, true, true, false);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void hidesTheScoreTheRequestComputesFromAMaskedField() {
        var policyId = UUID.randomUUID();
        var hits = hits("[{\"_id\":\"1\",\"_index\":\"people\",\"_score\":91234.0,\"_source\":{\"name\":\"Ada\"}},"
                + "{\"_id\":\"2\",\"_index\":\"people\",\"_score\":null,\"_source\":{\"name\":\"Bo\"}}]");
        var matcher = new EsMaskMatcher(List.of(), List.of());
        var result = mapper.materializeSearch(hits, false, 100, Duration.ofMillis(1), matcher,
                new EsScoreMask(Set.of(policyId)));
        assertThat(result.rows().get(0)).containsExactly("1", "people", "***", "Ada");
        assertThat(result.rows().get(1)).containsExactly("2", "people", null, "Bo");
        assertThat(result.columns().get(2).restricted()).isTrue();
        assertThat(result.columns().get(2).typeName()).isEqualTo("double");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);

        // A sorted search has no score column, so the decision masks and reports nothing.
        var sorted = mapper.materializeSearch(hits, true, 100, Duration.ofMillis(1), matcher,
                new EsScoreMask(Set.of(policyId)));
        assertThat(columnNames(sorted.columns())).containsExactly("_id", "_index", "name");
        assertThat(sorted.appliedMaskingPolicyIds()).isEmpty();

        var untouched = mapper.materializeSearch(hits, false, 100, Duration.ofMillis(1), matcher, null);
        assertThat(untouched.rows().get(0)).containsExactly("1", "people", 91234.0, "Ada");
        assertThat(untouched.columns().get(2).restricted()).isFalse();
    }

    @Test
    void aMaskNamedAfterAMetaFieldStillMasksIt() {
        var result = mapper.materializeSearch(hits(
                        "[{\"_id\":\"123-45-6789\",\"_index\":\"people\",\"_score\":1.0,\"_source\":{}}]"),
                false, 100, Duration.ofMillis(1), List.of("_id", "_score"), List.of());
        assertThat(result.rows().get(0)).containsExactly("***", "people", "***");
    }

    @Test
    void countResultIsASingleNumericRow() {
        var result = mapper.materializeCount(42, Duration.ofMillis(1));
        assertThat(columnNames(result.columns())).containsExactly("count");
        assertThat(result.rows()).containsExactly(List.of(42L));
    }
}
