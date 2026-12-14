package com.bablsoft.accessflow.deploygov.internal.web;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The linked query id caps on the trigger body (#1031): at most 50, distinct, no null element. */
class SubmitDeploymentRequestRequestValidationTest {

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

    private static SubmitDeploymentRequestRequest body(List<UUID> queryRequestIds) {
        return new SubmitDeploymentRequestRequest(UUID.randomUUID(), "production", "2.4.1", null,
                null, null, "run-1", null, null, null, null, queryRequestIds);
    }

    private static List<String> violations(List<UUID> queryRequestIds) {
        return validator.validate(body(queryRequestIds)).stream()
                .map(v -> v.getPropertyPath().toString())
                .toList();
    }

    private static List<UUID> ids(int count) {
        return IntStream.range(0, count).mapToObj(i -> UUID.randomUUID()).toList();
    }

    @Test
    void absentEmptyAndFiftyDistinctIdsAreValid() {
        assertThat(violations(null)).isEmpty();
        assertThat(violations(List.of())).isEmpty();
        assertThat(violations(ids(50))).isEmpty();
    }

    @Test
    void moreThanFiftyIdsAreRejected() {
        assertThat(violations(ids(51))).contains("queryRequestIds");
    }

    @Test
    void aRepeatedIdIsRejected() {
        var id = UUID.randomUUID();

        assertThat(violations(List.of(id, UUID.randomUUID(), id)))
                .contains("queryRequestIdsDistinct");
    }

    @Test
    void aNullIdIsRejected() {
        var withNull = new ArrayList<UUID>();
        withNull.add(UUID.randomUUID());
        withNull.add(null);

        assertThat(violations(withNull)).contains("queryRequestIdsDistinct");
    }
}
