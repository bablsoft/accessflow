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
