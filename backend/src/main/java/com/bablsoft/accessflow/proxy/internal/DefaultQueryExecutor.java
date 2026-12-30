package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryEngine;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.proxy.api.EffectiveRowCap;
import com.bablsoft.accessflow.core.api.QueryAffectedRowsResult;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.QueryEngineDryRunRequest;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionResult;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.proxy.internal.dryrun.AffectedRowCounter;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanRequest;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlanner;
import com.bablsoft.accessflow.proxy.internal.dryrun.DryRunPlannerRegistry;
import com.bablsoft.accessflow.proxy.internal.dryrun.PlanRedaction;
import com.bablsoft.accessflow.core.api.QueryExecutionException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.TableAccessScope;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

@Service
@RequiredArgsConstructor
class DefaultQueryExecutor implements QueryExecutor {

    private static final Logger log = LoggerFactory.getLogger(DefaultQueryExecutor.class);

    /**
     * How long past the statement timeout a connection may stay silent. The statement timeout is
     * enforced by asking the server to cancel, which cannot work once the server is out of reach.
     */
    private static final Duration NETWORK_TIMEOUT_GRACE = Duration.ofSeconds(30);

    private final RoutingDataSourceResolver routingResolver;
    private final DatasourceLookupService datasourceLookupService;
    private final ProxyPoolProperties properties;
    private final JdbcResultRowMapper rowMapper;
    private final SqlExceptionTranslator sqlExceptionTranslator;
    private final RowSecurityRewriter rowSecurityRewriter;
    private final QueryEngineCatalog engineCatalog;
    private final DryRunPlannerRegistry dryRunPlannerRegistry;
    private final SelectResultCache resultCache;
    private final DataChangeCaptureFactory dataChangeCaptureFactory;
    private final Clock clock;
    private final MessageSource messageSource;
    private final ObservationRegistry observationRegistry;

    private String msg(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    @Override
    public QueryExecutionResult execute(QueryExecutionRequest request) {
        var descriptor = datasourceLookupService.findById(request.datasourceId())
                .orElseThrow(() -> new DatasourceUnavailableException(
                        msg("error.datasource_unavailable_not_found")));
        var execProps = properties.execution();
        int effectiveMaxRows = EffectiveRowCap.of(request.maxRowsOverride(),
                descriptor.maxRowsPerQuery(), execProps.maxRows()).value();
        Duration effectiveTimeout = request.statementTimeoutOverride() != null
                ? request.statementTimeoutOverride()
                : execProps.statementTimeout();

        // accessflow.query.execute span (AF-454) — parents the datasource.acquire child span and
        // carries the engine + statement-class tags the Grafana dashboards group on.
        Observation observation = Observation.createNotStarted("accessflow.query.execute", observationRegistry)
                .lowCardinalityKeyValue("db_type", descriptor.dbType().name())
                .lowCardinalityKeyValue("query_type", request.queryType().name())
                .start();
        try (Observation.Scope ignored = observation.openScope()) {
            QueryExecutionResult result = executeInternal(request, descriptor,
                    effectiveMaxRows, effectiveTimeout, execProps, observation);
            if (result instanceof SelectExecutionResult select) {
                result = measureBytes(select, request.maxResultBytesOverride());
            }
            observation.lowCardinalityKeyValue("outcome", "success");
            return result;
        } catch (RuntimeException ex) {
            observation.lowCardinalityKeyValue("outcome", "failure");
            observation.error(ex);
            throw ex;
        } finally {
            observation.stop();
        }
    }

    /**
     * An engine runs a {@code DELETE} as it was written: nothing there turns it into the marker
     * update a soft-delete policy promises. So the delete is refused before the engine sees it,
     * and so is a statement the engine cannot read while such a policy is in force.
     */
    private void refuseDeleteUnderSoftDelete(QueryExecutionRequest request, QueryEngine engine) {
        if (request.softDeleteDirectives().isEmpty()) {
            return;
        }
        boolean protectedDelete;
        try {
            protectedDelete = EngineSoftDeleteGuard.deletesFromProtectedTable(request.queryType(),
                    engine.parse(request.sql()), request.softDeleteDirectives());
        } catch (InvalidSqlException ex) {
            protectedDelete = true;
        }
        if (protectedDelete) {
            throw new UnrewritableRowSecurityException(msg("error.soft_delete_engine_unsupported"));
        }
    }

    private QueryExecutionResult executeInternal(QueryExecutionRequest request,
                                                 DatasourceConnectionDescriptor descriptor,
                                                 int effectiveMaxRows, Duration effectiveTimeout,
                                                 ProxyPoolProperties.Execution execProps,
                                                 Observation observation) {
        if (engineCatalog.isEngineManaged(descriptor.dbType())) {
            // The JDBC path refuses an inactive datasource when its pool is built; an engine has none.
            if (!descriptor.active()) {
                throw new DatasourceUnavailableException(msg("error.datasource_unavailable_inactive"));
            }
            var engine = engineCatalog.engineFor(descriptor.dbType());
            refuseDeleteUnderSoftDelete(request, engine);
            return engine.execute(new QueryEngineExecutionRequest(
                    request, descriptor, effectiveMaxRows, effectiveTimeout));
        }

        Instant start = clock.instant();
        if (request.transactional()) {
            refuseLexicallyAmbiguous(request.sql(), descriptor.dbType());
            var result = executeTransactional(request, descriptor.dbType(), effectiveTimeout,
                    start);
            resultCache.invalidateTables(request.datasourceId(), request.referencedTables());
            return result;
        }
        if (MetadataStatementParser.supports(descriptor.dbType())) {
            var metadata = MetadataStatementParser.parse(request.sql());
            if (metadata.isPresent() && request.queryType() == QueryType.SELECT) {
                observation.lowCardinalityKeyValue("cache", "off");
                return executeMetadata(request, metadata.get(), descriptor.dbType(),
                        effectiveMaxRows, effectiveTimeout, execProps, start);
            }
            // A statement the server would read as SHOW / DESCRIBE runs through executeMetadata
            // or is refused: the path below would run the submitted text, unfiltered and without
            // a table access scope. A backstop behind the parser, not a second parser.
            if (metadata.isPresent() || MetadataStatementParser.startsLikeMetadata(request.sql())) {
                throw new QueryExecutionFailedException(msg("error.query_type_not_supported"),
                        null, null, 0, null);
            }
        }
        // A backstop behind the dialect-aware parse, for text that reaches the executor without it
        // (a statement stored before the check existed, an erasure or retention WHERE): what runs
        // below is the submitted text, so it must not read differently to the server than to the
        // gate. A metadata statement never gets here — it runs re-rendered from its parsed form.
        refuseLexicallyAmbiguous(request.sql(), descriptor.dbType());
        var rewrite = rowSecurityRewriter.rewrite(request.sql(), request.rowSecurityPredicates(),
                request.softDeleteDirectives());
        String effectiveSql = effectiveSql(rewrite, request.sql());
        // SELECT result cache (AF-457): keyed over the RLS-rewritten SQL + binds + mask/restriction
        // directives + row cap, so security scope is part of the key. SELECTs whose referenced
        // tables are unknown are never cached (no write-invalidation coverage).
        boolean cacheable = request.queryType() == QueryType.SELECT
                && !request.referencedTables().isEmpty()
                && !request.referencedTables().contains(SqlParserServiceImpl.UNNAMED_TABLE)
                && resultCache.enabledFor(descriptor);
        String cacheKey = null;
        if (cacheable) {
            cacheKey = SelectResultCache.cacheKey(rewrite.sql(), rewrite.binds(),
                    request.restrictedColumns(), request.columnMasks(), effectiveMaxRows);
            var hit = resultCache.get(request.datasourceId(), cacheKey, durationSince(start));
            if (hit.isPresent()) {
                observation.lowCardinalityKeyValue("cache", "hit");
                return hit.get().withEffectiveSql(effectiveSql);
            }
        }
        observation.lowCardinalityKeyValue("cache", cacheable ? "miss" : "off");
        // #1656: resolved before the customer database is touched, so a ledger that cannot be
        // consulted stops the statement instead of letting it run unrecorded.
        var capture = dataChangeCaptureFactory.open(request, descriptor.dbType(),
                toTimeoutSeconds(effectiveTimeout), execProps.maxResultBytes());
        boolean writeSent = false;
        try (Connection connection = routingResolver.acquire(request.datasourceId(),
                request.queryType(), descriptor.dbType())) {
            boundNetworkWait(connection, effectiveTimeout);
            connection.setReadOnly(request.queryType() == QueryType.SELECT);
            if (capture.isPresent()) {
                var result = runCaptured(connection, capture.get(), rewrite, start, effectiveSql,
                        effectiveTimeout, request);
                resultCache.invalidateTables(request.datasourceId(), request.referencedTables());
                return result;
            }
            try (PreparedStatement statement = connection.prepareStatement(rewrite.sql())) {
                statement.setQueryTimeout(toTimeoutSeconds(effectiveTimeout));
                statement.setFetchSize(Math.min(effectiveMaxRows + 1, execProps.defaultFetchSize()));
                bind(statement, rewrite.binds());
                if (request.queryType() == QueryType.SELECT) {
                    var result = runSelect(statement, effectiveMaxRows,
                            execProps.maxResultBytes(), descriptor.dbType(), start,
                            request.restrictedColumns(), request.columnMasks(),
                            rewrite.appliedPolicyIds(), StatementMaskAnalyzer.plan(request.sql(),
                                    request.restrictedColumns(), request.columnMasks()));
                    if (cacheable) {
                        resultCache.put(request.datasourceId(), cacheKey,
                                request.referencedTables(), resultCache.ttlFor(descriptor), result);
                    }
                    return result.withEffectiveSql(effectiveSql);
                }
                writeSent = true;
                var result = runUpdate(statement, start, rewrite.appliedPolicyIds(), effectiveSql,
                        request.queryType() == QueryType.INSERT || request.queryType() == QueryType.UPDATE
                                || request.queryType() == QueryType.DELETE);
                // Any successful write drops cached SELECTs over the touched tables (unknown
                // tables ⇒ full-datasource purge, fail-safe for DDL).
                resultCache.invalidateTables(request.datasourceId(), request.referencedTables());
                return result;
            }
        } catch (SQLException ex) {
            log.debug("SQL execution failed for datasource {}: {}",
                    request.datasourceId(), ex.getMessage());
            throw translateWrite(ex, writeSent, effectiveTimeout, request);
        }
    }

    /**
     * Runs a MySQL / MariaDB metadata statement (#1246). What is prepared is the statement
     * re-rendered from its parsed form, never the submitted text. Row security and column masks do
     * not apply — no table row is read, and a mask matches by bare column label, so one on
     * {@code users.type} would blank the {@code Type} column of every {@code DESCRIBE} — and the
     * result is never cached, since nothing invalidates a catalogue read.
     *
     * <p>A table listing is narrowed to the tables the request's {@link TableAccessScope} permits.
     * The JDBC row cap is left off for a narrowed listing so the cap counts visible tables only;
     * without a scope the listing is refused rather than returned whole.
     */
    private SelectExecutionResult executeMetadata(QueryExecutionRequest request,
                                                  MetadataStatement metadata, DbType dbType,
                                                  int effectiveMaxRows, Duration effectiveTimeout,
                                                  ProxyPoolProperties.Execution execProps,
                                                  Instant start) {
        var scope = request.tableAccessScope();
        if (metadata.listsTables() && scope == null) {
            throw new AccessDeniedException(msg("error.permission.table_scope_unavailable"));
        }
        try (Connection connection = routingResolver.acquire(request.datasourceId(),
                QueryType.SELECT, dbType)) {
            boundNetworkWait(connection, effectiveTimeout);
            connection.setReadOnly(true);
            Predicate<List<Object>> visible = metadata.listsTables() && !scope.isUnrestricted()
                    ? visibleTables(metadata, scope, currentDatabase(connection, effectiveTimeout))
                    : null;
            try (PreparedStatement statement = connection.prepareStatement(metadata.render())) {
                statement.setQueryTimeout(toTimeoutSeconds(effectiveTimeout));
                statement.setFetchSize(Math.min(effectiveMaxRows + 1, execProps.defaultFetchSize()));
                bind(statement, metadata.binds());
                if (visible == null) {
                    statement.setMaxRows(effectiveMaxRows + 1);
                }
                try (var resultSet = statement.executeQuery()) {
                    return rowMapper.materialize(resultSet, effectiveMaxRows,
                            execProps.maxResultBytes(), dbType, durationSince(start), List.of(),
                            List.of(), visible);
                }
            }
        } catch (SQLException ex) {
            log.debug("Metadata statement failed for datasource {}: {}",
                    request.datasourceId(), ex.getMessage());
            throw sqlExceptionTranslator.translate(ex, effectiveTimeout, LocaleContextHolder.getLocale());
        }
    }

    /**
     * Keeps a {@code SHOW TABLES} row when the reader could name that table in a query: qualified
     * by the listed database, or bare when the listing is of the connection's own database — the
     * only one an unqualified name resolves to. The database names are compared exactly, so a
     * listing written in another case than the server reports never widens through a bare entry.
     */
    private static Predicate<List<Object>> visibleTables(MetadataStatement metadata,
                                                         TableAccessScope scope,
                                                         String currentDatabase) {
        String listed = metadata.schema() != null ? metadata.schema() : currentDatabase;
        boolean listsCurrent = listed != null && listed.equals(currentDatabase);
        return row -> !row.isEmpty() && row.get(0) instanceof String table
                && ((listed != null && scope.permits(listed + "." + table))
                        || (listsCurrent && scope.permits(table)));
    }

    private String currentDatabase(Connection connection, Duration timeout) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT DATABASE()")) {
            statement.setQueryTimeout(toTimeoutSeconds(timeout));
            try (var resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        }
    }

    @Override
    public SelectExecutionResult sampleTable(SampleTableRequest request) {
        var descriptor = datasourceLookupService.findById(request.datasourceId())
                .orElseThrow(() -> new DatasourceUnavailableException(
                        msg("error.datasource_unavailable_not_found")));
        var execProps = properties.execution();
        int effectiveMaxRows = EffectiveRowCap.of(request.maxRowsOverride(),
                descriptor.maxRowsPerQuery(), execProps.maxRows()).value();
        Duration effectiveTimeout = request.statementTimeoutOverride() != null
                ? request.statementTimeoutOverride()
                : execProps.statementTimeout();

        if (engineCatalog.isEngineManaged(descriptor.dbType())) {
            return (SelectExecutionResult) engineCatalog.engineFor(descriptor.dbType())
                    .sampleTable(new QueryEngineSampleRequest(
                            request, descriptor, effectiveMaxRows, effectiveTimeout));
        }

        // Relational: build SELECT * FROM <dialect-quoted, allow-listed identifier> and run it
        // through the same row-security rewrite + column-masking path as a normal SELECT. The row
        // cap is enforced by JDBC setMaxRows (dialect-agnostic), so no per-dialect LIMIT is needed.
        var sql = "SELECT * FROM "
                + IdentifierQuoter.qualifiedTable(descriptor.dbType(), request.schema(), request.table());
        return (SelectExecutionResult) execute(new QueryExecutionRequest(
                request.datasourceId(), sql, QueryType.SELECT,
                request.maxRowsOverride(), request.statementTimeoutOverride(),
                request.restrictedColumns(), request.columnMasks(),
                request.rowSecurityPredicates(), false, null, java.util.List.of()));
    }

    @Override
    public QueryDryRunResult dryRun(QueryExecutionRequest request) {
        return dryRun(request, false);
    }

    @Override
    public QueryDryRunResult dryRunForDisclosure(QueryExecutionRequest request) {
        return dryRun(request, true);
    }

    private QueryDryRunResult dryRun(QueryExecutionRequest request, boolean forDisclosure) {
        var descriptor = datasourceLookupService.findById(request.datasourceId())
                .orElseThrow(() -> new DatasourceUnavailableException(
                        msg("error.datasource_unavailable_not_found")));
        var execProps = properties.execution();
        Duration effectiveTimeout = request.statementTimeoutOverride() != null
                ? request.statementTimeoutOverride()
                : execProps.statementTimeout();
        String engineId = descriptor.connectorId() != null
                ? descriptor.connectorId()
                : descriptor.dbType().name().toLowerCase(java.util.Locale.ROOT);

        // A BEGIN; … COMMIT; envelope has no single statement to plan, and letting one through
        // would hand a stacked language batch to the SQL Server SHOWPLAN Statement path (AF-762).
        // Mirrors the transactional branch executeInternal takes on the real-execution path.
        if (request.transactional()) {
            return QueryDryRunResult.unsupported(engineId,
                    msg("error.dry_run.transactional_unsupported"));
        }

        if (engineCatalog.isEngineManaged(descriptor.dbType())) {
            var result = engineCatalog.engineFor(descriptor.dbType())
                    .dryRun(new QueryEngineDryRunRequest(request, descriptor, effectiveTimeout));
            // The engine splices its own row security, and may inline the values into plan text.
            return forDisclosure && (!request.rowSecurityPredicates().isEmpty()
                    || !result.appliedRowSecurityPolicyIds().isEmpty())
                    ? PlanRedaction.forEngine(descriptor.dbType(),
                            request.rowSecurityPredicates(), result)
                    : result;
        }

        // A metadata statement has no plan, and EXPLAIN SHOW … is a syntax error on the server
        // (#1246). Answered here, so a cost estimate records "unsupported" instead of a failure.
        if (MetadataStatementParser.supports(descriptor.dbType())
                && MetadataStatementParser.startsLikeMetadata(request.sql())) {
            return QueryDryRunResult.unsupported(engineId,
                    msg("error.dry_run.metadata_unsupported"));
        }

        // Planning sends the text to the server too, and EXPLAIN of a statement the server reads
        // past the allow-list would describe a table outside the grant. Not planned, no connection.
        if (DialectSqlLexGuard.reject(request.sql(), descriptor.dbType())) {
            return QueryDryRunResult.unsupported(engineId, msg(DialectSqlLexGuard.REASON_KEY));
        }

        DryRunPlanner planner = dryRunPlannerRegistry.forDbType(descriptor.dbType());
        if (planner == null) {
            return QueryDryRunResult.unsupported(engineId);
        }

        // EXPLAIN-class statements never execute the planned query (no ANALYZE / no SHOWPLAN exec),
        // so this is non-mutating. SELECT dry-runs prefer the read replica via the routing resolver;
        // writes plan on the primary (e.g. Oracle writes its scratch PLAN_TABLE there).
        var rewrite = rowSecurityRewriter.rewrite(request.sql(), request.rowSecurityPredicates());
        Instant start = clock.instant();
        try (Connection connection = routingResolver.acquire(request.datasourceId(),
                request.queryType(), descriptor.dbType())) {
            var planRequest = new DryRunPlanRequest(connection, rewrite.sql(), rewrite.binds(),
                    request.queryType(), engineId, effectiveTimeout, rewrite.appliedPolicyIds(),
                    start, clock, rewrite.numberedSql());
            // Only a bound value can carry a row-security value into the plan text; IS NULL and
            // the deny-all 1 = 0 bind nothing.
            return forDisclosure && !rewrite.binds().isEmpty()
                    ? planner.planWithoutBoundValues(planRequest)
                    : planner.plan(planRequest);
        } catch (SQLException ex) {
            log.debug("Dry-run failed for datasource {}: {}",
                    request.datasourceId(), ex.getMessage());
            throw sqlExceptionTranslator.translate(ex, effectiveTimeout,
                    LocaleContextHolder.getLocale());
        }
    }

    @Override
    public QueryAffectedRowsResult countAffectedRows(QueryExecutionRequest request) {
        var descriptor = datasourceLookupService.findById(request.datasourceId())
                .orElseThrow(() -> new DatasourceUnavailableException(
                        msg("error.datasource_unavailable_not_found")));
        Duration effectiveTimeout = request.statementTimeoutOverride() != null
                ? request.statementTimeoutOverride()
                : properties.execution().statementTimeout();
        String engineId = descriptor.connectorId() != null
                ? descriptor.connectorId()
                : descriptor.dbType().name().toLowerCase(java.util.Locale.ROOT);

        if (engineCatalog.isEngineManaged(descriptor.dbType())) {
            return engineCatalog.engineFor(descriptor.dbType())
                    .countAffectedRows(new QueryEngineDryRunRequest(request, descriptor,
                            effectiveTimeout));
        }

        // The count is derived from this parser's reading of the statement; for text the server
        // reads differently that count would describe a statement that will never run.
        if (DialectSqlLexGuard.reject(request.sql(), descriptor.dbType())) {
            return QueryAffectedRowsResult.unsupported(engineId, msg(DialectSqlLexGuard.REASON_KEY));
        }
        var countSql = AffectedRowCounter.toCountSql(request.sql());
        if (countSql.isEmpty()) {
            return QueryAffectedRowsResult.unsupported(engineId);
        }
        Instant start = clock.instant();
        var result = execute(new QueryExecutionRequest(request.datasourceId(), countSql.get(),
                QueryType.SELECT, null, effectiveTimeout, List.of(), List.of(),
                request.rowSecurityPredicates(), false, null, List.of()));
        if (result instanceof SelectExecutionResult select
                && !select.rows().isEmpty()
                && !select.rows().get(0).isEmpty()
                && select.rows().get(0).get(0) instanceof Number count) {
            return QueryAffectedRowsResult.of(engineId, count.longValue(), durationSince(start));
        }
        return QueryAffectedRowsResult.unsupported(engineId);
    }

    private QueryExecutionResult executeTransactional(QueryExecutionRequest request, DbType dbType,
                                                      Duration effectiveTimeout, Instant start) {
        var appliedPolicyIds = new java.util.LinkedHashSet<java.util.UUID>();
        // Rewrite every statement first; only rewrite-no-op statements (no RLS/soft-delete binds,
        // SQL unchanged) are candidates for INSERT batching (AF-457).
        var statements = request.statements();
        var rewrites = new RowSecurityRewriter.RewriteResult[statements.size()];
        var batchable = new boolean[statements.size()];
        for (int i = 0; i < statements.size(); i++) {
            rewrites[i] = rowSecurityRewriter.rewrite(statements.get(i),
                    request.rowSecurityPredicates(), request.softDeleteDirectives());
            appliedPolicyIds.addAll(rewrites[i].appliedPolicyIds());
            batchable[i] = rewrites[i].binds().isEmpty()
                    && rewrites[i].sql().equals(statements.get(i));
        }
        var steps = BatchInsertPlanner.plan(statements, batchable);
        int chunkSize = properties.execution().insertBatchChunkSize();
        var capture = dataChangeCaptureFactory.open(request, dbType,
                toTimeoutSeconds(effectiveTimeout), properties.execution().maxResultBytes());
        // A transaction whose connection is lost before the commit is rolled back by the server.
        boolean commitSent = false;
        try (Connection connection = routingResolver.acquire(request.datasourceId(),
                QueryType.OTHER, dbType)) {
            boundNetworkWait(connection, effectiveTimeout);
            connection.setReadOnly(false);
            connection.setAutoCommit(false);
            long totalAffected = 0;
            try {
                for (var step : steps) {
                    totalAffected += switch (step) {
                        case BatchInsertPlanner.SingleStep single -> capture.isPresent()
                                ? capture.get().run(connection, rewrites[single.statementIndex()],
                                        single.statementIndex())
                                : runTransactionalStatement(connection,
                                        rewrites[single.statementIndex()], effectiveTimeout);
                        case BatchInsertPlanner.BatchStep batch ->
                                runInsertBatch(connection, batch, dbType, effectiveTimeout,
                                        chunkSize);
                    };
                }
                commitSent = true;
                if (capture.isPresent()) {
                    capture.get().commit(connection);
                } else {
                    connection.commit();
                }
            } catch (SQLException | RuntimeException ex) {
                rollback(connection, ex);
                throw ex;
            }
            return new UpdateExecutionResult(totalAffected, durationSince(start), appliedPolicyIds,
                    effectiveBatchSql(statements, rewrites));
        } catch (SQLException ex) {
            log.debug("Transactional SQL execution failed for datasource {}: {}",
                    request.datasourceId(), ex.getMessage());
            throw translateWrite(ex, commitSent, effectiveTimeout, request);
        }
    }

    /**
     * One UPDATE or DELETE and the record of its rows, in one customer transaction (#1656). A
     * connection lost before the commit is rolled back by the server, so only a failed commit can
     * leave the outcome unknown.
     */
    private UpdateExecutionResult runCaptured(Connection connection, DataChangeCapture capture,
                                              RowSecurityRewriter.RewriteResult rewrite,
                                              Instant start, String effectiveSql,
                                              Duration effectiveTimeout,
                                              QueryExecutionRequest request) throws SQLException {
        connection.setAutoCommit(false);
        boolean commitSent = false;
        try {
            long affected = capture.run(connection, rewrite, 0);
            commitSent = true;
            capture.commit(connection);
            return new UpdateExecutionResult(affected, durationSince(start),
                    rewrite.appliedPolicyIds(), effectiveSql);
        } catch (SQLException ex) {
            rollback(connection, ex);
            log.debug("Recorded SQL execution failed for datasource {}: {}",
                    request.datasourceId(), ex.getMessage());
            throw translateWrite(ex, commitSent, effectiveTimeout, request);
        } catch (RuntimeException ex) {
            rollback(connection, ex);
            throw ex;
        }
    }

    private static void rollback(Connection connection, Exception cause) {
        try {
            connection.rollback();
        } catch (SQLException rollbackEx) {
            cause.addSuppressed(rollbackEx);
        }
    }

    /**
     * Ends the wait for an answer that never comes, which then fails like any lost connection. The
     * pool restores the connection's own value when it is returned; a shorter one is kept. This is
     * best effort: a driver that cannot do it, or predates it (JDBC 4.1), still runs the statement.
     */
    private static void boundNetworkWait(Connection connection, Duration effectiveTimeout) {
        int millis = (int) Math.min(Integer.MAX_VALUE,
                Duration.ofSeconds(toTimeoutSeconds(effectiveTimeout))
                        .plus(NETWORK_TIMEOUT_GRACE).toMillis());
        try {
            int current = connection.getNetworkTimeout();
            if (current <= 0 || current > millis) {
                connection.setNetworkTimeout(Runnable::run, millis);
            }
        } catch (SQLException | UnsupportedOperationException | AbstractMethodError ex) {
            log.debug("The driver has no network timeout: {}", ex.getMessage());
        }
    }

    private QueryExecutionException translateWrite(SQLException ex, boolean sent,
                                                   Duration effectiveTimeout,
                                                   QueryExecutionRequest request) {
        var locale = LocaleContextHolder.getLocale();
        if (!sent) {
            return sqlExceptionTranslator.translate(ex, effectiveTimeout, locale,
                    hidesValues(request));
        }
        var translated = sqlExceptionTranslator.translateSentWrite(ex, effectiveTimeout, locale,
                hidesValues(request));
        if (translated instanceof QueryExecutionFailedException failed && failed.outcomeUnknown()) {
            // The change may have been applied, so cached reads of these tables may be stale.
            resultCache.invalidateTables(request.datasourceId(), request.referencedTables());
        }
        return translated;
    }

    private long runTransactionalStatement(Connection connection,
                                           RowSecurityRewriter.RewriteResult rewrite,
                                           Duration effectiveTimeout) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(rewrite.sql())) {
            statement.setQueryTimeout(toTimeoutSeconds(effectiveTimeout));
            bind(statement, rewrite.binds());
            return runWrite(statement, true);
        }
    }

    /**
     * Executes one homogeneous INSERT run as a single {@code PreparedStatement} with
     * {@code addBatch()} per row, flushing {@code executeLargeBatch()} every {@code chunkSize}
     * rows. {@code SUCCESS_NO_INFO} counts as one affected row.
     */
    private long runInsertBatch(Connection connection, BatchInsertPlanner.BatchStep batch,
                                DbType dbType, Duration effectiveTimeout, int chunkSize)
            throws SQLException {
        long affected = 0;
        try (PreparedStatement statement = connection.prepareStatement(batch.templateSql())) {
            statement.setQueryTimeout(toTimeoutSeconds(effectiveTimeout));
            int pending = 0;
            for (var row : batch.rowBinds()) {
                bindBatchRow(statement, row, dbType);
                statement.addBatch();
                pending++;
                if (pending >= chunkSize) {
                    affected += sumBatchCounts(statement.executeLargeBatch());
                    pending = 0;
                }
            }
            if (pending > 0) {
                affected += sumBatchCounts(statement.executeLargeBatch());
            }
        }
        return affected;
    }

    /**
     * Binds one batched-INSERT row. String literals came out of SQL text where the server infers
     * the column type; PostgreSQL types a plain {@code setString} bind as {@code varchar} and then
     * rejects it against uuid/jsonb/enum columns (42804), so PG strings are sent with an
     * unspecified type ({@code Types.OTHER}) to preserve literal semantics.
     */
    private static void bindBatchRow(PreparedStatement statement, List<Object> row, DbType dbType)
            throws SQLException {
        for (int i = 0; i < row.size(); i++) {
            Object value = row.get(i);
            if (value instanceof String text && dbType == DbType.POSTGRESQL) {
                statement.setObject(i + 1, text, java.sql.Types.OTHER);
            } else {
                statement.setObject(i + 1, value);
            }
        }
    }

    private static long sumBatchCounts(long[] counts) {
        long sum = 0;
        for (long count : counts) {
            sum += count == java.sql.Statement.SUCCESS_NO_INFO ? 1 : Math.max(count, 0);
        }
        return sum;
    }

    /**
     * The statement as actually executed (#937): the rewriter already deparses bound predicate
     * values as {@code ?} placeholders, so this is the redacted form. {@code null} when nothing was
     * rewritten, so an unrewritten query never stores a copy of its own SQL.
     */
    private static String effectiveSql(RowSecurityRewriter.RewriteResult rewrite, String original) {
        return rewrite.sql().equals(original) ? null : rewrite.sql();
    }

    /** Whole-batch effective form — every statement, joined — or {@code null} when none changed. */
    private static String effectiveBatchSql(List<String> statements,
                                            RowSecurityRewriter.RewriteResult[] rewrites) {
        boolean anyRewritten = false;
        var joined = new java.util.StringJoiner(";\n");
        for (int i = 0; i < rewrites.length; i++) {
            anyRewritten |= !rewrites[i].sql().equals(statements.get(i));
            joined.add(rewrites[i].sql());
        }
        return anyRewritten ? joined.toString() : null;
    }

    private SelectExecutionResult runSelect(PreparedStatement statement, int effectiveMaxRows,
                                           long maxResultBytes, DbType dbType, Instant start,
                                           List<String> restrictedColumns,
                                           List<ColumnMaskDirective> columnMasks,
                                           java.util.Set<java.util.UUID> appliedRowSecurityPolicyIds,
                                           StatementMaskPlan maskPlan)
            throws SQLException {
        statement.setMaxRows(effectiveMaxRows + 1);
        try (var resultSet = statement.executeQuery()) {
            SelectExecutionResult result = rowMapper.materialize(resultSet, effectiveMaxRows,
                    maxResultBytes, dbType, durationSince(start), restrictedColumns, columnMasks,
                    null, maskPlan);
            return appliedRowSecurityPolicyIds.isEmpty()
                    ? result
                    : result.withRowSecurityPolicyIds(appliedRowSecurityPolicyIds);
        }
    }

    private UpdateExecutionResult runUpdate(PreparedStatement statement, Instant start,
                                            java.util.Set<java.util.UUID> appliedRowSecurityPolicyIds,
                                            String effectiveSql, boolean changesRows)
            throws SQLException {
        long affected = runWrite(statement, changesRows);
        return new UpdateExecutionResult(affected, durationSince(start), appliedRowSecurityPolicyIds,
                effectiveSql);
    }

    /**
     * Runs a statement that is not a read and returns the number of rows it changed.
     *
     * <p>A write may hand rows back: {@code RETURNING}, SQL Server {@code OUTPUT}, {@code EXPLAIN
     * ANALYZE} of a write. {@code executeLargeUpdate} refuses such a statement only after the server
     * has run it and, under auto-commit, committed it, so the request was recorded as failed for a
     * change that had happened. The rows are counted and dropped, never returned: no mask or row
     * cap is applied to them here. Only a row-changing statement's rows are a count of what it
     * changed; anything else that answers with rows (a plan) reports zero.
     */
    static long runWrite(PreparedStatement statement, boolean changesRows) throws SQLException {
        if (!statement.execute()) {
            return Math.max(updateCount(statement), 0L);
        }
        long rows = 0;
        try (var returned = statement.getResultSet()) {
            while (returned != null && returned.next()) {
                rows++;
            }
        }
        return changesRows ? rows : 0L;
    }

    /** {@code getLargeUpdateCount} is optional in JDBC; an uploaded driver may only have the int form. */
    private static long updateCount(PreparedStatement statement) throws SQLException {
        try {
            return statement.getLargeUpdateCount();
        } catch (UnsupportedOperationException | SQLFeatureNotSupportedException ex) {
            return statement.getUpdateCount();
        }
    }

    private static void bind(PreparedStatement statement, List<Object> binds) throws SQLException {
        for (int i = 0; i < binds.size(); i++) {
            statement.setObject(i + 1, binds.get(i));
        }
    }

    /**
     * Whether the request keeps values from its reader — a mask, a hidden column or a row-security
     * predicate — so that a driver error must not hand one back in its text.
     */
    private static boolean hidesValues(QueryExecutionRequest request) {
        return !request.columnMasks().isEmpty() || !request.restrictedColumns().isEmpty()
                || !request.rowSecurityPredicates().isEmpty();
    }

    private void refuseLexicallyAmbiguous(String sql, DbType dbType) {
        if (DialectSqlLexGuard.reject(sql, dbType)) {
            throw new QueryExecutionFailedException(msg(DialectSqlLexGuard.REASON_KEY), null, null,
                    0, null);
        }
    }

    private Duration durationSince(Instant start) {
        return Duration.between(start, clock.instant());
    }

    /**
     * Stamps the delivered size (#942) and, under a result-byte override — which only the data
     * budget sets — trims the rows past it, attributing the cut to the budget.
     * Runs over every SELECT result — JDBC, engine plugin, cache hit — so accounting is uniform.
     * As in the row mapper, the first row is always kept.
     */
    static SelectExecutionResult measureBytes(SelectExecutionResult result, Long maxBytes) {
        long total = 0;
        var rows = result.rows();
        for (int i = 0; i < rows.size(); i++) {
            long next = total + ResultByteEstimator.estimateRow(rows.get(i));
            if (maxBytes != null && next > maxBytes && i > 0) {
                return result.truncatedTo(i, SelectExecutionResult.TRUNCATED_DATA_BUDGET, total);
            }
            total = next;
        }
        return result.withResultBytes(total);
    }

    private static int toTimeoutSeconds(Duration timeout) {
        long seconds = timeout.toSeconds();
        if (seconds <= 0) {
            return 1;
        }
        return (int) Math.min(seconds, Integer.MAX_VALUE);
    }
}
