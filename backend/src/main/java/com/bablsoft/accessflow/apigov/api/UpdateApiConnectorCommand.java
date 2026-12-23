package com.bablsoft.accessflow.apigov.api;

import java.util.Map;
import java.util.UUID;

/**
 * Update command for an API connector. {@code credentials} is null when the caller leaves the stored
 * secret unchanged; a non-null (possibly empty) map replaces it. Likewise each OAuth2 secret
 * ({@code oauth2ClientSecret}, {@code oauth2RefreshToken}, {@code oauth2Password}) is null to leave
 * the stored value unchanged. {@code reviewPlanId} follows the same null-means-unchanged rule, so
 * unassigning a plan goes through {@code clearReviewPlan} (mirrors the datasource update's
 * {@code clearAiConfig} convention); when true it wins over {@code reviewPlanId}.
 * {@code healthCheckIntervalMinutes} / {@code clearHealthCheck} follow the same shape (#894);
 * clearing also forgets the probe status and failure streak. The rate-limit and budget fields
 * (#971) are null to leave the stored value unchanged and {@code 0} to clear it (no clear flag).
 * The mTLS pair ({@code mtlsClientCertPem} / {@code mtlsClientKey}, #1017) is null to leave the stored
 * material unchanged, both blank to clear it, and otherwise must be supplied together.
 * {@code paginationDefaults} (#980) is null to leave the default unchanged and
 * {@link ApiPaginationConfig#EMPTY} to clear it.
 */
public record UpdateApiConnectorCommand(
        String name,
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
        Boolean clearReviewPlan,
        Boolean aiAnalysisEnabled,
        UUID aiConfigId,
        Boolean textToApiEnabled,
        Boolean requireReviewReads,
        Boolean requireReviewWrites,
        Long maxResponseBytes,
        Boolean active,
        Integer healthCheckIntervalMinutes,
        Boolean clearHealthCheck,
        Integer callsPerMinute,
        Integer callsPerDay,
        Integer perUserSharePercent,
        Long costPerCallMicros,
        Long monthlyBudgetMicros,
        String mtlsClientCertPem,
        String mtlsClientKey,
        ApiPaginationConfig paginationDefaults) {

    @Override
    public String toString() {
        return "UpdateApiConnectorCommand[name=" + name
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
                + ", clearReviewPlan=" + clearReviewPlan
                + ", aiAnalysisEnabled=" + aiAnalysisEnabled
                + ", aiConfigId=" + aiConfigId
                + ", textToApiEnabled=" + textToApiEnabled
                + ", requireReviewReads=" + requireReviewReads
                + ", requireReviewWrites=" + requireReviewWrites
                + ", maxResponseBytes=" + maxResponseBytes
                + ", active=" + active
                + ", healthCheckIntervalMinutes=" + healthCheckIntervalMinutes
                + ", clearHealthCheck=" + clearHealthCheck
                + ", callsPerMinute=" + callsPerMinute
                + ", callsPerDay=" + callsPerDay
                + ", perUserSharePercent=" + perUserSharePercent
                + ", costPerCallMicros=" + costPerCallMicros
                + ", monthlyBudgetMicros=" + monthlyBudgetMicros
                + ", mtlsClientCertPem=" + mtlsClientCertPem
                + ", mtlsClientKey=" + SecretRedaction.redact(mtlsClientKey)
                + ", paginationDefaults=" + paginationDefaults
                + "]";
    }
}
