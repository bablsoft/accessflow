package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * The one place a caller of the query executor gets its directives from, so no execution path can
 * leave a kind out: the masking and row-security policies that apply to {@code userId}, plus what
 * the datasource's enabled lifecycle policies add for every user — pseudonymization masks,
 * soft-delete read filters and the soft-delete rewrite signals.
 *
 * <p>Implemented by the {@code lifecycle} module, which owns the lifecycle policies; it lives here
 * because {@code proxy} cannot depend on {@code lifecycle}.
 */
public interface ExecutionDirectiveResolutionService {

    ExecutionDirectives resolve(UUID organizationId, UUID datasourceId, UUID userId);
}
