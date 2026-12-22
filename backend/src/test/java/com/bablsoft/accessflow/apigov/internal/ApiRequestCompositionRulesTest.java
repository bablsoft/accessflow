package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiFormField.ApiFormFieldType;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiRequestCompositionRulesTest {

    private static final String FOUR_BYTES_BASE64 = "AAAAAA==";

    private static ApiOperation operation(String id) {
        var operation = mock(ApiOperation.class);
        when(operation.operationId()).thenReturn(id);
        return operation;
    }

    private static void enforce(ApiBodyType type, String body, List<ApiFormField> fields, long max) {
        ApiRequestCompositionRules.enforceBodySize(type, body, fields, max);
    }

    @Test
    void anOperationMustBeInANonEmptyCatalog() {
        var catalog = List.of(operation("listOrders"));

        assertThatCode(() -> ApiRequestCompositionRules.requireInCatalog("listOrders", catalog))
                .doesNotThrowAnyException();
        assertThatCode(() -> ApiRequestCompositionRules.requireInCatalog("anything", List.of()))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> ApiRequestCompositionRules.requireInCatalog("gone", catalog))
                .isInstanceOf(ApiRequestValidationException.class).hasMessageContaining("gone");
    }

    @ParameterizedTest
    @EnumSource(ApiBodyType.class)
    void anAbsentBodyAlwaysFits(ApiBodyType type) {
        assertThatCode(() -> enforce(type, null, null, 0)).doesNotThrowAnyException();
    }

    @Test
    void aRawBodyIsMeasuredInUtf8Bytes() {
        assertThatCode(() -> enforce(ApiBodyType.RAW, "éé", null, 4)).doesNotThrowAnyException();
        assertThatThrownBy(() -> enforce(ApiBodyType.RAW, "éé", null, 3))
                .isInstanceOf(ApiRequestValidationException.class).hasMessageContaining("3 bytes");
    }

    @Test
    void aBinaryBodyIsMeasuredDecodedAndMustBeBase64() {
        assertThatCode(() -> enforce(ApiBodyType.BINARY, FOUR_BYTES_BASE64, null, 4)).doesNotThrowAnyException();
        assertThatCode(() -> enforce(ApiBodyType.BINARY, " ", null, 0)).doesNotThrowAnyException();
        assertThatThrownBy(() -> enforce(ApiBodyType.BINARY, FOUR_BYTES_BASE64, null, 3))
                .isInstanceOf(ApiRequestValidationException.class);
        assertThatThrownBy(() -> enforce(ApiBodyType.BINARY, "not base64!", null, 100))
                .isInstanceOf(ApiRequestValidationException.class).hasMessageContaining("base64");
    }

    @Test
    void formFieldsAreSummedWithFilesDecodedAndNullsSkipped() {
        var fields = new ArrayList<ApiFormField>();
        fields.add(null);
        fields.add(new ApiFormField("t", ApiFormFieldType.TEXT, "ab", null, null));
        fields.add(new ApiFormField("n", ApiFormFieldType.TEXT, null, null, null));
        fields.add(new ApiFormField("f", ApiFormFieldType.FILE, FOUR_BYTES_BASE64, "f.bin", null));

        assertThatCode(() -> enforce(ApiBodyType.FORM_DATA, null, fields, 6)).doesNotThrowAnyException();
        assertThatThrownBy(() -> enforce(ApiBodyType.FORM_DATA, null, fields, 5))
                .isInstanceOf(ApiRequestValidationException.class);
    }

    @ParameterizedTest
    @EnumSource(ApiBodyType.class)
    void whateverTheTypeNoStoredBodyFieldEscapesTheLimit(ApiBodyType type) {
        var fields = List.of(new ApiFormField("t", ApiFormFieldType.TEXT, "abcde", null, null));

        assertThatThrownBy(() -> enforceStored(type, "AAAAAAAA", null))
                .isInstanceOf(ApiRequestValidationException.class);
        assertThatThrownBy(() -> enforceStored(type, null, fields))
                .isInstanceOf(ApiRequestValidationException.class);
        assertThatCode(() -> enforceStored(type, "AAAA", List.of())).doesNotThrowAnyException();
    }

    private static void enforceStored(ApiBodyType type, String body, List<ApiFormField> fields) {
        enforce(type, body, fields, 4);
        ApiRequestCompositionRules.enforceUnusedBodySize(type, body, fields, 4);
    }
}
