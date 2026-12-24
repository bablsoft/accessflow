package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.proxy.api.DataChangePolicy;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataChangeCaptureFactoryTest {

    @Mock DataChangeRecorder recorder;
    @Mock MessageSource messageSource;
    @InjectMocks DataChangeCaptureFactory factory;

    private Optional<DataChangeCapture> open(QueryExecutionRequest request) {
        return factory.open(request, DbType.POSTGRESQL, 30, 1_000);
    }

    private static QueryExecutionRequest request(QueryType type, String... statements) {
        return new QueryExecutionRequest(UUID.randomUUID(), String.join(";", statements), type, null, null,
                List.of(), List.of(), List.of(), statements.length > 1, List.of(statements), List.of())
                .withDataChangeOrigin(new DataChangeOrigin(UUID.randomUUID(),
                        DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()), List.of());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            UPDATE | UPDATE t SET a = 1                                          | true
            DELETE | DELETE FROM t                                               | true
            INSERT | INSERT INTO t VALUES (1)                                    | false
            INSERT | ;INSERT INTO t VALUES (1)                                   | false
            INSERT | INSERT INTO t VALUES (1) ON CONFLICT (a) DO UPDATE SET a = 1 | true
            OTHER  | REPLACE INTO t VALUES (1)                                   | true
            OTHER  | EXPLAIN ANALYZE DELETE FROM t                               | true
            OTHER  | EXPLAIN ANALYZE SELECT 1                                    | false
            OTHER  | GRANT SELECT ON t TO u                                      | false
            DDL    | DROP TABLE t                                                | false
            SELECT | SELECT 1                                                    | false
            """)
    void opensForAStatementThatCanChangeExistingRows(QueryType type, String sql, boolean opened) {
        lenient().when(recorder.policyFor(any())).thenReturn(Optional.of(new DataChangePolicy(10, true)));

        assertThat(open(request(type, sql)).isPresent()).isEqualTo(opened);
    }

    @Test
    void opensForABatchWhateverItStartsWith() {
        when(recorder.policyFor(any())).thenReturn(Optional.of(new DataChangePolicy(10, true)));

        assertThat(open(request(QueryType.INSERT, "INSERT INTO t VALUES (1)", "DELETE FROM t"))).isPresent();
    }

    @Test
    void staysClosedWithoutAnOriginOrAPolicy() {
        var request = request(QueryType.DELETE, "DELETE FROM t");
        assertThat(open(request.withDataChangeOrigin(null, List.of()))).isEmpty();
        verifyNoInteractions(recorder);

        when(recorder.policyFor(any())).thenReturn(Optional.empty());
        assertThat(open(request)).isEmpty();
        assertThat(open(request(QueryType.OTHER, "text no parser reads"))).isEmpty();
    }
}
