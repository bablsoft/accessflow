package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnReference;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DeniedColumns;
import com.bablsoft.accessflow.core.api.DeniedShapes;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.MessageSource;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** How {@link SqlParserServiceImpl} reads the MySQL / MariaDB metadata statements (#1246). */
class SqlParserServiceImplMetadataTest {

    private SqlParserServiceImpl service;

    @BeforeEach
    void setUp() {
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(anyString(), any(), any(Locale.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        service = new SqlParserServiceImpl(messageSource);
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"MYSQL", "MARIADB"})
    void theStatementsOfTheIssueAreReadsOnMysqlAndMariadb(DbType dbType) {
        for (var sql : List.of("SHOW INDEX FROM v1_test.tablename;",
                "SHOW CREATE TABLE v1_test.tablename;", "DESCRIBE v1_test.tablename;",
                "SHOW COLUMNS FROM v1_test.tablename", "SHOW KEYS FROM tablename FROM v1_test")) {
            var parsed = service.parse(sql, dbType);

            assertThat(parsed.type()).as(sql).isEqualTo(QueryType.SELECT);
            assertThat(parsed.referencedTables()).as(sql).containsExactly("v1_test.tablename");
            assertThat(parsed.statements()).containsExactly(sql);
            assertThat(parsed.transactional()).isFalse();
        }
    }

    @Test
    void aTableStatementAnswersForEveryColumnOfItsTable() {
        var parsed = service.parse("DESCRIBE Shop.Orders", DbType.MYSQL);

        assertThat(parsed.columnsAnalyzed()).isTrue();
        assertThat(parsed.referencedColumns())
                .containsExactly(ColumnReference.wildcard(Set.of("shop.orders")));
        assertThat(parsed.hasWhereClause()).isFalse();
        assertThat(parsed.hasLimitClause()).isFalse();
    }

    @Test
    void aColumnDenyListRefusesDescribingItsTableAndNoOther() {
        var denied = List.of("orders.card_number");

        assertThat(DeniedColumns.rejected(denied, service.parse("DESCRIBE orders", DbType.MYSQL)))
                .containsExactly("orders.card_number");
        assertThat(DeniedColumns.rejected(denied,
                service.parse("SHOW CREATE TABLE shop.orders", DbType.MYSQL)))
                .containsExactly("orders.card_number");
        assertThat(DeniedColumns.rejected(denied, service.parse("DESCRIBE customers", DbType.MYSQL)))
                .isEmpty();
        assertThat(DeniedColumns.rejected(denied, service.parse("SHOW TABLES", DbType.MYSQL)))
                .isEmpty();
    }

    @Test
    void noShapeAppliesAndNoneIsLeftUnanalyzed() {
        var parsed = service.parse("SHOW FULL COLUMNS FROM orders", DbType.MARIADB);

        assertThat(parsed.shapesAnalyzed()).isTrue();
        assertThat(parsed.shapes()).isEmpty();
        assertThat(DeniedShapes.rejected(List.of(QueryShape.JOIN, QueryShape.SUBQUERY), parsed))
                .isEmpty();
    }

    @Test
    void aListingReferencesNoTable() {
        var parsed = service.parse("SHOW FULL TABLES FROM shop LIKE 'ord%'", DbType.MYSQL);

        assertThat(parsed.type()).isEqualTo(QueryType.SELECT);
        assertThat(parsed.referencedTables()).isEmpty();
        assertThat(parsed.referencedColumns()).isEmpty();
        assertThat(parsed.columnsAnalyzed()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"POSTGRESQL", "ORACLE", "MSSQL", "CUSTOM"})
    void everyOtherRelationalDialectClassifiesThemAsBefore(DbType dbType) {
        assertThat(service.parse("SHOW TABLES", dbType).type()).isEqualTo(QueryType.OTHER);

        var describe = service.parse("DESCRIBE orders", dbType);
        assertThat(describe.type()).isEqualTo(QueryType.OTHER);
        assertThat(describe.columnsAnalyzed()).isFalse();

        // JSqlParser cannot parse the qualified form at all — still a parse failure there.
        assertThatThrownBy(() -> service.parse("SHOW COLUMNS FROM shop.orders", dbType))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.sql_parse_failed");
        assertThat(service.isMetadataStatement("DESCRIBE orders", dbType)).isFalse();
    }

    /**
     * The grant fast path, routing and AI re-read an admitted statement without a dialect. They
     * must see the table it names: an empty set would let a table-scoped pre-approved grant cover
     * {@code SHOW KEYS FROM secret}.
     */
    @Test
    void theDialectLessParseReportsTheSameTables() {
        assertThat(service.parse("SHOW KEYS FROM secret").referencedTables())
                .containsExactly("secret");
        assertThat(service.parse("SHOW COLUMNS FROM shop.secret").referencedTables())
                .containsExactly("shop.secret");
        assertThat(service.parse("SHOW CREATE TABLE secret").type()).isEqualTo(QueryType.SELECT);
    }

    /** Recognised before the envelope scan, which would read these names as COMMIT markers. */
    @Test
    void aTableNamedLikeATransactionMarkerIsStillATable() {
        assertThat(service.parse("DESCRIBE end", DbType.MYSQL).referencedTables())
                .containsExactly("end");
        assertThat(service.parse("SHOW CREATE TABLE commit", DbType.MYSQL).referencedTables())
                .containsExactly("commit");
    }

    @Test
    void anythingOutsideTheGrammarKeepsItsOldFateOnMysql() {
        assertThat(service.parse("SHOW DATABASES", DbType.MYSQL).type()).isEqualTo(QueryType.OTHER);
        assertThat(service.parse("SELECT 1", DbType.MYSQL).type()).isEqualTo(QueryType.SELECT);
        assertThatThrownBy(() -> service.parse("SHOW TABLES; DROP TABLE orders", DbType.MYSQL))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.sql_multiple_statements");
        assertThatThrownBy(() -> service.parse("BEGIN; SHOW TABLES; COMMIT;", DbType.MYSQL))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.transaction_other_not_allowed");
        assertThatThrownBy(() -> service.parse(" ", DbType.MYSQL))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.sql_empty");
    }

    @Test
    void isMetadataStatementFollowsTheDialectAndTheGrammar() {
        assertThat(service.isMetadataStatement("DESCRIBE orders", DbType.MYSQL)).isTrue();
        assertThat(service.isMetadataStatement("show tables", DbType.MARIADB)).isTrue();
        assertThat(service.isMetadataStatement("SHOW GRANTS", DbType.MYSQL)).isFalse();
        assertThat(service.isMetadataStatement("SELECT 1", DbType.MYSQL)).isFalse();
        assertThat(service.isMetadataStatement(null, DbType.MYSQL)).isFalse();
        assertThat(service.isMetadataStatement("DESCRIBE orders", null)).isFalse();
    }
}
