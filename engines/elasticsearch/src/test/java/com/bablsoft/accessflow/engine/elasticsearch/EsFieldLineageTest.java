package com.bablsoft.accessflow.engine.elasticsearch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EsFieldLineageTest {

    private static final EsFieldLineage CORPUS = EsFieldLineage.of(EsJson.parse(
            "{\"" + EsMaskCorpus.INDEX + "\":" + EsMaskCorpus.MAPPING + "}"));

    @Test
    void anAliasStandsForItsPath() {
        assertThat(CORPUS.expand(List.of("ssn_alias")).names()).contains("ssn_alias", "ssn");
        assertThat(CORPUS.expand(List.of("PAY^2")).names()).contains("salary");
        assertThat(CORPUS.expand(List.of("pay")).unknown()).isFalse();
    }

    @Test
    void aCopyToTargetStandsForItsSources() {
        assertThat(CORPUS.expand(List.of("all_ids")).names()).contains("ssn");
        assertThat(CORPUS.expand(List.of("salary_copy")).names()).contains("salary");
        assertThat(CORPUS.expand(List.of("all_ids.keyword")).names()).contains("ssn");
    }

    @Test
    void aPatternStandsForTheMappedFieldsItMatches() {
        assertThat(CORPUS.expand(List.of("ss*")).names())
                .containsExactlyInAnyOrder("ssn", "ssn.raw", "ssn_alias");
        assertThat(CORPUS.expand(List.of("*.ssn")).names())
                .containsExactlyInAnyOrder("profile.ssn", "contacts.ssn");
        assertThat(CORPUS.expand(List.of("all_*")).names()).containsExactlyInAnyOrder("all_ids", "ssn");
        assertThat(CORPUS.expand(List.of("*")).names()).contains("ssn", "salary", "name.keyword",
                "profile.city", "contacts.kind");
        // A search term with a wildcard is no field of the index.
        assertThat(CORPUS.expand(List.of("jo*")).names()).isEmpty();
    }

    @Test
    void aNameTheMappingDoesNotListIsKeptAsWritten() {
        assertThat(CORPUS.expand(List.of("Name", "bool", "title^3")).names())
                .containsExactlyInAnyOrder("name", "bool", "title^3", "title");
    }

    @Test
    void aFieldAScriptComputesMayReadAnything() {
        var lineage = EsFieldLineage.of(EsJson.parse("{\"a\":{\"mappings\":{"
                + "\"runtime\":{\"masked_copy\":{\"type\":\"keyword\"}},"
                + "\"properties\":{\"name\":{\"type\":\"text\"}}}},"
                + "\"b\":{\"mappings\":{\"derived\":{\"other\":{\"type\":\"long\"}}}}}"));
        assertThat(lineage.expand(List.of("masked_copy")).unknown()).isTrue();
        assertThat(lineage.expand(List.of("OTHER")).unknown()).isTrue();
        assertThat(lineage.expand(List.of("mask*")).unknown()).isTrue();
        assertThat(lineage.expand(List.of("name", "na*")).unknown()).isFalse();
    }

    @Test
    void aPatternIntoAFieldWhoseKeysAreNotListedMayReadAnything() {
        var lineage = EsFieldLineage.of(EsJson.parse("{\"a\":{\"mappings\":{\"properties\":{"
                + "\"labels\":{\"type\":\"flattened\"},\"attrs\":{\"type\":\"flat_object\"},"
                + "\"name\":{\"type\":\"text\"}}}}}"));
        assertThat(lineage.expand(List.of("labels.*")).unknown()).isTrue();
        assertThat(lineage.expand(List.of("*.ssn")).unknown()).isTrue();
        assertThat(lineage.expand(List.of("att*")).unknown()).isTrue();
        assertThat(lineage.expand(List.of("na*")).unknown()).isFalse();
        // A key that is written out is compared with the masks as it stands.
        var named = lineage.expand(List.of("labels.ssn"));
        assertThat(named.unknown()).isFalse();
        assertThat(named.names()).containsExactly("labels.ssn");
    }

    @Test
    void severalIndicesAreReadTogetherAndAnOddResponseIsEmpty() {
        var lineage = EsFieldLineage.of(EsJson.parse("{"
                + "\"a\":{\"mappings\":{\"properties\":{\"x\":{\"type\":\"alias\",\"path\":\"ssn\"}}}},"
                + "\"b\":{\"mappings\":{\"properties\":{\"y\":{\"type\":\"keyword\",\"copy_to\":[\"x\",7]},"
                + "\"z\":{\"type\":\"alias\"}}}}}"));
        assertThat(lineage.expand(List.of("x")).names()).containsExactlyInAnyOrder("x", "ssn", "y");
        assertThat(lineage.expand(List.of("z")).names()).containsExactly("z");

        assertThat(EsFieldLineage.of(null).expand(List.of("x")).names()).containsExactly("x");
        assertThat(EsFieldLineage.of(EsJson.parse("[]")).expand(List.of("x*")).names()).isEmpty();
        assertThat(EsFieldLineage.of(EsJson.parse("{\"hits\":{\"hits\":[]},\"took\":1}"))
                .expand(List.of("x")).unknown()).isFalse();
    }

    @Test
    void matchesAWildcardTheWayTheServerDoes() {
        assertThat(EsFieldLineage.matches("ss*", "ssn")).isTrue();
        assertThat(EsFieldLineage.matches("*", "")).isTrue();
        assertThat(EsFieldLineage.matches("*.ssn", "profile.ssn")).isTrue();
        assertThat(EsFieldLineage.matches("s*n*", "ssn.raw")).isTrue();
        assertThat(EsFieldLineage.matches("ssn", "ssn")).isTrue();
        assertThat(EsFieldLineage.matches("ss*", "salary")).isFalse();
        assertThat(EsFieldLineage.matches("*.ssn", "ssn")).isFalse();
        assertThat(EsFieldLineage.matches("ssn", "ssn.raw")).isFalse();
        // Two patterns meet when some name matches both.
        assertThat(EsFieldLineage.matches("a*", "*b")).isTrue();
        assertThat(EsFieldLineage.matches("a*", "b*")).isFalse();
    }
}
