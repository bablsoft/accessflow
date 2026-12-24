package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DbType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.sql.SQLException;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Finds the {@link ConnectionFailureReason} of a failed connection. What the driver said decides
 * first ({@link ConnectionFailureClassifier}). Many drivers do not say that a host name did not
 * resolve — SQL Server and most engine plugins report a refused connection, a timeout or nothing
 * usable — so an inconclusive answer is followed by one DNS lookup of the host that was contacted.
 * The driver has just asked for the same name, so the JVM normally answers from its cache. A DNS
 * outage reads as a host that was not found, which is what the driver ran into as well.
 */
@Component
class ConnectionFailureDiagnostics {

    private static final String SCHEME_SEPARATOR = "://";
    private static final String AUTHORITY_START = "//";
    /**
     * The JDBC URLs known to name a plain host in that place. An uploaded driver may put a region or
     * a cluster name there, and MySQL's {@code +srv} and {@code loadbalance:} forms name no single
     * host. Oracle is left out: its driver reports an unknown host itself.
     */
    private static final Pattern JDBC_URL_WITH_HOST = Pattern.compile(
            "jdbc:(?:postgresql|mysql|mariadb|sqlserver)://", Pattern.CASE_INSENSITIVE);
    /** Rules out a host list and a key-value form such as {@code address=(host=…)}. */
    private static final Pattern ONE_HOST_AND_PORT = Pattern.compile("[\\w.:%\\[\\]-]+");
    private static final Pattern AUTHORITY_END = Pattern.compile("[/?#;\\\\]");
    private static final String HOST_PLACEHOLDER = "<host>";
    /** A Couchbase node whose last attempt failed with just the host name: it did not resolve. */
    private static final String COUCHBASE_UNRESOLVED_HOST =
            "\"lastConnectAttemptFailure\":\"" + HOST_PLACEHOLDER + "\"";

    private final Predicate<String> resolves;

    @Autowired
    ConnectionFailureDiagnostics() {
        this(ConnectionFailureDiagnostics::resolvesInDns);
    }

    ConnectionFailureDiagnostics(Predicate<String> resolves) {
        this.resolves = resolves;
    }

    /** The reason of a JDBC failure to connect to {@code url}. */
    ConnectionFailureReason classify(SQLException failure, String url) {
        var host = singleHost(url);
        var reason = ConnectionFailureClassifier.classify(failure,
                withoutHost(failure.getMessage(), host));
        return JDBC_URL_WITH_HOST.matcher(url).lookingAt() ? refineByLookup(reason, host) : reason;
    }

    /**
     * An engine plugin hands over the driver's message without a reason. Returns the same
     * exception when it does have one, otherwise a copy with the reason found.
     */
    DatasourceConnectionTestException reclassify(DatasourceConnectionTestException failure,
                                                 DatasourceConnectionDescriptor descriptor) {
        if (failure.reason() != ConnectionFailureReason.UNKNOWN) {
            return failure;
        }
        var host = contactedHost(descriptor);
        var message = withoutHost(failure.getMessage(), host);
        var reason = ConnectionFailureClassifier.classifyMessage(message);
        if (descriptor.dbType() == DbType.COUCHBASE) {
            // Its SDK tries the name as an SRV record first, and such a name has no address.
            if (mayHideAnUnresolvedHost(reason) && message != null
                    && message.contains(COUCHBASE_UNRESOLVED_HOST)) {
                reason = ConnectionFailureReason.HOST_NOT_FOUND;
            }
        } else {
            reason = refineByLookup(reason, host);
        }
        var classified = new DatasourceConnectionTestException(failure.getMessage(), reason);
        classified.initCause(failure);
        return classified;
    }

    private ConnectionFailureReason refineByLookup(ConnectionFailureReason reason, String host) {
        return mayHideAnUnresolvedHost(reason) && host != null && !resolves.test(host)
                ? ConnectionFailureReason.HOST_NOT_FOUND
                : reason;
    }

    private static boolean mayHideAnUnresolvedHost(ConnectionFailureReason reason) {
        return switch (reason) {
            case UNKNOWN, HOST_UNREACHABLE, TIMEOUT -> true;
            case SSL, AUTHENTICATION, HOST_NOT_FOUND, DATABASE_NOT_FOUND -> false;
        };
    }

    /** A URL override replaces the host field; a Databricks warehouse path does not name a host. */
    private static String contactedHost(DatasourceConnectionDescriptor descriptor) {
        var override = descriptor.jdbcUrlOverride();
        var target = override != null && override.contains(SCHEME_SEPARATOR)
                ? override
                : descriptor.host();
        return target == null ? null : singleHost(target);
    }

    /**
     * The host of a URL or of a bare {@code host[:port]}, or null unless it is one name with an
     * address of its own: a host list has several, and an SRV name usually has none. Parsed by hand
     * because {@link java.net.URI} finds no host in a SQL Server URL or a name with an underscore.
     */
    private static String singleHost(String target) {
        var start = target.indexOf(AUTHORITY_START);
        if (start >= 0 && target.substring(0, start).toLowerCase(Locale.ROOT).endsWith("+srv:")) {
            return null;
        }
        var rest = start < 0 ? target : target.substring(start + AUTHORITY_START.length());
        var authority = AUTHORITY_END.split(rest, 2)[0].strip();
        var hostAndPort = authority.substring(authority.lastIndexOf('@') + 1);
        if (!ONE_HOST_AND_PORT.matcher(hostAndPort).matches()) {
            return null;
        }
        var host = withoutPort(hostAndPort);
        return host.isEmpty() ? null : host;
    }

    private static String withoutPort(String hostAndPort) {
        if (hostAndPort.startsWith("[")) {
            return hostAndPort.substring(0, hostAndPort.indexOf(']') + 1);
        }
        var colon = hostAndPort.indexOf(':');
        var isIpv6Literal = colon >= 0 && colon != hostAndPort.lastIndexOf(':');
        return colon < 0 || isIpv6Literal ? hostAndPort : hostAndPort.substring(0, colon);
    }

    /** A host called {@code tls-db.corp} must not make its own name read as a TLS failure. */
    private static String withoutHost(String message, String host) {
        if (message == null || host == null) {
            return message;
        }
        return Pattern.compile("(?<![\\w-])" + Pattern.quote(host) + "(?![\\w-])",
                        Pattern.CASE_INSENSITIVE)
                .matcher(message)
                .replaceAll(HOST_PLACEHOLDER);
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
