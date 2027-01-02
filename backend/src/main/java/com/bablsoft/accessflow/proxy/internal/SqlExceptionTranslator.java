package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.QueryExecutionException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

@Component
@RequiredArgsConstructor
class SqlExceptionTranslator {

    private static final Set<String> TIMEOUT_SQL_STATES = Set.of(
            "57014", // PostgreSQL: query_canceled
            "HY008", // ODBC / MySQL: operation cancelled
            "70100"  // MySQL: connection was killed
    );
    /** MySQL: max_execution_time exceeded, which it reports with the catch-all state HY000. */
    private static final int MYSQL_QUERY_TIMEOUT = 3024;

    /** Stands for text a driver quoted; language-neutral, like a masked cell. */
    static final String REDACTED = "***";

    /** ASCII quotes, and the typographic ones a server with translated messages prints. */
    private static final String QUOTES =
            "'\"\u2018\u2019\u201a\u201c\u201d\u201e\u00ab\u00bb\u2039\u203a";

    private final MessageSource messageSource;

    QueryExecutionException translate(SQLException ex, Duration configuredTimeout, Locale locale) {
        return translate(ex, configuredTimeout, locale, false);
    }

    /**
     * @param hidesValues the request carried a column mask, a hidden column or a row-security
     *                    predicate: the driver's message is then stored without the text it
     *                    quotes, which is where a server prints the value it failed on
     */
    QueryExecutionException translate(SQLException ex, Duration configuredTimeout, Locale locale,
                                      boolean hidesValues) {
        if (isTimeout(ex)) {
            return new QueryExecutionTimeoutException(
                    messageSource.getMessage("error.query_execution_timeout",
                            new Object[]{configuredTimeout.toSeconds()}, locale),
                    configuredTimeout, ex);
        }
        return new QueryExecutionFailedException(
                messageSource.getMessage("error.query_execution_failed", null, locale),
                hidesValues ? withoutQuotedText(ex.getMessage()) : ex.getMessage(),
                ex.getSQLState(),
                ex.getErrorCode(),
                ex);
    }

    private static boolean isTimeout(SQLException ex) {
        return ex instanceof SQLTimeoutException
                || (ex.getSQLState() != null && TIMEOUT_SQL_STATES.contains(ex.getSQLState()))
                || ("HY000".equals(ex.getSQLState()) && ex.getErrorCode() == MYSQL_QUERY_TIMEOUT);
    }

    /**
     * Translates the failure of a write that was already sent, or of its commit. When the
     * connection was lost there was no answer, so whether the change was applied is unknown; any
     * other failure is the server's answer.
     */
    QueryExecutionException translateSentWrite(SQLException ex, Duration configuredTimeout,
                                               Locale locale, boolean hidesValues) {
        var translated = translate(ex, configuredTimeout, locale, hidesValues);
        if (translated instanceof QueryExecutionFailedException failed && isConnectionLost(ex)) {
            return QueryExecutionFailedException.outcomeUnknown(
                    messageSource.getMessage("error.query_execution_outcome_unknown", null, locale),
                    failed.detail(), failed.sqlState(), failed.vendorCode(), ex);
        }
        return translated;
    }

    /** SQLState class 08 is "connection exception"; some drivers only say so by exception type. */
    private static boolean isConnectionLost(SQLException ex) {
        return (ex.getSQLState() != null && ex.getSQLState().startsWith("08"))
                || ex instanceof SQLRecoverableException
                || ex instanceof SQLNonTransientConnectionException;
    }

    /**
     * The first line of a driver message with everything from its first quote character to its
     * last replaced by {@value #REDACTED}. A server quotes the value it could not cast or convert
     * (and identifiers, which go with it); the value may hold quote characters of its own, so
     * pairing quotes would let it end the redaction early. Later lines are dropped: PostgreSQL
     * prints a failing row and a conflicting key there unquoted. When a later line holds a quote
     * the first line may end inside a value, so nothing after its first quote is kept.
     */
    static String withoutQuotedText(String message) {
        if (message == null) {
            return null;
        }
        int lineEnd = 0;
        while (lineEnd < message.length() && message.charAt(lineEnd) != '\n'
                && message.charAt(lineEnd) != '\r') {
            lineEnd++;
        }
        int open = -1;
        int close = -1;
        for (int i = 0; i < lineEnd; i++) {
            if (QUOTES.indexOf(message.charAt(i)) >= 0) {
                open = open < 0 ? i : open;
                close = i;
            }
        }
        if (open < 0) {
            return message.substring(0, lineEnd);
        }
        boolean valueMayRunOn = close == open;
        for (int i = lineEnd; i < message.length() && !valueMayRunOn; i++) {
            valueMayRunOn = QUOTES.indexOf(message.charAt(i)) >= 0;
        }
        return message.substring(0, open) + REDACTED
                + (valueMayRunOn ? "" : message.substring(close + 1, lineEnd));
    }
}
