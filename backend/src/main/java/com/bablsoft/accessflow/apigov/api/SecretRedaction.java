package com.bablsoft.accessflow.apigov.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Renders write-only secrets for a record's {@code toString()} (#1407): a present value becomes
 * {@value #REDACTED}, an absent one stays {@code null}, so a logged record still shows which secrets
 * were supplied without ever printing one.
 */
public final class SecretRedaction {

    public static final String REDACTED = "<redacted>";

    private SecretRedaction() {
    }

    public static String redact(String value) {
        return value == null ? "null" : REDACTED;
    }

    /** Keeps the keys, which name the auth fields, and redacts every value. */
    public static String redactValues(Map<String, String> values) {
        if (values == null) {
            return "null";
        }
        var redacted = new LinkedHashMap<String, String>();
        values.keySet().forEach(key -> redacted.put(key, REDACTED));
        return redacted.toString();
    }
}
