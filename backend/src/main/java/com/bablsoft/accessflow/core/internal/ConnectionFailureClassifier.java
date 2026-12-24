package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConnectionFailureReason;

import javax.net.ssl.SSLException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Maps a connection failure onto a {@link ConnectionFailureReason}, so the API can say what went
 * wrong without returning the driver's message (which names hosts, users and server versions).
 * For JDBC the cause chain is the most reliable signal, then the SQLSTATE class, then vendor error
 * codes, and only last the wording of the message. An engine plugin hands over the message alone,
 * so there the wording is all there is ({@link #classifyMessage}).
 */
final class ConnectionFailureClassifier {

    private static final int MAX_DEPTH = 16;

    /** MySQL/MariaDB 1045, SQL Server 18456, Oracle ORA-01017. */
    private static final Set<Integer> AUTHENTICATION_CODES = Set.of(1045, 18456, 1017);
    /** MySQL/MariaDB 1049, SQL Server 4060, Oracle ORA-12514 and ORA-12505. */
    private static final Set<Integer> DATABASE_NOT_FOUND_CODES = Set.of(1049, 4060, 12514, 12505);

    private static final List<String> SSL_PHRASES = List.of(
            "ssl", "tls", "certif", "handshake", "secured connection",
            "compatible encryption settings");
    private static final List<String> AUTHENTICATION_PHRASES = List.of(
            "authenticat", "unauthorized", "access denied", "wrongpass", "noauth",
            "invalid credentials", "right credentials", "incorrect username or password",
            "invalid access token", "invalid password", "invalid_grant", "jwt token is invalid",
            "security token included in the request is invalid",
            "signature we calculated does not match");
    /**
     * An HTTP 401 / 403, never the bare digits: ports and hash codes contain those too. Snowflake's
     * "HTTP status=403" is left out: a wrong password has its own message there, and a bare 403
     * also comes from a wrong account host or a network policy.
     */
    private static final Pattern AUTHENTICATION_HTTP_STATUS =
            Pattern.compile("^40[13]\\b|\\b(?:http|code)\\b[ :]{0,3}40[13]\\b|\\bstatus=401\\b");
    /** Oracle ends every connect error with its timings, "Authentication lapse 0 ms." included. */
    private static final String ORACLE_AUTHENTICATION_TIMING = "authentication lapse";
    private static final List<String> HOST_NOT_FOUND_PHRASES = List.of(
            "unknownhostexception", "unknown host", "name or service not known",
            "nodename nor servname", "name does not resolve", "looking up srv record",
            "no srv records available");
    private static final List<String> HOST_UNREACHABLE_PHRASES = List.of(
            "connection refused", "connectexception", "no route to host", "unable to connect",
            "failed to connect", "could not reach");
    private static final List<String> DATABASE_NOT_FOUND_PHRASES = List.of(
            "database does not exist", "unknown database", "database not found",
            "bucket not found", "invalid keyspace");
    /** Cassandra's keyspace and Couchbase's bucket messages carry the name in the middle. */
    private static final Pattern MISSING_NAMED_DATABASE = Pattern.compile(
            "keyspace \\S+ does not exist|bucket \\S+ not found|bucket with name \\S+ is not present");
    private static final List<String> TIMEOUT_PHRASES = List.of("timed out", "timeout");

    private ConnectionFailureClassifier() {
    }

    /** {@code message} is the failure's own message, from which the caller has masked the host. */
    static ConnectionFailureReason classify(SQLException failure, String message) {
        var fromCause = fromCauseChain(failure);
        if (fromCause != ConnectionFailureReason.UNKNOWN) {
            return fromCause;
        }
        var state = failure.getSQLState() == null ? "" : failure.getSQLState();
        var fromMessage = classifyMessage(message);
        if (fromMessage == ConnectionFailureReason.SSL) {
            return fromMessage;
        }
        if (state.startsWith("28") || AUTHENTICATION_CODES.contains(failure.getErrorCode())) {
            return ConnectionFailureReason.AUTHENTICATION;
        }
        if ("3D000".equals(state) || DATABASE_NOT_FOUND_CODES.contains(failure.getErrorCode())) {
            return ConnectionFailureReason.DATABASE_NOT_FOUND;
        }
        if (fromMessage != ConnectionFailureReason.UNKNOWN) {
            return fromMessage;
        }
        if (state.startsWith("08")) {
            return ConnectionFailureReason.HOST_UNREACHABLE;
        }
        return ConnectionFailureReason.UNKNOWN;
    }

    /**
     * Classifies by wording only. The order matters: drivers nest the real cause inside a timeout
     * sentence (MongoDB reports a DNS failure as "Timed out … caused by
     * {java.net.UnknownHostException: …}"), so the more specific reasons are tried first.
     */
    static ConnectionFailureReason classifyMessage(String message) {
        if (message == null) {
            return ConnectionFailureReason.UNKNOWN;
        }
        var text = message.toLowerCase(Locale.ROOT).replace(ORACLE_AUTHENTICATION_TIMING, "");
        if (containsAny(text, SSL_PHRASES)) {
            return ConnectionFailureReason.SSL;
        }
        if (containsAny(text, AUTHENTICATION_PHRASES)
                || AUTHENTICATION_HTTP_STATUS.matcher(text).find()) {
            return ConnectionFailureReason.AUTHENTICATION;
        }
        if (containsAny(text, HOST_NOT_FOUND_PHRASES)) {
            return ConnectionFailureReason.HOST_NOT_FOUND;
        }
        if (containsAny(text, HOST_UNREACHABLE_PHRASES)) {
            return ConnectionFailureReason.HOST_UNREACHABLE;
        }
        if (containsAny(text, DATABASE_NOT_FOUND_PHRASES) || MISSING_NAMED_DATABASE.matcher(text).find()) {
            return ConnectionFailureReason.DATABASE_NOT_FOUND;
        }
        return containsAny(text, TIMEOUT_PHRASES)
                ? ConnectionFailureReason.TIMEOUT
                : ConnectionFailureReason.UNKNOWN;
    }

    private static boolean containsAny(String text, List<String> phrases) {
        return phrases.stream().anyMatch(text::contains);
    }

    private static ConnectionFailureReason fromCauseChain(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
            switch (current) {
                case SSLException ignored -> {
                    return ConnectionFailureReason.SSL;
                }
                case SocketTimeoutException ignored -> {
                    return ConnectionFailureReason.TIMEOUT;
                }
                case SQLTimeoutException ignored -> {
                    return ConnectionFailureReason.TIMEOUT;
                }
                case UnknownHostException ignored -> {
                    return ConnectionFailureReason.HOST_NOT_FOUND;
                }
                case NoRouteToHostException ignored -> {
                    return ConnectionFailureReason.HOST_UNREACHABLE;
                }
                case ConnectException ignored -> {
                    return ConnectionFailureReason.HOST_UNREACHABLE;
                }
                default -> current = current.getCause() == current ? null : current.getCause();
            }
        }
        return ConnectionFailureReason.UNKNOWN;
    }
}
