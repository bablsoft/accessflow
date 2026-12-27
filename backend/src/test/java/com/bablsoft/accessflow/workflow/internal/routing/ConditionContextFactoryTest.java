package com.bablsoft.accessflow.workflow.internal.routing;

import com.bablsoft.accessflow.ai.api.BehaviorAnomalyLookupService;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryCorpusRow;
import com.bablsoft.accessflow.core.api.QueryEstimateLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ConditionContextFactoryTest {

    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock DatasourceLookupService datasourceLookupService;
    @Mock DatasourceConnectionDescriptor datasource;
    @Mock QueryParser queryParser;
    @Mock SqlParserService sqlParserService;
    @Mock UserQueryService userQueryService;
    @Mock UserGroupService userGroupService;
    @Mock BehaviorAnomalyLookupService behaviorAnomalyLookupService;
    @Mock QueryEstimateLookupService queryEstimateLookupService;
    @Mock com.bablsoft.accessflow.core.api.DataBudgetStatusService dataBudgetStatusService;

    private ConditionContextFactory factory;

    private final UUID queryId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private static final Instant SUBMITTED_AT = Instant.parse("2026-07-14T09:12:00Z");

    @BeforeEach
    void setUp() {
        factory = new ConditionContextFactory(queryRequestLookupService,
                datasourceLookupService, queryParser, sqlParserService,
                userQueryService, userGroupService, behaviorAnomalyLookupService,
                queryEstimateLookupService, dataBudgetStatusService);
        lenient().when(dataBudgetStatusService.statusFor(any(), any()))
                .thenAnswer(inv -> com.bablsoft.accessflow.core.api.DataBudgetStatus.none(inv.getArgument(0)));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(datasource));
        when(datasource.dbType()).thenReturn(DbType.POSTGRESQL);
        when(queryParser.parse(any(), any())).thenReturn(new SqlParseResult(QueryType.SELECT, false,
                List.of("SELECT 1"), Set.of("public.orders"), true, false));
        when(sqlParserService.parse(any())).thenThrow(new IllegalStateException("not SQL"));
        when(userQueryService.findById(submitterId)).thenReturn(Optional.empty());
        when(userGroupService.findGroupIdsForUser(submitterId)).thenReturn(List.of());
        when(queryRequestLookupService.findLastApprovalInstant(any(), any(), any(), any()))
                .thenReturn(Optional.empty());
    }

    private com.bablsoft.accessflow.core.api.QueryEstimateSnapshot estimate(
            Long estimatedRows, Long affectedRowCount, String scanType, boolean failed) {
        return new com.bablsoft.accessflow.core.api.QueryEstimateSnapshot(UUID.randomUUID(),
                queryId, "postgresql", QueryType.SELECT, true, estimatedRows, affectedRowCount,
                scanType, null, null, null, null, null, failed, null, 5, SUBMITTED_AT);
    }

    private QueryCorpusRow row(RiskLevel level, Integer score) {
        return new QueryCorpusRow(queryId, orgId, datasourceId, "prod", DbType.POSTGRESQL,
                submitterId, "a@x.io", "Ada", "SELECT * FROM orders", QueryType.SELECT,
                QueryStatus.EXECUTED, false, level, score, false,
                "10.0.0.7", "psql/16", true, SUBMITTED_AT);
    }

    @Test
    void historicalRowIsEvaluatedAtItsOwnSubmissionInstantNotNow() {
        var context = factory.forHistoricalRow(row(RiskLevel.HIGH, 80), ZoneId.of("UTC"));

        // time_of_day / day_of_week must replay against the moment the query was submitted.
        assertThat(context.evaluatedAt().getHour()).isEqualTo(9);
        assertThat(context.evaluatedAt().getMinute()).isEqualTo(12);
        assertThat(context.evaluatedAt().toLocalDate())
                .isEqualTo(java.time.LocalDate.of(2026, 7, 14));
    }

    @Test
    void historicalRowConvertsTheInstantIntoTheRequestedZone() {
        var context = factory.forHistoricalRow(row(RiskLevel.HIGH, 80), ZoneId.of("Asia/Yerevan"));
        assertThat(context.evaluatedAt().getHour()).isEqualTo(13);
    }

    @Test
    void historicalRowCarriesTheClientContextAndParsedSignals() {
        var context = factory.forHistoricalRow(row(RiskLevel.HIGH, 80), ZoneId.of("UTC"));

        assertThat(context.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(context.referencedTables()).containsExactly("public.orders");
        assertThat(context.hasWhereClause()).isTrue();
        assertThat(context.hasLimitClause()).isFalse();
        assertThat(context.requesterIpAddress()).isEqualTo("10.0.0.7");
        assertThat(context.requesterUserAgent()).isEqualTo("psql/16");
        assertThat(context.ciCdOrigin()).isTrue();
        assertThat(context.riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(context.riskScore()).isEqualTo(80);
        assertThat(context.hasRiskSignal()).isTrue();
    }

    @Test
    void historicalRowWithNoAiVerdictHasNoRiskSignalSoRiskPoliciesFailClosed() {
        var context = factory.forHistoricalRow(row(null, null), ZoneId.of("UTC"));

        assertThat(context.riskLevel()).isNull();
        assertThat(context.riskScore()).isEqualTo(-1);
        assertThat(context.hasRiskSignal()).isFalse();
    }

    @Test
    void historicalRowForcesTheAnomalySignalOffBecauseItCannotBeReconstructed() {
        when(behaviorAnomalyLookupService.hasActiveAnomaly(any(), any(), any())).thenReturn(true);

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        // Today's open anomalies say nothing about a query submitted months ago; the caller reports
        // this as a caveat rather than letting a stale signal move the result.
        assertThat(context.anomalyActive()).isFalse();
    }

    @Test
    void historicalRowReplaysThePersistedCostEstimate() {
        when(queryEstimateLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(estimate(5_000L, null, "Seq Scan", false)));

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        // The AF-624 estimate is a persisted per-query fact. Dropping it would make an
        // estimated_rows policy simulate as matching nothing — a false all-clear.
        assertThat(context.hasEstimateSignal()).isTrue();
        assertThat(context.estimatedRows()).isEqualTo(5_000L);
        assertThat(context.scanType()).isEqualTo("Seq Scan");
    }

    @Test
    void theBytesEstimateIsReplayedAndAbsentOnAFailedEstimate() {
        var withBytes = new com.bablsoft.accessflow.core.api.QueryEstimateSnapshot(
                UUID.randomUUID(), queryId, "bigquery", QueryType.SELECT, true, 10L, null, null,
                null, 7_000_000L, null, null, null, false, null, 5, SUBMITTED_AT);
        when(queryEstimateLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(withBytes));

        assertThat(factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"))
                .estimatedBytesScanned()).isEqualTo(7_000_000L);

        when(queryEstimateLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(estimate(5_000L, null, "Seq Scan", true)));
        assertThat(factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"))
                .estimatedBytesScanned()).isNull();
    }

    @Test
    void historicalRowPrefersTheExactAffectedRowCountOverThePlanEstimate() {
        when(queryEstimateLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(estimate(5_000L, 12L, "Index Scan", false)));

        assertThat(factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC")).estimatedRows())
                .isEqualTo(12L);
    }

    @Test
    void aFailedEstimateLeavesTheSignalAbsentSoThoseOperandsFailClosed() {
        when(queryEstimateLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(estimate(5_000L, null, "Seq Scan", true)));

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.hasEstimateSignal()).isFalse();
        assertThat(context.scanType()).isNull();
    }

    @Test
    void anAbsentEstimateLeavesTheSignalAbsent() {
        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.hasEstimateSignal()).isFalse();
    }

    @Test
    void historicalRowMeasuresRecencyFromTheSubmissionInstantAndIgnoresLaterApprovals() {
        when(queryRequestLookupService.findLastApprovalInstant(eq(orgId), eq(submitterId),
                eq(datasourceId), eq(queryId)))
                .thenReturn(Optional.of(SUBMITTED_AT.minusSeconds(1800)));

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.minutesSinceLastApproval()).isEqualTo(30);
    }

    @Test
    void anApprovalAfterTheHistoricalRowIsNotCountedAsRecency() {
        when(queryRequestLookupService.findLastApprovalInstant(any(), any(), any(), any()))
                .thenReturn(Optional.of(SUBMITTED_AT.plusSeconds(3600)));

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        // Leaking a later approval into the past would make the recency operand match on evidence
        // that did not exist when the query ran.
        assertThat(context.minutesSinceLastApproval()).isNull();
    }

    @Test
    void anUnparseableHistoricalQueryDegradesToEmptyTableSignals() {
        when(queryParser.parse(any(), any())).thenThrow(new IllegalStateException("bad sql"));

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.referencedTables()).isEmpty();
        assertThat(context.hasWhereClause()).isFalse();
        assertThat(context.hasLimitClause()).isFalse();
        assertThat(context.queryShapes()).isEmpty();
        assertThat(context.shapesAnalyzed()).isFalse();
        assertThat(context.statementAnalyzed()).isFalse();
    }

    private QueryCorpusRow batchRow() {
        return new QueryCorpusRow(queryId, orgId, datasourceId, "prod", DbType.POSTGRESQL,
                submitterId, "a@x.io", "Ada",
                "BEGIN; INSERT INTO audit (id) VALUES (1); DELETE FROM customers; COMMIT;",
                QueryType.INSERT, QueryStatus.EXECUTED, true, RiskLevel.LOW, 10, false,
                "10.0.0.7", "psql/16", true, SUBMITTED_AT);
    }

    @Test
    void aBatchCarriesEveryKindOfWriteItHolds() {
        when(queryParser.parse(any(), any())).thenReturn(new SqlParseResult(QueryType.INSERT, true,
                List.of("INSERT INTO audit (id) VALUES (1)", "DELETE FROM customers"),
                Set.of("audit", "customers"), false, false, Set.of(), true, Set.of(), true,
                Set.of(QueryType.INSERT, QueryType.DELETE)));

        var context = factory.forHistoricalRow(batchRow(), ZoneId.of("UTC"));

        assertThat(context.queryType()).isEqualTo(QueryType.INSERT);
        assertThat(context.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.DELETE);
    }

    @Test
    void theFilteredWriteKindsOfAnUpsertReachTheContext() {
        when(queryParser.parse(any(), any())).thenReturn(new SqlParseResult(QueryType.INSERT, false,
                List.of("INSERT INTO t (id) VALUES (1) ON CONFLICT (id) DO UPDATE SET v = 0"),
                Set.of("t"), false, false, Set.of(), true, Set.of(), true,
                Set.of(QueryType.INSERT, QueryType.UPDATE), Set.of(QueryType.UPDATE)));

        var context = factory.forHistoricalRow(batchRow(), ZoneId.of("UTC"));

        assertThat(context.hasWhereClause()).isFalse();
        assertThat(context.filteredWriteTypes()).containsExactly(QueryType.UPDATE);
        assertThat(context.perStatementType()).filteredOn(
                reading -> reading.queryType() == QueryType.UPDATE)
                .singleElement().satisfies(reading ->
                        assertThat(reading.hasWhereClause()).isTrue());
    }

    @Test
    void aBatchThatCannotBeReadAgainIsTakenToHoldEveryKindOfWrite() {
        when(queryParser.parse(any(), any())).thenThrow(new IllegalStateException("bad sql"));

        var context = factory.forHistoricalRow(batchRow(), ZoneId.of("UTC"));

        assertThat(context.statementAnalyzed()).isFalse();
        assertThat(context.statementTypes()).containsExactlyInAnyOrder(
                QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
        assertThat(context.filteredWriteTypes()).isEmpty();
    }

    @Test
    void aSingleStatementThatCannotBeReadAgainKeepsItsStoredType() {
        when(queryParser.parse(any(), any())).thenThrow(new IllegalStateException("bad sql"));

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.statementTypes()).containsExactly(QueryType.SELECT);
    }

    @Test
    void aStatementThatWasReadIsMarkedAnalyzed() {
        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.statementAnalyzed()).isTrue();
    }

    @Test
    void historicalRowCarriesTheParsedQueryShapes() {
        when(queryParser.parse(any(), any())).thenReturn(new SqlParseResult(QueryType.SELECT, false,
                List.of("SELECT 1"), Set.of("public.orders"), true, false, Set.of(), true,
                Set.of(QueryShape.JOIN, QueryShape.AGGREGATE), true));

        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.queryShapes()).containsExactlyInAnyOrder(QueryShape.JOIN, QueryShape.AGGREGATE);
        assertThat(context.shapesAnalyzed()).isTrue();
    }

    private com.bablsoft.accessflow.core.api.QueryRequestSnapshot live(QueryType type) {
        return new com.bablsoft.accessflow.core.api.QueryRequestSnapshot(queryId, datasourceId,
                orgId, submitterId, "SELECT 1", type, false,
                com.bablsoft.accessflow.core.api.QueryStatus.PENDING_AI, null, null, null, false);
    }

    @Test
    void aLiveSelectCarriesTheSubmittersMostUsedBudgetShare() {
        when(dataBudgetStatusService.statusFor(datasourceId, submitterId)).thenReturn(
                new com.bablsoft.accessflow.core.api.DataBudgetStatus(datasourceId, "ds", List.of(
                        new com.bablsoft.accessflow.core.api.DataBudgetConsumption(
                                java.util.UUID.randomUUID(), "b", 200L, null, 60,
                                com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT,
                                null, 171, 0))));

        var context = factory.forLiveQuery(live(QueryType.SELECT), RiskLevel.LOW, 10,
                java.time.Clock.systemUTC());

        assertThat(context.dataBudgetUsedPercent()).isEqualTo(85);
    }

    @Test
    void aLiveSelectWithoutABudgetHasNoBudgetSignal() {
        var context = factory.forLiveQuery(live(QueryType.SELECT), RiskLevel.LOW, 10,
                java.time.Clock.systemUTC());

        assertThat(context.dataBudgetUsedPercent()).isNull();
    }

    @Test
    void aLiveWriteNeverReadsTheBudget() {
        var context = factory.forLiveQuery(live(QueryType.UPDATE), RiskLevel.LOW, 10,
                java.time.Clock.systemUTC());

        assertThat(context.dataBudgetUsedPercent()).isNull();
        org.mockito.Mockito.verify(dataBudgetStatusService, org.mockito.Mockito.never())
                .statusFor(any(), any());
    }

    @Test
    void theHistoricalReplayNeverCarriesTheBudgetSignal() {
        var context = factory.forHistoricalRow(row(RiskLevel.LOW, 10), ZoneId.of("UTC"));

        assertThat(context.dataBudgetUsedPercent()).isNull();
    }

    // ---- engine-managed datasources -----------------------------------------------------------------

    private static final ConditionNode UNFILTERED_WRITE = new ConditionNode.And(List.of(
            new ConditionNode.QueryTypeIn(Set.of(QueryType.UPDATE, QueryType.DELETE)),
            new ConditionNode.HasWhereClause(false)));

    @Test
    void aLiveEngineQueryIsReadByItsOwnEngineNotTheSqlParser() {
        when(datasource.dbType()).thenReturn(DbType.REDIS);
        when(queryParser.parse("SELECT 1", DbType.REDIS)).thenReturn(new SqlParseResult(
                QueryType.DELETE, false, List.of("DEL user:1"), Set.of("user"), true, false));

        var context = factory.forLiveQuery(live(QueryType.DELETE), RiskLevel.LOW, 10,
                java.time.Clock.systemUTC());

        assertThat(context.referencedTables()).containsExactly("user");
        assertThat(context.hasWhereClause()).isTrue();
        assertThat(context.shapesAnalyzed()).isFalse();
        // The policy "reject UPDATE / DELETE without WHERE" must leave a key-addressed write alone.
        assertThat(new RoutingConditionEvaluator().matches(UNFILTERED_WRITE, context)).isFalse();
    }

    @Test
    void aHistoricalEngineRowIsReadByTheEngineItWasSubmittedTo() {
        when(queryParser.parse("MATCH (u:User) DELETE u", DbType.NEO4J)).thenReturn(new SqlParseResult(
                QueryType.DELETE, false, List.of("MATCH (u:User) DELETE u"), Set.of("user"), false, false));
        var row = new QueryCorpusRow(queryId, orgId, datasourceId, "graph", DbType.NEO4J,
                submitterId, "a@x.io", "Ada", "MATCH (u:User) DELETE u", QueryType.DELETE,
                QueryStatus.EXECUTED, false, RiskLevel.LOW, 10, false, null, null, false, SUBMITTED_AT);

        var context = factory.forHistoricalRow(row, ZoneId.of("UTC"));

        assertThat(context.referencedTables()).containsExactly("user");
        assertThat(new RoutingConditionEvaluator().matches(UNFILTERED_WRITE, context)).isTrue();
    }

    @Test
    void shapesAnEngineDoesNotAnalyseStillComeFromTheSqlParser() {
        when(datasource.dbType()).thenReturn(DbType.SNOWFLAKE);
        doReturn(new SqlParseResult(QueryType.SELECT, false, List.of("SELECT 1"), Set.of("ignored"),
                false, true, Set.of(), true, Set.of(QueryShape.JOIN), true))
                .when(sqlParserService).parse("SELECT 1");
        var context = factory.forLiveQuery(live(QueryType.SELECT), RiskLevel.LOW, 10,
                java.time.Clock.systemUTC());

        assertThat(context.queryShapes()).containsExactly(QueryShape.JOIN);
        assertThat(context.shapesAnalyzed()).isTrue();
        assertThat(context.referencedTables()).containsExactly("public.orders");
        assertThat(context.hasWhereClause()).isTrue();
    }

    @Test
    void aMissingDatasourceLeavesTheSignalsUnavailable() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.empty());

        var context = factory.forLiveQuery(live(QueryType.SELECT), RiskLevel.LOW, 10,
                java.time.Clock.systemUTC());

        assertThat(context.referencedTables()).isEmpty();
        assertThat(context.hasWhereClause()).isFalse();
    }
}
