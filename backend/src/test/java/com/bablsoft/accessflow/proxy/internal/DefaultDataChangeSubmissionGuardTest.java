package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DataLifecycleDirectiveService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.proxy.api.DataChangePolicy;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordableException;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.StaticMessageSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultDataChangeSubmissionGuardTest {

    private static final String JOIN = "UPDATE a SET x = b.x FROM b WHERE a.id = b.id";
    private static final String ALIASED_DELETE = "DELETE a FROM a WHERE id = 1";

    @Mock DataChangeRecorder recorder;
    @Mock DataLifecycleDirectiveService lifecycleDirectiveService;

    private final StaticMessageSource messages = new StaticMessageSource();
    private final RowSecurityRewriter rewriter = new RowSecurityRewriter(messages);
    private final UUID organizationId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private DefaultDataChangeSubmissionGuard guard;

    @BeforeEach
    void setUp() {
        messages.setUseCodeAsDefaultMessage(true);
        guard = new DefaultDataChangeSubmissionGuard(recorder, lifecycleDirectiveService, rewriter,
                messages);
    }

    private void policy(boolean rejectUnrecordable) {
        when(recorder.policyFor(datasourceId))
                .thenReturn(Optional.of(new DataChangePolicy(10, rejectUnrecordable)));
    }

    private void softDeletes(String table) {
        when(lifecycleDirectiveService.resolveSoftDeletes(organizationId, datasourceId))
                .thenReturn(List.of(new SoftDeleteDirective(UUID.randomUUID(), table, "deleted_at")));
    }

    private static Supplier<SqlParseResult> parsed(QueryType type, String... statements) {
        return () -> new SqlParseResult(type, statements.length > 1, List.of(statements), Set.of());
    }

    private Optional<DataChangeUnrecordedReason> refusal(QueryType type, String... statements) {
        return guard.findRefusal(organizationId, datasourceId, DataChangeOrigin.Kind.QUERY_REQUEST,
                parsed(type, statements));
    }

    @Test
    void aStatementThatWritesNothingIsNotLookedAt() {
        policy(true);

        assertThat(refusal(QueryType.SELECT, "SELECT 1")).isEmpty();
        assertThat(refusal(QueryType.DDL, "DROP TABLE a")).isEmpty();
        verifyNoInteractions(lifecycleDirectiveService);
    }

    @Test
    void nothingIsParsedOrRefusedWithoutALedger() {
        when(recorder.policyFor(datasourceId)).thenReturn(Optional.empty());

        assertThat(guard.findRefusal(organizationId, datasourceId, DataChangeOrigin.Kind.QUERY_REQUEST, () -> {
            throw new AssertionError("parsed");
        })).isEmpty();
        verifyNoInteractions(lifecycleDirectiveService);
    }

    @Test
    void nothingIsRefusedWhereUnrecordableStatementsMayRun() {
        policy(false);

        assertThat(refusal(QueryType.UPDATE, JOIN)).isEmpty();
        verifyNoInteractions(lifecycleDirectiveService);
    }

    @Test
    void oneStatementOfABatchIsEnough() {
        policy(true);

        assertThat(refusal(QueryType.UPDATE, "UPDATE a SET x = 1", "DELETE FROM a WHERE x = 1 LIMIT 5"))
                .contains(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);
        assertThat(refusal(QueryType.UPDATE, "UPDATE a SET x = 1", "DELETE FROM a")).isEmpty();
    }

    @Test
    void aGroupMemberIsRefusedEvenWhenItsTextCouldBeRecorded() {
        policy(true);

        assertThat(guard.findRefusal(organizationId, datasourceId,
                DataChangeOrigin.Kind.REQUEST_GROUP_ITEM, parsed(QueryType.DELETE, "DELETE FROM a")))
                .contains(DataChangeUnrecordedReason.REQUEST_GROUP);
        assertThat(guard.findRefusal(organizationId, datasourceId,
                DataChangeOrigin.Kind.REQUEST_GROUP_ITEM,
                parsed(QueryType.INSERT, "INSERT INTO a VALUES (1)"))).isEmpty();
    }

    @Test
    void aSoftDeleteIsJudgedAsTheUpdateItRunsAs() {
        policy(true);
        assertThat(refusal(QueryType.DELETE, ALIASED_DELETE))
                .contains(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);

        softDeletes("a");
        assertThat(refusal(QueryType.DELETE, ALIASED_DELETE)).isEmpty();
    }

    @Test
    void whatTheRewriterRefusesIsJudgedAsWritten() {
        policy(true);
        softDeletes("a");

        assertThat(refusal(QueryType.DELETE, "DELETE FROM a USING b WHERE a.id = b.id"))
                .contains(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);
    }

    @Test
    void theRefusalCarriesItsReasonAndTheTextOfTheExecutor() {
        policy(true);

        assertThatThrownBy(() -> guard.requireRecordable(organizationId, datasourceId,
                DataChangeOrigin.Kind.QUERY_REQUEST, parsed(QueryType.UPDATE, JOIN)))
                .isInstanceOfSatisfying(DataChangeUnrecordableException.class, ex -> assertThat(ex.reason())
                        .isEqualTo(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT))
                .hasMessage("error.data_change.unsupported_statement");
        guard.requireRecordable(organizationId, datasourceId, DataChangeOrigin.Kind.QUERY_REQUEST,
                parsed(QueryType.UPDATE, "UPDATE a SET x = 1"));
        verify(recorder, never()).prepare(any());
    }

    /**
     * What is refused here is what the executor refuses before it asks the database anything, with
     * the same words; everything else reaches the database.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            UPDATE | UPDATE a SET x = 1 WHERE id = 1
            UPDATE | UPDATE a SET x = b.x FROM b WHERE a.id = b.id
            UPDATE | UPDATE a JOIN b ON a.id = b.id SET a.x = 1
            UPDATE | UPDATE a SET x = 1 ORDER BY id LIMIT 5
            UPDATE | WITH c AS (SELECT 1 AS id) UPDATE a SET x = 1 WHERE id IN (SELECT id FROM c)
            DELETE | DELETE FROM a WHERE id = 1
            DELETE | DELETE a FROM a WHERE id = 1
            DELETE | DELETE s FROM s WHERE id = 1
            DELETE | DELETE FROM s WHERE id = 1
            DELETE | DELETE FROM a USING b WHERE a.id = b.id
            DELETE | DELETE FROM a WHERE x = 1 LIMIT 5
            INSERT | INSERT INTO a VALUES (1)
            INSERT | INSERT INTO a VALUES (1) ON CONFLICT DO NOTHING
            INSERT | INSERT INTO a VALUES (1) ON CONFLICT (id) DO UPDATE SET x = 1
            INSERT | INSERT INTO a VALUES (1) ON DUPLICATE KEY UPDATE x = 1
            INSERT | WITH moved AS (DELETE FROM a RETURNING *) INSERT INTO b SELECT * FROM moved
            OTHER  | REPLACE INTO a VALUES (1)
            OTHER  | MERGE INTO a USING b ON a.id = b.id WHEN MATCHED THEN UPDATE SET x = 1
            OTHER  | EXPLAIN ANALYZE DELETE FROM a
            OTHER  | GRANT SELECT ON a TO u
            """)
    void submissionAndExecutionRefuseTheSame(QueryType type, String sql) throws Exception {
        assertRefusedAlike(parsed(type, sql).get());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "BEGIN; UPDATE a SET x = 1 WHERE id = 1; DELETE FROM a WHERE id = 2; COMMIT;",
            "BEGIN; UPDATE a SET x = 1 WHERE id = 1; DELETE FROM a WHERE x = 1 LIMIT 5; COMMIT;",
            "BEGIN; INSERT INTO a VALUES (1); INSERT INTO a VALUES (2); COMMIT;",
            "BEGIN; INSERT INTO a VALUES (1); UPDATE a SET x = b.x FROM b WHERE a.id = b.id; COMMIT;",
            "BEGIN; INSERT INTO a VALUES (1) ON CONFLICT (id) DO UPDATE SET x = 1; DELETE FROM s; COMMIT;"})
    void submissionAndExecutionRefuseTheSameBatches(String sql) throws Exception {
        var batch = new SqlParserServiceImpl(messages).parse(sql, DbType.POSTGRESQL);
        assertThat(batch.transactional()).isTrue();

        assertRefusedAlike(batch);
    }

    private void assertRefusedAlike(SqlParseResult submitted) throws SQLException {
        policy(true);
        softDeletes("s");
        var factory = new DataChangeCaptureFactory(recorder, messages);
        for (var kind : DataChangeOrigin.Kind.values()) {
            var refused = guard.findRefusal(organizationId, datasourceId, kind, () -> submitted)
                    .map(DataChangeRefusalMessages::key);

            assertThat(refusedByTheExecutor(factory, kind, submitted)).as("%s", kind).isEqualTo(refused);
        }
    }

    /** The executor's message when it refuses by the text, empty when it goes to the database. */
    private Optional<String> refusedByTheExecutor(DataChangeCaptureFactory factory,
                                                  DataChangeOrigin.Kind kind,
                                                  SqlParseResult submitted) throws SQLException {
        var request = new QueryExecutionRequest(datasourceId, String.join("; ", submitted.statements()),
                submitted.type(), null, null, List.of(), List.of(), List.of(), submitted.transactional(),
                submitted.statements(), List.of())
                .withDataChangeOrigin(new DataChangeOrigin(organizationId, kind, UUID.randomUUID()),
                        List.of());
        var capture = factory.open(request, DbType.POSTGRESQL, 30, 1_000);
        if (capture.isEmpty()) {
            return Optional.empty();
        }
        var database = new SQLException("asked the database");
        var connection = mock(Connection.class, invocation -> {
            throw database;
        });
        // A soft delete always comes with this filter, which the submission leaves out.
        var notDeleted = new RowSecurityDirective(UUID.randomUUID(), "s", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());
        var softDeletes = lifecycleDirectiveService.resolveSoftDeletes(organizationId, datasourceId);
        for (var statement : submitted.statements()) {
            try {
                capture.get().run(connection, rewriter.rewrite(statement, List.of(notDeleted), softDeletes), 0);
            } catch (QueryExecutionFailedException ex) {
                return Optional.of(ex.getMessage());
            } catch (SQLException ex) {
                assertThat((Throwable) ex).isSameAs(database);
            }
        }
        return Optional.empty();
    }
}
