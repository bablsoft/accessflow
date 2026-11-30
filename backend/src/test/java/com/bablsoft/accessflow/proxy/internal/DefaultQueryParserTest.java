package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryEngine;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultQueryParserTest {

    private final SqlParserService sqlParserService = mock(SqlParserService.class);
    private final QueryEngineCatalog engineCatalog = mock(QueryEngineCatalog.class);
    private final QueryEngine engine = mock(QueryEngine.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final ObservationRegistry observationRegistry = ObservationRegistry.create();
    private final DefaultQueryParser parser;

    {
        observationRegistry.observationConfig()
                .observationHandler(new DefaultMeterObservationHandler(meterRegistry));
        parser = new DefaultQueryParser(sqlParserService, engineCatalog, observationRegistry);
    }

    @Test
    void routesRelationalToSqlParser() {
        when(sqlParserService.parse("SELECT 1", DbType.POSTGRESQL))
                .thenReturn(new SqlParseResult(QueryType.SELECT, "SELECT 1"));
        var result = parser.parse("SELECT 1", DbType.POSTGRESQL);
        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        verify(sqlParserService).parse("SELECT 1", DbType.POSTGRESQL);
        verify(engineCatalog, never()).engineFor(any());
    }

    @Test
    void recordsParseObservationWithDbTypeAndSuccessOutcome() {
        when(sqlParserService.parse("SELECT 1", DbType.POSTGRESQL))
                .thenReturn(new SqlParseResult(QueryType.SELECT, "SELECT 1"));

        parser.parse("SELECT 1", DbType.POSTGRESQL);

        var timer = meterRegistry.get("accessflow.query.parse")
                .tags("db_type", "POSTGRESQL", "outcome", "success")
                .timer();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    void recordsFailureOutcomeWhenParserThrows() {
        when(sqlParserService.parse("bad", DbType.POSTGRESQL)).thenThrow(new IllegalStateException("parse failed"));

        assertThatThrownBy(() -> parser.parse("bad", DbType.POSTGRESQL))
                .isInstanceOf(IllegalStateException.class);

        assertThat(meterRegistry.get("accessflow.query.parse")
                .tags("db_type", "POSTGRESQL", "outcome", "failure")
                .timer().count()).isEqualTo(1);
    }

    @Test
    void routesMongoToEngineFromCatalog() {
        var mongoResult = new SqlParseResult(QueryType.SELECT, false,
                List.of("db.users.find({})"), Set.of("users"), false, false);
        when(engineCatalog.isEngineManaged(DbType.MONGODB)).thenReturn(true);
        when(engineCatalog.engineFor(DbType.MONGODB)).thenReturn(engine);
        when(engine.parse("db.users.find({})")).thenReturn(mongoResult);

        var result = parser.parse("db.users.find({})", DbType.MONGODB);

        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.referencedTables()).containsExactly("users");
        verify(sqlParserService, never()).parse(anyString());
        verify(sqlParserService, never()).parse(anyString(), any());
    }

    /** The dialect decides whether SHOW / DESCRIBE are read as metadata statements (#1246). */
    @Test
    void handsTheDialectToTheSqlParser() {
        when(sqlParserService.parse("SHOW TABLES", DbType.MYSQL))
                .thenReturn(new SqlParseResult(QueryType.SELECT, "SHOW TABLES"));

        var result = parser.parse("SHOW TABLES", DbType.MYSQL);

        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        verify(sqlParserService, never()).parse(anyString());
    }
}
