package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.QueryType;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.merge.Merge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class StatementWriteKindsTest {

    private static Statement parse(String sql) throws JSQLParserException {
        return CCJSqlParserUtil.parse(sql);
    }

    private static Set<QueryType> kinds(String csv) {
        return Arrays.stream(csv.split(",")).map(String::trim).map(QueryType::valueOf)
                .collect(Collectors.toSet());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "INSERT INTO t (id) VALUES (1) | INSERT | INSERT",
        "INSERT INTO t (id) SELECT id FROM s | INSERT | INSERT",
        "INSERT INTO t (id) VALUES (1) ON CONFLICT (id) DO NOTHING | INSERT | INSERT",
        "INSERT INTO t (id, v) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET v = 0"
            + " | INSERT | INSERT,UPDATE",
        "INSERT INTO t (id, v) VALUES (1, 2) ON DUPLICATE KEY UPDATE v = 0 | INSERT | INSERT,UPDATE",
        "INSERT OVERWRITE TABLE t SELECT id FROM s | INSERT | INSERT,DELETE",
        "UPDATE t SET v = 0 WHERE id = 1 | UPDATE | UPDATE",
        "DELETE FROM t WHERE id = 1 | DELETE | DELETE",
        "SELECT * FROM t | SELECT | SELECT",
        "REPLACE INTO t (id, v) VALUES (1, 2) | OTHER | OTHER,INSERT,DELETE",
        "INSERT OR REPLACE INTO t (id, v) VALUES (1, 2) | OTHER | OTHER,INSERT,DELETE",
        "UPSERT INTO t (id, v) VALUES (1, 2) | OTHER | OTHER,INSERT,UPDATE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.v = s.v"
            + " | OTHER | OTHER,UPDATE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id)"
            + " | OTHER | OTHER,INSERT",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN DELETE | OTHER | OTHER,DELETE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.v = s.v"
            + " WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id) | OTHER | OTHER,INSERT,UPDATE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.v = s.v"
            + " DELETE WHERE t.v = 0 | OTHER | OTHER,UPDATE,DELETE"})
    void reportsEveryKindOfWriteTheStatementMakes(String sql, QueryType type, String expected)
            throws JSQLParserException {
        assertThat(StatementWriteKinds.of(parse(sql), type))
                .containsExactlyInAnyOrderElementsOf(kinds(expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "INSERT INTO t (id, v) VALUES (1, 2) ON CONFLICT (id) DO UPDATE SET v = 0 | UPDATE",
        "INSERT INTO t (id, v) VALUES (1, 2) ON DUPLICATE KEY UPDATE v = 0 | UPDATE",
        "REPLACE INTO t (id, v) VALUES (1, 2) | DELETE",
        "INSERT OR REPLACE INTO t (id, v) VALUES (1, 2) | DELETE",
        "UPSERT INTO t (id, v) VALUES (1, 2) | UPDATE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.v = s.v | UPDATE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN DELETE | DELETE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.v = s.v"
            + " WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id) | UPDATE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.v = s.v"
            + " DELETE WHERE t.v = 0 | UPDATE,DELETE",
        // Rows the source did not match are every other row; a predicate of its own narrows them.
        "MERGE INTO t USING s ON (t.id = s.id) WHEN NOT MATCHED BY SOURCE AND t.v = 0 THEN DELETE"
            + " | DELETE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET t.v = s.v"
            + " WHEN NOT MATCHED BY SOURCE THEN DELETE | UPDATE"})
    void theWriteAnUpsertOrAMergeMakesOnTheRowsItSinglesOutCountsAsFiltered(String sql,
                                                                           String expected)
            throws JSQLParserException {
        assertThat(StatementWriteKinds.filtered(parse(sql)))
                .containsExactlyInAnyOrderElementsOf(kinds(expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "INSERT INTO t (id) VALUES (1)",
        "INSERT INTO t (id) VALUES (1) ON CONFLICT (id) DO NOTHING",
        // Replaces every row of the table: a delete of everything, not of the rows in the way.
        "INSERT OVERWRITE TABLE t SELECT id FROM s",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id)",
        // Every target row the source does not hold: nothing narrows these.
        "MERGE INTO t USING s ON (t.id = s.id) WHEN NOT MATCHED BY SOURCE THEN DELETE",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN NOT MATCHED BY SOURCE THEN UPDATE SET t.v = 0",
        "MERGE INTO t USING s ON (t.id = s.id) WHEN MATCHED THEN DELETE"
            + " WHEN NOT MATCHED BY SOURCE THEN DELETE",
        // Their own WHERE, or the lack of one, is what says whether these are filtered.
        "UPDATE t SET v = 0",
        "UPDATE t SET v = 0 WHERE id = 1",
        "DELETE FROM t",
        "SELECT * FROM t"})
    void nothingElseIsReportedAsFilteredWithoutAWhere(String sql) throws JSQLParserException {
        assertThat(StatementWriteKinds.filtered(parse(sql))).isEmpty();
    }

    @Test
    void aMergeWhoseBranchesWereNotKeptIsNotTakenToBeFiltered() {
        var merge = new Merge();
        merge.setOperations(List.of());

        assertThat(StatementWriteKinds.filtered(merge)).isEmpty();
        assertThat(StatementWriteKinds.filtered(new Merge())).isEmpty();
    }

    @Test
    void aMergeWhoseBranchesWereNotKeptIsTakenToMakeEveryKindOfWrite() {
        var merge = new Merge();
        merge.setOperations(List.of());

        assertThat(StatementWriteKinds.of(merge, QueryType.OTHER)).containsExactlyInAnyOrder(
                QueryType.OTHER, QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
        assertThat(StatementWriteKinds.of(new Merge(), QueryType.OTHER)).containsExactlyInAnyOrder(
                QueryType.OTHER, QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
    }
}
