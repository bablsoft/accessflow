package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.MessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The dialect-aware parse refuses text its server could read differently from JSqlParser, before
 * JSqlParser reports a table set for it; the dialect-less parse, which only re-reads statements
 * already admitted for their datasource, does not.
 */
class SqlParserServiceImplLexicalGuardTest {

    private static final String EXECUTABLE_COMMENT =
            "SELECT * FROM allowed /*!50000 UNION SELECT * FROM secret */";

    private SqlParserServiceImpl service;

    @BeforeEach
    void setUp() {
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(anyString(), any(), any(Locale.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        service = new SqlParserServiceImpl(messageSource);
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = {"MYSQL", "MARIADB", "CUSTOM"})
    void theDialectParseRefusesALexicalDifferential(DbType dbType) {
        assertThatThrownBy(() -> service.parse(EXECUTABLE_COMMENT, dbType))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage(DialectSqlLexGuard.REASON_KEY);
    }

    /** Left alone, JSqlParser reads the executable comment as a comment and reports one table. */
    @Test
    void withoutTheGuardJsqlParserWouldHaveAuthorisedOnlyTheOuterTable() {
        var parsed = service.parse(EXECUTABLE_COMMENT);

        assertThat(parsed.referencedTables()).containsExactly("allowed");
    }

    @Test
    void theSameTextIsAnOrdinaryCommentOnPostgres() {
        var parsed = service.parse(EXECUTABLE_COMMENT, DbType.POSTGRESQL);

        assertThat(parsed.referencedTables()).containsExactly("allowed");
    }

    /** Not a metadata statement (its grammar has no comments), so it is held to the guard. */
    @Test
    void anExecutableCommentAroundAMetadataKeywordIsRefused() {
        assertThatThrownBy(() -> service.parse("/*! SHOW TABLES */", DbType.MYSQL))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage(DialectSqlLexGuard.REASON_KEY);
    }

    /**
     * A recognised metadata statement is re-rendered with its pattern bound before it runs, so
     * the server never reads the submitted text: a backslash-escaped wildcard is fine there.
     */
    @Test
    void aRecognisedMetadataStatementIsNotHeldToTheGuard() {
        var parsed = service.parse("SHOW TABLES LIKE 'a\\_b'", DbType.MYSQL);

        assertThat(parsed.type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void anOrdinaryQueryWithCommentsStillParses() {
        var parsed = service.parse(
                "SELECT /* plain */ v FROM allowed WHERE v = 'a--b' -- trailing", DbType.MYSQL);

        assertThat(parsed.type()).isEqualTo(QueryType.SELECT);
        assertThat(parsed.referencedTables()).containsExactly("allowed");
    }

    @Test
    void aBlankStatementIsStillReportedAsEmpty() {
        assertThatThrownBy(() -> service.parse("   ", DbType.MYSQL))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.sql_empty");
    }
}
