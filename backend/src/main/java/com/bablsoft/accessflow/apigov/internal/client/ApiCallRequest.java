package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.SecretRedaction;

import javax.net.ssl.SSLContext;
import java.util.List;
import java.util.Map;

/**
 * Fully composed outbound call handed to {@link ApiCallExecutor}: target + headers plus the body
 * composition ({@code bodyType} with its raw text / form parts / base64 binary) and query parameters.
 * Built by {@code ApiExecutionService} from the stored API request and its connector. {@code sslContext}
 * (#1017) comes from {@link ApiConnectorSslContextProvider}; null means the JDK default.
 */
public record ApiCallRequest(
        ApiProtocol protocol,
        String baseUrl,
        String verb,
        String path,
        Map<String, String> headers,
        Map<String, String> queryParams,
        ApiBodyType bodyType,
        String body,
        String contentType,
        List<ApiFormField> formFields,
        String binaryFilename,
        int timeoutMs,
        long maxResponseBytes,
        String operationId,
        SSLContext sslContext) {

    /** The same call to another path or query — a further page of a paginated fetch (#980). */
    ApiCallRequest withTarget(String newPath, Map<String, String> newQueryParams) {
        return new ApiCallRequest(protocol, baseUrl, verb, newPath, headers, newQueryParams, bodyType, body,
                contentType, formFields, binaryFilename, timeoutMs, maxResponseBytes, operationId, sslContext);
    }

    /**
     * Headers and query parameters hold the decrypted auth material and substituted variable values,
     * and the body or form fields may hold substituted values too (#1407): only their shape prints.
     */
    @Override
    public String toString() {
        return "ApiCallRequest[protocol=" + protocol
                + ", baseUrl=" + baseUrl
                + ", verb=" + verb
                + ", path=" + path
                + ", headers=" + SecretRedaction.redactValues(headers)
                + ", queryParams=" + SecretRedaction.redactValues(queryParams)
                + ", bodyType=" + bodyType
                + ", body=" + SecretRedaction.redact(body)
                + ", contentType=" + contentType
                + ", formFields=" + (formFields == null ? "null" : SecretRedaction.REDACTED)
                + ", binaryFilename=" + binaryFilename
                + ", timeoutMs=" + timeoutMs
                + ", maxResponseBytes=" + maxResponseBytes
                + ", operationId=" + operationId
                + ", sslContext=" + (sslContext == null ? "null" : "present")
                + "]";
    }
}
