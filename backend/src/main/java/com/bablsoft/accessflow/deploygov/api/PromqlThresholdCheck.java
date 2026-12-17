package com.bablsoft.accessflow.deploygov.api;

/**
 * Passes when the value of {@code query} on {@code prometheusUrl} satisfies
 * {@code value <comparator> threshold}. {@code noDataIsFailure} decides an empty result.
 * {@code credential} (#1333, nullable) is sent with every fetch.
 */
public record PromqlThresholdCheck(String name, String prometheusUrl, String query,
                                   VerificationComparator comparator, double threshold,
                                   boolean noDataIsFailure, VerificationCredential credential)
        implements VerificationCheck {

    public PromqlThresholdCheck(String name, String prometheusUrl, String query,
                                VerificationComparator comparator, double threshold,
                                boolean noDataIsFailure) {
        this(name, prometheusUrl, query, comparator, threshold, noDataIsFailure, null);
    }

    @Override
    public VerificationCheckKind kind() {
        return VerificationCheckKind.PROMQL_THRESHOLD;
    }

    @Override
    public PromqlThresholdCheck withCredential(VerificationCredential newCredential) {
        return new PromqlThresholdCheck(name, prometheusUrl, query, comparator, threshold,
                noDataIsFailure, newCredential);
    }
}
