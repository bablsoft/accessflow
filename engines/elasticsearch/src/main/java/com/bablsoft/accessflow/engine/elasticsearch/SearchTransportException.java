package com.bablsoft.accessflow.engine.elasticsearch;

import javax.net.ssl.SSLException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.List;

/**
 * Transport-neutral failure raised by a {@link SearchTransport} so the executor and the admin probes
 * never see a driver-specific exception type (Elastic vs OpenSearch {@code ResponseException}).
 * {@code statusCode > 0} is an HTTP error carrying the cluster's response {@code body};
 * {@code statusCode == 0} is a connect/IO failure, with {@code timeout} distinguishing a
 * connect/socket timeout. Mapped to the host's engine-neutral execution exceptions by
 * {@link EsExceptionTranslator}.
 *
 * <p>The message of a connect/IO failure names the cause's type, which is what the host classifies a
 * failed connection by. It never quotes the driver's own text: that names hosts and resolved
 * addresses, and this message reaches query submitters. The driver's text stays on the cause.
 */
class SearchTransportException extends RuntimeException {

    private static final int MAX_DEPTH = 16;
    /** Wording that is safe to repeat; matched inside the driver's text, never copied from it. */
    private static final List<String> SOCKET_ERRORS = List.of("Connection refused",
            "No route to host", "Network is unreachable", "Connection reset");
    /** The Elastic client reports a connect timeout as a plain {@link ConnectException}. */
    private static final String ELASTIC_CONNECT_TIMEOUT = "Timeout connecting to";

    private final int statusCode;
    private final transient String responseBody;
    private final boolean timeout;

    SearchTransportException(int statusCode, String responseBody, boolean timeout, Throwable cause) {
        super(message(statusCode, responseBody, timeout, cause), cause);
        this.statusCode = statusCode;
        this.responseBody = responseBody;
        this.timeout = timeout;
    }

    /** A request that got no HTTP response: connect, TLS, DNS or socket failure, or a timeout. */
    static SearchTransportException withoutResponse(Exception cause) {
        return new SearchTransportException(0, null, isTimeout(cause), cause);
    }

    int statusCode() {
        return statusCode;
    }

    String responseBody() {
        return responseBody;
    }

    boolean timeout() {
        return timeout;
    }

    private static String message(int statusCode, String responseBody, boolean timeout,
                                  Throwable cause) {
        if (timeout) {
            return "Search request timed out";
        }
        if (statusCode > 0) {
            return "Search request failed with HTTP " + statusCode
                    + (responseBody == null ? "" : ": " + responseBody);
        }
        return "Search transport error" + (cause == null ? "" : ": " + describe(cause));
    }

    private static boolean isTimeout(Exception cause) {
        return cause instanceof InterruptedIOException
                || cause instanceof ConnectException && cause.getMessage() != null
                && cause.getMessage().startsWith(ELASTIC_CONNECT_TIMEOUT);
    }

    /**
     * The drivers wrap the telling exception, and a TLS failure wraps certificate exceptions in
     * turn, so the first telling type from the outside wins and the innermost is the fallback.
     */
    private static String describe(Throwable failure) {
        var innermost = failure;
        var current = failure;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
            switch (current) {
                case SSLException ssl -> {
                    return ssl.getClass().getSimpleName();
                }
                case UnknownHostException ignored -> {
                    return "UnknownHostException";
                }
                case ConnectException connect -> {
                    return "ConnectException" + socketError(connect);
                }
                case org.apache.http.ProtocolException ignored -> {
                    return notHttp();
                }
                case org.apache.hc.core5.http.ProtocolException ignored -> {
                    return notHttp();
                }
                default -> {
                    innermost = current;
                    current = current.getCause();
                }
            }
        }
        return innermost.getClass().getSimpleName() + socketError(innermost);
    }

    /** What a TLS port answers to a plain-HTTP request is a TLS alert, which is not HTTP. */
    private static String notHttp() {
        return "ProtocolException: the server did not answer in HTTP, it may expect TLS";
    }

    private static String socketError(Throwable failure) {
        var text = failure.getMessage() == null ? "" : failure.getMessage();
        return SOCKET_ERRORS.stream().filter(text::contains).findFirst()
                .map(error -> ": " + error).orElse("");
    }
}
