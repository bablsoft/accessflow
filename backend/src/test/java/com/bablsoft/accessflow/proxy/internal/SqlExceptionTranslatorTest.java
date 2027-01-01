package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SqlExceptionTranslatorTest {

    @Mock
    private MessageSource messageSource;

    private final Duration timeout = Duration.ofSeconds(30);

    private SqlExceptionTranslator translator() {
        when(messageSource.getMessage(anyString(), any(), any(Locale.class))).thenAnswer(
                inv -> inv.getArgument(0));
        return new SqlExceptionTranslator(messageSource);
    }

    static Stream<Arguments> lostConnections() {
        return Stream.of(
                arguments(new SQLException("I/O error", "08006")),
                arguments(new SQLException("Communications link failure", "08S01")),
                arguments(new SQLException("resolution unknown", "08007")),
                arguments(new SQLRecoverableException("Closed Connection")),
                arguments(new SQLNonTransientConnectionException("closed")));
    }

    @ParameterizedTest
    @MethodSource("lostConnections")
    void aSentWriteThatLostItsConnectionHasAnUnknownOutcome(SQLException ex) {
        var translated = translator().translateSentWrite(ex, timeout, Locale.ENGLISH, false);

        assertThat(translated).isInstanceOfSatisfying(QueryExecutionFailedException.class, failed -> {
            assertThat(failed.outcomeUnknown()).isTrue();
            assertThat(failed).hasMessage("error.query_execution_outcome_unknown").hasCause(ex);
            assertThat(failed.detail()).isEqualTo(ex.getMessage());
            assertThat(failed.sqlState()).isEqualTo(ex.getSQLState());
        });
    }

    @Test
    void aSentWriteTheServerAnsweredKeepsItsOrdinaryTranslation() {
        var translator = translator();

        assertThat(translator.translateSentWrite(new SQLException("duplicate key", "23505"),
                timeout, Locale.ENGLISH, false))
                .isInstanceOfSatisfying(QueryExecutionFailedException.class,
                        failed -> assertThat(failed.outcomeUnknown()).isFalse());
        assertThat(translator.translateSentWrite(new SQLException("cancelled", "57014"),
                timeout, Locale.ENGLISH, false))
                .isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void sqlTimeoutExceptionMapsToTimeout() {
        var ex = new SQLTimeoutException("query timed out", "57014", 0);

        var translated = translator().translate(ex, timeout, Locale.ENGLISH);

        assertThat(translated).isInstanceOf(QueryExecutionTimeoutException.class);
        assertThat(((QueryExecutionTimeoutException) translated).timeout()).isEqualTo(timeout);
    }

    @Test
    void postgresCancelledStateMapsToTimeout() {
        var ex = new SQLException("query cancelled", "57014", 0);

        var translated = translator().translate(ex, timeout, Locale.ENGLISH);

        assertThat(translated).isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void mysqlTimeoutStateMapsToTimeout() {
        var ex = new SQLException("operation cancelled", "HY008", 0);

        var translated = translator().translate(ex, timeout, Locale.ENGLISH);

        assertThat(translated).isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void mysqlConnectionKilledStateMapsToTimeout() {
        var ex = new SQLException("connection killed", "70100", 1317);

        var translated = translator().translate(ex, timeout, Locale.ENGLISH);

        assertThat(translated).isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void mysqlExecutionTimeLimitMapsToTimeout() {
        assertThat(translator().translate(new SQLException("maximum statement execution time exceeded",
                "HY000", 3024), timeout, Locale.ENGLISH))
                .isInstanceOf(QueryExecutionTimeoutException.class);
        assertThat(translator().translate(new SQLException("something else", "HY000", 1105), timeout,
                Locale.ENGLISH)).isInstanceOf(QueryExecutionFailedException.class);
        assertThat(translator().translate(new SQLException("another server's 3024", "72000", 3024),
                timeout, Locale.ENGLISH)).isInstanceOf(QueryExecutionFailedException.class);
    }

    @Test
    void otherSqlStatesMapToFailed() {
        var ex = new SQLException("relation does not exist", "42P01", 7);

        var translated = translator().translate(ex, timeout, Locale.ENGLISH);

        assertThat(translated).isInstanceOf(QueryExecutionFailedException.class);
        var failed = (QueryExecutionFailedException) translated;
        assertThat(failed.detail()).isEqualTo("relation does not exist");
        assertThat(failed.sqlState()).isEqualTo("42P01");
        assertThat(failed.vendorCode()).isEqualTo(7);
        assertThat(failed.getCause()).isSameAs(ex);
    }

    @ParameterizedTest(name = "[{index}] {1}")
    @MethodSource
    void aRequestThatHidesValuesGetsNoTextTheDriverQuoted(String driverMessage, String expected) {
        var ex = new SQLException(driverMessage, "22P02", 7);

        var failed = (QueryExecutionFailedException) translator()
                .translate(ex, timeout, Locale.ENGLISH, true);

        assertThat(failed.detail()).isEqualTo(expected);
        assertThat(failed.sqlState()).isEqualTo("22P02");
        assertThat(failed.vendorCode()).isEqualTo(7);
        assertThat(failed.getCause()).isSameAs(ex);
    }

    static Stream<Arguments> aRequestThatHidesValuesGetsNoTextTheDriverQuoted() {
        return Stream.of(
                // a cast error quotes the value it could not convert
                arguments("ERROR: invalid input syntax for type integer: \"123-45-6789\"",
                        "ERROR: invalid input syntax for type integer: ***"),
                arguments("Conversion failed when converting the nvarchar value 'secret' to data type int.",
                        "Conversion failed when converting the nvarchar value *** to data type int."),
                arguments("Incorrect integer value: 'secret' for column 'age' at row 1",
                        "Incorrect integer value: *** at row 1"),
                arguments("FEHLER: ung\u00fcltige Eingabesyntax f\u00fcr Typ integer: \u00bb123-45-6789\u00ab",
                        "FEHLER: ung\u00fcltige Eingabesyntax f\u00fcr Typ integer: ***"),
                // a value that carries its own quotes cannot move the end of the quoted text
                arguments("ERROR: invalid input syntax for type integer: \"\"123-45-6789\"",
                        "ERROR: invalid input syntax for type integer: ***"),
                arguments("Truncated incorrect DOUBLE value: 'a' 123-45-6789 ''",
                        "Truncated incorrect DOUBLE value: ***"),
                arguments("ERROR: unterminated \"123-45-6789", "ERROR: unterminated ***"),
                // later lines are dropped: a failing row or a key is printed there unquoted
                arguments("ERROR: null value in column \"name\" of relation \"users\" violates not-null"
                                + " constraint\n  Detail: Failing row contains (5, null, 123-45-6789).",
                        "ERROR: null value in column *** violates not-null constraint"),
                arguments("ERROR: column \"nmae\" does not exist\n  Position: 8",
                        "ERROR: column *** does not exist"),
                arguments("ERROR: division by zero\r\n  Where: SQL function \"f\" statement 1",
                        "ERROR: division by zero"),
                // a later line that quotes may be the rest of a value that began on the first
                arguments("ERROR: invalid input syntax for type integer: \"123\n45-6789\"",
                        "ERROR: invalid input syntax for type integer: ***"),
                arguments("ERROR: bad value \"x\" 123-45\n-6789\"", "ERROR: bad value ***"),
                arguments("ERROR: column \"a\" does not exist\n  Hint: Perhaps you meant \"t.b\".",
                        "ERROR: column ***"),
                // nothing quoted, nothing to hide
                arguments("ORA-01722: invalid number", "ORA-01722: invalid number"),
                arguments("", ""));
    }

    @Test
    void aRequestThatHidesValuesKeepsANullDriverMessageNull() {
        var failed = (QueryExecutionFailedException) translator()
                .translate(new SQLException((String) null), timeout, Locale.ENGLISH, true);

        assertThat(failed.detail()).isNull();
    }

    @Test
    void aRequestThatHidesNothingKeepsTheDriverMessage() {
        var ex = new SQLException("ERROR: column \"nmae\" does not exist\n  Position: 8", "42703", 0);

        var failed = (QueryExecutionFailedException) translator()
                .translate(ex, timeout, Locale.ENGLISH, false);

        assertThat(failed.detail()).isEqualTo("ERROR: column \"nmae\" does not exist\n  Position: 8");
    }

    @Test
    void aTimeoutIsATimeoutWhetherOrNotValuesAreHidden() {
        var translated = translator().translate(new SQLException("query cancelled", "57014", 0),
                timeout, Locale.ENGLISH, true);

        assertThat(translated).isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void nullSqlStateMapsToFailed() {
        var ex = new SQLException("oops");

        var translated = translator().translate(ex, timeout, Locale.ENGLISH);

        assertThat(translated).isInstanceOf(QueryExecutionFailedException.class);
        var failed = (QueryExecutionFailedException) translated;
        assertThat(failed.detail()).isEqualTo("oops");
        assertThat(failed.sqlState()).isNull();
    }
}
