package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * Where a datasource belongs: its organization and its environment ({@code null} when unset).
 * Network zones (#1423) decide reachability from this alone, so it carries no connection details.
 */
public record DatasourceScope(UUID id, UUID organizationId, DatasourceEnvironment environment) {
}
