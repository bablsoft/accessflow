package com.bablsoft.accessflow.apigov.api;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiCallTemplateViewTest {

    private static final ApiFormField FIELD =
            new ApiFormField("file", ApiFormField.ApiFormFieldType.TEXT, "v", null, null);

    private static ApiCallTemplateView template(List<String> tags, Map<String, String> headers,
                                                Map<String, String> params, List<ApiFormField> fields) {
        return new ApiCallTemplateView(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Ada", null,
                "weekly", null, tags, ApiCallTemplateVisibility.TEAM, "listOrders", "GET", "/orders", headers,
                params, ApiBodyType.NONE, null, null, fields, null, 1, Instant.now(), Instant.now());
    }

    private static ApiCallTemplateVersionView version(List<String> tags, Map<String, String> headers,
                                                      Map<String, String> params, List<ApiFormField> fields) {
        return new ApiCallTemplateVersionView(UUID.randomUUID(), UUID.randomUUID(), 1, null, "weekly", null,
                tags, ApiCallTemplateVisibility.PRIVATE, "listOrders", "GET", "/orders", headers, params,
                ApiBodyType.NONE, null, null, fields, null, ApiCallTemplateChangeType.CREATED,
                UUID.randomUUID(), "Ada", Instant.now());
    }

    private static Map<String, String> headersInOrder() {
        var headers = new LinkedHashMap<String, String>();
        for (int i = 20; i > 0; i--) {
            headers.put("X-" + i, "v" + i);
        }
        return headers;
    }

    @Test
    void nullCollectionsBecomeEmpty() {
        var template = template(null, null, null, null);
        assertThat(template.tags()).isEmpty();
        assertThat(template.requestHeaders()).isEmpty();
        assertThat(template.queryParams()).isEmpty();
        assertThat(template.formFields()).isEmpty();

        var version = version(null, null, null, null);
        assertThat(version.tags()).isEmpty();
        assertThat(version.requestHeaders()).isEmpty();
        assertThat(version.queryParams()).isEmpty();
        assertThat(version.formFields()).isEmpty();
    }

    @Test
    void templateCopiesItsCollectionsAndKeepsTheSourceMapOrder() {
        var tags = new ArrayList<>(List.of("finance"));
        var headers = headersInOrder();
        var expectedOrder = List.copyOf(headers.keySet());
        var fields = new ArrayList<>(List.of(FIELD));
        var template = template(tags, headers, Map.of("page", "1"), fields);
        tags.clear();
        headers.clear();
        fields.clear();

        assertThat(template.tags()).containsExactly("finance");
        assertThat(template.requestHeaders().keySet()).containsExactlyElementsOf(expectedOrder);
        assertThat(template.queryParams()).containsEntry("page", "1");
        assertThat(template.formFields()).containsExactly(FIELD);
        assertThatThrownBy(() -> template.requestHeaders().put("X", "y"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void versionCopiesItsCollectionsAndKeepsTheSourceMapOrder() {
        var tags = new ArrayList<>(List.of("finance"));
        var headers = headersInOrder();
        var expectedOrder = List.copyOf(headers.keySet());
        var fields = new ArrayList<>(List.of(FIELD));
        var version = version(tags, headers, Map.of("page", "1"), fields);
        tags.clear();
        headers.clear();
        fields.clear();

        assertThat(version.tags()).containsExactly("finance");
        assertThat(version.requestHeaders().keySet()).containsExactlyElementsOf(expectedOrder);
        assertThat(version.queryParams()).containsEntry("page", "1");
        assertThat(version.formFields()).containsExactly(FIELD);
        assertThatThrownBy(() -> version.queryParams().put("X", "y"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
