package com.bablsoft.accessflow.apigov.internal.web;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.bablsoft.accessflow.apigov.api.RecordToStringRedactionAssertions.assertRedacts;

class ApiConnectorSecretRequestsToStringTest {

    private static final Set<String> CONNECTOR_SECRETS = Set.of("credentials", "oauth2ClientSecret",
            "oauth2RefreshToken", "oauth2Password", "mtlsClientKey");

    @Test
    void createConnectorRequestRedactsSecrets() {
        assertRedacts(CreateApiConnectorRequest.class, CONNECTOR_SECRETS);
    }

    @Test
    void updateConnectorRequestRedactsSecrets() {
        assertRedacts(UpdateApiConnectorRequest.class, CONNECTOR_SECRETS);
    }

    @Test
    void rotateCredentialsRequestRedactsSecrets() {
        assertRedacts(RotateApiConnectorCredentialsRequest.class, CONNECTOR_SECRETS);
    }

    @Test
    void createVariableRequestRedactsSecret() {
        assertRedacts(CreateApiConnectorVariableRequest.class, Set.of("secret"));
    }

    @Test
    void updateVariableRequestRedactsSecret() {
        assertRedacts(UpdateApiConnectorVariableRequest.class, Set.of("secret"));
    }
}
