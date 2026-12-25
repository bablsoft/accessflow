package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ApiMaskingFieldRefValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {"//ssn", "/Envelope/Body/user/ssn", "//user/@card", "//a | //b",
            "//*[local-name()='ssn']", "//user[position() = 1]/email", "//price[text()='$5']",
            "//a[@t=\"x:y\"]", "child::ssn"})
    void acceptsNodeSelectingXPath(String expression) {
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.XML_PATH, expression)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"//user[", "//ssn[@", "///", "count(//ssn)", "string(//ssn)", "//ns:ssn",
            "//ssn[$x]", "//a[@x:y]", "unknownFn(//ssn)", "//a[@t='$x']/b[$y]"})
    void rejectsInvalidOrNonNodeSetXPath(String expression) {
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.XML_PATH, expression))
                .contains(ApiMaskingFieldRefValidator.INVALID_XPATH_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\d{3}-\\d{2}-\\d{4}", "\"ssn\":\"([^\"]+)\"", "(?i)secret"})
    void acceptsCompilableRegex(String regex) {
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.REGEX, regex)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"(unclosed", "[a-z", "*leading", "\\"})
    void rejectsUncompilableRegex(String regex) {
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.REGEX, regex))
                .contains(ApiMaskingFieldRefValidator.INVALID_REGEX_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ssn", "customer.ssn", "data.items.card_number", "user.e-mail", "a.$ref",
            "Account Number", "customer.Date of birth", "price($)", "élève.nom"})
    void acceptsADotPathOfFieldNames(String path) {
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.JSON_PATH, path)).isEmpty();
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.SCHEMA_FIELD, path)).isEmpty();
    }

    /** Each of these saves today and then matches nothing, so the field is returned unmasked. */
    @ParameterizedTest
    @ValueSource(strings = {"$.user.ssn", "$", "$..ssn", "users[0].ssn", "users[*].ssn", "users[].ssn",
            "users.*.ssn", "*", ".ssn", "user.", "user..ssn", "user. ssn", "user .ssn", "user.\tssn",
            "['user']['ssn']"})
    void rejectsAPathTheMaskerCouldNeverMatch(String path) {
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.JSON_PATH, path))
                .contains(ApiMaskingFieldRefValidator.INVALID_PATH_KEY);
        assertThat(ApiMaskingFieldRefValidator.validate(ApiMaskingMatcherType.SCHEMA_FIELD, path))
                .contains(ApiMaskingFieldRefValidator.INVALID_PATH_KEY);
    }
}
