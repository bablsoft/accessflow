package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartiQlQueryParserTest {

    private final PartiQlQueryParser parser = new PartiQlQueryParser(TestMessages.keyEcho());

    @Test
    void classifiesSelectInsertUpdateDelete() {
        assertThat(parser.parse("SELECT * FROM \"Music\"").type()).isEqualTo(QueryType.SELECT);
        assertThat(parser.parse("INSERT INTO \"Music\" VALUE {'id': '1'}").type())
                .isEqualTo(QueryType.INSERT);
        assertThat(parser.parse("UPDATE \"Music\" SET plays = 1 WHERE \"id\" = '1'").type())
                .isEqualTo(QueryType.UPDATE);
        assertThat(parser.parse("DELETE FROM \"Music\" WHERE \"id\" = '1'").type())
                .isEqualTo(QueryType.DELETE);
    }

    @Test
    void extractsReferencedTableCasePreservedAndIndexResolvesToBase() {
        assertThat(parser.parse("SELECT * FROM \"Music\"").referencedTables()).containsExactly("Music");
        assertThat(parser.parse("SELECT * FROM \"Music\".\"GenreIndex\" WHERE g = 'rock'")
                .referencedTables()).containsExactly("Music");
        assertThat(parser.parse("UPDATE \"Orders\" SET total = 1 WHERE \"id\" = '1'")
                .referencedTables()).containsExactly("Orders");
    }

    @Test
    void detectsTopLevelWhereClause() {
        assertThat(parser.parse("SELECT * FROM \"Music\" WHERE \"id\" = '1'").hasWhereClause()).isTrue();
        assertThat(parser.parse("SELECT * FROM \"Music\"").hasWhereClause()).isFalse();
    }

    @Test
    void dispatchesJsonCommandToDdl() {
        var result = parser.parse("{\"CreateTable\": {\"TableName\": \"Music\"}}");
        assertThat(result.type()).isEqualTo(QueryType.DDL);
        assertThat(result.referencedTables()).containsExactly("Music");
        assertThat(PartiQlQueryParser.isJsonCommand("  {\"DeleteTable\": {}}")).isTrue();
        assertThat(PartiQlQueryParser.isJsonCommand("SELECT 1")).isFalse();
    }

    @Test
    void rejectsTransactionAndBatchVerbs() {
        assertThatThrownBy(() -> parser.parse("EXECUTE TRANSACTION"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("transaction_forbidden");
        assertThatThrownBy(() -> parser.parse("BEGIN"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("transaction_forbidden");
    }

    @Test
    void rejectsMultipleStatements() {
        assertThatThrownBy(() -> parser.parse("SELECT * FROM \"a\"; SELECT * FROM \"b\""))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("multiple_statements");
    }

    @Test
    void rejectsBlankAndUnsupportedStatements() {
        assertThatThrownBy(() -> parser.parse("   "))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("blank");
        assertThatThrownBy(() -> parser.parse("DESCRIBE \"t\""))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("unsupported_statement");
    }

    @Test
    void rejectsStatementWithoutTable() {
        assertThatThrownBy(() -> parser.parse("SELECT *"))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("table_required");
    }

    @Test
    void toleratesTrailingSemicolon() {
        assertThat(parser.parse("SELECT * FROM \"Music\";").type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void recordsWhichTokenNamesTheTargetTable() {
        var select = parser.parseStatement("SELECT * FROM \"Music\".\"GenreIndex\" WHERE g = 'rock'");
        assertThat(select.tokens().get(select.targetIndex()).text()).isEqualTo("\"Music\"");
        var update = parser.parseStatement("UPDATE Orders SET total = 1 WHERE \"id\" = '1'");
        assertThat(update.tokens().get(update.targetIndex()).text()).isEqualTo("Orders");
    }

    /** Bound values are reserved for row security; a submitted placeholder would take one. */
    @Test
    void rejectsSubmittedPlaceholders() {
        assertThatThrownBy(() -> parser.parse("SELECT * FROM \"Music\" WHERE \"id\" = ?"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("unsupported_statement").hasMessageContaining("?");
        assertThat(parser.parse("SELECT * FROM \"Music\" WHERE title = 'who?'").type())
                .isEqualTo(QueryType.SELECT);
    }

    @Test
    void rejectsTextTheServerWouldLexDifferently() {
        for (var sql : new String[] {"SELECT * FROM \"Music\" -- c\rWHERE g = 'rock'",
                "SELECT * FROM \"Music\" // all", "UPDATE \"Music\" SET plays = 5WHERE id = '1'"}) {
            assertThatThrownBy(() -> parser.parse(sql)).as(sql)
                    .isInstanceOf(InvalidSqlException.class)
                    .hasMessageContaining("error.sql_lexical_ambiguous");
        }
    }

    // ---- referencedTables: what the host's allow-list and deny-list see --------------------------

    private Set<String> tables(String sql) {
        return parser.parse(sql).referencedTables();
    }

    /** DynamoDB runs none of these, but the allow-list must not rest on the server saying so. */
    @Test
    void reportsEveryTableOfACommaListAJoinAndANestedSelect() {
        assertThat(tables("SELECT * FROM \"Orders\", \"Users\", Music"))
                .containsExactlyInAnyOrder("Orders", "Users", "Music");
        assertThat(tables("SELECT * FROM \"Orders\" AS o, \"Users\".\"TenantIndex\" AS u"))
                .containsExactlyInAnyOrder("Orders", "Users");
        assertThat(tables("SELECT * FROM \"Orders\" o INNER JOIN \"Users\" u ON o.uid = u.id"))
                .containsExactlyInAnyOrder("Orders", "Users");
        assertThat(tables("SELECT * FROM \"Orders\" WHERE EXISTS(SELECT * FROM \"Users\" "
                + "WHERE id IN (SELECT id FROM \"Music\"))"))
                .containsExactlyInAnyOrder("Orders", "Users", "Music");
        assertThat(tables("UPDATE \"Orders\" SET total = 1 WHERE id IN (SELECT id FROM \"Users\")"))
                .containsExactlyInAnyOrder("Orders", "Users");
        assertThat(tables("INSERT INTO \"Orders\" SELECT * FROM \"Users\""))
                .containsExactlyInAnyOrder("Orders", "Users");
    }

    @Test
    void reportsTheWildcardWhereATableIsReachedButNotNamed() {
        assertThat(tables("SELECT * FROM \"Orders\", (SELECT * FROM \"Users\")"))
                .containsExactlyInAnyOrder("Orders", "Users", PartiQlQueryParser.ANY_TABLE);
        assertThat(tables("SELECT * FROM \"Orders\" WHERE EXISTS(SELECT * FROM [1, 2])"))
                .containsExactlyInAnyOrder("Orders", PartiQlQueryParser.ANY_TABLE);
    }

    @Test
    void reportsNoMoreThanTheTableForOrdinaryPartiQl() {
        assertThat(tables("SELECT a, b FROM \"Music\" WHERE id IN ['1', '2'] ORDER BY a, b"))
                .containsExactly("Music");
        assertThat(tables("SELECT * FROM \"Music\".\"GenreIndex\" WHERE g = 'rock'"))
                .containsExactly("Music");
        assertThat(tables("UPDATE \"Music\" SET tags = [1, 2], m = {'FROM': 'x'} WHERE id = '1' "
                + "RETURNING ALL OLD *")).containsExactly("Music");
        assertThat(tables("INSERT INTO \"Music\" VALUE {'id': '1', 'l': [1, 2]}"))
                .containsExactly("Music");
        assertThat(tables("DELETE FROM \"Music\" WHERE id = '1'")).containsExactly("Music");
    }
}
