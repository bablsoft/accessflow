package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbRowSecurityShapeCorpusTest.Expect;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbRowSecurityShapeCorpusTest.Shape;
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
 * the parser accepts must report the table it names — or {@link PartiQlQueryParser#ANY_TABLE},
 * which the host refuses under either list — and every other table it names as well.
 */
class PartiQlReferencedTablesCorpusTest {

    private static final PartiQlQueryParser PARSER = new PartiQlQueryParser(TestMessages.keyEcho());

    /** Shapes that spell a policied table's name without naming the table. */
    private static final Set<String> NAME_IS_NO_TABLE =
            Set.of("attribute of another table spelled like the policied table");

    /** The other tables a shape names, by its corpus label. */
    private static final Map<String, List<String>> OTHER_TABLES = Map.of(
            "EXISTS sub-select over the policied table", List.of("Orders"),
            "second table in FROM", List.of("Orders"),
            "second table in FROM, through an index", List.of("Orders"),
            "attribute of another table spelled like the policied table", List.of("Orders"),
            "join with another table", List.of("Orders"));

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("com.bablsoft.accessflow.engine.dynamodb.DynamoDbRowSecurityShapeCorpusTest#corpus")
    void anAcceptedStatementReportsEveryTableItNames(Shape shape) {
        Set<String> reported;
        try {
            reported = PARSER.parse(shape.sql()).referencedTables();
        } catch (InvalidSqlException ex) {
            assertThat(shape.expect()).isEqualTo(Expect.PARSER_REFUSES);
            return;
        }
        assertThat(shape.expect()).isNotEqualTo(Expect.PARSER_REFUSES);
        if (!NAME_IS_NO_TABLE.contains(shape.label())) {
            assertThat(reported).as("tables reported for %s", shape.sql()).anyMatch(table ->
                    table.equals(PartiQlQueryParser.ANY_TABLE)
                            || names(table, DynamoDbRowSecurityShapeCorpusTest.TABLE)
                            || names(table, DynamoDbRowSecurityShapeCorpusTest.DOTTED_TABLE));
        }
        for (var other : OTHER_TABLES.getOrDefault(shape.label(), List.of())) {
            assertThat(reported).as("tables reported for %s", shape.sql())
                    .anyMatch(table -> names(table, other));
        }
    }

    @Test
    void everyShapeWithAnotherTableIsInTheCorpus() {
        assertThat(DynamoDbRowSecurityShapeCorpusTest.corpus()).extracting(Shape::label)
                .containsAll(OTHER_TABLES.keySet()).containsAll(NAME_IS_NO_TABLE);
    }

    /** {@code reported} is {@code table}, the way the host normalises both. */
    private static boolean names(String reported, String table) {
        var name = AllowedTables.normalizeEntry(reported);
        return name != null && name.equals(AllowedTables.normalizeEntry(table));
    }
}
