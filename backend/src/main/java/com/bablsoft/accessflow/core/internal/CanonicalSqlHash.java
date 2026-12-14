package com.bablsoft.accessflow.core.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 hex of a canonical SQL text, the fixed-width key of {@code idx_query_requests_diff_lookup}
 * (#1382). Must equal V208's backfill, {@code encode(sha256(convert_to(canonical_sql, 'UTF8')),
 * 'hex')}.
 */
final class CanonicalSqlHash {

    private CanonicalSqlHash() {
    }

    static String of(String canonicalSql) {
        if (canonicalSql == null) {
            return null;
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonicalSql.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
