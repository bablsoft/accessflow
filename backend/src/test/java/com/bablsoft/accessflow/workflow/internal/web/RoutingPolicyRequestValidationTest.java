package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.workflow.internal.web.model.CreateRoutingPolicyRequest;
import com.bablsoft.accessflow.workflow.internal.web.model.UpdateRoutingPolicyRequest;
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
 * misspelled {@code datasource_id} and leave a policy for every datasource of the organization.
 */
class RoutingPolicyRequestValidationTest {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final String BODY = """
            {"name":"auto-approve reads","%s":"11111111-1111-1111-1111-111111111111","priority":1,
             "enabled":true,"condition":{"type":"and","children":[]},"action":"AUTO_APPROVE"}""";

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
        var request = MAPPER.readValue(BODY.formatted("datasourceId"),
                CreateRoutingPolicyRequest.class);

        assertThat(request.datasourceId()).isNull();
        assertThat(request.unrecognized()).containsOnlyKeys("datasourceId");
        assertThat(validator.validate(request)).singleElement()
                .satisfies(violation -> assertThat(violation.getMessageTemplate())
                        .isEqualTo("{validation.routing_policy_unknown_field}"));
    }

    @Test
    void updateRefusesAnUnknownKey() {
        var request = MAPPER.readValue(BODY.formatted("datasource"),
                UpdateRoutingPolicyRequest.class);

        assertThat(validator.validate(request)).singleElement()
                .satisfies(violation -> assertThat(violation.getMessageTemplate())
                        .isEqualTo("{validation.routing_policy_unknown_field}"));
    }

    @Test
    void theKnownKeysBindAndValidate() {
        var create = MAPPER.readValue(BODY.formatted("datasource_id"),
                CreateRoutingPolicyRequest.class);
        var update = MAPPER.readValue(BODY.formatted("datasource_id"),
                UpdateRoutingPolicyRequest.class);

        assertThat(create.datasourceId()).isNotNull();
        assertThat(create.unrecognized()).isNullOrEmpty();
        assertThat(validator.validate(create)).isEmpty();
        assertThat(validator.validate(update)).isEmpty();
    }
}
