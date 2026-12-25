package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.elasticsearch.EsMaskCorpus.Probe;
import com.bablsoft.accessflow.engine.elasticsearch.EsMaskCorpus.Score;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class EsScoreMaskTest {

    private static final JsonNode MAPPING = EsJson.parse(
            "{\"" + EsMaskCorpus.INDEX + "\":" + EsMaskCorpus.MAPPING + "}");
    private static final EsMaskMatcher MATCHER = new EsMaskMatcher(List.of(), EsMaskCorpus.MASKS);

    private final EsQueryParser parser = new EsQueryParser(TestMessages.keyEcho());

    static List<Probe> scoredProbes() {
        return EsMaskCorpus.probes().stream().filter(probe -> probe.score() != Score.NO_COLUMN).toList();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scoredProbes")
    void decidesEveryCorpusRequestAsItsOutcomeSays(Probe probe) {
        var decision = EsScoreMask.of(parser.parseCommand(probe.request()).query(), MATCHER,
                () -> MAPPING);
        if (probe.score() == Score.RETURNED) {
            assertThat(decision).isNull();
        } else {
            assertThat(decision).isNotNull();
            assertThat(decision.policyIds()).containsExactlyInAnyOrderElementsOf(probe.policies());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scoredProbes")
    void decidesNothingWhenNoFieldIsMasked(Probe probe) {
        Supplier<JsonNode> never = () -> {
            throw new AssertionError("the mapping is not needed without a mask");
        };
        assertThat(EsScoreMask.of(parser.parseCommand(probe.request()).query(),
                new EsMaskMatcher(List.of(), List.of()), never)).isNull();
    }

    @Test
    void theMappingIsFetchedOnlyWhenAScoringClauseNamesAField() {
        var fetched = new AtomicInteger();
        Supplier<JsonNode> counting = () -> {
            fetched.incrementAndGet();
            return MAPPING;
        };
        EsScoreMask.of(null, MATCHER, counting);
        EsScoreMask.of(EsJson.parse("{\"match_all\":{}}"), MATCHER, counting);
        EsScoreMask.of(EsJson.parse("{\"ids\":{\"values\":[\"1\"]}}"), MATCHER, counting);
        EsScoreMask.of(EsJson.parse("{\"query_string\":{\"query\":\"x\"}}"), MATCHER, counting);
        assertThat(fetched).hasValue(0);
        EsScoreMask.of(EsJson.parse("{\"match\":{\"name\":\"ada\"}}"), MATCHER, counting);
        assertThat(fetched).hasValue(1);
    }

    @Test
    void withoutTheMappingANameMayBeAnAliasSoTheScoreIsHidden() {
        Supplier<JsonNode> failing = () -> {
            throw new SearchTransportException(403, "{}", false, null);
        };
        Supplier<JsonNode> unreadable = () -> EsJson.parse("{not json");
        var query = EsJson.parse("{\"match\":{\"name\":\"ada\"}}");
        assertThat(EsScoreMask.of(query, MATCHER, failing).policyIds())
                .containsExactlyInAnyOrder(EsMaskCorpus.SSN_POLICY, EsMaskCorpus.SALARY_POLICY);
        assertThat(EsScoreMask.of(query, MATCHER, unreadable).policyIds())
                .containsExactlyInAnyOrder(EsMaskCorpus.SSN_POLICY, EsMaskCorpus.SALARY_POLICY);
    }

    @Test
    void aFieldAScriptComputesHidesTheScore() {
        var mapping = EsJson.parse("{\"i\":{\"mappings\":{\"runtime\":{\"derived_pay\":{\"type\":\"long\"}}}}}");
        var query = EsJson.parse("{\"range\":{\"derived_pay\":{\"gte\":1}}}");
        assertThat(EsScoreMask.of(query, MATCHER, () -> mapping).policyIds())
                .containsExactlyInAnyOrder(EsMaskCorpus.SSN_POLICY, EsMaskCorpus.SALARY_POLICY);
    }

    @Test
    void aRestrictedEntryHidesTheScoreWithoutAPolicyToReport() {
        var matcher = new EsMaskMatcher(List.of("people.salary"), List.of());
        var decision = EsScoreMask.of(EsJson.parse("{\"range\":{\"pay\":{\"gte\":1}}}"), matcher,
                () -> MAPPING);
        assertThat(decision).isNotNull();
        assertThat(decision.policyIds()).isEmpty();
    }

    @Test
    void aMaskOnAnotherIndexHidesTheScoreAsItMasksTheField() {
        var matcher = new EsMaskMatcher(List.of(), List.of(new ColumnMaskDirective("payroll.salary",
                MaskingStrategy.FULL, Map.of(), EsMaskCorpus.SALARY_POLICY)));
        assertThat(matcher.maskForPath("salary")).isNotNull();
        for (var field : List.of("salary", "pay", "salary_copy")) {
            var query = EsJson.parse("{\"function_score\":{\"field_value_factor\":{\"field\":\"" + field
                    + "\"}}}");
            assertThat(EsScoreMask.of(query, matcher, () -> MAPPING).policyIds()).as(field)
                    .containsExactly(EsMaskCorpus.SALARY_POLICY);
        }
    }
}
