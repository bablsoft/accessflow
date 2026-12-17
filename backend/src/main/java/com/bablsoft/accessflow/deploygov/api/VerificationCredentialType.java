package com.bablsoft.accessflow.deploygov.api;

/**
 * How a verification check's credential is sent (#1333): {@code BEARER} as
 * {@code Authorization: Bearer <secret>}, {@code HEADER} as {@code <headerName>: <secret>}.
 */
public enum VerificationCredentialType {
    BEARER,
    HEADER
}
