package com.bablsoft.accessflow.sqlreview.internal;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import net.sf.jsqlparser.statement.select.Select;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SqlStatementParserTest {

    private final SqlParserService parser = mock(SqlParserService.class);

    @Test
    void aSingleStatementCarriesTheProxyParsersTables() {
        var sql = "SELECT * FROM secret WHERE EXISTS (SELECT 1 FROM (SELECT 1) AS secret)";
        var contexts = SqlStatementParser.parse(new SqlParseResult(QueryType.SELECT, false, List.of(sql),
                Set.of("secret"), true, false), parser);

        assertThat(contexts).singleElement()
                .satisfies(c -> assertThat(c.referencedTables()).containsExactly("secret"));
        verifyNoInteractions(parser);
    }

    @Test
    void eachEnvelopeSliceCarriesItsOwnTables() {
        when(parser.parse("DELETE FROM a")).thenReturn(new SqlParseResult(QueryType.DELETE, false,
                List.of("DELETE FROM a"), Set.of("a"), false, false));
        when(parser.parse("DELETE FROM b")).thenThrow(new InvalidSqlException("bad"));

        var contexts = SqlStatementParser.parse(new SqlParseResult(QueryType.DELETE, true,
                List.of("DELETE FROM a", "DELETE FROM b"), Set.of("a", "b", "hidden")), parser);

        assertThat(contexts.get(0).referencedTables()).containsExactly("a");
        // A slice the proxy cannot re-read answers for every table of the batch.
        assertThat(contexts.get(1).referencedTables()).containsExactly("a", "b", "hidden");
    }

    @Test
    void singleStatementIsVerbatimWithKnownLines() {
        var contexts = SqlStatementParser.parse(new SqlParseResult(QueryType.SELECT, "SELECT a\nFROM t"), parser);
        assertThat(contexts).singleElement().satisfies(c -> {
            assertThat(c.statementIndex()).isZero();
            assertThat(c.transactional()).isFalse();
            assertThat(c.lineNumbersKnown()).isTrue();
            assertThat(c.statement()).isInstanceOf(Select.class);
        });
    }

    @Test
    void trailingSemicolonsAndCommentsReparseLikeTheProxyAccepted() {
        for (String sql : List.of("SELECT * FROM t;", "SELECT * FROM t ;  ", "-- c\nSELECT * FROM t",
                "/* c */ SELECT * FROM t; -- trailing", "SELECT * FROM t;\n")) {
            assertThat(SqlStatementParser.parse(new SqlParseResult(QueryType.SELECT, sql), parser)).as(sql).hasSize(1);
        }
    }

    @Test
    void envelopeSlicesAreIndexedTransactionalAndLineless() {
        when(parser.parse(anyString())).thenThrow(new InvalidSqlException("unread"));
        var contexts = SqlStatementParser.parse(new SqlParseResult(QueryType.INSERT, true,
                List.of("INSERT INTO t VALUES (1)", "UPDATE t SET a = 2"), Set.of("t")), parser);
        assertThat(contexts).hasSize(2);
        assertThat(contexts.get(1).statementIndex()).isEqualTo(1);
        assertThat(contexts).allSatisfy(c -> {
            assertThat(c.transactional()).isTrue();
            assertThat(c.lineNumbersKnown()).isFalse();
        });
    }

    @Test
    void unparseableSliceIsSkippedKeepingTheOthersIndices() {
        when(parser.parse(anyString())).thenThrow(new InvalidSqlException("unread"));
        var contexts = SqlStatementParser.parse(new SqlParseResult(QueryType.OTHER, true,
                List.of("DELETE FROM t", "THIS IS NOT SQL", "DELETE FROM u"), Set.of()), parser);
        assertThat(contexts).extracting(c -> c.statementIndex()).containsExactly(0, 2);
    }
}
