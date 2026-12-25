package com.bablsoft.accessflow.deploygov.internal.web;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The application's mapper ignores unknown properties. For routing conditions that would turn a
 * misspelled key into a policy that matches every deployment, so the request refuses it instead.
 */
class DeploymentRoutingConditionsRequestValidationTest {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static DeploymentRoutingConditionsRequest read(String json) {
        return MAPPER.readValue(json, DeploymentRoutingConditionsRequest.class);
    }

    @Test
    void aKeyInTheWrongCaseIsRefusedNotIgnored() {
        var request = read("{\"versionGlobs\":[\"hotfix-*\"],\"minRiskLevel\":\"HIGH\"}");

        assertThat(request.versionGlobs()).isNull();
        assertThat(request.unrecognized()).containsOnlyKeys("versionGlobs", "minRiskLevel");
        assertThat(validator.validate(request)).singleElement()
                .satisfies(violation -> assertThat(violation.getMessageTemplate())
                        .isEqualTo("{validation.deployment_routing_policy.unknown_field}"));
    }

    @Test
    void aMisspelledKeyIsRefused() {
        assertThat(validator.validate(read("{\"environment\":[\"production\"]}"))).hasSize(1);
    }

    @Test
    void everyKnownKeyBindsAndValidates() {
        var request = read("""
                {"environments":["production"],"providers":["GITHUB_ACTIONS"],
                 "min_risk_level":"HIGH","version_globs":["2.*"],"days_of_week":[5],
                 "start_time":"16:00","end_time":"23:00","timezone":"Europe/Berlin"}""");

        assertThat(request.versionGlobs()).containsExactly("2.*");
        assertThat(request.unrecognized()).isNullOrEmpty();
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void anEmptyObjectIsTheDeliberateMatchEverything() {
        assertThat(validator.validate(read("{}"))).isEmpty();
    }

    @Test
    void aResponseNeverCarriesTheGuardField() {
        var response = DeploymentRoutingConditionsRequest.from(read("{}").toConditions());

        assertThat(response.unrecognized()).isNull();
    }
}
