package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.RotateApiConnectorCredentialsCommand;
import com.bablsoft.accessflow.apigov.api.SecretRedaction;
import jakarta.validation.constraints.Size;

import java.util.Map;

/**
 * Body of {@code POST /api-connectors/{id}/rotate-credentials} (#1019): the secret fields only, with
 * the same size limits as the connector update request. Blank or omitted fields are left unchanged.
 */
public record RotateApiConnectorCredentialsRequest(
        Map<String, String> credentials,
        @Size(max = 1024, message = "{validation.api_connector.oauth2_client_secret.size}")
        String oauth2ClientSecret,
        @Size(max = 4096, message = "{validation.api_connector.oauth2_refresh_token.size}")
        String oauth2RefreshToken,
        @Size(max = 1024, message = "{validation.api_connector.oauth2_password.size}")
        String oauth2Password,
        @Size(max = 65536, message = "{validation.api_connector.mtls_client_cert_pem.size}")
        String mtlsClientCertPem,
        @Size(max = 16384, message = "{validation.api_connector.mtls_client_key.size}")
        String mtlsClientKey) {

    RotateApiConnectorCredentialsCommand toCommand() {
        return new RotateApiConnectorCredentialsCommand(credentials, oauth2ClientSecret, oauth2RefreshToken,
                oauth2Password, mtlsClientCertPem, mtlsClientKey);
    }

    @Override
    public String toString() {
        return "RotateApiConnectorCredentialsRequest[credentials=" + SecretRedaction.redactValues(credentials)
                + ", oauth2ClientSecret=" + SecretRedaction.redact(oauth2ClientSecret)
                + ", oauth2RefreshToken=" + SecretRedaction.redact(oauth2RefreshToken)
                + ", oauth2Password=" + SecretRedaction.redact(oauth2Password)
                + ", mtlsClientCertPem=" + mtlsClientCertPem
                + ", mtlsClientKey=" + SecretRedaction.redact(mtlsClientKey)
                + "]";
    }
}
