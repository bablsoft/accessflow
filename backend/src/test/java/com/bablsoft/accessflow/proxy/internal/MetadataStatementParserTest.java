package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.proxy.internal.MetadataStatement.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class MetadataStatementParserTest {

    @Test
    void recognisesABareTableListing() {
        assertThat(MetadataStatementParser.parse("SHOW TABLES"))
                .contains(new MetadataStatement(Kind.SHOW_TABLES, null, null, null, false));
    }

    @Test
    void recognisesAFullListingOfANamedDatabaseWithAPattern() {
        assertThat(MetadataStatementParser.parse("show full tables in App like 'ord%';"))
                .contains(new MetadataStatement(Kind.SHOW_TABLES, "App", null, "ord%", true));
    }

    @Test
    void recognisesAListingWithOnlyAPattern() {
        assertThat(MetadataStatementParser.parse("SHOW TABLES LIKE'tmp_2024-01'"))
                .contains(new MetadataStatement(Kind.SHOW_TABLES, null, null, "tmp_2024-01", false));
    }

    /** The pattern is bound, so an escaped wildcard needs no interpretation here. */
    @Test
    void aLikePatternMayEscapeItsWildcards() {
        assertThat(MetadataStatementParser.parse("SHOW TABLES LIKE 'wp\\_%'"))
                .contains(new MetadataStatement(Kind.SHOW_TABLES, null, null, "wp\\_%", false));
        assertThat(MetadataStatementParser.parse("SHOW COLUMNS FROM t LIKE 'a\\'"))
                .contains(new MetadataStatement(Kind.SHOW_COLUMNS, null, "t", "a\\", false));
    }

    @Test
    void recognisesShowColumnsInEverySpelling() {
        var qualified = new MetadataStatement(Kind.SHOW_COLUMNS, "shop", "orders", null, false);

        assertThat(MetadataStatementParser.parse("SHOW COLUMNS FROM shop.orders")).contains(qualified);
        assertThat(MetadataStatementParser.parse("SHOW FIELDS IN orders IN shop")).contains(qualified);
        assertThat(MetadataStatementParser.parse("SHOW COLUMNS FROM orders FROM shop"))
                .contains(qualified);
        assertThat(MetadataStatementParser.parse("SHOW FULL COLUMNS FROM orders LIKE 'card%'"))
                .contains(new MetadataStatement(Kind.SHOW_COLUMNS, null, "orders", "card%", true));
    }

    @Test
    void recognisesShowIndexInEverySpelling() {
        var expected = new MetadataStatement(Kind.SHOW_INDEX, "v1_test", "tablename", null, false);

        assertThat(MetadataStatementParser.parse("SHOW INDEX FROM v1_test.tablename;"))
                .contains(expected);
        assertThat(MetadataStatementParser.parse("SHOW INDEXES IN tablename FROM v1_test"))
                .contains(expected);
        assertThat(MetadataStatementParser.parse("show keys from tablename in v1_test"))
                .contains(expected);
        assertThat(MetadataStatementParser.parse("SHOW KEYS FROM tablename"))
                .contains(new MetadataStatement(Kind.SHOW_INDEX, null, "tablename", null, false));
    }

    @Test
    void recognisesShowCreateTable() {
        assertThat(MetadataStatementParser.parse("SHOW CREATE TABLE v1_test.tablename;"))
                .contains(new MetadataStatement(Kind.SHOW_CREATE_TABLE, "v1_test", "tablename", null,
                        false));
        assertThat(MetadataStatementParser.parse("SHOW  CREATE\tTABLE\n`order-items`"))
                .contains(new MetadataStatement(Kind.SHOW_CREATE_TABLE, null, "order-items", null,
                        false));
    }

    @Test
    void recognisesDescribeAndItsAbbreviation() {
        assertThat(MetadataStatementParser.parse("DESCRIBE v1_test.tablename;"))
                .contains(new MetadataStatement(Kind.DESCRIBE, "v1_test", "tablename", null, false));
        assertThat(MetadataStatementParser.parse("  desc Shop.Orders ;  "))
                .contains(new MetadataStatement(Kind.DESCRIBE, "Shop", "Orders", null, false));
        assertThat(MetadataStatementParser.parse("DESC`orders`"))
                .contains(new MetadataStatement(Kind.DESCRIBE, null, "orders", null, false));
    }

    @Test
    void aBacktickedNameMayCarryAHyphen() {
        assertThat(MetadataStatementParser.parse("SHOW KEYS FROM `Order-Items` FROM `my-db`"))
                .contains(new MetadataStatement(Kind.SHOW_INDEX, "my-db", "Order-Items", null, false));
    }

    /**
     * Words that mean something elsewhere in SQL are ordinary table names here, including the ones
     * the transaction-envelope scanner looks for.
     */
    @ParameterizedTest
    @ValueSource(strings = {"end", "commit", "begin", "tables", "full", "show", "desc", "2024_sales",
            "a$b", "_x"})
    void anOrdinaryWordIsATableName(String name) {
        assertThat(MetadataStatementParser.parse("DESCRIBE " + name))
                .contains(new MetadataStatement(Kind.DESCRIBE, null, name, null, false));
    }

    @Test
    void theTwoSpellingsOfAQualifiedTableAreTheSameReference() {
        var dotted = MetadataStatementParser.parse("SHOW FULL COLUMNS FROM shop.orders").orElseThrow();
        var trailing = MetadataStatementParser.parse("SHOW FULL FIELDS IN orders IN shop").orElseThrow();

        assertThat(dotted).isEqualTo(trailing);
        assertThat(dotted.referencedTables()).isEqualTo(Set.of("shop.orders"));
    }

    @ParameterizedTest
    @MethodSource("rejected")
    void everythingOutsideTheGrammarIsLeftAlone(String sql) {
        assertThat(MetadataStatementParser.parse(sql)).isEmpty();
    }

    static Stream<String> rejected() {
        return Stream.of(
                // nothing, or not a statement
                "", " ", ";", "SHOW", "DESCRIBE", "DESC", "SHOW FULL", "SHOWTABLES", "SELECT 1",
                // stacking and terminators
                "SHOW TABLES; DROP TABLE x", "SHOW TABLES;;", "SHOW TABLES\\G",
                "BEGIN; SHOW TABLES; COMMIT;", "SHOW TABLES; SHOW TABLES",
                // comments — MySQL executes the body of /*! … */
                "SHOW /*!50000 FULL */ TABLES", "SHOW TABLES /* c */", "SHOW TABLES -- x",
                "SHOW TABLES # x", "/*M! SHOW TABLES */", "/* c */ SHOW TABLES",
                // WHERE admits subqueries; other tails
                "SHOW TABLES WHERE (SELECT COUNT(*) FROM secret) > 0",
                "SHOW TABLES WHERE Tables_in_shop = 'x'", "SHOW COLUMNS FROM t WHERE Field='x'",
                "SHOW INDEX FROM t WHERE 1", "SHOW TABLES LIMIT 1",
                "SHOW TABLES INTO OUTFILE '/tmp/x'", "SHOW TABLES FROM a FROM b",
                "SHOW TABLES FROM a.b", "SHOW INDEX FROM t LIKE 'x'", "SHOW CREATE TABLE t LIKE 'x'",
                "DESCRIBE t LIKE 'x'",
                // a trailing database overrides the qualifier on MySQL
                "SHOW COLUMNS FROM a.t FROM b", "SHOW INDEX FROM a.t IN b",
                "SHOW COLUMNS FROM t FROM b FROM c",
                // qualification
                "DESCRIBE a.b.c", "DESCRIBE .t", "DESCRIBE t.", "DESCRIBE a . t", "DESCRIBE a. t",
                "DESCRIBE a .t", "SHOW COLUMNS FROM a. t",
                // DESCRIBE variants that are not a single table
                "DESC t col", "DESCRIBE t 'c%'", "EXPLAIN t", "DESC SELECT * FROM t",
                "DESC ANALYZE DELETE FROM t", "DESCRIBE FORMAT=JSON SELECT 1",
                "DESCRIBE FOR CONNECTION 1", "DESCRIBE TABLE t",
                // other SHOW families
                "SHOW CREATE VIEW v", "SHOW CREATE USER root", "SHOW CREATE TABLE t FROM d",
                "SHOW CREATE TABLE", "SHOW CREATE", "SHOW DATABASES", "SHOW SCHEMAS", "SHOW GRANTS",
                "SHOW PROCESSLIST", "SHOW FULL PROCESSLIST", "SHOW TABLE STATUS", "SHOW VARIABLES",
                "SHOW ENGINE INNODB STATUS", "SHOW BINLOG EVENTS", "SHOW EXTENDED TABLES",
                "SHOW EXTENDED COLUMNS FROM t", "SHOW EXTENDED INDEX FROM t",
                "SHOW FULL EXTENDED COLUMNS FROM t", "SHOW FULL INDEX FROM t", "SHOW FULL KEYS FROM t",
                "SHOW FULL CREATE TABLE t", "SHOW COLUMNS t", "SHOW COLUMNS FROM", "SHOW INDEX t",
                "SHOW TABLES FROM", "SHOW TABLES IN",
                // LIKE literals
                "SHOW TABLES LIKE \"x\"", "SHOW TABLES LIKE 'a''b'", "SHOW TABLES LIKE 'a\\'b'",
                "SHOW TABLES LIKE 'a' 'b'", "SHOW TABLES LIKE N'a'", "SHOW TABLES LIKE _utf8mb4'a'",
                "SHOW TABLES LIKE 0x61", "SHOW TABLES LIKE ?", "SHOW TABLES LIKE 'a' ESCAPE '|'",
                "SHOW TABLES LIKE 'a?'", "SHOW TABLES LIKE ''", "SHOW TABLES LIKE 'a",
                "SHOW TABLES LIKE 'a b'", "SHOW TABLES LIKE 'a.b'", "SHOW TABLES LIKE '{fn x}'",
                "SHOW TABLES LIKE", "SHOW TABLES LIKE '" + "a".repeat(129) + "'",
                // identifiers
                "DESCRIBE `a``b`", "DESCRIBE ``", "DESCRIBE `a.b`", "DESCRIBE `a*`", "DESCRIBE `a\"b`",
                "DESCRIBE `a b`", "DESCRIBE `a", "DESCRIBE \"t\"", "DESCRIBE [t]", "DESCRIBE 't'",
                "DESCRIBE 123", "DESCRIBE a.123", "DESCRIBE t@x", "DESCRIBE t\u00e4ble",
                "DESCRIBE `t\u00e4ble`", "DESCRIBE " + "t".repeat(65), "DESCRIBE `" + "t".repeat(65) + "`",
                "DESCRIBE from", "DESCRIBE IN", "DESCRIBE like", "DESCRIBE where",
                "SHOW COLUMNS FROM t FROM where",
                // whitespace the server and the gate would not agree on
                "SHOW\u00a0TABLES", "SHOW\u2003TABLES", "SHOW\u3000TABLES", "SHOW\u000bTABLES",
                "SHOW\fTABLES", "SHOW TABLES\0", "\ufeffSHOW TABLES", "SHOW\u200bTABLES",
                "SHOW TABLES\u2028",
                // case folding must not manufacture a keyword
                "\u017fHOW TABLES", "SHOW TABLE\u017f", "SHOW \u0130NDEX FROM t", "SHOW \u212aEYS FROM t",
                "DE\u017fC t", "\uff33\uff28\uff2f\uff37 TABLES",
                // over the length cap
                "SHOW TABLES" + " ".repeat(1024));
    }

    @Test
    void nullIsNotAStatement() {
        assertThat(MetadataStatementParser.parse(null)).isEmpty();
        assertThat(MetadataStatementParser.startsLikeMetadata(null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHOW TABLES", "show databases", "  DESC t col", "\n\tDescribe x",
            "/* c */ SHOW GRANTS", "-- c\nSHOW TABLES WHERE 1", "# c\ndesc t", "\u00a0SHOW TABLES",
            "SHOW", "/*!50000 SHOW TABLES */ SHOW TABLES",
            // the server runs the body of an executable comment, so its first word counts
            "/*!50000 SHOW TABLES WHERE */ (SELECT 1)", "/*! DESC t */", "/*!*/ SHOW TABLES",
            "/*!50000*/describe t", "/*M!100100 SHOW GRANTS */", "/*M! SHOW TABLES */",
            "/* c */ /*!80000 SHOW TABLES */", "/*!50000 SHOW TABLES"})
    void aStatementOpeningWithAMetadataKeywordIsFlaggedEvenWhenNotRecognised(String sql) {
        assertThat(MetadataStatementParser.startsLikeMetadata(sql)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "SELECT 1", "SHOWTABLES", "DESCENDING", "EXPLAIN t",
            "SELECT 'SHOW TABLES'", "/* unterminated SHOW TABLES", "-- SHOW TABLES", "# DESC t",
            "\u017fHOW TABLES", "/*!50000 SELECT 1 */", "/*! */ SELECT 1", "/*!50000 */ (SELECT 1)",
            "/* SHOW TABLES */ SELECT 1", "/*M SHOW TABLES */ SELECT 1", "/*", "/*!", "/*M"})
    void anythingElseIsNotFlagged(String sql) {
        assertThat(MetadataStatementParser.startsLikeMetadata(sql)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"MYSQL", "MARIADB"})
    void mysqlAndMariadbHaveTheseStatements(DbType dbType) {
        assertThat(MetadataStatementParser.supports(dbType)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"MYSQL", "MARIADB"}, mode = EnumSource.Mode.EXCLUDE)
    void noOtherDialectDoes(DbType dbType) {
        assertThat(MetadataStatementParser.supports(dbType)).isFalse();
    }

    @Test
    void anUnknownDialectDoesNot() {
        assertThat(MetadataStatementParser.supports(null)).isFalse();
    }
}
