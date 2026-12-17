package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.deploygov.api.VerificationCredentialChange;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * A verification check's credential on the wire (#1333). {@code secret} is write-only: omitted, the
 * stored secret of the same-named check is kept and only {@code type} / {@code headerName} change.
 */
public record VerificationCredentialRequest(
        @NotNull(message = "{validation.deployment_verification.check.credential.type.required}")
        VerificationCredentialType type,
        @Size(max = 128, message = "{validation.deployment_verification.check.credential.header_name.size}")
        String headerName,
        @Size(max = 4096, message = "{validation.deployment_verification.check.credential.secret.size}")
        String secret) {

    /** A {@code HEADER} credential names its header; an unset type is reported by its own rule. */
    @AssertTrue(message = "{validation.deployment_verification.check.credential.header_name.required}")
    public boolean isHeaderNamePresent() {
        return type != VerificationCredentialType.HEADER || headerName != null && !headerName.isBlank();
    }

    VerificationCredentialChange toChange() {
        return secret == null || secret.isEmpty()
                ? new VerificationCredentialChange.Retain(type, headerName)
                : new VerificationCredentialChange.Replace(type, headerName, secret);
    }

    @Override
    public String toString() {
        return "VerificationCredentialRequest[type=" + type + ", headerName=" + headerName
                + ", secret=<redacted>]";
    }
}
