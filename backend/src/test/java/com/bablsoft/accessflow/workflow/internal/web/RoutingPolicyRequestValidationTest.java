package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.workflow.internal.web.model.CreateRoutingPolicyRequest;
import com.bablsoft.accessflow.workflow.internal.web.model.SimulateRoutingPolicyRequest;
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

    private static final String SIMULATION = """
            {"from":"2026-01-01T00:00:00Z","to":"2026-01-08T00:00:00Z"%s,
             "draft":{"name":"auto-approve reads","priority":1,"enabled":true%s,
                      "condition":{"type":"and","children":[]},"action":"AUTO_APPROVE"}}""";

    /** The preview would otherwise be of an organization-wide draft, not the one being saved. */
    @Test
    void aSimulationRefusesADraftKeyInTheWrongCase() {
        var request = MAPPER.readValue(SIMULATION.formatted("",
                ",\"datasourceId\":\"11111111-1111-1111-1111-111111111111\""),
                SimulateRoutingPolicyRequest.class);

        assertThat(request.draft().datasourceId()).isNull();
        assertThat(request.draft().unrecognized()).containsOnlyKeys("datasourceId");
        assertThat(validator.validate(request)).singleElement()
                .satisfies(violation -> assertThat(violation.getMessageTemplate())
                        .isEqualTo("{validation.routing_policy_unknown_field}"));
    }

    /** The top-level datasource narrows the traffic replayed; dropped, every datasource is. */
    @Test
    void aSimulationRefusesATopLevelKeyInTheWrongCase() {
        var request = MAPPER.readValue(SIMULATION.formatted(
                ",\"datasourceId\":\"11111111-1111-1111-1111-111111111111\"", ""),
                SimulateRoutingPolicyRequest.class);

        assertThat(request.datasourceId()).isNull();
        assertThat(request.unrecognized()).containsOnlyKeys("datasourceId");
        assertThat(validator.validate(request)).singleElement()
                .satisfies(violation -> assertThat(violation.getMessageTemplate())
                        .isEqualTo("{validation.routing_policy_unknown_field}"));
    }

    @Test
    void aSimulationInTheDocumentedShapeIsAccepted() {
        var request = MAPPER.readValue(SIMULATION.formatted(
                ",\"datasource_id\":\"11111111-1111-1111-1111-111111111111\"",
                ",\"datasource_id\":\"22222222-2222-2222-2222-222222222222\","
                        + "\"replaces_policy_id\":\"33333333-3333-3333-3333-333333333333\","
                        + "\"required_approvals\":2,\"reason\":\"why\""),
                SimulateRoutingPolicyRequest.class);

        assertThat(request.datasourceId()).isNotNull();
        assertThat(request.draft().datasourceId()).isNotNull();
        assertThat(request.draft().replacesPolicyId()).isNotNull();
        assertThat(validator.validate(request)).isEmpty();
    }
}
