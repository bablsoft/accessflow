package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType;
import com.bablsoft.accessflow.apigov.api.ResolvedApiMask;
import com.bablsoft.accessflow.apigov.internal.ApiOperationMatcher.SentCall;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GraphQlAliasGuardTest {

    private static ResolvedApiMask mask(ApiMaskingMatcherType type, String fieldRef) {
        return new ResolvedApiMask(UUID.randomUUID(), type, null, fieldRef, MaskingStrategy.FULL, Map.of());
    }

    private static SentCall post(String document) {
        var body = tools.jackson.databind.json.JsonMapper.builder().build()
                .writeValueAsString(Map.of("query", document));
        return new SentCall("https://api.example/graphql", "POST", "", Map.of(), Map.of(), ApiBodyType.RAW,
                "application/json", body);
    }

    private static final List<ResolvedApiMask> SSN = List.of(mask(ApiMaskingMatcherType.JSON_PATH, "data.user.ssn"));

    @Test
    void aCallThatRenamesNothingMayGoOut() {
        assertThat(GraphQlAliasGuard.check(post("{ user(id: 1) { name ssn } }"), SSN)).isEmpty();
    }

    @Test
    void renamingTheMaskedFieldIsAViolation() {
        assertThat(GraphQlAliasGuard.check(post("{ user(id: 1) { s: ssn } }"), SSN).orElseThrow().field())
                .isEqualTo("ssn");
    }

    @Test
    void renamingAFieldOnTheWayToItIsAViolation() {
        assertThat(GraphQlAliasGuard.check(post("{ u: user(id: 1) { ssn } }"), SSN).orElseThrow().field())
                .isEqualTo("user");
    }

    @Test
    void renamingInsideAFragmentIsAViolation() {
        assertThat(GraphQlAliasGuard.check(
                post("{ user { ...F } } fragment F on User { s: ssn }"), SSN)).isPresent();
    }

    @Test
    void anAliasOnAFieldNoMaskCoversIsFine() {
        assertThat(GraphQlAliasGuard.check(post("{ user { ssn first: name } }"), SSN)).isEmpty();
        // Naming another field like the masked one only masks more.
        assertThat(GraphQlAliasGuard.check(post("{ user { ssn: name } }"), SSN)).isEmpty();
    }

    @Test
    void aSchemaFieldMaskAndALegacyRestrictedFieldCountToo() {
        assertThat(GraphQlAliasGuard.check(post("{ user { c: card } }"),
                List.of(mask(ApiMaskingMatcherType.SCHEMA_FIELD, "data.user.card")))).isPresent();
        assertThat(GraphQlAliasGuard.check(post("{ user { c: card } }"),
                List.of(ResolvedApiMask.legacyRestrictedField("data.user.card")))).isPresent();
    }

    @Test
    void withoutADotPathMaskNothingIsChecked() {
        var unreadable = new SentCall("https://api.example/graphql", "GET", "", Map.of(),
                Map.of("query", "{ user { s: ssn } }"), ApiBodyType.NONE, null, null);

        assertThat(GraphQlAliasGuard.check(unreadable, List.of())).isEmpty();
        assertThat(GraphQlAliasGuard.check(unreadable,
                List.of(mask(ApiMaskingMatcherType.REGEX, "\\d{3}-\\d{2}-\\d{4}")))).isEmpty();
        assertThat(GraphQlAliasGuard.check(unreadable,
                List.of(mask(ApiMaskingMatcherType.XML_PATH, "//ssn")))).isEmpty();
    }

    @Test
    void aDocumentThatCannotBeReadIsAViolationWithoutAField() {
        var inUrl = new SentCall("https://api.example/graphql", "GET", "", Map.of(),
                Map.of("query", "{ user { s: ssn } }"), ApiBodyType.NONE, null, null);
        var persisted = new SentCall("https://api.example/graphql", "POST", "", Map.of(), Map.of(),
                ApiBodyType.RAW, "application/json", "{\"id\":\"abc\"}");

        assertThat(GraphQlAliasGuard.check(inUrl, SSN).orElseThrow().field()).isNull();
        assertThat(GraphQlAliasGuard.check(persisted, SSN).orElseThrow().field()).isNull();
        assertThat(GraphQlAliasGuard.check(post("{ user { ssn }"), SSN).orElseThrow().field()).isNull();
    }
}
