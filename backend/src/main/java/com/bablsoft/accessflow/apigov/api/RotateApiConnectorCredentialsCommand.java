package com.bablsoft.accessflow.apigov.api;

import java.util.Map;

/**
 * Secrets-only rotation of a connector (#1019). Null or blank fields are left unchanged — clearing a
 * secret stays on update. {@code credentials} replaces the whole map; the mTLS pair is supplied
 * together. Any value may be a secret reference (#1018).
 */
public record RotateApiConnectorCredentialsCommand(
        Map<String, String> credentials,
        String oauth2ClientSecret,
        String oauth2RefreshToken,
        String oauth2Password,
        String mtlsClientCertPem,
        String mtlsClientKey) {

    @Override
    public String toString() {
        return "RotateApiConnectorCredentialsCommand[credentials=" + SecretRedaction.redactValues(credentials)
                + ", oauth2ClientSecret=" + SecretRedaction.redact(oauth2ClientSecret)
                + ", oauth2RefreshToken=" + SecretRedaction.redact(oauth2RefreshToken)
                + ", oauth2Password=" + SecretRedaction.redact(oauth2Password)
                + ", mtlsClientCertPem=" + mtlsClientCertPem
                + ", mtlsClientKey=" + SecretRedaction.redact(mtlsClientKey)
                + "]";
    }
}
