package com.bablsoft.accessflow.apigov.internal.client;

import java.net.URI;
import java.util.Locale;

/**
 * The connector's base URL fixes the host a governed call may reach (#1523): connector auth headers,
 * an OAuth2 token, the mTLS client certificate and a {@code tls_verify=false} trust-all handshake all
 * go wherever the call goes. A {@code request_path} that starts with {@code http://} or
 * {@code https://} replaces the base URL in {@link ApiCallExecutor}, so it must stay on the base URL's
 * scheme, host and port.
 */
public final class ApiRequestOrigin {

    private ApiRequestOrigin() {
    }

    /**
     * Whether the executor would use {@code path} in place of the base URL. Case-sensitive on purpose,
     * and shared with {@link ApiCallExecutor}: {@code HTTPS://…} is appended under the base URL, so it
     * never changes the host. Keep both sides on this one method.
     */
    public static boolean isAbsolute(String path) {
        return path != null && (path.startsWith("http://") || path.startsWith("https://"));
    }

    /**
     * Submission-time check, before variable substitution. A relative path is always allowed. An
     * absolute path is allowed only on the base URL's origin; an authority that does not parse, or one
     * a {@code {{…}}} placeholder would decide at execution, is refused.
     */
    public static boolean isAllowedPath(String baseUrl, String path) {
        if (!isAbsolute(path)) {
            return true;
        }
        int authorityStart = path.indexOf("://") + 3;
        int authorityEnd = authorityStart;
        while (authorityEnd < path.length() && "/?#".indexOf(path.charAt(authorityEnd)) < 0) {
            authorityEnd++;
        }
        var origin = path.substring(0, authorityEnd);
        if (baseUrl == null || origin.contains("{{") || origin.contains("}}")) {
            return false;
        }
        try {
            return sameOrigin(URI.create(baseUrl), URI.create(origin));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Scheme, host and effective port equal — the browser same-origin rule. A URI without a parsed
     * host (a registry-based authority) never matches: the JDK client would not send it anyway.
     */
    public static boolean sameOrigin(URI base, URI target) {
        if (base.getHost() == null || target.getHost() == null
                || !equalsIgnoreCase(base.getScheme(), target.getScheme())) {
            return false;
        }
        return base.getHost().equalsIgnoreCase(target.getHost()) && effectivePort(base) == effectivePort(target);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        return switch (scheme) {
            case "http" -> 80;
            case "https" -> 443;
            default -> -1;
        };
    }

    private static boolean equalsIgnoreCase(String a, String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }
}
