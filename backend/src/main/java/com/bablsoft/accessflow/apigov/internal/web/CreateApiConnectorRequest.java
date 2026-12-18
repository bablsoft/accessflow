package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.CreateApiConnectorCommand;
import com.bablsoft.accessflow.apigov.api.Oauth2ClientAuth;
import com.bablsoft.accessflow.apigov.api.Oauth2GrantType;
import com.bablsoft.accessflow.apigov.api.SecretRedaction;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Map;
import java.util.UUID;

public record CreateApiConnectorRequest(
        @NotBlank(message = "{validation.api_connector.name.required}")
        @Size(min = 3, max = 255, message = "{validation.api_connector.name.size}")
        String name,
        @NotNull(message = "{validation.api_connector.protocol.required}")
        ApiProtocol protocol,
        @NotBlank(message = "{validation.api_connector.base_url.required}")
        @Size(max = 2048, message = "{validation.api_connector.base_url.size}")
        String baseUrl,
        Map<String, String> defaultHeaders,
        Map<String, String> traceHeaderMapping,
        @Min(value = 1, message = "{validation.api_connector.timeout.min}")
        Integer timeoutMs,
        Boolean tlsVerify,
        ApiAuthMethod authMethod,
        Map<String, String> credentials,
        @Size(max = 2048, message = "{validation.api_connector.oauth2_token_uri.size}")
        String oauth2TokenUri,
        @Size(max = 512, message = "{validation.api_connector.oauth2_client_id.size}")
        String oauth2ClientId,
        @Size(max = 1024, message = "{validation.api_connector.oauth2_client_secret.size}")
        String oauth2ClientSecret,
        @Size(max = 1024, message = "{validation.api_connector.oauth2_scopes.size}")
        String oauth2Scopes,
        @Size(max = 512, message = "{validation.api_connector.oauth2_audience.size}")
        String oauth2Audience,
        @Size(max = 4096, message = "{validation.api_connector.oauth2_refresh_token.size}")
        String oauth2RefreshToken,
        @Size(max = 255, message = "{validation.api_connector.oauth2_username.size}")
        String oauth2Username,
        @Size(max = 1024, message = "{validation.api_connector.oauth2_password.size}")
        String oauth2Password,
        Oauth2GrantType oauth2GrantType,
        Oauth2ClientAuth oauth2ClientAuth,
        UUID reviewPlanId,
        Boolean aiAnalysisEnabled,
        UUID aiConfigId,
        Boolean textToApiEnabled,
        Boolean requireReviewReads,
        Boolean requireReviewWrites,
        @Min(value = 1, message = "{validation.api_connector.max_response_bytes.min}")
        Long maxResponseBytes,
        @Min(value = 1, message = "{validation.api_connector.health_check_interval.min}")
        Integer healthCheckIntervalMinutes,
        @Min(value = 0, message = "{validation.api_connector.calls_per_minute.min}")
        Integer callsPerMinute,
        @Min(value = 0, message = "{validation.api_connector.calls_per_day.min}")
        Integer callsPerDay,
        @Min(value = 0, message = "{validation.api_connector.per_user_share_percent.min}")
        @Max(value = 100, message = "{validation.api_connector.per_user_share_percent.max}")
        Integer perUserSharePercent,
        @Min(value = 0, message = "{validation.api_connector.cost_per_call_micros.min}")
        Long costPerCallMicros,
        @Min(value = 0, message = "{validation.api_connector.monthly_budget_micros.min}")
        Long monthlyBudgetMicros,
        @Size(max = 65536, message = "{validation.api_connector.mtls_client_cert_pem.size}")
        String mtlsClientCertPem,
        @Size(max = 16384, message = "{validation.api_connector.mtls_client_key.size}")
        String mtlsClientKey) {

    CreateApiConnectorCommand toCommand(UUID organizationId) {
        return new CreateApiConnectorCommand(organizationId, name, protocol, baseUrl, defaultHeaders,
                traceHeaderMapping, timeoutMs, tlsVerify, authMethod, credentials, oauth2TokenUri, oauth2ClientId,
                oauth2ClientSecret, oauth2Scopes, oauth2Audience, oauth2RefreshToken, oauth2Username,
                oauth2Password, oauth2GrantType, oauth2ClientAuth, reviewPlanId, aiAnalysisEnabled,
                aiConfigId, textToApiEnabled, requireReviewReads, requireReviewWrites, maxResponseBytes,
                healthCheckIntervalMinutes,
                callsPerMinute, callsPerDay, perUserSharePercent, costPerCallMicros, monthlyBudgetMicros,
                mtlsClientCertPem, mtlsClientKey);
    }

    @Override
    public String toString() {
        return "CreateApiConnectorRequest[name=" + name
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
