package com.bablsoft.accessflow.apigov.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Read view of an API connector. Never carries the auth secret — only {@code authMethod} and a
 * {@code hasCredentials} flag indicating whether secret material is stored. A null rate-limit or
 * budget field (#971) means unlimited. The mTLS fields (#1017) describe the stored client certificate;
 * the private key is never carried. {@code credentialsRotatedAt} / {@code credentialsStale} (#1019)
 * report the secrets' age against {@code accessflow.apigov.secret-max-age}. {@code paginationDefaults}
 * (#980) is null when the connector has no default pagination config.
 */
public record ApiConnectorView(
        UUID id,
        UUID organizationId,
        String name,
        ApiProtocol protocol,
        String baseUrl,
        Map<String, String> defaultHeaders,
        Map<String, String> traceHeaderMapping,
        int timeoutMs,
        boolean tlsVerify,
        ApiAuthMethod authMethod,
        boolean hasCredentials,
        String oauth2TokenUri,
        String oauth2ClientId,
        String oauth2Scopes,
        String oauth2Audience,
        String oauth2Username,
        Oauth2GrantType oauth2GrantType,
        Oauth2ClientAuth oauth2ClientAuth,
        boolean oauth2ClientSecretConfigured,
        boolean oauth2RefreshTokenConfigured,
        boolean oauth2PasswordConfigured,
        UUID reviewPlanId,
        boolean aiAnalysisEnabled,
        UUID aiConfigId,
        boolean textToApiEnabled,
        boolean requireReviewReads,
        boolean requireReviewWrites,
        long maxResponseBytes,
        boolean active,
        boolean schemaPresent,
        Integer healthCheckIntervalMinutes,
        ApiConnectorHealthStatus lastProbeStatus,
        Instant lastProbeAt,
        Instant createdAt,
        Integer callsPerMinute,
        Integer callsPerDay,
        Integer perUserSharePercent,
        Long costPerCallMicros,
        Long monthlyBudgetMicros,
        boolean mtlsConfigured,
        String mtlsCertSubject,
        String mtlsCertFingerprintSha256,
        Instant mtlsCertNotAfter,
        Instant credentialsRotatedAt,
        boolean credentialsStale,
        ApiPaginationConfig paginationDefaults) {
}
