package com.bablsoft.accessflow.proxy.internal.dryrun;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class AffectedRowCounterTest {

    @Test
    void updateWithWhereBecomesCountOverSamePredicate() {
        var count = AffectedRowCounter.toCountSql(
                "UPDATE users SET active = false WHERE last_login < '2020-01-01'");
        assertThat(count).hasValue(
                "SELECT COUNT(*) FROM users WHERE last_login < '2020-01-01'");
    }

    @Test
    void updateWithoutWhereCountsWholeTable() {
        var count = AffectedRowCounter.toCountSql("UPDATE users SET active = false");
        assertThat(count).hasValue("SELECT COUNT(*) FROM users");
    }

    @Test
    void deleteWithWhereBecomesCount() {
        var count = AffectedRowCounter.toCountSql(
            "DELETE FROM payroll.salaries WHERE year < 2019");
        // JSqlParser 5.4 parses a bare `year` as a date unit and renders it upper-case; unquoted
        // identifiers are case-insensitive, so the count still targets the same column.
        assertThat(count).hasValue("SELECT COUNT(*) FROM payroll.salaries WHERE YEAR < 2019");
    }

    @Test
    void deleteKeepsAlias() {
        var count = AffectedRowCounter.toCountSql("DELETE FROM users u WHERE u.active = false");
        assertThat(count).hasValue("SELECT COUNT(*) FROM users u WHERE u.active = false");
    }

    @Test
    void updateWithJoinIsUnsupported() {
        assertThat(AffectedRowCounter.toCountSql(
                "UPDATE orders o JOIN users u ON o.user_id = u.id SET o.flag = 1")).isEmpty();
    }

    @Test
    void updateFromIsUnsupported() {
        assertThat(AffectedRowCounter.toCountSql(
                "UPDATE orders SET flag = 1 FROM users WHERE orders.user_id = users.id")).isEmpty();
    }

    @Test
    void deleteUsingIsUnsupported() {
        assertThat(AffectedRowCounter.toCountSql(
                "DELETE FROM orders USING users WHERE orders.user_id = users.id")).isEmpty();
    }

    /** The count keeps the table and the WHERE only, so a WITH name would turn into a real table. */
    @ParameterizedTest
    @ValueSource(strings = {
            "WITH x AS (SELECT 1 AS id) UPDATE users SET active = false "
                    + "WHERE id IN (SELECT id FROM x)",
            "WITH x AS (SELECT 1 AS id) DELETE FROM users WHERE id IN (SELECT id FROM x)",
            "WITH x AS (SELECT 1 AS id) DELETE FROM users"
    })
    void writeUnderAWithClauseIsUnsupported(String sql) {
        assertThat(AffectedRowCounter.toCountSql(sql)).isEmpty();
    }

    @Test
    void withClauseInsideTheWhereIsKept() {
        var count = AffectedRowCounter.toCountSql(
                "DELETE FROM users WHERE id IN (WITH x AS (SELECT 1 AS id) SELECT id FROM x)");
        assertThat(count).hasValue("SELECT COUNT(*) FROM users "
                + "WHERE id IN (WITH x AS (SELECT 1 AS id) SELECT id FROM x)");
    }

    @Test
    void selectAndInsertAreUnsupported() {
        assertThat(AffectedRowCounter.toCountSql("SELECT * FROM users")).isEmpty();
        assertThat(AffectedRowCounter.toCountSql(
                "INSERT INTO users (id) VALUES (1)")).isEmpty();
    }

    @Test
    void unparseableSqlIsUnsupported() {
        assertThat(AffectedRowCounter.toCountSql("DELETE FROM WHERE nope !!")).isEmpty();
    }
}
