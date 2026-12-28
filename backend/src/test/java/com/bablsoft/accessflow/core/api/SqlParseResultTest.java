package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlParseResultTest {

    @Test
    void aResultWithoutStatementTypesIsReadAsItsOneType() {
        assertThat(new SqlParseResult(QueryType.SELECT, "SELECT 1").statementTypes())
                .containsExactly(QueryType.SELECT);
        assertThat(new SqlParseResult(QueryType.DELETE, false, List.of("DELETE FROM t"),
                Set.of("t"), false, false, Set.of(), true, Set.of(), true).statementTypes())
                .containsExactly(QueryType.DELETE);
    }

    @Test
    void theStatementTypesAlwaysHoldTheRepresentativeType() {
        var batch = new SqlParseResult(QueryType.INSERT, true,
                List.of("INSERT INTO a (id) VALUES (1)", "DELETE FROM b"), Set.of("a", "b"),
                false, false, Set.of(), true, Set.of(), true, Set.of(QueryType.DELETE));

        assertThat(batch.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.DELETE);
    }

    @Test
    void theStatementTypesCannotBeChangedAfterwards() {
        var result = new SqlParseResult(QueryType.INSERT, "INSERT INTO a (id) VALUES (1)");

        assertThatThrownBy(() -> result.statementTypes().add(QueryType.DELETE))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aResultNeedsAtLeastOneStatement() {
        assertThatThrownBy(() -> new SqlParseResult(QueryType.SELECT, false, List.of(), Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSetHoldingTheMarkerReachesDataTheStatementDoesNotName() {
        assertThat(SqlParseResult.reachesUnnamedData(Set.of("orders", SqlParseResult.UNNAMED_TABLE)))
                .isTrue();
        assertThat(SqlParseResult.reachesUnnamedData(List.of("orders", "public.users"))).isFalse();
        assertThat(SqlParseResult.reachesUnnamedData(List.of())).isFalse();
        assertThat(SqlParseResult.reachesUnnamedData(null)).isFalse();
    }
}
