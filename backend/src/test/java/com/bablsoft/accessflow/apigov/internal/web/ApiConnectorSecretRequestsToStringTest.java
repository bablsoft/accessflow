package com.bablsoft.accessflow.apigov.internal.web;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.bablsoft.accessflow.apigov.api.RecordToStringRedactionAssertions.CONNECTOR_SECRETS;
import static com.bablsoft.accessflow.apigov.api.RecordToStringRedactionAssertions.assertRedacts;

class ApiConnectorSecretRequestsToStringTest {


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
