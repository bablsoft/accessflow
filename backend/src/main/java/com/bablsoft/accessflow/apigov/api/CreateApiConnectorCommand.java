package com.bablsoft.accessflow.apigov.api;

import java.util.Map;
import java.util.UUID;

/**
 * Create command for an API connector. {@code credentials} holds the raw auth secret fields keyed by
 * method (e.g. {@code api-key}, {@code header-name}, {@code token}, {@code username}/{@code password},
 * {@code client-id}/{@code client-secret}/{@code token-url}/{@code scopes}, {@code client-cert}/
 * {@code client-key}); the implementation serializes and AES-256-GCM encrypts it. Never persisted in
 * the clear, never echoed back. {@code healthCheckIntervalMinutes} opts the connector into the
 * scheduled health probe (#894); null leaves it unmonitored. The rate-limit and budget fields
 * (#971) store no limit when null or {@code <= 0}. {@code mtlsClientCertPem} / {@code mtlsClientKey}
 * (#1017) are the PEM client certificate (leaf then chain) and private key for {@code MTLS}; both or
 * neither, the key is encrypted and never echoed back.
 */
public record CreateApiConnectorCommand(
        UUID organizationId,
        String name,
        ApiProtocol protocol,
        String baseUrl,
        Map<String, String> defaultHeaders,
        Map<String, String> traceHeaderMapping,
        Integer timeoutMs,
        Boolean tlsVerify,
        ApiAuthMethod authMethod,
        Map<String, String> credentials,
        String oauth2TokenUri,
        String oauth2ClientId,
        String oauth2ClientSecret,
        String oauth2Scopes,
        String oauth2Audience,
        String oauth2RefreshToken,
        String oauth2Username,
        String oauth2Password,
        Oauth2GrantType oauth2GrantType,
        Oauth2ClientAuth oauth2ClientAuth,
        UUID reviewPlanId,
        Boolean aiAnalysisEnabled,
        UUID aiConfigId,
        Boolean textToApiEnabled,
        Boolean requireReviewReads,
        Boolean requireReviewWrites,
        Long maxResponseBytes,
        Integer healthCheckIntervalMinutes,
        Integer callsPerMinute,
        Integer callsPerDay,
        Integer perUserSharePercent,
        Long costPerCallMicros,
        Long monthlyBudgetMicros,
        String mtlsClientCertPem,
        String mtlsClientKey) {

    @Override
    public String toString() {
        return "CreateApiConnectorCommand[organizationId=" + organizationId
                + ", name=" + name
                + ", protocol=" + protocol
                + ", baseUrl=" + baseUrl
                + ", defaultHeaders=" + defaultHeaders
                + ", traceHeaderMapping=" + traceHeaderMapping
                + ", timeoutMs=" + timeoutMs
                + ", tlsVerify=" + tlsVerify
                + ", authMethod=" + authMethod
                + ", credentials=" + SecretRedaction.redactValues(credentials)
                + ", oauth2TokenUri=" + oauth2TokenUri
                + ", oauth2ClientId=" + oauth2ClientId
                + ", oauth2ClientSecret=" + SecretRedaction.redact(oauth2ClientSecret)
                + ", oauth2Scopes=" + oauth2Scopes
                + ", oauth2Audience=" + oauth2Audience
                + ", oauth2RefreshToken=" + SecretRedaction.redact(oauth2RefreshToken)
                + ", oauth2Username=" + oauth2Username
                + ", oauth2Password=" + SecretRedaction.redact(oauth2Password)
                + ", oauth2GrantType=" + oauth2GrantType
                + ", oauth2ClientAuth=" + oauth2ClientAuth
                + ", reviewPlanId=" + reviewPlanId
                + ", aiAnalysisEnabled=" + aiAnalysisEnabled
                + ", aiConfigId=" + aiConfigId
                + ", textToApiEnabled=" + textToApiEnabled
                + ", requireReviewReads=" + requireReviewReads
                + ", requireReviewWrites=" + requireReviewWrites
                + ", maxResponseBytes=" + maxResponseBytes
                + ", healthCheckIntervalMinutes=" + healthCheckIntervalMinutes
                + ", callsPerMinute=" + callsPerMinute
                + ", callsPerDay=" + callsPerDay
                + ", perUserSharePercent=" + perUserSharePercent
                + ", costPerCallMicros=" + costPerCallMicros
                + ", monthlyBudgetMicros=" + monthlyBudgetMicros
                + ", mtlsClientCertPem=" + mtlsClientCertPem
                + ", mtlsClientKey=" + SecretRedaction.redact(mtlsClientKey)
                + "]";
    }
}
