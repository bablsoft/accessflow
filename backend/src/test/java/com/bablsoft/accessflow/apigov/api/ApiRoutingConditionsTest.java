package com.bablsoft.accessflow.apigov.api;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class ApiRoutingConditionsTest {

    @Test
    void noneHasEmptyListsAndNullScalars() {
        assertThat(ApiRoutingConditions.NONE.verbs()).isEmpty();
        assertThat(ApiRoutingConditions.NONE.operations()).isEmpty();
        assertThat(ApiRoutingConditions.NONE.write()).isNull();
    }

    @Test
    void dropsNullBlankAndDuplicateEntries() {
        var conditions = new ApiRoutingConditions(null, Arrays.asList("GET", null, " ", "GET"),
                Arrays.asList(" listPets ", "listPets"), null, null, null);

        assertThat(conditions.verbs()).containsExactly("GET");
        assertThat(conditions.operations()).containsExactly("listPets");
    }
}
