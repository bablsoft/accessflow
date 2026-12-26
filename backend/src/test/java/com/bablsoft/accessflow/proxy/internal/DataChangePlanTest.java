package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class DataChangePlanTest {

    private static DataChangePlan.Recordable recordable(String sql) {
        assertThat(DataChangePlan.of(sql)).isInstanceOf(DataChangePlan.Recordable.class);
        return (DataChangePlan.Recordable) DataChangePlan.of(sql);
    }

    private static DataChangePlan.Unrecordable unrecordable(String sql) {
        assertThat(DataChangePlan.of(sql)).isInstanceOf(DataChangePlan.Unrecordable.class);
        return (DataChangePlan.Unrecordable) DataChangePlan.of(sql);
    }

    @Test
    void anUpdateIsReadUnderItsOwnWhere() {
        var plan = recordable("UPDATE app.users u SET u.name = 'x', \"Email\" = NULL "
                + "WHERE u.id = 5 AND u.tenant = ?");

        assertThat(plan.operation()).isEqualTo(DataChangeOperation.UPDATE);
        assertThat(plan.tableName()).isEqualTo("app.users");
        assertThat(plan.updatedColumns()).containsExactly("name", "\"Email\"");
        assertThat(plan.lockingRead())
                .isEqualTo("SELECT * FROM app.users u WHERE u.id = 5 AND u.tenant = ? FOR UPDATE");
    }

    @Test
    void aStatementWithoutAWhereReadsTheWholeTable() {
        var plan = recordable("DELETE FROM users");

        assertThat(plan.operation()).isEqualTo(DataChangeOperation.DELETE);
        assertThat(plan.updatedColumns()).isEmpty();
        assertThat(plan.lockingRead()).isEqualTo("SELECT * FROM users FOR UPDATE");
        assertThat(plan.whereFunctions()).isEmpty();
    }

    @Test
    void aSubqueryInTheWhereIsKept() {
        assertThat(recordable("DELETE FROM a WHERE id IN (SELECT a_id FROM b)").lockingRead())
                .isEqualTo("SELECT * FROM a WHERE id IN (SELECT a_id FROM b) FOR UPDATE");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE a SET x = b.x FROM b WHERE a.id = b.id",
            "UPDATE a JOIN b ON a.id = b.id SET a.x = 1",
            "UPDATE a, b SET a.x = 1 WHERE a.id = b.id",
            "UPDATE a SET x = 1 ORDER BY id LIMIT 5",
            "WITH c AS (SELECT 1 AS id) UPDATE a SET x = 1 WHERE id IN (SELECT id FROM c)",
            "DELETE FROM a USING b WHERE a.id = b.id",
            "DELETE a FROM a JOIN b ON a.id = b.id",
            "DELETE FROM a WHERE x = 1 LIMIT 5",
            "WITH c AS (SELECT 1 AS id) DELETE FROM a WHERE id IN (SELECT id FROM c)"
    })
    void rowsThatOneTableAndOneWhereCannotNameAreNotRecorded(String sql) {
        var plan = unrecordable(sql);

        assertThat(plan.reason()).isEqualTo(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);
        assertThat(plan.tableName()).isEqualTo("a");
        assertThat(plan.operation().name()).isIn("UPDATE", "DELETE");
        assertThat(sql).contains(plan.operation().name());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "id IN (SELECT id FROM b LIMIT 5)",
            "id IN (SELECT id FROM b FETCH FIRST 5 ROWS ONLY)",
            "id IN (SELECT id FROM b OFFSET 5)",
            "id IN ((SELECT id FROM b) UNION (SELECT id FROM c) LIMIT 5)",
            "id = 1 OR EXISTS (SELECT 1 FROM (SELECT id FROM b LIMIT 1) x WHERE x.id = a.id)",
            "id IN (SELECT DISTINCT ON (kind) id FROM b)",
            "id IN (SELECT id FROM b FOR UPDATE SKIP LOCKED)",
            "id IN (SELECT id FROM b TABLESAMPLE SYSTEM (10))",
            "id = NEXT VALUE FOR seq",
            "(@n := @n + 1) < 5"
    })
    void aWhereThatCanPickOtherRowsTheSecondTimeIsNotRecorded(String where) {
        assertThat(unrecordable("DELETE FROM a WHERE " + where).reason())
                .isEqualTo(DataChangeUnrecordedReason.UNSTABLE_ROWS);
    }

    @Test
    void functionsAreCollectedFromTheWhereOnly() {
        assertThat(recordable("UPDATE a SET x = random() WHERE Lower(b) = 'c' AND id IN "
                + "(SELECT app.\"Pick\"(id) FROM generate_series(1, floor(2.5)) id)").whereFunctions())
                .containsExactlyInAnyOrder("lower", "pick", "generate_series", "floor");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT INTO a VALUES (1) ON CONFLICT (id) DO UPDATE SET x = 1",
            "INSERT INTO a VALUES (1) ON DUPLICATE KEY UPDATE x = 1",
            "REPLACE INTO a VALUES (1)",
            "MERGE INTO a USING b ON a.id = b.id WHEN MATCHED THEN UPDATE SET x = 1"
    })
    void aStatementThatMayUpdateWhatItConflictsWithIsAnUpsert(String sql) {
        assertThat(unrecordable(sql)).isEqualTo(new DataChangePlan.Unrecordable(
                DataChangeOperation.UPDATE, "a", DataChangeUnrecordedReason.UPSERT, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "EXPLAIN ANALYZE DELETE FROM a WHERE id = 1",
            "EXPLAIN (ANALYZE, BUFFERS) DELETE FROM a",
            "WITH moved AS (DELETE FROM a WHERE id = 1 RETURNING *) INSERT INTO b SELECT * FROM moved",
            "INSERT INTO b WITH moved AS (DELETE FROM a RETURNING *) SELECT * FROM moved"
    })
    void aChangeInsideAnotherStatementCannotBeRecorded(String sql) {
        assertThat(unrecordable(sql)).isEqualTo(new DataChangePlan.Unrecordable(
                DataChangeOperation.DELETE, "a", DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "EXPLAIN DELETE FROM a",
            "WITH s AS (SELECT 1) INSERT INTO a SELECT * FROM s",
            "INSERT INTO a VALUES (1)",
            "INSERT INTO a VALUES (1) ON CONFLICT DO NOTHING",
            "INSERT IGNORE INTO a VALUES (1)",
            "SELECT * FROM a",
            "CREATE TABLE a (id INT)"
    })
    void aStatementThatChangesNoExistingRowIsLeftAlone(String sql) {
        assertThat(DataChangePlan.of(sql)).isInstanceOf(DataChangePlan.Untouched.class);
    }
}
