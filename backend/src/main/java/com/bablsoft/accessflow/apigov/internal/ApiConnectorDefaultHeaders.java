package com.bablsoft.accessflow.apigov.internal;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Which default headers of a connector carry a credential. Default headers are plain configuration:
 * stored unencrypted and shown, with their values, to everyone who can use the connector. A
 * credential belongs in the connector's authentication settings, which are encrypted and write-only.
 *
 * <p>The names are the ones that carry a credential by definition or by wide convention. The list
 * cannot be complete, so it is a guard against the obvious mistake, not a classification.
 */
public final class ApiConnectorDefaultHeaders {

    static final String HIDDEN_VALUE = "***";

    private static final Set<String> CREDENTIAL_HEADERS = Set.of("authorization", "proxy-authorization",
            "cookie", "x-api-key", "api-key", "apikey", "x-auth-token", "x-access-token", "x-auth",
            "x-amz-security-token", "x-goog-api-key", "ocp-apim-subscription-key", "private-token",
            "x-vault-token");

    private ApiConnectorDefaultHeaders() {
    }

    static boolean carriesCredential(String name) {
        return name != null && CREDENTIAL_HEADERS.contains(name.strip().toLowerCase(Locale.ROOT));
    }

    /** The first header of the map, as written, that carries a credential. */
    static Optional<String> firstCredentialHeader(Map<String, String> headers) {
        if (headers == null) {
            return Optional.empty();
        }
        return headers.keySet().stream().filter(ApiConnectorDefaultHeaders::carriesCredential).findFirst();
    }

    /**
     * The headers with the value of every credential header hidden: what someone who can use the
     * connector, but not manage it, is shown. A connector saved before credentials were refused here
     * may still hold one.
     */
    public static Map<String, String> withoutCredentialValues(Map<String, String> headers) {
        if (headers == null) {
            return null;
        }
        var shown = new LinkedHashMap<String, String>();
        headers.forEach((name, value) -> shown.put(name, carriesCredential(name) ? HIDDEN_VALUE : value));
        return shown;
    }
}
