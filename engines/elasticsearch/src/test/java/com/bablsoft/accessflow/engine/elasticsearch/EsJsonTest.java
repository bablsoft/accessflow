package com.bablsoft.accessflow.engine.elasticsearch;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EsJsonTest {

    @Test
    void parsesValidJson() {
        var node = EsJson.parse("{\"a\":1,\"b\":[true,\"x\"]}");
        assertThat(node.isObject()).isTrue();
        assertThat(node.get("a").intValue()).isEqualTo(1);
    }

    @Test
    void rejectsMalformedJson() {
        assertThatThrownBy(() -> EsJson.parse("{not json"))
                .isInstanceOf(EsJson.JsonException.class);
    }

    @Test
    void boolFilterWrapsUserQueryInMustAndFiltersInFilter() {
        var user = EsJson.matchAll();
        var filters = List.<tools.jackson.databind.JsonNode>of(EsJson.term("tenant", "acme"));
        var wrapped = EsJson.boolFilter(user, filters);
        assertThat(EsJson.write(wrapped)).isEqualTo(
                "{\"bool\":{\"must\":[{\"match_all\":{}}],\"filter\":[{\"term\":{\"tenant\":\"acme\"}}]}}");
    }

    @Test
    void buildsTermRangeTermsAndNegations() {
        assertThat(EsJson.write(EsJson.term("f", 5))).isEqualTo("{\"term\":{\"f\":5}}");
        assertThat(EsJson.write(EsJson.range("age", "gte", 18)))
                .isEqualTo("{\"range\":{\"age\":{\"gte\":18}}}");
        assertThat(EsJson.write(EsJson.terms("g", List.of("a", "b"))))
                .isEqualTo("{\"terms\":{\"g\":[\"a\",\"b\"]}}");
        assertThat(EsJson.write(EsJson.not(EsJson.term("f", "v"))))
                .isEqualTo("{\"bool\":{\"must_not\":{\"term\":{\"f\":\"v\"}}}}");
        assertThat(EsJson.write(EsJson.presentAndNot("f", EsJson.term("f", "v"))))
                .isEqualTo("{\"bool\":{\"filter\":[{\"exists\":{\"field\":\"f\"}}],"
                        + "\"must_not\":[{\"term\":{\"f\":\"v\"}}]}}");
        assertThat(EsJson.write(EsJson.notMatchAll()))
                .isEqualTo("{\"bool\":{\"must_not\":{\"match_all\":{}}}}");
        assertThat(EsJson.write(EsJson.idsQuery(List.of("1", "2"))))
                .isEqualTo("{\"ids\":{\"values\":[\"1\",\"2\"]}}");
    }

    @Test
    void forbidsScriptingAndClusterApisAnywhereInTheTree() {
        assertThatThrownBy(() -> EsJson.assertNoForbiddenConstructs(
                EsJson.parse("{\"query\":{\"script\":{\"source\":\"1\"}}}")))
                .isInstanceOf(EsParseException.class)
                .extracting(e -> ((EsParseException) e).messageKey())
                .isEqualTo("error.elasticsearch.forbidden_construct");
        assertThatThrownBy(() -> EsJson.assertNoForbiddenConstructs(
                EsJson.parse("{\"query\":{\"bool\":{\"must\":[{\"script_fields\":{}}]}}}")))
                .isInstanceOf(EsParseException.class);
        assertThatThrownBy(() -> EsJson.assertNoForbiddenConstructs(
                EsJson.parse("{\"runtime_mappings\":{\"x\":{}}}")))
                .isInstanceOf(EsParseException.class);
    }

    private static void assertForbidden(String json) {
        assertThatThrownBy(() -> EsJson.assertNoForbiddenConstructs(EsJson.parse(json)))
                .as(json)
                .isInstanceOf(EsParseException.class)
                .extracting(e -> ((EsParseException) e).messageKey())
                .isEqualTo("error.elasticsearch.forbidden_construct");
    }

    @Test
    void forbidsEveryKeyThatNamesAScript() {
        assertForbidden("{\"sort\":[{\"_script\":{\"type\":\"number\",\"script\":\"1\"}}]}");
        assertForbidden("{\"sort\":{\"_script\":{\"type\":\"number\"}}}");
        assertForbidden("{\"query\":{\"terms_set\":{\"tags\":{\"terms\":[\"a\"],"
                + "\"minimum_should_match_script\":{\"source\":\"1\"}}}}}");
        assertForbidden("{\"aggs\":{\"a\":{\"bucket_script\":{}}}}");
        assertForbidden("{\"aggs\":{\"a\":{\"scripted_metric\":{\"init_script\":\"1\"}}}}");
        assertForbidden("{\"query\":{\"x\":{\"Script\":{}}}}");
    }

    @Test
    void allowsFieldNamesThatMerelyContainTheLettersOfScript() {
        EsJson.assertNoForbiddenConstructs(EsJson.parse(
                "{\"query\":{\"bool\":{\"must\":[{\"match\":{\"description\":\"x\"}},"
                        + "{\"term\":{\"subscription_id\":\"7\"}},"
                        + "{\"exists\":{\"field\":\"transcript\"}}]}},"
                        + "\"document\":{\"manuscript\":\"m\",\"prescriptions\":[]}}"));
    }

    @Test
    void forbidsTheWrapperQueryWhoseInnerQueryIsNeverScanned() {
        // The value is a Base64-encoded query: {"script":{"script":"1"}} would hide in it.
        assertForbidden("{\"query\":{\"wrapper\":{\"query\":\"eyJtYXRjaF9hbGwiOnt9fQ==\"}}}");
        assertForbidden("{\"query\":{\"bool\":{\"filter\":[{\"wrapper\":{\"query\":\"e30=\"}}]}}}");
    }

    @Test
    void forbidsQueriesThatReadADocumentFromAnotherIndex() {
        assertForbidden("{\"query\":{\"terms\":{\"user\":"
                + "{\"index\":\"salaries\",\"id\":\"1\",\"path\":\"ssn\"}}}}");
        assertForbidden("{\"query\":{\"more_like_this\":{\"fields\":[\"t\"],"
                + "\"like\":[{\"_index\":\"salaries\",\"_id\":\"1\"}]}}}");
        assertForbidden("{\"query\":{\"more_like_this\":{\"like\":{\"_id\":\"1\"}}}}");
        assertForbidden("{\"query\":{\"more_like_this\":{\"like\":\"text\","
                + "\"unlike\":[\"text\",{\"_index\":\"salaries\",\"_id\":\"1\"}]}}}");
        assertForbidden("{\"query\":{\"more_like_this\":{\"ids\":[\"1\"]}}}");
        assertForbidden("{\"query\":{\"more_like_this\":{\"docs\":[{\"_id\":\"1\"}]}}}");
        assertForbidden("{\"query\":{\"percolate\":{\"field\":\"q\","
                + "\"index\":\"salaries\",\"id\":\"1\"}}}");
        assertForbidden("{\"query\":{\"percolate\":{\"field\":\"q\",\"id\":\"1\"}}}");
        assertForbidden("{\"query\":{\"geo_shape\":{\"location\":{\"indexed_shape\":"
                + "{\"index\":\"shapes\",\"id\":\"1\",\"path\":\"location\"}}}}}");
    }

    @Test
    void allowsTheSameQueriesWhenTheyCarryTheirValuesInline() {
        EsJson.assertNoForbiddenConstructs(EsJson.parse(
                "{\"query\":{\"bool\":{\"must\":["
                        + "{\"terms\":{\"user\":[\"a\",\"b\"],\"boost\":1.0}},"
                        + "{\"more_like_this\":{\"fields\":[\"t\"],\"like\":[\"some text\"],"
                        + "\"unlike\":\"other text\"}},"
                        + "{\"percolate\":{\"field\":\"q\",\"document\":{\"m\":\"x\"}}},"
                        + "{\"geo_shape\":{\"location\":{\"shape\":{\"type\":\"point\","
                        + "\"coordinates\":[1,2]}}}}]}},"
                        + "\"document\":{\"terms\":{\"payment\":{\"days\":30}}}}"));
    }

    @Test
    void allowsSourceFieldSelectionWhichIsNotForbidden() {
        EsJson.assertNoForbiddenConstructs(EsJson.parse("{\"query\":{\"match_all\":{}},\"_source\":[\"a\"]}"));
    }

    @Test
    void convertsScalarsAndContainersToJavaValues() {
        assertThat(EsJson.toJava(EsJson.parse("\"x\""))).isEqualTo("x");
        assertThat(EsJson.toJava(EsJson.parse("7"))).isEqualTo(7);
        assertThat(EsJson.toJava(EsJson.parse("true"))).isEqualTo(true);
        assertThat(EsJson.toJava(EsJson.parse("{\"a\":1}"))).isEqualTo(Map.of("a", 1));
        assertThat(EsJson.toJava(EsJson.parse("[1,2]"))).isEqualTo(List.of(1, 2));
        assertThat(EsJson.toJava(EsJson.parse("null"))).isNull();
    }

    @Test
    void infersEsTypeNames() {
        assertThat(EsJson.esTypeName(EsJson.parse("\"x\""))).isEqualTo("text");
        assertThat(EsJson.esTypeName(EsJson.parse("3"))).isEqualTo("long");
        assertThat(EsJson.esTypeName(EsJson.parse("3.5"))).isEqualTo("double");
        assertThat(EsJson.esTypeName(EsJson.parse("true"))).isEqualTo("boolean");
        assertThat(EsJson.esTypeName(EsJson.parse("{}"))).isEqualTo("object");
        assertThat(EsJson.esTypeName(EsJson.parse("[]"))).isEqualTo("nested");
    }
}
