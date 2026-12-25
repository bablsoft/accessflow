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
 * The application's mapper ignores unknown properties. On a routing policy that would drop a
 * misspelled {@code pipeline_id} and leave a policy for every pipeline of the organization.
 */
class DeploymentRoutingPolicyRequestValidationTest {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final String UNKNOWN_FIELD = "{validation.deployment_routing_policy.unknown_field}";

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

    @Test
    void createRefusesAKeyInTheWrongCaseInsteadOfWideningThePolicy() {
        var request = MAPPER.readValue("""
                {"pipelineId":"11111111-1111-1111-1111-111111111111","name":"auto-approve",
                 "action":"AUTO_APPROVE"}""", CreateDeploymentRoutingPolicyRequest.class);

        assertThat(request.pipelineId()).isNull();
        assertThat(request.unrecognized()).containsOnlyKeys("pipelineId");
        assertThat(validator.validate(request)).singleElement()
                .satisfies(violation -> assertThat(violation.getMessageTemplate())
                        .isEqualTo(UNKNOWN_FIELD));
    }

    @Test
    void updateRefusesAKeyItDoesNotKnow() {
        var request = MAPPER.readValue("{\"requiredApprovals\":3,\"clearPipeline\":true}",
                UpdateDeploymentRoutingPolicyRequest.class);

        assertThat(validator.validate(request)).singleElement()
                .satisfies(violation -> assertThat(violation.getMessageTemplate())
                        .isEqualTo(UNKNOWN_FIELD));
    }

    @Test
    void theKnownKeysBindAndValidate() {
        var create = MAPPER.readValue("""
                {"pipeline_id":"11111111-1111-1111-1111-111111111111","name":"auto-approve",
                 "action":"REQUIRE_APPROVALS","required_approvals":2,"priority":5,"enabled":true}""",
                CreateDeploymentRoutingPolicyRequest.class);
        var update = MAPPER.readValue("{\"clear_pipeline\":true,\"required_approvals\":3}",
                UpdateDeploymentRoutingPolicyRequest.class);

        assertThat(create.pipelineId()).isNotNull();
        assertThat(create.requiredApprovals()).isEqualTo(2);
        assertThat(validator.validate(create)).isEmpty();
        assertThat(update.clearPipeline()).isTrue();
        assertThat(validator.validate(update)).isEmpty();
    }
}
