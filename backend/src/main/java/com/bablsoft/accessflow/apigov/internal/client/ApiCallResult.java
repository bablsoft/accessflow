package com.bablsoft.accessflow.apigov.internal.client;

/**
 * Raw outcome of an executed outbound API call (before response-field masking). {@code contentType}
 * is the upstream {@code Content-Type} header (null when absent) — kept so the stored snapshot can be
 * downloaded in its correct format. {@code linkHeader} joins every {@code Link} response header (RFC
 * 8288) with commas, null when there is none; the paginated fetch (#980) reads the next page from it.
 */
public record ApiCallResult(int statusCode, int durationMs, long bytes, boolean truncated, String body,
                            String contentType, String linkHeader) {
}
