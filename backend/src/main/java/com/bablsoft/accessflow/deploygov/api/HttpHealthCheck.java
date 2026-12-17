package com.bablsoft.accessflow.deploygov.api;

/**
 * Passes when {@code url} answers {@code expectedStatus} and, when {@code bodyContains} is set,
 * the response body contains it. {@code credential} (#1333, nullable) is sent with every fetch.
 */
public record HttpHealthCheck(String name, String url, int expectedStatus, String bodyContains,
                              VerificationCredential credential)
        implements VerificationCheck {

    public HttpHealthCheck(String name, String url, int expectedStatus, String bodyContains) {
        this(name, url, expectedStatus, bodyContains, null);
    }

    @Override
    public VerificationCheckKind kind() {
        return VerificationCheckKind.HTTP_HEALTH;
    }

    @Override
    public HttpHealthCheck withCredential(VerificationCredential newCredential) {
        return new HttpHealthCheck(name, url, expectedStatus, bodyContains, newCredential);
    }
}
