package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the {@link ConnectionFailureReason} of a failure raised by an engine plugin, which carries
 * the driver's message but no reason. The wording decides first. Most drivers do not say that a
 * host name did not resolve — they report a refused connection, a timeout or nothing usable — so
 * an inconclusive wording is followed by one DNS lookup of the host the engine contacted.
 */
@Component
class EngineConnectionFailures {

    private static final String JDBC_PREFIX = "jdbc:";

    private final Predicate<String> resolves;

    @Autowired
    EngineConnectionFailures() {
        this(EngineConnectionFailures::resolvesInDns);
    }

    EngineConnectionFailures(Predicate<String> resolves) {
        this.resolves = resolves;
    }

    /** The same exception when it already has a reason, otherwise one with the reason found. */
    DatasourceConnectionTestException reclassify(DatasourceConnectionTestException failure,
                                                 DatasourceConnectionDescriptor descriptor) {
        if (failure.reason() != ConnectionFailureReason.UNKNOWN) {
            return failure;
        }
        var host = contactedHost(descriptor);
        var reason = ConnectionFailureClassifier.classifyMessage(
                withoutHost(failure.getMessage(), host));
        if (mayHideAnUnresolvedHost(reason) && host != null && !resolves.test(host)) {
            reason = ConnectionFailureReason.HOST_NOT_FOUND;
        }
        var classified = new DatasourceConnectionTestException(failure.getMessage(), reason);
        classified.initCause(failure);
        return classified;
    }

    private static boolean mayHideAnUnresolvedHost(ConnectionFailureReason reason) {
        return switch (reason) {
            case UNKNOWN, HOST_UNREACHABLE, TIMEOUT -> true;
            case SSL, AUTHENTICATION, HOST_NOT_FOUND, DATABASE_NOT_FOUND -> false;
        };
    }

    /**
     * A URL override replaces the host field; a Databricks warehouse path does not name a host.
     * Null when the engine has no configured host (a cloud API) or the URL has none to read.
     */
    private static String contactedHost(DatasourceConnectionDescriptor descriptor) {
        var override = descriptor.jdbcUrlOverride();
        if (override == null || !override.contains("://")) {
            return blankToNull(descriptor.host());
        }
        var url = override.strip();
        if (url.regionMatches(true, 0, JDBC_PREFIX, 0, JDBC_PREFIX.length())) {
            url = url.substring(JDBC_PREFIX.length());
        }
        try {
            return blankToNull(URI.create(url).getHost());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** A host called {@code tls-db.corp} must not make its own name read as a TLS failure. */
    private static String withoutHost(String message, String host) {
        if (message == null || host == null) {
            return message;
        }
        return Pattern.compile(Pattern.quote(host), Pattern.CASE_INSENSITIVE)
                .matcher(message)
                .replaceAll(Matcher.quoteReplacement("<host>"));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static boolean resolvesInDns(String host) {
        try {
            InetAddress.getByName(host);
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
