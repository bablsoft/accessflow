package com.bablsoft.accessflow.proxy.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bablsoft.accessflow.core.api.ColumnReference;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.util.Locale;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SqlParserServiceImplTest {

    private final MessageSource messageSource = mock(MessageSource.class);
    private SqlParserServiceImpl service;

    @BeforeEach
    void setUp() {
        when(messageSource.getMessage(anyString(), any(), any(Locale.class))).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return switch (key) {
                case "error.sql_empty" -> "SQL must not be empty";
                case "error.sql_parse_failed" -> "Failed to parse SQL";
                case "error.sql_no_statement" -> "SQL must contain a statement";
                case "error.sql_multiple_statements" -> "Multiple SQL statements are not allowed";
                case "error.transaction_mixed_select_dml" -> "Transactions cannot mix SELECT with DML";
                case "error.transaction_select_only" -> "SELECT does not require a transaction";
                case "error.transaction_ddl_not_allowed" -> "DDL not allowed inside a transaction";
                case "error.transaction_other_not_allowed" -> "Only INSERT/UPDATE/DELETE allowed inside a transaction";
                case "error.transaction_nested_not_allowed" -> "Nested transactions are not allowed";
                case "error.transaction_rollback_not_allowed" -> "ROLLBACK is not allowed";
                case "error.transaction_savepoint_not_allowed" -> "SAVEPOINT is not allowed";
                case "error.transaction_unmatched_begin" -> "Missing closing COMMIT";
                case "error.transaction_unmatched_commit" -> "COMMIT without matching BEGIN";
                case "error.transaction_empty_body" -> "Empty transaction body";
                case "error.sql_embedded_write_not_allowed" -> "Data-modifying WITH / SELECT INTO not allowed";
                default -> key;
            };
        });
        service = new SqlParserServiceImpl(messageSource);
    }

    @Test
    void parsesSimpleSelect() {
        SqlParseResult result = service.parse("SELECT * FROM users");

        assertThat(result.type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void recordsReferencedColumnsForADataQuery() {
        var result = service.parse("SELECT national_id FROM customer WHERE ssn = '1'");

        assertThat(result.columnsAnalyzed()).isTrue();
        assertThat(result.referencedColumns()).containsExactlyInAnyOrder(
                new ColumnReference(java.util.Set.of("customer"), "national_id"),
                new ColumnReference(java.util.Set.of("customer"), "ssn"));
    }

    @Test
    void aTransactionReportsEveryKindOfWriteItHoldsBesideItsRepresentativeType() {
        var result = service.parse("BEGIN; INSERT INTO audit (id) VALUES (1); "
                + "DELETE FROM customers; UPDATE accounts SET locked = true; COMMIT;");

        assertThat(result.type()).isEqualTo(QueryType.INSERT);
        assertThat(result.statementTypes()).containsExactlyInAnyOrder(
                QueryType.INSERT, QueryType.DELETE, QueryType.UPDATE);
    }

    @Test
    void anUpsertIsAnInsertThatAlsoReportsItsUpdate() {
        var result = service.parse("INSERT INTO salaries (id, amount) VALUES (7, 0) "
                + "ON CONFLICT (id) DO UPDATE SET amount = 0");

        assertThat(result.type()).isEqualTo(QueryType.INSERT);
        assertThat(result.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE);
    }

    @Test
    void aMergeReportsTheWritesOfItsBranches() {
        var result = service.parse("MERGE INTO salaries t USING staging s ON (t.id = s.id) "
                + "WHEN MATCHED THEN DELETE WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id)");

        assertThat(result.type()).isEqualTo(QueryType.OTHER);
        assertThat(result.statementTypes()).containsExactlyInAnyOrder(
                QueryType.OTHER, QueryType.INSERT, QueryType.DELETE);
    }

    @Test
    void anUpsertInsideATransactionAddsItsUpdateToTheBatch() {
        var result = service.parse("BEGIN; INSERT INTO a (id) VALUES (1); "
                + "INSERT INTO b (id, v) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET v = 0; COMMIT;");

        assertThat(result.type()).isEqualTo(QueryType.INSERT);
        assertThat(result.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE);
    }

    @Test
    void theUpdateOfAnUpsertIsReportedAsFilteredAlthoughTheStatementHasNoWhere() {
        var upsert = service.parse("INSERT INTO salaries (id, amount) VALUES (7, 0) "
                + "ON CONFLICT (id) DO UPDATE SET amount = 0");
        var merge = service.parse("MERGE INTO salaries t USING staging s ON (t.id = s.id) "
                + "WHEN MATCHED THEN DELETE WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id)");

        assertThat(upsert.hasWhereClause()).isFalse();
        assertThat(upsert.filteredWriteTypes()).containsExactly(QueryType.UPDATE);
        assertThat(merge.hasWhereClause()).isFalse();
        assertThat(merge.filteredWriteTypes()).containsExactly(QueryType.DELETE);
    }

    @Test
    void aPlainStatementReportsNoFilteredWriteOfThatKind() {
        assertThat(service.parse("UPDATE salaries SET amount = 0").filteredWriteTypes()).isEmpty();
        assertThat(service.parse("UPDATE salaries SET amount = 0 WHERE id = 1")
                .filteredWriteTypes()).isEmpty();
        assertThat(service.parse("INSERT INTO salaries (id) VALUES (1)").filteredWriteTypes())
                .isEmpty();
        assertThat(service.parse("INSERT OVERWRITE TABLE salaries SELECT id FROM staging")
                .filteredWriteTypes()).isEmpty();
    }

    @Test
    void anUpsertInsideATransactionKeepsItsUpdateFiltered() {
        var result = service.parse("BEGIN; INSERT INTO a (id) VALUES (1); "
                + "INSERT INTO b (id, v) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET v = 0; COMMIT;");

        assertThat(result.hasWhereClause()).isFalse();
        assertThat(result.filteredWriteTypes()).containsExactly(QueryType.UPDATE);
    }

    @Test
    void anUnfilteredUpdateBesideAnUpsertLeavesTheBatchWithAnUnfilteredUpdate() {
        var result = service.parse("BEGIN; "
                + "INSERT INTO b (id, v) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET v = 0; "
                + "UPDATE b SET v = 0; COMMIT;");

        assertThat(result.hasWhereClause()).isFalse();
        assertThat(result.filteredWriteTypes()).isEmpty();
    }

    @Test
    void anUnfilteredDeleteBesideAnUpsertDoesNotUnfilterTheUpdate() {
        var result = service.parse("BEGIN; "
                + "INSERT INTO b (id, v) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET v = 0; "
                + "DELETE FROM b; COMMIT;");

        assertThat(result.hasWhereClause()).isFalse();
        assertThat(result.statementTypes()).containsExactlyInAnyOrder(
                QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
        assertThat(result.filteredWriteTypes()).containsExactly(QueryType.UPDATE);
    }

    @Test
    void anOverwritingInsertInsideATransactionIsABlanketDelete() {
        var result = service.parse("BEGIN; INSERT INTO a (id) VALUES (1); "
                + "INSERT OVERWRITE TABLE b SELECT id FROM s; COMMIT;");

        assertThat(result.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.DELETE);
        assertThat(result.filteredWriteTypes()).isEmpty();
    }

    @Test
    void aSingleStatementReportsItsOwnTypeOnly() {
        assertThat(service.parse("DELETE FROM customers WHERE id = 1").statementTypes())
                .containsExactly(QueryType.DELETE);
        assertThat(service.parse("BEGIN; INSERT INTO a (id) VALUES (1); "
                + "INSERT INTO b (id) VALUES (2); COMMIT;").statementTypes())
                .containsExactly(QueryType.INSERT);
    }

    @Test
    void transactionUnionsColumnsOfEveryStatement() {
        var result = service.parse(
                "BEGIN; UPDATE a SET x = 1; DELETE FROM b WHERE y = 2; COMMIT;");

        assertThat(result.columnsAnalyzed()).isTrue();
        assertThat(result.referencedColumns()).containsExactlyInAnyOrder(
                new ColumnReference(java.util.Set.of("a"), "x"),
                new ColumnReference(java.util.Set.of("b"), "y"));
    }

    @Test
    void ddlIsColumnAnalyzedThroughItsEmbeddedQuery() {
        var result = service.parse("CREATE TABLE copy AS SELECT ssn FROM users");

        assertThat(result.columnsAnalyzed()).isTrue();
        assertThat(result.referencedColumns())
                .contains(new ColumnReference(java.util.Set.of("users"), "ssn"));
    }

    @Test
    void aTopLevelUnionReportsNoWhereInsteadOfFailing() {
        assertThat(service.parse("SELECT id FROM a WHERE x = 1 UNION SELECT id FROM b")
                .hasWhereClause()).isFalse();
    }

    @Test
    void parenthesisedTableStatementInFromIsRefused() {
        assertThatThrownBy(() -> service.parse("SELECT t.ssn FROM (TABLE users) t"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void tableStatementIsAnalyzedAsAWholeRowRead() {
        var result = service.parse("TABLE users");

        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.referencedColumns())
                .containsExactly(ColumnReference.wildcard(java.util.Set.of("users")));
    }

    @Test
    void detectsWhereClauseOnSelect() {
        assertThat(service.parse("SELECT * FROM users WHERE id = 1").hasWhereClause()).isTrue();
        assertThat(service.parse("SELECT * FROM users").hasWhereClause()).isFalse();
    }

    @Test
    void detectsLimitClauseOnSelect() {
        assertThat(service.parse("SELECT * FROM users LIMIT 10").hasLimitClause()).isTrue();
        assertThat(service.parse("SELECT * FROM users").hasLimitClause()).isFalse();
    }

    @Test
    void detectsWhereClauseOnUpdateAndDelete() {
        assertThat(service.parse("UPDATE users SET active = false WHERE id = 1").hasWhereClause())
                .isTrue();
        assertThat(service.parse("DELETE FROM users WHERE id = 1").hasWhereClause()).isTrue();
        assertThat(service.parse("DELETE FROM users").hasWhereClause()).isFalse();
    }

    @Test
    void updateAndDeleteNeverReportLimit() {
        assertThat(service.parse("DELETE FROM users WHERE id = 1").hasLimitClause()).isFalse();
    }

    @Test
    void transactionalBatchHasNoWhereClauseWhenOneUpdateOrDeleteLacksIt() {
        var unfilteredUpdate = service.parse(
                "BEGIN; UPDATE users SET active = false; DELETE FROM users WHERE id = 1; COMMIT;");
        var unfilteredDelete = service.parse(
                "BEGIN; UPDATE users SET active = false WHERE id = 1; DELETE FROM users; COMMIT;");

        assertThat(unfilteredUpdate.transactional()).isTrue();
        assertThat(unfilteredUpdate.hasWhereClause()).isFalse();
        assertThat(unfilteredDelete.hasWhereClause()).isFalse();
    }

    @Test
    void transactionalBatchHasAWhereClauseWhenEveryUpdateAndDeleteDoes() {
        var result = service.parse("BEGIN; INSERT INTO users (id) VALUES (1); "
                + "UPDATE users SET active = false WHERE id = 1; DELETE FROM users WHERE id = 2; COMMIT;");

        assertThat(result.hasWhereClause()).isTrue();
    }

    @Test
    void transactionalBatchOfInsertsHasNoWhereClause() {
        var result = service.parse("BEGIN; INSERT INTO users (id) VALUES (1); "
                + "INSERT INTO users (id) SELECT id FROM staging WHERE id > 1; COMMIT;");

        assertThat(result.hasWhereClause()).isFalse();
    }

    @Test
    void reportsQueryShapesOnASingleStatement() {
        var result = service.parse("SELECT u.id, count(*) FROM users u JOIN orders o ON o.user_id = u.id GROUP BY u.id");

        assertThat(result.shapesAnalyzed()).isTrue();
        assertThat(result.shapes()).containsExactlyInAnyOrder(QueryShape.JOIN, QueryShape.AGGREGATE,
                QueryShape.GROUP_BY);
    }

    @Test
    void aSimpleQueryIsAnalyzedWithNoShapes() {
        var result = service.parse("SELECT id FROM users WHERE id = 1");

        assertThat(result.shapesAnalyzed()).isTrue();
        assertThat(result.shapes()).isEmpty();
    }

    @Test
    void transactionalBatchUnionsShapesAcrossStatements() {
        var result = service.parse("BEGIN; UPDATE users SET active = false WHERE id IN (SELECT user_id FROM bans);"
                + " DELETE FROM orders USING users WHERE orders.user_id = users.id; COMMIT;");

        assertThat(result.transactional()).isTrue();
        assertThat(result.shapesAnalyzed()).isTrue();
        assertThat(result.shapes()).containsExactlyInAnyOrder(QueryShape.SUBQUERY, QueryShape.JOIN);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CREATE TABLE t (id INT)",
            "CREATE INDEX idx_users_name ON users (name)",
            "ALTER TABLE users ADD COLUMN age INT",
            "DROP TABLE users",
            "TRUNCATE TABLE users"
    })
    void commonDdlIsShapeAnalyzed(String sql) {
        var result = service.parse(sql);

        assertThat(result.shapesAnalyzed()).isTrue();
        assertThat(result.shapes()).isEmpty();
    }

    @Test
    void aStatementTheDetectorCannotWalkIsReportedAsNotShapeAnalyzed() {
        // JSqlParser's finder raises on CREATE SCHEMA; parsing still succeeds, the shape is unknown.
        var result = service.parse("CREATE SCHEMA reporting");

        assertThat(result.type()).isEqualTo(QueryType.DDL);
        assertThat(result.shapesAnalyzed()).isFalse();
        assertThat(result.shapes()).isEmpty();
    }

    @Test
    void parsesSelectWithCte() {
        SqlParseResult result =
                service.parse("WITH t AS (SELECT 1 AS x) SELECT x FROM t");

        assertThat(result.type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void parsesSelectWithJoin() {
        SqlParseResult result = service.parse(
                "SELECT u.id, o.id FROM users u JOIN orders o ON o.user_id = u.id");

        assertThat(result.type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void parsesInsert() {
        SqlParseResult result =
                service.parse("INSERT INTO users (id, email) VALUES (1, 'a@b.c')");

        assertThat(result.type()).isEqualTo(QueryType.INSERT);
    }

    @Test
    void parsesUpdate() {
        SqlParseResult result =
                service.parse("UPDATE users SET email = 'x@y.z' WHERE id = 1");

        assertThat(result.type()).isEqualTo(QueryType.UPDATE);
    }

    @Test
    void parsesDelete() {
        SqlParseResult result = service.parse("DELETE FROM users WHERE id = 1");

        assertThat(result.type()).isEqualTo(QueryType.DELETE);
    }

    @Test
    void parsesCreateTableAsDdl() {
        SqlParseResult result = service.parse("CREATE TABLE t (id INT)");

        assertThat(result.type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void parsesAlterTableAsDdl() {
        SqlParseResult result =
                service.parse("ALTER TABLE users ADD COLUMN nickname VARCHAR(50)");

        assertThat(result.type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void parsesDropTableAsDdl() {
        SqlParseResult result = service.parse("DROP TABLE users");

        assertThat(result.type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void parsesDropDatabaseAsDdl() {
        assertThat(service.parse("DROP DATABASE shop").type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void parsesTruncateAsDdl() {
        SqlParseResult result = service.parse("TRUNCATE TABLE users");

        assertThat(result.type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void parsesCreateIndexAsDdl() {
        SqlParseResult result =
                service.parse("CREATE INDEX idx_users_email ON users (email)");

        assertThat(result.type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void parsesCreateViewAsDdl() {
        SqlParseResult result = service.parse(
                "CREATE VIEW active_users AS SELECT id FROM users WHERE active = TRUE");

        assertThat(result.type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void mergeStatementClassifiedAsOther() {
        SqlParseResult result = service.parse(
                "MERGE INTO users u USING staging s ON u.id = s.id "
                        + "WHEN MATCHED THEN UPDATE SET u.email = s.email");

        assertThat(result.type()).isEqualTo(QueryType.OTHER);
    }

    @Test
    void rejectsInvalidSyntax() {
        assertThatThrownBy(() -> service.parse("SELEKT * FROM users"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("Failed to parse SQL");
    }

    @Test
    void rejectsEmptyString() {
        assertThatThrownBy(() -> service.parse(""))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("must not be empty");
    }

    @Test
    void rejectsWhitespaceOnly() {
        assertThatThrownBy(() -> service.parse("   \n\t "))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsNull() {
        assertThatThrownBy(() -> service.parse(null))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsStackedStatements() {
        assertThatThrownBy(() -> service.parse("SELECT 1; DROP TABLE users;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("Multiple SQL statements");
    }

    // ── transactional submissions ────────────────────────────────────────────

    @Test
    void parsesDmlTransactionWithBeginCommit() {
        SqlParseResult result = service.parse("""
                BEGIN;
                INSERT INTO t(id) VALUES (1);
                INSERT INTO t(id) VALUES (2);
                COMMIT;""");

        assertThat(result.type()).isEqualTo(QueryType.INSERT);
        assertThat(result.transactional()).isTrue();
        assertThat(result.statements()).hasSize(2);
        assertThat(result.statements().get(0)).contains("INSERT INTO t");
        assertThat(result.statements().get(1)).contains("VALUES (2)");
    }

    @Test
    void parsesUpdateTransactionRepresentativeTypeIsUpdate() {
        SqlParseResult result = service.parse(
                "BEGIN; UPDATE t SET v=1 WHERE id=1; UPDATE t SET v=2 WHERE id=2; COMMIT;");

        assertThat(result.type()).isEqualTo(QueryType.UPDATE);
        assertThat(result.transactional()).isTrue();
        assertThat(result.statements()).hasSize(2);
    }

    @Test
    void acceptsStartTransactionMarker() {
        SqlParseResult result = service.parse(
                "START TRANSACTION; INSERT INTO t(id) VALUES(1); COMMIT;");

        assertThat(result.transactional()).isTrue();
        assertThat(result.statements()).hasSize(1);
    }

    @Test
    void acceptsBeginTransactionMarker() {
        SqlParseResult result = service.parse(
                "BEGIN TRANSACTION; INSERT INTO t(id) VALUES(1); COMMIT;");

        assertThat(result.transactional()).isTrue();
    }

    @Test
    void acceptsBeginWorkMarker() {
        SqlParseResult result = service.parse(
                "BEGIN WORK; INSERT INTO t(id) VALUES(1); COMMIT WORK;");

        assertThat(result.transactional()).isTrue();
    }

    @Test
    void acceptsLowercaseAndMixedCaseMarkers() {
        SqlParseResult result = service.parse(
                "begin; INSERT INTO t(id) VALUES(1); Commit;");

        assertThat(result.transactional()).isTrue();
        assertThat(result.type()).isEqualTo(QueryType.INSERT);
    }

    @Test
    void acceptsEndAsClosingMarker() {
        SqlParseResult result = service.parse(
                "BEGIN; INSERT INTO t(id) VALUES(1); END;");

        assertThat(result.transactional()).isTrue();
    }

    @Test
    void acceptsLeadingLineAndBlockComments() {
        SqlParseResult result = service.parse("""
                -- prepare batch
                /* multi
                   line */
                BEGIN;
                INSERT INTO t(id) VALUES(1);
                COMMIT;""");

        assertThat(result.transactional()).isTrue();
    }

    @Test
    void acceptsIssueExamplePayload() {
        SqlParseResult result = service.parse("""
                BEGIN; -- start a transaction
                INSERT INTO card.pending_activation_cards_report (id, user_id, card_ids, generation_date)
                SELECT uuid_generate_v4(), user_id, STRING_AGG(id::text, ','), '2026-05-07'
                FROM card.card
                WHERE card_status = 'CREATED' AND card_type = 'PHYSICAL_DEBIT'
                AND user_id NOT IN (SELECT user_id FROM card.pending_activation_cards_report WHERE generation_date = '2026-05-07')
                GROUP BY user_id;
                INSERT INTO card.event_outbox(id, reference_id, type, created_at, event)
                VALUES(uuid_generate_v4(), 'a89117ae-c760-4f83-acd3-20b24e9a4abd', 'PENDING_ACTIVATION_CARDS_REPORT_POPULATED', now(), '{"eventId":"ea159aaf-9f96-4a91-854e-83fbac8c53ce","generationDate":"2026-05-07"}');
                COMMIT; -- commit the change (or roll it back later)
                """);

        assertThat(result.transactional()).isTrue();
        assertThat(result.type()).isEqualTo(QueryType.INSERT);
        assertThat(result.statements()).hasSize(2);
    }

    @Test
    void rejectsMixedSelectAndDmlInsideTransaction() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; SELECT * FROM t; INSERT INTO t(id) VALUES(1); COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("mix SELECT");
    }

    @Test
    void rejectsSelectOnlyTransaction() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; SELECT 1; SELECT 2; COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("SELECT does not require");
    }

    @Test
    void rejectsDdlInsideTransaction() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; CREATE TABLE t(id int); INSERT INTO t(id) VALUES(1); COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("DDL not allowed");
    }

    @Test
    void rejectsRollbackInsideTransaction() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; ROLLBACK; INSERT INTO t(id) VALUES(1); COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("ROLLBACK");
    }

    @Test
    void rejectsBeginWithoutCommitWhenLastStatementIsRollback() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; INSERT INTO t(id) VALUES(1); ROLLBACK;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("Missing closing COMMIT");
    }

    @Test
    void rejectsSavepointInsideTransaction() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; SAVEPOINT sp1; INSERT INTO t(id) VALUES(1); COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("SAVEPOINT");
    }

    @Test
    void rejectsEmptyTransactionBody() {
        assertThatThrownBy(() -> service.parse("BEGIN; COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("Empty transaction");
    }

    @Test
    void rejectsUnmatchedBegin() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; INSERT INTO t(id) VALUES(1);"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("Missing closing COMMIT");
    }

    @Test
    void rejectsUnmatchedCommit() {
        assertThatThrownBy(() -> service.parse(
                "INSERT INTO t(id) VALUES(1); COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("COMMIT without matching BEGIN");
    }

    @Test
    void referencedTablesUnqualifiedSelect() {
        SqlParseResult result = service.parse("SELECT * FROM users");

        assertThat(result.referencedTables()).containsExactly("users");
    }

    @Test
    void referencedTablesQualifiedSelect() {
        SqlParseResult result = service.parse("SELECT * FROM public.users");

        assertThat(result.referencedTables()).containsExactly("public.users");
    }

    @Test
    void referencedTablesJoinAcrossSchemas() {
        SqlParseResult result = service.parse(
                "SELECT u.id, o.id FROM users u JOIN public.orders o ON o.user_id = u.id");

        assertThat(result.referencedTables()).containsExactlyInAnyOrder("users", "public.orders");
    }

    @Test
    void referencedTablesCteAliasNotCounted() {
        SqlParseResult result = service.parse(
                "WITH t AS (SELECT * FROM real_table) SELECT * FROM t");

        assertThat(result.referencedTables()).containsExactly("real_table");
    }

    @Test
    void referencedTablesSubqueryInJoin() {
        SqlParseResult result = service.parse(
                "SELECT * FROM a JOIN (SELECT id FROM b) s ON s.id = a.id");

        assertThat(result.referencedTables()).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void referencedTablesInsert() {
        SqlParseResult result =
                service.parse("INSERT INTO public.users (id, email) VALUES (1, 'a@b.c')");

        assertThat(result.referencedTables()).containsExactly("public.users");
    }

    @Test
    void referencedTablesUpdate() {
        SqlParseResult result = service.parse("UPDATE public.users SET email='a@b.c' WHERE id=1");

        assertThat(result.referencedTables()).containsExactly("public.users");
    }

    @Test
    void referencedTablesDelete() {
        SqlParseResult result = service.parse("DELETE FROM public.users WHERE id=1");

        assertThat(result.referencedTables()).containsExactly("public.users");
    }

    @Test
    void referencedTablesQuotedMixedCaseLowercased() {
        SqlParseResult result = service.parse("SELECT * FROM \"Public\".\"Users\"");

        assertThat(result.referencedTables()).containsExactly("public.users");
    }

    @Test
    void referencedTablesUnionAcrossTransactionalBatch() {
        SqlParseResult result = service.parse(
                "BEGIN; INSERT INTO a (id) VALUES (1); UPDATE b SET x=1 WHERE y=2; COMMIT;");

        assertThat(result.referencedTables()).containsExactlyInAnyOrder("a", "b");
        assertThat(result.transactional()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "WITH d AS (DELETE FROM secret RETURNING *) SELECT count(*) FROM d",
            "WITH d AS (UPDATE secret SET a = 1 RETURNING *) SELECT * FROM d",
            "WITH d AS (INSERT INTO secret (a) VALUES (1) RETURNING *) SELECT * FROM d",
            "SELECT * FROM (WITH d AS (DELETE FROM secret RETURNING *) SELECT * FROM d) x",
            "SELECT * FROM t WHERE a = (WITH d AS (DELETE FROM secret RETURNING *) SELECT 1 FROM d)",
            "SELECT 1 UNION ALL (WITH d AS (DELETE FROM secret RETURNING *) SELECT 1 FROM d)",
            "WITH d AS (DELETE FROM secret RETURNING *) UPDATE t SET a = 1",
            "WITH d AS (DELETE FROM secret RETURNING *) INSERT INTO t SELECT * FROM d",
            "WITH d AS (UPDATE secret SET a = 1 RETURNING *) DELETE FROM t",
            "SELECT * INTO new_t FROM t",
            "SELECT * INTO #tmp FROM t",
            "SELECT a INTO OUTFILE '/tmp/x' FROM t",
            "SELECT a INTO DUMPFILE '/tmp/x' FROM t",
            "SELECT a FROM t INTO OUTFILE '/tmp/x'"
    })
    void rejectsStatementsThatWriteFromInsideAQueryShape(String sql) {
        assertThatThrownBy(() -> service.parse(sql))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("Data-modifying WITH / SELECT INTO not allowed");
    }

    @Test
    void rejectsDataModifyingCteInsideTransactionEnvelope() {
        assertThatThrownBy(() -> service.parse(
                "BEGIN; WITH d AS (DELETE FROM secret RETURNING id) INSERT INTO t SELECT id FROM d; COMMIT;"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("Data-modifying WITH / SELECT INTO not allowed");
    }

    @Test
    void stillAcceptsReadOnlyCteAndRecursiveCte() {
        assertThat(service.parse("WITH s AS (SELECT * FROM secret) SELECT * FROM s").type())
                .isEqualTo(QueryType.SELECT);
        assertThat(service.parse("WITH RECURSIVE r AS (SELECT 1 AS n UNION ALL "
                + "SELECT n + 1 FROM r WHERE n < 3) SELECT * FROM r").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void referencedTablesIncludeSubqueryInWindowPartitionBy() {
        SqlParseResult result = service.parse(
                "SELECT row_number() OVER (PARTITION BY (SELECT s FROM secret LIMIT 1)) FROM t");

        assertThat(result.referencedTables()).containsExactlyInAnyOrder("t", "secret");
    }

    @Test
    void referencedTablesIncludeSubqueryInAggregateOrderBy() {
        SqlParseResult result = service.parse(
                "SELECT string_agg(a, ',' ORDER BY (SELECT s FROM secret LIMIT 1)) FROM t");

        assertThat(result.referencedTables()).containsExactlyInAnyOrder("t", "secret");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM t ORDER BY (SELECT s FROM secret LIMIT 1)",
            "SELECT * FROM t LIMIT (SELECT count(*) FROM secret)",
            "SELECT * FROM t OFFSET (SELECT count(*) FROM secret)",
            "SELECT * FROM t FETCH FIRST (SELECT count(*) FROM secret) ROWS ONLY",
            "UPDATE t SET a = 1 RETURNING (SELECT s FROM secret LIMIT 1)",
            "INSERT INTO t (a) VALUES (1) ON CONFLICT (a) DO UPDATE SET a = (SELECT s FROM secret LIMIT 1)"
    })
    void referencedTablesIncludeSubqueriesInTrailingClauses(String sql) {
        assertThat(service.parse(sql).referencedTables()).contains("t", "secret");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM secret WHERE EXISTS (SELECT 1 FROM (SELECT 1) AS secret)",
            "SELECT (SELECT count(*) FROM secret) FROM (SELECT 1) secret",
            "WITH secret AS (SELECT * FROM secret) SELECT * FROM secret",
            "SELECT * FROM t, LATERAL (SELECT * FROM secret) secret",
            "SELECT * FROM XMLTABLE('/r/v' PASSING (SELECT xmlagg(xmlelement(name v, s)) FROM secret) "
                    + "COLUMNS v text PATH '.') x",
            "SELECT (ARRAY['x'])[(SELECT count(*) FROM secret)]",
            "SELECT TOP ((SELECT count(*) FROM secret)) * FROM t"
    })
    void aliasesAndTableFunctionsNeverHideARealTable(String sql) {
        assertThat(service.parse(sql).referencedTables()).contains("secret");
    }

    @Test
    void cteNamesAreExcludedOnlyWhereTheyAreInScope() {
        assertThat(service.parse("WITH a AS (SELECT * FROM secret), b AS (SELECT * FROM a) "
                + "SELECT * FROM b").referencedTables()).containsExactly("secret");
        assertThat(service.parse("SELECT * FROM (WITH s AS (SELECT 1) SELECT * FROM s) x, s")
                .referencedTables()).containsExactly("s");
        assertThat(service.parse("WITH s AS (SELECT 1) SELECT * FROM public.s")
                .referencedTables()).containsExactly("public.s");
        assertThat(service.parse("WITH b AS (SELECT * FROM a), a AS (SELECT 1) SELECT * FROM b")
                .referencedTables()).containsExactly("a");
        assertThat(service.parse("WITH a AS (SELECT 1) UPDATE t SET x = (SELECT 1 FROM a)")
                .referencedTables()).containsExactly("t");
    }

    @Test
    void aSqlTextFunctionMakesTheStatementAnswerForATableItCannotName() {
        var result = service.parse(
                "SELECT query_to_xml('select * from payroll.salaries', true, false, '')");

        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.referencedTables()).containsExactly("*");
        assertThat(result.columnsAnalyzed()).isFalse();
    }

    @Test
    void aSqlTextFunctionBesideANamedTableKeepsTheNameToo() {
        var result = service.parse("SELECT o.id, table_to_xml('payroll.salaries', true, false, '')"
                + " FROM orders o");

        assertThat(result.referencedTables()).containsExactlyInAnyOrder("orders", "*");
        assertThat(result.columnsAnalyzed()).isFalse();
    }

    @Test
    void anOrdinaryFunctionCallChangesNothing() {
        var result = service.parse("SELECT lower(name) FROM customer");

        assertThat(result.referencedTables()).containsExactly("customer");
        assertThat(result.columnsAnalyzed()).isTrue();
    }
}
