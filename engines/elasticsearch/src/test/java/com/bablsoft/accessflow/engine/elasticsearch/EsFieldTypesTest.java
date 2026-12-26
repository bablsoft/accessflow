package com.bablsoft.accessflow.engine.elasticsearch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

class EsFieldTypesTest {

    /** Two indices behind one target: the same field may be mapped differently in each. */
    private static final JsonNode MAPPING = EsJson.parse("""
            {"logs-1":{"mappings":{
               "runtime":{"day":{"type":"keyword"}},
               "properties":{
                 "tenant":{"type":"text","fields":{"keyword":{"type":"keyword"},"raw":{"type":"wildcard"}}},
                 "region":{"type":"keyword"},
                 "level":{"type":"integer"},
                 "owner":{"type":"alias","path":"user.name"},
                 "dangling":{"type":"alias","path":"nowhere"},
                 "user":{"properties":{"name":{"type":"keyword"},"bio":{"type":"text"}}},
                 "labels":{"type":"flattened"}}}},
             "logs-2":{"mappings":{"properties":{
                 "region":{"type":"text"},
                 "level":{"type":"long"}}}}}
            """);

    @Test
    void readsATopLevelFieldInEveryIndex() {
        assertThat(EsFieldTypes.typesOf(MAPPING, "tenant")).containsExactly("text");
        assertThat(EsFieldTypes.typesOf(MAPPING, "region")).containsExactly("keyword", "text");
        assertThat(EsFieldTypes.typesOf(MAPPING, "level")).containsExactly("integer", "long");
    }

    @Test
    void readsAMultiFieldANestedFieldAnAliasAndARuntimeField() {
        assertThat(EsFieldTypes.typesOf(MAPPING, "tenant.keyword")).containsExactly("keyword");
        assertThat(EsFieldTypes.typesOf(MAPPING, "tenant.raw")).containsExactly("wildcard");
        assertThat(EsFieldTypes.typesOf(MAPPING, "user.name")).containsExactly("keyword");
        assertThat(EsFieldTypes.typesOf(MAPPING, "user.bio")).containsExactly("text");
        assertThat(EsFieldTypes.typesOf(MAPPING, "owner")).containsExactly("keyword");
        assertThat(EsFieldTypes.typesOf(MAPPING, "day")).containsExactly("keyword");
    }

    @Test
    void anObjectAndAnAliasToNowhereAreNotExactTypes() {
        assertThat(EsFieldTypes.typesOf(MAPPING, "user")).containsExactly("object");
        assertThat(EsFieldTypes.typesOf(MAPPING, "dangling")).containsExactly("alias");
        assertThat(EsFieldTypes.typesOf(MAPPING, "labels")).containsExactly("flattened");
        assertThat(EsFieldTypes.isExact("object")).isFalse();
        assertThat(EsFieldTypes.isExact("alias")).isFalse();
        assertThat(EsFieldTypes.isExact("flattened")).isFalse();
    }

    @Test
    void aFieldNoIndexMapsHasNoType() {
        assertThat(EsFieldTypes.typesOf(MAPPING, "missing")).isEmpty();
        assertThat(EsFieldTypes.typesOf(MAPPING, "user.missing")).isEmpty();
        assertThat(EsFieldTypes.typesOf(MAPPING, "region.keyword")).isEmpty();
        assertThat(EsFieldTypes.typesOf(MAPPING, null)).isEmpty();
        assertThat(EsFieldTypes.typesOf(null, "tenant")).isEmpty();
        assertThat(EsFieldTypes.typesOf(EsJson.parse("[]"), "tenant")).isEmpty();
        assertThat(EsFieldTypes.typesOf(EsJson.object(), "tenant")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"keyword", "constant_keyword", "wildcard", "version", "boolean", "ip",
            "long", "integer", "short", "byte", "double", "float", "half_float", "scaled_float",
            "unsigned_long", "date", "date_nanos"})
    void aTypeIndexedWholeIsExact(String type) {
        assertThat(EsFieldTypes.isExact(type)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "match_only_text", "search_as_you_type", "annotated_text",
            "nested", "runtime", ""})
    void anAnalysedOrStructuredTypeIsNot(String type) {
        assertThat(EsFieldTypes.isExact(type)).isFalse();
    }
}
