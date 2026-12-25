package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.engine.cassandra.CassandraRowSecurityShapeCorpusTest.Expect;
import com.bablsoft.accessflow.engine.cassandra.CassandraRowSecurityShapeCorpusTest.Shape;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The host checks a statement's {@code referencedTables} against the submitter's table allow-list
 * and deny-list, and lets an empty set through. So over the whole row-security corpus: a statement
 * the parser accepts must report the table it names — or {@link CqlQueryParser#ANY_TABLE}, which
 * the host refuses under either list — and every other table it names as well.
 */
class CqlReferencedTablesCorpusTest {

    private static final CqlQueryParser PARSER = new CqlQueryParser(TestMessages.keyEcho());

    /** Shapes that spell the policied table's name without naming the table. */
    private static final Set<String> NAME_IS_NO_TABLE =
            Set.of("column of another table spelled like the policied table");

    /** The other tables a shape names, by its corpus label. */
    private static final Map<String, List<String>> OTHER_TABLES = Map.of(
            "sub-select over the policied table (not CQL)", List.of("events"),
            "column of another table spelled like the policied table", List.of("events"),
            "second table in FROM (not CQL)", List.of("events"),
            "join (not CQL)", List.of("events"),
            "CREATE TABLE … LIKE the table", List.of("users_copy"),
            "CREATE MATERIALIZED VIEW over the table", List.of("app.users_by_name"));

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("com.bablsoft.accessflow.engine.cassandra.CassandraRowSecurityShapeCorpusTest#corpus")
    void anAcceptedStatementReportsEveryTableItNames(Shape shape) {
        Set<String> reported;
        try {
            reported = PARSER.parse(shape.cql()).referencedTables();
        } catch (InvalidSqlException ex) {
            assertThat(shape.expect()).isEqualTo(Expect.PARSER_REFUSES);
            return;
        }
        assertThat(shape.expect()).isNotEqualTo(Expect.PARSER_REFUSES);
        if (!NAME_IS_NO_TABLE.contains(shape.label())) {
            assertThat(reported).as("tables reported for %s", shape.cql()).anyMatch(table ->
                    table.equals(CqlQueryParser.ANY_TABLE)
                            || names(table, CassandraRowSecurityShapeCorpusTest.TABLE));
        }
        for (var other : OTHER_TABLES.getOrDefault(shape.label(), List.of())) {
            assertThat(reported).as("tables reported for %s", shape.cql())
                    .anyMatch(table -> names(table, other));
        }
    }

    @Test
    void everyShapeWithAnotherTableIsInTheCorpus() {
        assertThat(CassandraRowSecurityShapeCorpusTest.corpus()).extracting(Shape::label)
                .containsAll(OTHER_TABLES.keySet()).containsAll(NAME_IS_NO_TABLE);
    }

    /** {@code reported} is {@code table}, bare or keyspace-qualified, the way the host normalises. */
    private static boolean names(String reported, String table) {
        var name = AllowedTables.normalizeEntry(reported);
        var wanted = AllowedTables.normalizeEntry(table);
        return name != null && (name.equals(wanted) || name.endsWith("." + wanted));
    }
}
