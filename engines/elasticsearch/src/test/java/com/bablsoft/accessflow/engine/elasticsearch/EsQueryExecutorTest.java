package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the executor's governed affected-row preflight (AF-624): the by-query mutations
 * are counted via a non-mutating {@code _count} of the row-security-wrapped query; every other
 * operation and every shape/parse failure degrades to {@code unsupported} without throwing.
 * Transport-level tests mock the {@link SearchClientManager} / {@link SearchTransport} seam, the
 * convention of the engine's other Spring-free unit tests.
 */
class EsQueryExecutorTest {

    private static final UUID DS_ID = UUID.randomUUID();
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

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

    private static QueryExecutionRequest request(String sql, QueryType type,
                                                 List<RowSecurityDirective> rls) {
        return new QueryExecutionRequest(DS_ID, sql, type, null, null, List.of(), List.of(), rls,
                false, null);
    }

    private void givenTransportReturns(String response) {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        when(transport.perform(anyString(), anyString(), anyMap(), any(), anyString()))
                .thenReturn(response);
    }

    /** Stubs the alias / data-stream lookup that precedes row security. */
    private void givenTargetResolvesTo(String target, String response) {
        when(transport.perform(eq("GET"), eq("/_resolve/index/" + target), anyMap(), any(),
                anyString())).thenReturn(response);
    }

    private static String anIndexNamed(String name) {
        return "{\"indices\":[{\"name\":\"" + name + "\",\"attributes\":[\"open\"]}],"
                + "\"aliases\":[],\"data_streams\":[]}";
    }

    private static RowSecurityDirective tenantPolicyOn(String index) {
        return new RowSecurityDirective(UUID.randomUUID(), index, "tenant",
                RowSecurityOperator.EQUALS, List.of("acme"));
    }

    private JsonNode sentQuery(String path) {
        var body = ArgumentCaptor.forClass(String.class);
        verify(transport).perform(eq("POST"), eq(path), anyMap(), body.capture(), anyString());
        return EsJson.parse(body.getValue()).path("query");
    }

    @Test
    void appliesAPolicyOnTheIndexBehindAnAlias() {
        givenTransportReturns("{\"count\":1}");
        givenTargetResolvesTo("people", "{\"indices\":[],\"aliases\":[{\"name\":\"people\","
                + "\"indices\":[\"badges\",\"salaries\"]}],\"data_streams\":[]}");
        var result = executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"people\"}", QueryType.DELETE,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isTrue();
        assertThat(sentQuery("/people/_count").path("bool").path("filter").get(0).path("term")
                .path("tenant").asString()).isEqualTo("acme");
    }

    @Test
    void appliesAPolicyOnTheBackingIndexOfADataStream() {
        givenTransportReturns("{\"count\":1}");
        givenTargetResolvesTo("events", "{\"indices\":[],\"aliases\":[],\"data_streams\":["
                + "{\"name\":\"events\",\"backing_indices\":[\".ds-events-2026.12.25-000001\"],"
                + "\"timestamp_field\":\"@timestamp\"}]}");
        executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"events\"}", QueryType.DELETE,
                        List.of(tenantPolicyOn(".ds-events-2026.12.25-000001"))),
                descriptor, TIMEOUT);
        assertThat(sentQuery("/events/_count").path("bool").path("filter").size()).isEqualTo(1);
    }

    @Test
    void appliesAPolicyKeyedToAnAliasOrDataStreamOfTheTargetIndex() {
        givenTransportReturns("{\"count\":1}");
        givenTargetResolvesTo("salaries", "{\"indices\":[{\"name\":\"salaries\","
                + "\"aliases\":[\"people\"],\"data_stream\":\"payroll\"}],"
                + "\"aliases\":[],\"data_streams\":[]}");
        executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"salaries\"}", QueryType.DELETE,
                        List.of(tenantPolicyOn("people"), tenantPolicyOn("payroll"))),
                descriptor, TIMEOUT);
        assertThat(sentQuery("/salaries/_count").path("bool").path("filter").size()).isEqualTo(2);
    }

    @Test
    void refusesATargetThatExistsButTheResolveAnswerDoesNotName() {
        givenTransportReturns("{\"count\":1}");
        givenTargetResolvesTo("people",
                "{\"indices\":[],\"aliases\":[],\"data_streams\":[]}");
        when(transport.perform(eq("GET"), eq("/people/_alias"), anyMap(), any(), anyString()))
                .thenReturn("{\"salaries\":{\"aliases\":{\"people\":{}}}}");
        var result = executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"people\"}", QueryType.DELETE,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).contains("error.row_security_subselect_unsupported");
        verify(transport, never()).perform(eq("POST"), anyString(), anyMap(), any(), anyString());

        assertThatThrownBy(() -> executor.execute(
                request("{\"search\":\"people\"}", QueryType.SELECT,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, 100, TIMEOUT))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void matchesByNameOnlyWhenTheTargetDoesNotExistYet() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        when(transport.perform(eq("GET"), eq("/_resolve/index/fresh"), anyMap(), any(), anyString()))
                .thenThrow(new SearchTransportException(404, "{\"status\":404}", false, null));
        when(transport.perform(eq("POST"), eq("/fresh/_doc"), anyMap(), any(), anyString()))
                .thenReturn("{\"result\":\"created\"}");
        var result = executor.execute(
                request("{\"index\":\"fresh\",\"document\":{\"a\":1}}", QueryType.INSERT,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, 100, TIMEOUT);
        assertThat(result).isInstanceOf(UpdateExecutionResult.class);

        assertThatThrownBy(() -> executor.execute(
                request("{\"index\":\"fresh\",\"document\":{\"a\":1}}", QueryType.INSERT,
                        List.of(tenantPolicyOn("fresh"))),
                descriptor, 100, TIMEOUT))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void matchesByNameOnlyWhenAnEmptyAnswerIsConfirmedByASecondRequest() {
        // OpenSearch: an unknown name resolves to three empty lists, not to a 404.
        when(clientManager.transport(descriptor)).thenReturn(transport);
        givenTargetResolvesTo("fresh", "{\"indices\":[],\"aliases\":[],\"data_streams\":[]}");
        when(transport.perform(eq("GET"), eq("/fresh/_alias"), anyMap(), any(), anyString()))
                .thenThrow(new SearchTransportException(404, "{\"status\":404}", false, null));
        when(transport.perform(eq("POST"), eq("/fresh/_doc"), anyMap(), any(), anyString()))
                .thenReturn("{\"result\":\"created\"}");
        var result = executor.execute(
                request("{\"index\":\"fresh\",\"document\":{\"a\":1}}", QueryType.INSERT,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, 100, TIMEOUT);
        assertThat(result).isInstanceOf(UpdateExecutionResult.class);
    }

    @Test
    void failsTheQueryWhenTheSecondRequestFails() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        givenTargetResolvesTo("people", "{\"indices\":[],\"aliases\":[],\"data_streams\":[]}");
        when(transport.perform(eq("GET"), eq("/people/_alias"), anyMap(), any(), anyString()))
                .thenThrow(new SearchTransportException(403, "{\"status\":403}", false, null));
        assertThatThrownBy(() -> executor.execute(
                request("{\"search\":\"people\"}", QueryType.SELECT,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, 100, TIMEOUT))
                .isInstanceOf(QueryExecutionFailedException.class);
    }

    @Test
    void failsTheQueryWhenTheTargetCannotBeResolved() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        when(transport.perform(eq("GET"), eq("/_resolve/index/people"), anyMap(), any(), anyString()))
                .thenThrow(new SearchTransportException(403, "{\"status\":403}", false, null));
        var rls = List.of(tenantPolicyOn("salaries"));
        assertThatThrownBy(() -> executor.execute(
                request("{\"search\":\"people\"}", QueryType.SELECT, rls), descriptor, 100, TIMEOUT))
                .isInstanceOf(QueryExecutionFailedException.class);
        assertThatThrownBy(() -> executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"people\"}", QueryType.DELETE, rls),
                descriptor, TIMEOUT))
                .isInstanceOf(QueryExecutionFailedException.class);
        assertThatThrownBy(() -> executor.dryRun("elasticsearch",
                request("{\"search\":\"people\"}", QueryType.SELECT, rls), descriptor, TIMEOUT))
                .isInstanceOf(QueryExecutionFailedException.class);
        verify(transport, never()).perform(eq("POST"), anyString(), anyMap(), any(), anyString());
    }

    @Test
    void doesNotResolveTheTargetWithoutADirective() {
        givenTransportReturns("{\"count\":4}");
        executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"people\"}", QueryType.DELETE, List.of()),
                descriptor, TIMEOUT);
        verify(transport, never()).perform(eq("GET"), anyString(), anyMap(), any(), anyString());
    }

    @Test
    void refusesAPatternTheClusterExpandsToAnAliasOfAPoliciedIndex() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        givenTargetResolvesTo("peop*", "{\"indices\":[],\"aliases\":[{\"name\":\"people\","
                + "\"indices\":[\"badges\",\"salaries\"]}],\"data_streams\":[]}");
        assertThatThrownBy(() -> executor.execute(
                request("{\"search\":\"peop*\"}", QueryType.SELECT,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, 100, TIMEOUT))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_search_pattern_unsupported");
        verify(transport, never()).perform(eq("POST"), anyString(), anyMap(), any(), anyString());
    }

    @Test
    void refusesAPatternTheClusterExpandsToADataStreamOrAnIndexUnderAPoliciedAlias() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        givenTargetResolvesTo("ev*", "{\"indices\":[{\"name\":\"evidence\","
                + "\"aliases\":[\"cases\"]}],\"aliases\":[],\"data_streams\":["
                + "{\"name\":\"events\",\"backing_indices\":[\".ds-events-000001\"]}]}");
        for (var policied : List.of("cases", ".ds-events-000001", "events")) {
            assertThatThrownBy(() -> executor.execute(
                    request("{\"count\":\"ev*\"}", QueryType.SELECT,
                            List.of(tenantPolicyOn(policied))),
                    descriptor, 100, TIMEOUT))
                    .as(policied)
                    .isInstanceOf(UnrewritableRowSecurityException.class);
        }
        verify(transport, never()).perform(eq("POST"), anyString(), anyMap(), any(), anyString());
    }

    @Test
    void runsAPatternUnfilteredWhenNothingItExpandsToIsPolicied() {
        givenTransportReturns("{\"count\":4}");
        givenTargetResolvesTo("logs-*", "{\"indices\":[{\"name\":\"logs-1\"},"
                + "{\"name\":\"logs-2\",\"aliases\":[\"logs-current\"]}],"
                + "\"aliases\":[],\"data_streams\":[]}");
        var result = executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"logs-*\"}", QueryType.DELETE,
                        List.of(tenantPolicyOn("salaries"))),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isTrue();
        assertThat(sentQuery("/logs-*/_count").has("bool")).isFalse();
    }

    @Test
    void refusesAPatternTargetUnderRowSecurityWithoutCallingTheCluster() {
        var rls = List.of(tenantPolicyOn("salaries"));
        assertThatThrownBy(() -> executor.execute(
                request("{\"search\":\"salarie*\"}", QueryType.SELECT, rls), descriptor, 100,
                TIMEOUT))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> executor.dryRun("elasticsearch",
                request("{\"delete_by_query\":\"salarie*\"}", QueryType.DELETE, rls), descriptor,
                TIMEOUT))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        verifyNoInteractions(transport);
    }

    @Test
    void countsDeleteByQueryViaNonMutatingCount() {
        givenTransportReturns("{\"count\":2}");
        var result = executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"logs\",\"query\":{\"term\":{\"tenant\":\"acme\"}}}",
                        QueryType.DELETE, List.of()),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isTrue();
        assertThat(result.engineId()).isEqualTo("elasticsearch");
        assertThat(result.affectedRows()).isEqualTo(2L);
        assertThat(result.duration()).isNotNull();
        var body = ArgumentCaptor.forClass(String.class);
        verify(transport).perform(eq("POST"), eq("/logs/_count"), eq(Map.of()), body.capture(),
                eq("application/json"));
        assertThat(EsJson.parse(body.getValue()).path("query").path("term").path("tenant").asString())
                .isEqualTo("acme");
    }

    @Test
    void countsUpdateByQueryDefaultingToMatchAllWhenQueryAbsent() {
        givenTransportReturns("{\"count\":3}");
        var result = executor.countAffectedRows("elasticsearch",
                request("{\"update_by_query\":\"logs\"}", QueryType.UPDATE, List.of()),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(3L);
        var body = ArgumentCaptor.forClass(String.class);
        verify(transport).perform(eq("POST"), eq("/logs/_count"), eq(Map.of()), body.capture(),
                eq("application/json"));
        assertThat(EsJson.parse(body.getValue()).path("query").has("match_all")).isTrue();
    }

    @Test
    void wrapsRowSecurityDirectivesInBoolFilterAroundTheUserQuery() {
        givenTransportReturns("{\"count\":1}");
        givenTargetResolvesTo("logs", anIndexNamed("logs"));
        var directive = new RowSecurityDirective(UUID.randomUUID(), "logs", "tenant",
                RowSecurityOperator.EQUALS, List.of("acme"));
        var result = executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"logs\",\"query\":{\"term\":{\"level\":\"debug\"}}}",
                        QueryType.DELETE, List.of(directive)),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(1L);
        var body = ArgumentCaptor.forClass(String.class);
        verify(transport).perform(eq("POST"), eq("/logs/_count"), eq(Map.of()), body.capture(),
                eq("application/json"));
        var query = EsJson.parse(body.getValue()).path("query");
        assertThat(query.path("bool").path("must").get(0).path("term").path("level").asString())
                .isEqualTo("debug");
        assertThat(query.path("bool").path("filter").get(0).path("term").path("tenant").asString())
                .isEqualTo("acme");
    }

    @Test
    void emptyDirectiveValuesFailClosedToAMatchNothingCount() {
        givenTransportReturns("{\"count\":0}");
        givenTargetResolvesTo("logs", anIndexNamed("logs"));
        var directive = new RowSecurityDirective(UUID.randomUUID(), "logs", "tenant",
                RowSecurityOperator.IN, List.of());
        var result = executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"logs\"}", QueryType.DELETE, List.of(directive)),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isZero();
        var body = ArgumentCaptor.forClass(String.class);
        verify(transport).perform(eq("POST"), eq("/logs/_count"), eq(Map.of()), body.capture(),
                eq("application/json"));
        assertThat(body.getValue()).contains("must_not");
    }

    @Test
    void nonMutatingOperationsAreUnsupportedWithoutTouchingTheTransport() {
        for (var sql : List.of(
                "{\"search\":\"logs\"}",
                "{\"count\":\"logs\"}",
                "{\"index\":\"logs\",\"document\":{\"a\":1}}",
                "{\"bulk\":\"logs\",\"operations\":[{\"document\":{\"a\":1}}]}",
                "{\"create_index\":\"logs\"}",
                "{\"delete_index\":\"logs\"}")) {
            var result = executor.countAffectedRows("elasticsearch",
                    request(sql, QueryType.SELECT, List.of()), descriptor, TIMEOUT);
            assertThat(result.supported()).as(sql).isFalse();
            assertThat(result.engineId()).isEqualTo("elasticsearch");
        }
        verifyNoInteractions(clientManager);
    }

    @Test
    void parseFailureIsUnsupportedNotThrown() {
        var result = executor.countAffectedRows("elasticsearch",
                request("not json at all", QueryType.DELETE, List.of()), descriptor, TIMEOUT);
        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isNotBlank();
        verifyNoInteractions(clientManager);
    }

    @Test
    void stampsTheOpenSearchEngineIdWhenAsked() {
        givenTransportReturns("{\"count\":5}");
        var result = executor.countAffectedRows("opensearch",
                request("{\"delete_by_query\":\"logs\"}", QueryType.DELETE, List.of()),
                descriptor, TIMEOUT);
        assertThat(result.supported()).isTrue();
        assertThat(result.engineId()).isEqualTo("opensearch");
        assertThat(result.affectedRows()).isEqualTo(5L);
    }

    @Test
    void transportFailurePropagatesAsTranslatedExecutionException() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        when(transport.perform(anyString(), anyString(), anyMap(), any(), anyString()))
                .thenThrow(new SearchTransportException(500, "boom", false, null));
        assertThatThrownBy(() -> executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"logs\"}", QueryType.DELETE, List.of()),
                descriptor, TIMEOUT))
                .isInstanceOf(QueryExecutionFailedException.class);
    }

    @Test
    void transportTimeoutPropagatesAsTimeoutException() {
        when(clientManager.transport(descriptor)).thenReturn(transport);
        when(transport.perform(anyString(), anyString(), anyMap(), any(), anyString()))
                .thenThrow(new SearchTransportException(0, null, true, null));
        assertThatThrownBy(() -> executor.countAffectedRows("elasticsearch",
                request("{\"delete_by_query\":\"logs\"}", QueryType.DELETE, List.of()),
                descriptor, TIMEOUT))
                .isInstanceOf(QueryExecutionTimeoutException.class);
    }
}
