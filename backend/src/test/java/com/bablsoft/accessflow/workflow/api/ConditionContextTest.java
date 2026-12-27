package com.bablsoft.accessflow.workflow.api;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ConditionContextTest {

    private static ConditionContext context(QueryType queryType, Set<QueryType> statementTypes) {
        return new ConditionContext(queryType, Set.of("public.orders"), RiskLevel.LOW, 10, "ANALYST",
                Set.of(), LocalDateTime.of(2026, 6, 3, 10, 0), true, false, true, "203.0.113.7",
                "curl/8.4.0", true, 30, false, 12L, "Seq Scan", Set.of(), true, 4096L, 40, true,
                statementTypes);
    }

    @Test
    void aSingleStatementIsItsOwnOnlyType() {
        var withoutTypes = new ConditionContext(QueryType.UPDATE, Set.of(), null, -1, "ANALYST",
                Set.of(), LocalDateTime.of(2026, 6, 3, 10, 0), true, false, false, null, null,
                false, null, false);

        assertThat(withoutTypes.statementTypes()).containsExactly(QueryType.UPDATE);
        assertThat(withoutTypes.perStatementType()).containsExactly(withoutTypes);
        assertThat(context(QueryType.UPDATE, null).statementTypes())
                .containsExactly(QueryType.UPDATE);
    }

    @Test
    void theStatementTypesAlwaysHoldTheQueryType() {
        assertThat(context(QueryType.INSERT, Set.of(QueryType.DELETE)).statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.DELETE);
    }

    @Test
    void aContextWithNoTypeAtAllIsStillReadOnce() {
        var untyped = context(null, Set.of());

        assertThat(untyped.statementTypes()).isEmpty();
        assertThat(untyped.perStatementType()).containsExactly(untyped);
    }

    @Test
    void aMixedBatchIsReadOncePerTypeWithEveryOtherSignalUnchanged() {
        var batch = context(QueryType.INSERT, Set.of(QueryType.INSERT, QueryType.DELETE));

        var readings = batch.perStatementType();

        assertThat(readings).extracting(ConditionContext::queryType)
                .containsExactly(QueryType.INSERT, QueryType.DELETE);
        for (var reading : readings) {
            assertThat(reading.statementTypes()).containsExactly(reading.queryType());
            assertThat(reading.referencedTables()).containsExactly("public.orders");
            assertThat(reading.riskLevel()).isEqualTo(RiskLevel.LOW);
            assertThat(reading.riskScore()).isEqualTo(10);
            assertThat(reading.requesterRoleName()).isEqualTo("ANALYST");
            assertThat(reading.evaluatedAt()).isEqualTo(batch.evaluatedAt());
            assertThat(reading.hasWhereClause()).isTrue();
            assertThat(reading.hasLimitClause()).isFalse();
            assertThat(reading.transactional()).isTrue();
            assertThat(reading.requesterIpAddress()).isEqualTo("203.0.113.7");
            assertThat(reading.requesterUserAgent()).isEqualTo("curl/8.4.0");
            assertThat(reading.ciCdOrigin()).isTrue();
            assertThat(reading.minutesSinceLastApproval()).isEqualTo(30);
            assertThat(reading.estimatedRows()).isEqualTo(12L);
            assertThat(reading.scanType()).isEqualTo("Seq Scan");
            assertThat(reading.shapesAnalyzed()).isTrue();
            assertThat(reading.estimatedBytesScanned()).isEqualTo(4096L);
            assertThat(reading.dataBudgetUsedPercent()).isEqualTo(40);
            assertThat(reading.statementAnalyzed()).isTrue();
        }
    }

    /** {@code INSERT … ON CONFLICT DO UPDATE}: no WHERE, and an update of the colliding rows only. */
    private static ConditionContext upsert(Set<QueryType> filteredWriteTypes) {
        return new ConditionContext(QueryType.INSERT, Set.of("public.orders"), RiskLevel.LOW, 10,
                "ANALYST", Set.of(), LocalDateTime.of(2026, 6, 3, 10, 0), false, false, false,
                null, null, false, null, false, null, null, Set.of(), true, null, null, true,
                Set.of(QueryType.INSERT, QueryType.UPDATE), filteredWriteTypes);
    }

    @Test
    void aFilteredWriteKindIsReadAsHavingAWhereAndTheStatementsOwnKindIsNot() {
        var readings = upsert(Set.of(QueryType.UPDATE)).perStatementType();

        assertThat(readings).extracting(ConditionContext::queryType)
                .containsExactly(QueryType.INSERT, QueryType.UPDATE);
        assertThat(readings.get(0).hasWhereClause()).isFalse();
        assertThat(readings.get(1).hasWhereClause()).isTrue();
        assertThat(readings).allSatisfy(reading ->
                assertThat(reading.filteredWriteTypes()).isEmpty());
    }

    @Test
    void withoutAFilteredKindEveryReadingKeepsTheOneFlag() {
        assertThat(upsert(Set.of()).perStatementType())
                .extracting(ConditionContext::hasWhereClause).containsExactly(false, false);
        assertThat(upsert(null).filteredWriteTypes()).isEmpty();
        assertThat(context(QueryType.INSERT, Set.of(QueryType.DELETE)).filteredWriteTypes())
                .isEmpty();
    }
}
