package com.bablsoft.accessflow.apigov.api;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.bablsoft.accessflow.apigov.api.RecordToStringRedactionAssertions.assertRedacts;
import static org.assertj.core.api.Assertions.assertThat;

class ApiConnectorSecretRecordsToStringTest {

    private static final Set<String> CONNECTOR_SECRETS = Set.of("credentials", "oauth2ClientSecret",
            "oauth2RefreshToken", "oauth2Password", "mtlsClientKey");
    private static final String PEM_KEY = """
            -----BEGIN PRIVATE KEY-----
            MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC7
            -----END PRIVATE KEY-----""";

    @Test
    void createConnectorCommandRedactsSecrets() {
        assertRedacts(CreateApiConnectorCommand.class, CONNECTOR_SECRETS);
    }

    @Test
    void updateConnectorCommandRedactsSecrets() {
        assertRedacts(UpdateApiConnectorCommand.class, CONNECTOR_SECRETS);
    }

    @Test
    void rotateCredentialsCommandRedactsSecrets() {
        assertRedacts(RotateApiConnectorCredentialsCommand.class, CONNECTOR_SECRETS);
    }

    @Test
    void createVariableCommandRedactsSecret() {
        assertRedacts(CreateApiConnectorVariableCommand.class, Set.of("secret"));
    }

    @Test
    void updateVariableCommandRedactsSecret() {
        assertRedacts(UpdateApiConnectorVariableCommand.class, Set.of("secret"));
    }

    @Test
    void createConnectorCommandNeverPrintsThePemKey() {
        var command = new CreateApiConnectorCommand(UUID.randomUUID(), "billing", ApiProtocol.REST,
                "https://billing.example.com", null, null, null, null, ApiAuthMethod.MTLS,
                Map.of("token", "bearer-value"), null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null,
                "-----BEGIN CERTIFICATE-----", PEM_KEY);

        assertThat(command.toString())
                .doesNotContain("PRIVATE KEY")
                .doesNotContain("MIIEvQ")
                .doesNotContain("bearer-value")
                .contains("name=billing")
                .contains("mtlsClientKey=<redacted>")
                .contains("credentials={token=<redacted>}");
    }

    @Test
    void resolvedVariablesRedactValuesAndInjections() {
        var resolved = new ResolvedApiVariables(Map.of("signature", "hmac-value"),
                List.of(new ResolvedApiVariables.ApiVariableInjection(ApiVariableTargetType.values()[0],
                        "X-Signature", "hmac-value")));

        assertThat(resolved.toString())
                .doesNotContain("hmac-value")
                .contains("values={signature=<redacted>}")
                .contains("key=X-Signature")
                .contains("value=<redacted>");
        assertThat(new ResolvedApiVariables.ApiVariableInjection(null, "k", null).toString())
                .isEqualTo("ApiVariableInjection[type=null, key=k, value=null]");
    }
}
