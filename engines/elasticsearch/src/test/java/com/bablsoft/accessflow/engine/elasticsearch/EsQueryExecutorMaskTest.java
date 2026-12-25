package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.engine.elasticsearch.EsMaskCorpus.Probe;
import com.bablsoft.accessflow.engine.elasticsearch.EsMaskCorpus.Score;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What a search sends and what of the answer it returns, under masks, against a server that
 * answers every request with every part a search response can have — each one carrying a stored
 * value under a name no mask matches.
 */
class EsQueryExecutorMaskTest {

    private static final UUID DS_ID = UUID.randomUUID();
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String SEARCH = "/" + EsMaskCorpus.INDEX + "/_search";
    private static final String MAPPING = "/" + EsMaskCorpus.INDEX + "/_mapping";

    private static final String RESPONSE = """
            {"took":1,"timed_out":false,
             "hits":{"total":{"value":1},"max_score":0.5,"hits":[{
               "_index":"people-mask","_id":"1","_score":0.5,
               "_source":{"name":"Ada Lovelace","ssn":"123-45-6789","salary":91234,
                          "profile":{"ssn":"111-22-3333","city":"London"},
                          "contacts":[{"ssn":"222-33-4444","kind":"spouse"}],
                          "profile.ssn":"777-88-9999"},
               "sort":["123-45-6789",91234],
               "fields":{"ssn":["123-45-6789"],"ssn.raw":["123-45-6789"],"salary":["91234"]},
               "highlight":{"ssn":["<em>123-45-6789</em>"]},
               "inner_hits":{"contacts":{"hits":{"hits":[{"_source":{"ssn":"222-33-4444"}}]}}},
               "matched_queries":["987-65-4321"],
               "_explanation":{"value":91234,"description":"field value function: salary"}}]},
             "aggregations":{"by":{"buckets":[{"key":"123-45-6789","doc_count":1,
                 "top":{"hits":{"hits":[{"_source":{"ssn":"555-66-7777"}}]}}}]},
               "pay":{"min":76543,"max":91234,"avg":87654}},
             "suggest":{"s":[{"text":"123","options":[{"text":"123-45-6789"}]}]},
             "profile":{"shards":[{"description":"ssn:123-45-6789"}]}}
            """;

    private final SearchClientManager clientManager = mock(SearchClientManager.class);
    private final SearchTransport transport = mock(SearchTransport.class);
    private final EsQueryExecutor executor = new EsQueryExecutor(clientManager,
            new EsQueryParser(TestMessages.keyEcho()),
            new EsRowSecurityApplier(TestMessages.keyEcho()), new EsResultMapper(),
            new EsExceptionTranslator(TestMessages.keyEcho()), Clock.systemUTC());
    private final DatasourceConnectionDescriptor descriptor = new DatasourceConnectionDescriptor(
            DS_ID, UUID.randomUUID(), DbType.ELASTICSEARCH, "localhost", 9200, null, "", "",
            SslMode.DISABLE, 10, 10000, false, null, false, null, "elasticsearch", null, null,
            null, null, true, null, null);

    static List<Probe> probes() {
        return EsMaskCorpus.probes();
    }

    static List<String> refused() {
        return EsMaskCorpus.refused();
    }

    @BeforeEach
    void serverAnswersEverything() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        when(transport.perform(eq("POST"), eq(SEARCH), anyMap(), any(), anyString())).thenReturn(RESPONSE);
        when(transport.perform(eq("GET"), eq(MAPPING), anyMap(), any(), anyString()))
                .thenReturn("{\"" + EsMaskCorpus.INDEX + "\":" + EsMaskCorpus.MAPPING + "}");
    }

    private SelectExecutionResult execute(String request, List<ColumnMaskDirective> masks,
                                          List<RowSecurityDirective> rls) {
        return (SelectExecutionResult) executor.execute(new QueryExecutionRequest(DS_ID, request,
                QueryType.SELECT, null, null, List.of(), masks, rls, false, null), descriptor, 100,
                TIMEOUT);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("probes")
    void sendsFiveKeysAndReturnsMetaFieldsAndSourceOnly(Probe probe) {
        var result = execute(probe.request(), EsMaskCorpus.MASKS, List.of());

        var body = ArgumentCaptor.forClass(String.class);
        verify(transport).perform(eq("POST"), eq(SEARCH), anyMap(), body.capture(), anyString());
        assertThat(EsJson.parse(body.getValue()).propertyNames())
                .isSubsetOf("query", "size", "from", "sort", "_source");

        var names = result.columns().stream().map(column -> column.name()).toList();
        assertThat(EsMaskCorpus.KNOWN_COLUMNS).containsAll(names);
        assertThat(EsMaskCorpus.HIDDEN).allSatisfy(
                part -> assertThat(String.valueOf(result.rows())).doesNotContain(part));
        var row = result.rows().get(0);
        assertThat(row.get(names.indexOf("ssn"))).isEqualTo("*******6789");
        assertThat(row.get(names.indexOf("profile.ssn"))).isEqualTo("*******9999");
        assertThat(row.get(names.indexOf("salary"))).isEqualTo("***");
        assertThat(row.get(names.indexOf("name"))).isEqualTo("Ada Lovelace");

        int score = names.indexOf("_score");
        switch (probe.score()) {
            case NO_COLUMN -> assertThat(score).isNegative();
            case RETURNED -> {
                assertThat(row.get(score)).isEqualTo(0.5);
                assertThat(result.columns().get(score).restricted()).isFalse();
            }
            case HIDDEN -> {
                assertThat(row.get(score)).isEqualTo("***");
                assertThat(result.columns().get(score).restricted()).isTrue();
                assertThat(result.appliedMaskingPolicyIds()).containsAll(probe.policies());
            }
        }
        if (probe.score() == Score.NO_COLUMN) {
            verify(transport, never()).perform(eq("GET"), eq(MAPPING), anyMap(), any(), anyString());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("probes")
    void aRequestWithoutMasksIsAnsweredAsBefore(Probe probe) {
        var result = execute(probe.request(), List.of(), List.of());
        var names = result.columns().stream().map(column -> column.name()).toList();
        assertThat(result.rows().get(0).get(names.indexOf("ssn"))).isEqualTo("123-45-6789");
        if (probe.score() != Score.NO_COLUMN) {
            assertThat(result.rows().get(0).get(names.indexOf("_score"))).isEqualTo(0.5);
        }
        assertThat(result.columns()).allSatisfy(column -> assertThat(column.restricted()).isFalse());
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
        verify(transport, never()).perform(eq("GET"), eq(MAPPING), anyMap(), any(), anyString());
    }

    @ParameterizedTest
    @MethodSource("refused")
    void refusesAScriptedOrUnreadableRequestBeforeItIsSent(String request) {
        assertThatThrownBy(() -> execute(request, EsMaskCorpus.MASKS, List.of()))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.elasticsearch.forbidden_construct");
        verifyNoInteractions(transport);
    }

    @Test
    void theRowSecurityFilterAddsNothingToTheScoreItWraps() {
        // The policy filters on a masked field; the submitted query scores by an unmasked one.
        var masks = List.of(new ColumnMaskDirective("tenant", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID()));
        var policy = new RowSecurityDirective(UUID.randomUUID(), EsMaskCorpus.INDEX, "tenant",
                RowSecurityOperator.EQUALS, List.of("acme"));
        when(transport.perform(eq("GET"), eq("/_resolve/index/" + EsMaskCorpus.INDEX), anyMap(), any(),
                anyString())).thenReturn("{\"indices\":[{\"name\":\"" + EsMaskCorpus.INDEX
                + "\"}],\"aliases\":[],\"data_streams\":[]}");
        var result = execute(EsMaskCorpus.search("\"query\":{\"match\":{\"name\":\"ada\"}}"), masks,
                List.of(policy));
        var names = result.columns().stream().map(column -> column.name()).toList();
        assertThat(result.rows().get(0).get(names.indexOf("_score"))).isEqualTo(0.5);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(policy.policyId());

        var body = ArgumentCaptor.forClass(String.class);
        verify(transport).perform(eq("POST"), eq(SEARCH), anyMap(), body.capture(), anyString());
        assertThat(EsJson.parse(body.getValue()).path("query").path("bool").path("filter").get(0)
                .path("term").path("tenant").asString()).isEqualTo("acme");
    }

    @Test
    void asksForTheMappingOncePerScoredSearchThatNamesAField() {
        execute(EsMaskCorpus.search(""), EsMaskCorpus.MASKS, List.of());
        execute("{\"get\":\"" + EsMaskCorpus.INDEX + "\",\"id\":\"1\"}", EsMaskCorpus.MASKS, List.of());
        execute(EsMaskCorpus.search("\"query\":{\"query_string\":{\"query\":\"x\"}}"),
                EsMaskCorpus.MASKS, List.of());
        verify(transport, never()).perform(eq("GET"), eq(MAPPING), anyMap(), any(), anyString());

        execute(EsMaskCorpus.search("\"query\":{\"match\":{\"name\":\"ada\"}}"), EsMaskCorpus.MASKS,
                List.of());
        verify(transport, times(1)).perform(eq("GET"), eq(MAPPING), anyMap(), any(), anyString());
    }

    @Test
    void hidesTheScoreWhenTheMappingCannotBeRead() {
        when(transport.perform(eq("GET"), eq(MAPPING), anyMap(), any(), anyString()))
                .thenThrow(new SearchTransportException(403, "{\"status\":403}", false, null));
        var result = execute(EsMaskCorpus.search("\"query\":{\"match\":{\"name\":\"ada\"}}"),
                EsMaskCorpus.MASKS, List.of());
        var names = result.columns().stream().map(column -> column.name()).toList();
        assertThat(result.rows().get(0).get(names.indexOf("_score"))).isEqualTo("***");
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(EsMaskCorpus.SSN_POLICY, EsMaskCorpus.SALARY_POLICY);
    }

    @Test
    void aSampleSendsNoQueryAndMasksBySourcePath() {
        var result = executor.sampleTable(new SampleTableRequest(DS_ID, null, EsMaskCorpus.INDEX,
                List.of("salary"), List.of(EsMaskCorpus.MASKS.get(0)), List.of(), null, null),
                descriptor, 100, TIMEOUT);
        var names = result.columns().stream().map(column -> column.name()).toList();
        assertThat(result.rows().get(0).get(names.indexOf("ssn"))).isEqualTo("*******6789");
        assertThat(result.rows().get(0).get(names.indexOf("salary"))).isEqualTo("***");
        assertThat(result.rows().get(0).get(names.indexOf("_score"))).isEqualTo(0.5);
        assertThat(EsMaskCorpus.HIDDEN).allSatisfy(
                part -> assertThat(String.valueOf(result.rows())).doesNotContain(part));
        assertThat(result.appliedMaskingPolicyIds()).isEqualTo(Set.of(EsMaskCorpus.SSN_POLICY));
        verify(transport, never()).perform(eq("GET"), eq(MAPPING), anyMap(), any(), anyString());
    }

    @Test
    void aCountReturnsANumberOfDocumentsAndNothingOfAField() {
        when(transport.perform(eq("POST"), eq("/" + EsMaskCorpus.INDEX + "/_count"), anyMap(), any(),
                anyString())).thenReturn("{\"count\":2}");
        var result = execute("{\"count\":\"" + EsMaskCorpus.INDEX
                + "\",\"query\":{\"range\":{\"salary\":{\"gte\":80000}}}}", EsMaskCorpus.MASKS, List.of());
        assertThat(result.rows()).containsExactly(List.of(2L));
        assertThat(result.columns().get(0).restricted()).isFalse();
    }
}
