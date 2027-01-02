package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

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
        assertThat(plan.read())
                .isEqualTo("SELECT * FROM app.users u WHERE u.id = 5 AND u.tenant = ?");
    }

    @Test
    void aStatementWithoutAWhereReadsTheWholeTable() {
        var plan = recordable("DELETE FROM users");

        assertThat(plan.operation()).isEqualTo(DataChangeOperation.DELETE);
        assertThat(plan.updatedColumns()).isEmpty();
        assertThat(plan.read()).isEqualTo("SELECT * FROM users");
        assertThat(plan.whereFunctions()).isEmpty();
    }

    @Test
    void anAssignedColumnIsFoundHoweverItIsWritten() {
        var plan = recordable("UPDATE a SET (x, \"Email\") = (1, 'e'), TAGS[1] = 'x', \"odd[x]\" = 1");

        assertThat(plan.assignsWholeColumns()).isTrue();
        assertThat(List.of("x", "Email", "tags", "odd[x]")).allMatch(plan::assigns);
        assertThat(plan.assigns("y")).isFalse();
        assertThat(plan.assigns(null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE a SET x = 1, place.city = 'c'", "DELETE FROM a"})
    void aFieldOfAColumnIsNotAWholeColumn(String sql) {
        assertThat(recordable(sql).assignsWholeColumns()).isFalse();
    }

    @Test
    void aSubqueryInTheWhereIsKept() {
        assertThat(recordable("DELETE FROM a WHERE id IN (SELECT a_id FROM b)").read())
                .isEqualTo("SELECT * FROM a WHERE id IN (SELECT a_id FROM b)");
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
            "id IN (SELECT id FROM b)",
            "id IN ((SELECT id FROM b) UNION (SELECT id FROM c))",
            "id = 1 OR EXISTS (SELECT 1 FROM b WHERE b.id = a.id)",
            "id > (SELECT AVG(id) FROM a)",
            "id IN (WITH c AS (SELECT id FROM b) SELECT id FROM c)",
            "@@timestamp > 5",
            "id = NEXT VALUE FOR seq",
            "(@n := @n + 1) < 5"
    })
    void aWhereThatCanPickOtherRowsTheSecondTimeIsNotStable(String where) {
        assertThat(recordable("DELETE FROM a WHERE " + where).stableWhere()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"id = 5", "id IN (1, 2)", "b BETWEEN 1 AND 2 OR c IS NULL", "id = (SELECT 1)"})
    void aWhereOnItsOwnColumnsIsStable(String where) {
        assertThat(recordable("DELETE FROM a WHERE " + where).stableWhere()).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "DELETE FROM a | ''",
            "DELETE FROM a WHERE id = 5 | id",
            "DELETE FROM b.a x WHERE x.id = ? OR `N[` IS NULL AND NOT (c BETWEEN -1 AND 2.5) | c,id,N[",
            "DELETE FROM a WHERE (a, b) IN ((1, 'x'), (2, NULL)) AND c LIKE 'y%' | a,b,c",
            "DELETE FROM a WHERE a <> 1 AND b < 2 AND c <= 3 AND d > 4 AND e >= DATE '2026-01-01' | a,b,c,d,e"
    })
    void aPlainDeleteComparesColumnsAndConstants(String sql, String columns) {
        assertThat(recordable(sql).plainlyReads().orElseThrow())
                .containsExactlyInAnyOrder(columns.isEmpty() ? new String[0] : columns.split(","));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE FROM a WHERE b = @grp",
            "DELETE FROM a WHERE lower(b) = 'c'",
            "DELETE FROM a WHERE b < CURRENT_TIMESTAMP",
            "DELETE FROM a WHERE b < CURRENT_DATE",
            "DELETE FROM a WHERE b = CAST(c AS TIME)",
            "DELETE FROM a WHERE b = CONVERT(c, TIME)",
            "DELETE FROM a WHERE b + 1 = 2",
            "DELETE FROM a WHERE b REGEXP 'x'",
            "DELETE FROM a WHERE CASE WHEN b = 1 THEN 1 END = 1",
            "DELETE FROM a WHERE id IN (SELECT id FROM b)",
            "DELETE IGNORE FROM a WHERE id = 5",
            "DELETE FROM a WHERE id = 5 ORDER BY id",
            "DELETE FROM a WHERE id = 5 RETURNING id",
            "DELETE FROM a FOR PORTION OF p FROM '2026-03-01' TO '2027-01-01' WHERE id = 5",
            "UPDATE a SET x = 1 WHERE id = 5"
    })
    void anythingElseIsNotAPlainDelete(String sql) {
        assertThat(recordable(sql).plainlyReads()).isEmpty();
    }

    @Test
    void theReadCanAskForMoreThanTheColumnsOfTheTable() {
        var plan = recordable("DELETE FROM a x WHERE x.id = ?");

        assertThat(plan.read("")).isEqualTo("SELECT * FROM a x WHERE x.id = ?");
        assertThat(plan.read(", `f` + 0e0")).isEqualTo("SELECT *, `f` + 0e0 FROM a x WHERE x.id = ?");
    }

    @Test
    void theClockIsAFunctionWithOrWithoutParentheses() {
        assertThat(recordable("DELETE FROM a WHERE x < NOW() OR x < CURRENT_TIMESTAMP OR x < CURRENT_DATE()"
                + " OR x < UTC_TIMESTAMP OR a.utc_date = 1").whereFunctions())
                .containsExactlyInAnyOrder("now", "current_timestamp", "current_date", "utc_timestamp");
    }

    @Test
    void theStatementCanRunOnTheKeysThatWereRead() {
        assertThat(recordable("UPDATE a x SET n = 1 WHERE x.id IN (SELECT id FROM b) AND t = ? RETURNING id")
                .onKeys(List.of("\"id\""), 3))
                .isEqualTo("UPDATE a x SET n = 1 WHERE \"id\" IN (?, ?, ?) RETURNING id");
        assertThat(recordable("DELETE FROM a WHERE random() > 0.5").onKeys(List.of("`k`", "`l`"), 2))
                .isEqualTo("DELETE FROM a WHERE (`k`, `l`) IN ((?, ?), (?, ?))");
        assertThat(recordable("DELETE FROM a WHERE random() > 0.5").onKeys(List.of("`k`"), 0))
                .isEqualTo("DELETE FROM a WHERE 1 = 0");
    }

    @Test
    void whatTheGateReadsIsReadTheSame() {
        assertThat(DataChangePlan.of(";INSERT INTO a (x) VALUES (1)")).isInstanceOf(DataChangePlan.Untouched.class);
        assertThat(recordable(";DELETE FROM a").tableName()).isEqualTo("a");
    }

    @ParameterizedTest
    @ValueSource(strings = {"no parser reads this (", "DELETE FROM a; DELETE FROM b", ""})
    void whatCannotBeReadCannotBeRecorded(String sql) {
        assertThat(unrecordable(sql).reason()).isEqualTo(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);
    }

    @Test
    void functionsOfTheWhereAreKeptApartFromThoseOfWhatIsComputed() {
        var plan = recordable("UPDATE a SET x = random(), y = (SELECT Max(z) FROM c) "
                + "WHERE Lower(b) = 'c' AND id IN "
                + "(SELECT app.\"Pick\"(id) FROM generate_series(1, floor(2.5)) id)");

        assertThat(plan.whereFunctions())
                .containsExactlyInAnyOrder("lower", "pick", "generate_series", "floor");
        assertThat(plan.valueFunctions()).containsExactlyInAnyOrder("random", "max");
    }

    @Test
    void whatIsReturnedAndWhatOrdersTheRowsIsComputedToo() {
        assertThat(recordable("DELETE FROM a WHERE b = current_setting('k') "
                + "RETURNING set_config('k', 'v', false)").valueFunctions()).containsExactly("set_config");
        assertThat(recordable("UPDATE a SET x = 1 WHERE b = @grp ORDER BY bump()").valueFunctions())
                .containsExactly("bump");
        assertThat(recordable("DELETE FROM a WHERE b = @grp ORDER BY bump()").valueFunctions())
                .containsExactly("bump");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE a SET x = 1 WHERE id = 5",
            "UPDATE a SET x = (SELECT MAX(y) FROM b), z = NOW(), w = CURRENT_TIMESTAMP, v = @grp WHERE id = 5",
            "DELETE FROM a WHERE id = 5 RETURNING (SELECT COUNT(*) FROM b)"
    })
    void aReadInWhatIsComputedChangesNothingForTheNextRow(String sql) {
        var plan = recordable(sql);

        assertThat(plan.quietValues()).isTrue();
        assertThat(plan.stableWhere()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE a SET x = NEXT VALUE FOR seq WHERE id = 5",
            "UPDATE a SET x = @grp := 2 WHERE b = @grp",
            "UPDATE a SET x = (@grp := 2) WHERE b = @grp",
            "DELETE FROM a WHERE id = 5 RETURNING NEXT VALUE FOR seq"
    })
    void aVariableOrASequenceInWhatIsComputedCanMoveTheNextRow(String sql) {
        assertThat(recordable(sql).quietValues()).isFalse();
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

    @Test
    void aRecordableChangeOfAGroupMemberIsNotRecordedYet() {
        assertThat(DataChangePlan.of("DELETE FROM a", DataChangeOrigin.Kind.REQUEST_GROUP_ITEM))
                .isEqualTo(new DataChangePlan.Unrecordable(DataChangeOperation.DELETE, "a",
                        DataChangeUnrecordedReason.REQUEST_GROUP, false));
        assertThat(DataChangePlan.of("DELETE FROM a", DataChangeOrigin.Kind.QUERY_REQUEST))
                .isInstanceOf(DataChangePlan.Recordable.class);
    }

    @Test
    void aGroupMemberKeepsTheReasonOfItsOwnText() {
        assertThat(((DataChangePlan.Unrecordable) DataChangePlan.of("REPLACE INTO a VALUES (1)",
                DataChangeOrigin.Kind.REQUEST_GROUP_ITEM)).reason())
                .isEqualTo(DataChangeUnrecordedReason.UPSERT);
        assertThat(DataChangePlan.of("INSERT INTO a VALUES (1)",
                DataChangeOrigin.Kind.REQUEST_GROUP_ITEM)).isInstanceOf(DataChangePlan.Untouched.class);
    }

    @ParameterizedTest
    @CsvSource({"SELECT,false,false", "DDL,false,false", "INSERT,false,true", "UPDATE,false,true",
            "DELETE,false,true", "OTHER,false,true", "SELECT,true,true"})
    void onlyAStatementThatMayWriteIsLookedAt(QueryType type, boolean transactional, boolean writes) {
        assertThat(DataChangePlan.writes(type, transactional)).isEqualTo(writes);
    }
}
