package com.bablsoft.accessflow.engine.elasticsearch;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EsScoreReadsTest {

    private static EsScoreReads reads(String query) {
        return EsScoreReads.of(EsJson.parse(query));
    }

    @Test
    void aQueryThatScoresEveryHitAlikeReadsNothing() {
        assertThat(EsScoreReads.of(null).nothing()).isTrue();
        assertThat(reads("{}").nothing()).isTrue();
        assertThat(reads("[]").nothing()).isTrue();
        assertThat(reads("{\"match_all\":{}}").nothing()).isTrue();
        assertThat(reads("{\"ids\":{\"values\":[\"ssn\"]}}").nothing()).isTrue();
    }

    @Test
    void collectsAFieldNamedAsAKeyOrAsAString() {
        assertThat(reads("{\"term\":{\"ssn\":\"x\"}}").names()).contains("ssn");
        assertThat(reads("{\"match\":{\"profile.ssn\":{\"query\":\"x\"}}}").names()).contains("profile.ssn");
        assertThat(reads("{\"exists\":{\"field\":\"ssn\"}}").names()).contains("ssn");
        assertThat(reads("{\"multi_match\":{\"query\":\"x\",\"fields\":[\"ss*^2\",\"name\"]}}").names())
                .contains("ss*^2", "name");
        assertThat(reads("{\"function_score\":{\"functions\":[{\"field_value_factor\":"
                + "{\"field\":\"salary\"}}]}}").names()).contains("salary");
        assertThat(reads("{\"function_score\":{\"gauss\":{\"salary\":{\"origin\":1,\"scale\":2}}}}").names())
                .contains("salary");
        assertThat(reads("{\"nested\":{\"path\":\"contacts\",\"query\":{\"term\":{\"contacts.ssn\":\"x\"}}}}")
                .names()).contains("contacts", "contacts.ssn");
        assertThat(reads("{\"dis_max\":{\"queries\":[{\"term\":{\"a\":1}},{\"term\":{\"b\":2}}]}}").names())
                .contains("a", "b");
        assertThat(reads("{\"rank_feature\":{\"field\":\"pagerank\"}}").names()).contains("pagerank");
        assertThat(reads("{\"term\":{\"ssn\":\"x\"}}").everyField()).isFalse();
    }

    @Test
    void aFilterContextIsNotRead() {
        assertThat(reads("{\"bool\":{\"filter\":[{\"term\":{\"ssn\":\"x\"}}]}}").names())
                .doesNotContain("ssn");
        assertThat(reads("{\"bool\":{\"must_not\":{\"term\":{\"ssn\":\"x\"}}}}").names())
                .doesNotContain("ssn");
        assertThat(reads("{\"constant_score\":{\"filter\":{\"term\":{\"ssn\":\"x\"}},\"boost\":2}}").names())
                .doesNotContain("ssn");
        var mixed = reads("{\"bool\":{\"must\":[{\"match\":{\"name\":\"a\"}}],"
                + "\"filter\":[{\"query_string\":{\"query\":\"ssn:1*\"}}],"
                + "\"should\":[{\"bool\":{\"must_not\":[{\"exists\":{\"field\":\"salary\"}}]}}]}}");
        assertThat(mixed.names()).contains("name").doesNotContain("ssn:1*", "salary");
        assertThat(mixed.everyField()).isFalse();
    }

    @Test
    void aFilterOutsideABoolOrConstantScoreIsReadInFull() {
        // function_score reads its functions' filters as filters, but nothing is assumed of a
        // clause this class does not know, nor of one spelled another way.
        assertThat(reads("{\"function_score\":{\"functions\":[{\"filter\":{\"term\":{\"ssn\":\"x\"}},"
                + "\"weight\":2}]}}").names()).contains("ssn");
        assertThat(reads("{\"BOOL\":{\"filter\":[{\"term\":{\"ssn\":\"x\"}}]}}").names()).contains("ssn");
        assertThat(reads("{\"bool\":{\"FILTER\":[{\"term\":{\"ssn\":\"x\"}}]}}").names()).contains("ssn");
        assertThat(reads("{\"bool\":{\"must\":[{\"bool\":{\"should\":[{\"term\":{\"ssn\":\"x\"}}]}}]}}")
                .names()).contains("ssn");
    }

    @Test
    void aClauseThatNamesNoFieldReadsEveryField() {
        assertThat(reads("{\"query_string\":{\"query\":\"ssn:1*\",\"fields\":[\"name\"]}}").everyField())
                .isTrue();
        assertThat(reads("{\"multi_match\":{\"query\":\"x\"}}").everyField()).isTrue();
        assertThat(reads("{\"multi_match\":{\"query\":\"x\",\"fields\":[]}}").everyField()).isTrue();
        assertThat(reads("{\"simple_query_string\":{\"query\":\"x\"}}").everyField()).isTrue();
        assertThat(reads("{\"more_like_this\":{\"like\":\"x\"}}").everyField()).isTrue();
        assertThat(reads("{\"bool\":{\"should\":[{\"Query_String\":{\"query\":\"x\"}}]}}").everyField())
                .isTrue();
        assertThat(reads("{\"simple_query_string\":{\"query\":\"x\",\"fields\":[\"name\"]}}").everyField())
                .isFalse();
        assertThat(reads("{\"more_like_this\":{\"like\":\"x\",\"fields\":[\"name\"]}}").everyField())
                .isFalse();
    }
}
