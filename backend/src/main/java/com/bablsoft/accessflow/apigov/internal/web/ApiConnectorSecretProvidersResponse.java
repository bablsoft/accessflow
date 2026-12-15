package com.bablsoft.accessflow.apigov.internal.web;

import java.util.List;

/**
 * Response of {@code GET /api/v1/api-connectors/secret-providers} (#1018): the external secret-store
 * providers enabled in this deployment, so the connector form can show the matching reference hints.
 */
record ApiConnectorSecretProvidersResponse(List<String> providers) {
}
