package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryExecutionRequestTest {

    private final UUID datasourceId = UUID.randomUUID();

    @Test
    void allFieldsSetIsAccepted() {
        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, 100, Duration.ofSeconds(5));

        assertThat(request.datasourceId()).isEqualTo(datasourceId);
        assertThat(request.sql()).isEqualTo("SELECT 1");
        assertThat(request.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(request.maxRowsOverride()).isEqualTo(100);
        assertThat(request.statementTimeoutOverride()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void nullableOverridesAreAllowed() {
        var request = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null);

        assertThat(request.maxRowsOverride()).isNull();
        assertThat(request.statementTimeoutOverride()).isNull();
    }

    @Test
    void columnMasksDefaultToEmptyAcrossConstructors() {
        var basic = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT, null, null);
        assertThat(basic.columnMasks()).isEmpty();

        var withRestricted = new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null, java.util.List.of("public.t.c"));
        assertThat(withRestricted.columnMasks()).isEmpty();
        assertThat(withRestricted.restrictedColumns()).containsExactly("public.t.c");

        var transactional = new QueryExecutionRequest(datasourceId, "UPDATE t SET v=1",
                QueryType.UPDATE, null, null, java.util.List.of(), true,
                java.util.List.of("UPDATE t SET v=1"));
        assertThat(transactional.columnMasks()).isEmpty();
    }

    @Test
    void columnMasksAreRetainedAndCopied() {
        var directive = new ColumnMaskDirective("public.t.c",
                com.bablsoft.accessflow.core.api.MaskingStrategy.HASH, java.util.Map.of(),
                UUID.randomUUID());
        var request = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT,
                null, null, java.util.List.of(), java.util.List.of(directive), java.util.List.of(),
                false, null);

        assertThat(request.columnMasks()).containsExactly(directive);
    }

    @Test
    void rowSecurityPredicatesDefaultEmptyAndAreRetained() {
        var basic = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT, null, null);
        assertThat(basic.rowSecurityPredicates()).isEmpty();

        var directive = new RowSecurityDirective(UUID.randomUUID(), "public.t", "region",
                com.bablsoft.accessflow.core.api.RowSecurityOperator.EQUALS,
                java.util.List.of("EU"));
        var request = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT,
                null, null, java.util.List.of(), java.util.List.of(), java.util.List.of(directive),
                false, null);
        assertThat(request.rowSecurityPredicates()).containsExactly(directive);
    }

    @Test
    void nullDatasourceIdIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(null, "SELECT 1",
                QueryType.SELECT, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("datasourceId");
    }

    @Test
    void nullQueryTypeIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, "SELECT 1",
                null, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("queryType");
    }

    @Test
    void nullSqlIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, null,
                QueryType.SELECT, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sql must not be blank");
    }

    @Test
    void blankSqlIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, "   ",
                QueryType.SELECT, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sql must not be blank");
    }

    @Test
    void zeroMaxRowsOverrideIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, 0, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxRowsOverride must be positive");
    }

    @Test
    void negativeMaxRowsOverrideIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, -1, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxRowsOverride must be positive");
    }

    @Test
    void zeroTimeoutOverrideIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("statementTimeoutOverride must be positive");
    }

    @Test
    void negativeTimeoutOverrideIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("statementTimeoutOverride must be positive");
    }

    @Test
    void nonPositiveResultByteOverrideIsRejected() {
        assertThatThrownBy(() -> new QueryExecutionRequest(datasourceId, "SELECT 1",
                QueryType.SELECT, null, null, null, null, null, false, null, null, null, 0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxResultBytesOverride must be positive");
    }

    @Test
    void withAllowanceOnlyEverLowersTheCaps() {
        var base = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT, 50,
                null);

        var lowered = base.withAllowance(10L, 2_048L);
        assertThat(lowered.maxRowsOverride()).isEqualTo(10);
        assertThat(lowered.maxResultBytesOverride()).isEqualTo(2_048L);

        var kept = base.withAllowance(500L, null);
        assertThat(kept.maxRowsOverride()).isEqualTo(50);
        assertThat(kept.maxResultBytesOverride()).isNull();

        var tighterBytes = lowered.withAllowance(null, 4_096L);
        assertThat(tighterBytes.maxResultBytesOverride()).isEqualTo(2_048L);
    }

    @Test
    void withAllowanceFloorsAtOneAndSetsAnAbsentRowCap() {
        var base = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT, null,
                null);

        var floored = base.withAllowance(0L, 0L);
        assertThat(floored.maxRowsOverride()).isEqualTo(1);
        assertThat(floored.maxResultBytesOverride()).isEqualTo(1L);
        assertThat(base.withAllowance(Long.MAX_VALUE, null).maxRowsOverride())
                .isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void tableAccessScopeIsAbsentUnlessSet() {
        var basic = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT, null, null);
        var preScopeCanonical = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT,
                null, null, java.util.List.of(), java.util.List.of(), java.util.List.of(), false, null,
                java.util.List.of(), java.util.Set.of("t"), 1_024L);

        assertThat(basic.tableAccessScope()).isNull();
        assertThat(preScopeCanonical.tableAccessScope()).isNull();
        assertThat(preScopeCanonical.maxResultBytesOverride()).isEqualTo(1_024L);
    }

    @Test
    void withTableAccessScopeChangesNothingElse() {
        var scope = new TableAccessScope(java.util.List.of("shop"), java.util.List.of(),
                java.util.List.of(), java.util.List.of());
        var base = new QueryExecutionRequest(datasourceId, "SHOW TABLES", QueryType.SELECT, 50,
                Duration.ofSeconds(5));

        var scoped = base.withTableAccessScope(scope);

        assertThat(scoped.tableAccessScope()).isEqualTo(scope);
        assertThat(scoped.withTableAccessScope(null)).isEqualTo(base);
    }

    @Test
    void theScopeSurvivesADataBudgetAllowance() {
        var scope = TableAccessScope.unrestricted();
        var scoped = new QueryExecutionRequest(datasourceId, "SHOW TABLES", QueryType.SELECT, null,
                null).withTableAccessScope(scope);

        assertThat(scoped.withAllowance(10L, 2_048L).tableAccessScope()).isSameAs(scope);
    }

    @Test
    void theDataChangeOriginIsAbsentUnlessSetAndSurvivesTheOtherCopies() {
        var origin = new DataChangeOrigin(java.util.UUID.randomUUID(),
                DataChangeOrigin.Kind.QUERY_REQUEST, java.util.UUID.randomUUID());
        var base = new QueryExecutionRequest(datasourceId, "DELETE FROM t", QueryType.DELETE, null, null);

        var tagged = base.withDataChangeOrigin(origin, java.util.List.of("t.secret"));

        assertThat(base.dataChangeOrigin()).isNull();
        assertThat(tagged.dataChangeOrigin()).isSameAs(origin);
        assertThat(tagged.withDataChangeOrigin(null, null)).isEqualTo(base);
        assertThat(tagged.withAllowance(1L, 1L).dataChangeOrigin()).isSameAs(origin);
        assertThat(tagged.withAllowance(1L, 1L).deniedColumns()).containsExactly("t.secret");
        assertThat(tagged.withTableAccessScope(TableAccessScope.unrestricted()).dataChangeOrigin())
                .isSameAs(origin);
    }
}
