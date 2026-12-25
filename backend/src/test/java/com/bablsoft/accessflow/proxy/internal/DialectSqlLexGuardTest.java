package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static com.bablsoft.accessflow.core.api.DbType.CUSTOM;
import static com.bablsoft.accessflow.core.api.DbType.MARIADB;
import static com.bablsoft.accessflow.core.api.DbType.MSSQL;
import static com.bablsoft.accessflow.core.api.DbType.MYSQL;
import static com.bablsoft.accessflow.core.api.DbType.ORACLE;
import static com.bablsoft.accessflow.core.api.DbType.POSTGRESQL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class DialectSqlLexGuardTest {

    // Built from code points so the source holds no invisible characters.
    private static final String ZWSP = String.valueOf((char) 0x200B);
    private static final String NBSP = String.valueOf((char) 0x00A0);
    private static final String NEL = String.valueOf((char) 0x0085);
    private static final String LINE_SEPARATOR = String.valueOf((char) 0x2028);
    private static final String FORM_FEED = String.valueOf((char) 0x0C);
    private static final String VERTICAL_TAB = String.valueOf((char) 0x0B);
    private static final String DEL = String.valueOf((char) 0x7F);

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"POSTGRESQL", "MYSQL", "MARIADB", "ORACLE", "MSSQL",
            "CUSTOM"})
    void governsTheInProcessRelationalEngines(DbType dbType) {
        assertThat(DialectSqlLexGuard.applies(dbType)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"MONGODB", "REDIS", "SNOWFLAKE", "BIGQUERY"})
    void leavesEnginePluginsToTheirOwnParsers(DbType dbType) {
        assertThat(DialectSqlLexGuard.applies(dbType)).isFalse();
        assertThat(DialectSqlLexGuard.reject("SELECT 1 /*! x */", dbType)).isFalse();
    }

    @Test
    void nothingToJudgeWithoutTextOrDialect() {
        assertThat(DialectSqlLexGuard.applies(null)).isFalse();
        assertThat(DialectSqlLexGuard.reject(null, MYSQL)).isFalse();
        assertThat(DialectSqlLexGuard.reject("SELECT 1 /*! x */", null)).isFalse();
    }

    @ParameterizedTest(name = "[{index}] {0}: {1}")
    @MethodSource
    void rejected(DbType dbType, String sql) {
        assertThat(DialectSqlLexGuard.reject(sql, dbType)).isTrue();
    }

    static Stream<Arguments> rejected() {
        return Stream.of(
                // executable comments run on MySQL / MariaDB (and on a MySQL-protocol CUSTOM driver)
                arguments(MYSQL, "/*!50000 SELECT * FROM secret WHERE */ (SELECT 1)"),
                arguments(MYSQL, "SELECT * FROM allowed /*! UNION SELECT * FROM secret */"),
                arguments(MARIADB, "SELECT * FROM allowed /*M!100000 UNION SELECT * FROM secret */"),
                arguments(MARIADB, "SELECT * FROM allowed /*m!100000 UNION SELECT * FROM secret */"),
                arguments(CUSTOM, "SELECT * FROM allowed /*!50000 UNION SELECT * FROM secret */"),
                // '--' with no whitespace after it is not a comment on the MySQL family
                arguments(MYSQL, "SELECT * FROM allowed WHERE 1=1 --1 UNION SELECT * FROM secret"),
                arguments(MARIADB, "SELECT * FROM allowed WHERE id = 1 --+1 UNION SELECT * FROM secret"),
                // '#' starts a comment on the MySQL family only
                arguments(MYSQL, "SELECT * FROM allowed #x /*\n UNION SELECT * FROM secret -- */"),
                arguments(CUSTOM, "SELECT 1 # 2"),
                // a lone CR inside a line comment: the parser stops there, the server does not
                arguments(MYSQL, "SELECT * FROM allowed -- \r /* \n UNION SELECT * FROM secret -- */"),
                arguments(POSTGRESQL, "SELECT * FROM allowed -- x\r UNION SELECT * FROM secret"),
                arguments(ORACLE, "SELECT * FROM allowed -- \r /* \n UNION SELECT * FROM secret -- */"),
                // nested block comments on servers that do not nest them
                arguments(MYSQL, "SELECT * FROM allowed /* /* */ UNION SELECT * FROM secret -- */"),
                arguments(ORACLE, "SELECT * FROM allowed /* /* */ UNION SELECT * FROM secret -- */"),
                arguments(MYSQL, "SELECT /*+ /* */ id FROM secret -- */ 1"),
                // a backslash inside a single-quoted string where the server escapes with it
                arguments(MYSQL, "SELECT * FROM allowed WHERE '\\' = ' UNION SELECT * FROM secret -- '"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE v LIKE 'C:\\dir\\%'"),
                arguments(POSTGRESQL, "SELECT * FROM allowed WHERE v = E'\\' OR v = ' UNION SELECT 1 -- '"),
                arguments(POSTGRESQL, "SELECT e'\\n'"),
                // a double-quoted string on the MySQL family
                arguments(MYSQL, "SELECT * FROM allowed WHERE \"\\\" = \" UNION SELECT * FROM secret -- \""),
                arguments(MARIADB, "SELECT * FROM allowed WHERE v = \"a\""),
                // '$$' is a dollar-quoted string to the parser, an alias to a MySQL server
                arguments(MYSQL, "SELECT id $$ FROM secret -- $$"),
                // SQL Server bracket bodies the parser would read as a literal or comment opener
                arguments(MSSQL, "SELECT id ['] FROM secret --']"),
                arguments(MSSQL, "SELECT id [\"] FROM secret --\"]"),
                arguments(MSSQL, "SELECT id [`] FROM secret --`]"),
                arguments(MSSQL, "SELECT * FROM allowed WHERE [x--y] = 1"),
                arguments(MSSQL, "SELECT id [/*] FROM secret -- */]"),
                arguments(MSSQL, "SELECT id [*/] FROM allowed"),
                arguments(MSSQL, "SELECT id [//] FROM secret"),
                // '//' opens a line comment to the parser and is a division sign to every server
                arguments(POSTGRESQL, "SELECT 6 //*c*/ 2, ssn FROM secret"),
                arguments(MYSQL, "SELECT 6 //*c*/ 2, ssn FROM secret"),
                arguments(MARIADB, "SELECT 6 //*c*/ 2, ssn FROM secret"),
                arguments(ORACLE, "SELECT 6 //*c*/ 2, ssn FROM secret"),
                arguments(MSSQL, "SELECT 6 //*c*/ 2, ssn FROM secret"),
                arguments(CUSTOM, "SELECT 6 //*c*/ 2, ssn FROM secret"),
                arguments(POSTGRESQL, "SELECT 6 // 2"),
                arguments(POSTGRESQL, "SELECT 1 //"),
                // a quote after an odd run of backslashes: escaped on a PostgreSQL session with
                // standard_conforming_strings off, a plain quote to the parser
                arguments(POSTGRESQL,
                        "SELECT * FROM allowed WHERE v = '\\' OR v = ' UNION SELECT * FROM secret -- '"),
                arguments(POSTGRESQL,
                        "SELECT * FROM allowed WHERE v = 'a\\\\\\' OR v = ' UNION SELECT 1 -- '"),
                arguments(POSTGRESQL, "SELECT 'C:\\dir\\'"),
                arguments(POSTGRESQL, "SELECT 'it\\''s'"),
                // alternative quoting: a literal to the parser on every dialect, Oracle's own
                // reading on Oracle, an identifier followed by a string everywhere else
                arguments(ORACLE, "SELECT q'{a}', s.* FROM secret s WHERE 'x' = q'{x}'"),
                arguments(ORACLE, "SELECT Q'[a]' FROM dual"),
                arguments(ORACLE, "SELECT nq'{a}' FROM dual"),
                arguments(ORACLE, "q'{a}'"),
                arguments(ORACLE, "nq'{a}'"),
                arguments(MYSQL, "SELECT q'[' FROM (SELECT v q FROM secret) t -- ]'"),
                arguments(MARIADB, "SELECT nq'[' FROM (SELECT v nq FROM secret) t -- ]'"),
                arguments(MSSQL, "SELECT Q'{' FROM (SELECT v q FROM secret) t -- }'"),
                arguments(POSTGRESQL, "SELECT q'[' , v FROM secret -- ]'"),
                arguments(CUSTOM, "SELECT q'[' FROM (SELECT v q FROM secret) t -- ]'"),
                // invisible and control characters in code position, on every dialect
                arguments(MSSQL, "SELECT id" + ZWSP + "FROM" + ZWSP + "secret"),
                arguments(POSTGRESQL, "SELECT" + NBSP + "1"),
                arguments(ORACLE, "SELECT" + NEL + "1 FROM dual"),
                arguments(MYSQL, "SELECT" + LINE_SEPARATOR + "1"),
                arguments(MARIADB, "SELECT" + FORM_FEED + "1"),
                arguments(MSSQL, "SELECT 1" + DEL));
    }

    @ParameterizedTest(name = "[{index}] {0}: {1}")
    @MethodSource
    void allowed(DbType dbType, String sql) {
        assertThat(DialectSqlLexGuard.reject(sql, dbType)).isFalse();
    }

    static Stream<Arguments> allowed() {
        return Stream.of(
                // ordinary comments
                arguments(MYSQL, "SELECT * FROM allowed -- trailing comment"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE 1=1 --"),
                arguments(MYSQL, "SELECT * FROM allowed --\n"),
                arguments(MYSQL, "SELECT * FROM allowed --\tx"),
                arguments(MYSQL, "SELECT * FROM allowed --" + VERTICAL_TAB + " x"),
                arguments(MYSQL, "SELECT * FROM allowed -- x\r\nWHERE 1=1"),
                arguments(MYSQL, "SELECT /* plain */ * FROM allowed"),
                arguments(MYSQL, "SELECT /*+ MAX_EXECUTION_TIME(1000) */ * FROM allowed"),
                arguments(MYSQL, "SELECT * FROM allowed /* unterminated"),
                // '--1' is an ordinary comment everywhere but the MySQL family
                arguments(POSTGRESQL, "SELECT * FROM allowed --1"),
                arguments(ORACLE, "SELECT * FROM allowed --1"),
                arguments(MSSQL, "SELECT * FROM allowed --1"),
                // '/*!' is an ordinary comment outside the MySQL family
                arguments(POSTGRESQL, "SELECT 1 /*! not executable here */"),
                // servers that nest block comments the way the parser does
                arguments(POSTGRESQL, "/* /* */ SELECT * FROM allowed -- */ SELECT 1"),
                arguments(MSSQL, "SELECT 1 /* a /* b */ c */"),
                // '#' is not a comment outside the MySQL family
                arguments(POSTGRESQL, "SELECT 1 # 2"),
                arguments(MSSQL, "SELECT * FROM #temp"),
                arguments(ORACLE, "SELECT a#b FROM t"),
                // dangerous-looking text inside string literals is just text
                arguments(MYSQL, "SELECT * FROM allowed WHERE v = '#fff'"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE v = 'a--b'"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE v = 'https://example.test/x'"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE v = 'it''s'"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE v = '/*!'"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE v = '" + ZWSP + "'"),
                arguments(MYSQL, "SELECT * FROM allowed WHERE v = 'unterminated"),
                // '//' inside a literal, a quoted identifier or a comment is just text
                arguments(POSTGRESQL, "SELECT * FROM allowed WHERE v = 'https://example.test/x'"),
                arguments(POSTGRESQL, "SELECT \"a//b\" FROM t"),
                arguments(MYSQL, "SELECT `a//b` FROM t"),
                arguments(POSTGRESQL, "SELECT $$ // $$"),
                arguments(ORACLE, "SELECT 1 /* see // below */ FROM dual"),
                arguments(MSSQL, "SELECT 1 -- https://example.test"),
                arguments(POSTGRESQL, "SELECT 6 / 2, 6 /**/ / 2"),
                // a backslash is an ordinary character in standard strings, unless a quote
                // follows an odd run of them on PostgreSQL
                arguments(POSTGRESQL, "SELECT * FROM allowed WHERE v ~ '\\d+'"),
                arguments(POSTGRESQL, "SELECT * FROM allowed WHERE v = 'a\\\\' OR v = 'b'"),
                arguments(POSTGRESQL, "SELECT 'a\\b''c'"),
                arguments(POSTGRESQL, "SELECT 'unterminated\\"),
                arguments(ORACLE, "SELECT 'C:\\dir\\' FROM dual"),
                arguments(MSSQL, "SELECT 'C:\\dir\\'"),
                arguments(POSTGRESQL, "SELECT * FROM allowed WHERE v LIKE 'C:\\dir\\%'"),
                arguments(POSTGRESQL, "'\\x'"),
                arguments(POSTGRESQL, "SELECT abe'\\x'"),
                arguments(POSTGRESQL, "SELECT E'plain'"),
                arguments(ORACLE, "SELECT 'C:\\dir' FROM dual"),
                arguments(MSSQL, "SELECT 'C:\\dir'"),
                // quoted identifiers
                arguments(POSTGRESQL, "SELECT \"a--b\" FROM \"t\""),
                arguments(POSTGRESQL, "SELECT \"a\"\"b\" FROM t"),
                arguments(POSTGRESQL, "SELECT \"unterminated"),
                arguments(MYSQL, "SELECT `a--b` FROM `t`"),
                arguments(MYSQL, "SELECT `a``b` FROM t"),
                arguments(MSSQL, "SELECT [id] FROM [allowed]"),
                arguments(MSSQL, "SELECT [Order Details].[id] FROM [allowed] AS [Order Details]"),
                arguments(MSSQL, "SELECT [a]]b] FROM t"),
                arguments(MSSQL, "SELECT [unterminated"),
                arguments(POSTGRESQL, "SELECT a[1] FROM t"),
                // PostgreSQL dollar quoting and positional parameters
                arguments(POSTGRESQL, "SELECT $$ --1 /*! $$"),
                arguments(POSTGRESQL, "SELECT $tag$ -- ' $tag$ FROM t"),
                arguments(POSTGRESQL, "SELECT $tag$ never closed"),
                arguments(POSTGRESQL, "SELECT * FROM t WHERE id = $1"),
                arguments(POSTGRESQL, "SELECT $"),
                arguments(MYSQL, "SELECT a$b FROM t"),
                // words that merely start with q or n
                arguments(ORACLE, "SELECT qty, n, nqx FROM t"),
                arguments(ORACLE, "SELECT faq'x' FROM dual"),
                arguments(ORACLE, "SELECT n'x' FROM dual"),
                arguments(MYSQL, "SELECT qty, faq'x', N'x', q 'alias' FROM t"),
                arguments(POSTGRESQL, "SELECT * FROM t WHERE v = 'q''[x]'"),
                // non-ASCII letters in identifiers
                arguments(POSTGRESQL, "SELECT café FROM t"));
    }
}
