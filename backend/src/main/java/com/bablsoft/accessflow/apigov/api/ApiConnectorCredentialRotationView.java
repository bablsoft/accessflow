package com.bablsoft.accessflow.apigov.api;

import java.util.List;

/**
 * Result of a credential rotation (#1019): the updated connector and the snake_case names of the
 * secret fields that were replaced — names only, never values, so the list is safe to audit.
 */
public record ApiConnectorCredentialRotationView(ApiConnectorView connector, List<String> rotatedFields) {
}
