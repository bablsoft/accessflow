package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiCallRequestToStringTest {

    @Test
    void redactsAuthMaterialAndSubstitutedValues() {
        var request = new ApiCallRequest(ApiProtocol.REST, "https://billing.example.com", "POST", "/invoices",
                Map.of("Authorization", "Bearer live-token"), Map.of("api_key", "query-secret"),
                ApiBodyType.RAW, "{\"sig\":\"hmac-secret\"}", "application/json",
                List.of(new ApiFormField("token", ApiFormField.ApiFormFieldType.TEXT, "form-secret", null, null)),
                "invoice.pdf", 5000, 1024L, "createInvoice", null);

        assertThat(request.toString())
                .doesNotContain("live-token", "query-secret", "hmac-secret", "form-secret")
                .contains("baseUrl=https://billing.example.com", "verb=POST", "path=/invoices",
                        "headers={Authorization=<redacted>}", "queryParams={api_key=<redacted>}",
                        "body=<redacted>", "formFields=<redacted>", "timeoutMs=5000",
                        "maxResponseBytes=1024", "operationId=createInvoice", "sslContext=null");
    }

    @Test
    void rendersAbsentPartsAsNull() {
        var request = new ApiCallRequest(ApiProtocol.REST, "https://x.example.com", "GET", "/", null, null,
                null, null, null, null, null, 1, 1L, null, null);

        assertThat(request.toString()).contains("headers=null", "queryParams=null", "body=null",
                "formFields=null");
    }
}
