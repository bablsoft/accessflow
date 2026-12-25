package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EsMaskMatcherTest {

    private static final UUID SSN = UUID.randomUUID();
    private static final UUID EMAIL = UUID.randomUUID();

    private static ColumnMaskDirective mask(String ref, MaskingStrategy strategy, UUID policy) {
        return new ColumnMaskDirective(ref, strategy, Map.of(), policy);
    }

    @Test
    void theExactPathWinsOverAnIndexQualifiedAndABareOne() {
        var matcher = new EsMaskMatcher(List.of(), List.of(
                mask("email", MaskingStrategy.FULL, UUID.randomUUID()),
                mask("logs.user.email", MaskingStrategy.HASH, UUID.randomUUID()),
                mask("user.email", MaskingStrategy.EMAIL, EMAIL)));
        assertThat(matcher.maskForPath("user.email").policyId()).isEqualTo(EMAIL);
        assertThat(matcher.maskForPath("USER.Email").strategy()).isEqualTo(MaskingStrategy.EMAIL);
        assertThat(matcher.maskForPath("contact.email").strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(matcher.maskForPath("user.name")).isNull();
    }

    @Test
    void aRuleCoversEverythingUnderItsField() {
        var matcher = new EsMaskMatcher(List.of(), List.of(
                mask("ssn", MaskingStrategy.PARTIAL, SSN),
                mask("people.profile", MaskingStrategy.FULL, EMAIL)));
        // A sub-field of a multi-field, and a document that spells a nested field as one key.
        assertThat(matcher.maskForPath("ssn.keyword").policyId()).isEqualTo(SSN);
        assertThat(matcher.maskForPath("ssn.raw.lower").policyId()).isEqualTo(SSN);
        assertThat(matcher.maskForPath("contacts.ssn.raw").policyId()).isEqualTo(SSN);
        assertThat(matcher.maskForPath("profile.city").policyId()).isEqualTo(EMAIL);
        assertThat(matcher.maskForPath("profile").policyId()).isEqualTo(EMAIL);
        assertThat(matcher.maskForPath("ssnx")).isNull();
        assertThat(matcher.maskForPath("profiles.city")).isNull();
        assertThat(matcher.maskForPath(".")).isNull();
    }

    @Test
    void theOutermostRuleWinsAsItDoesWhenTheMapperWalksNestedObjects() {
        var matcher = new EsMaskMatcher(List.of(), List.of(
                mask("user.email", MaskingStrategy.EMAIL, EMAIL),
                mask("user", MaskingStrategy.FULL, SSN)));
        assertThat(matcher.maskForPath("user.email").policyId()).isEqualTo(SSN);
    }

    @Test
    void aRestrictedEntryMasksFullyAndADirectiveOnTheSamePathWins() {
        var matcher = new EsMaskMatcher(List.of("users.ssn", " ", "salary"),
                List.of(mask("ssn", MaskingStrategy.PARTIAL, SSN)));
        assertThat(matcher.maskForPath("ssn").strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(matcher.maskForPath("salary").strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(matcher.maskForPath("salary").policyId()).isNull();
        assertThat(matcher.hasRules()).isTrue();
        assertThat(matcher.allPolicyIds()).containsExactly(SSN);
    }

    @Test
    void theIndexOfARuleIsNotHeldAgainstAFieldOfAnotherIndex() {
        // The path is all a hit says about a field, so "users.ssn" masks ssn wherever it is read.
        var matcher = new EsMaskMatcher(List.of(), List.of(mask("users.ssn", MaskingStrategy.FULL, SSN)));
        assertThat(matcher.maskForPath("ssn")).isNotNull();
        assertThat(matcher.policiesRead(List.of("ssn"))).containsExactly(SSN);
        assertThat(matcher.policiesRead(List.of("ssn.raw"))).containsExactly(SSN);
    }

    @Test
    void readsThePoliciesOfTheMaskedFieldsAmongSomeNames() {
        var matcher = new EsMaskMatcher(List.of("salary"), List.of(
                mask("ssn", MaskingStrategy.PARTIAL, SSN), mask("user.email", MaskingStrategy.EMAIL, EMAIL)));
        assertThat(matcher.policiesRead(List.of("name", "bool", "must", ""))).isNull();
        assertThat(matcher.policiesRead(List.of("name", " SSN "))).containsExactly(SSN);
        assertThat(matcher.policiesRead(List.of("user.email.keyword", "profile.ssn")))
                .containsExactlyInAnyOrder(SSN, EMAIL);
        // Masked, by an entry that has no policy to report.
        assertThat(matcher.policiesRead(List.of("salary"))).isEmpty();
    }

    @Test
    void noRulesMeansNothingIsMasked() {
        var nulls = new ArrayList<ColumnMaskDirective>();
        nulls.add(null);
        var matcher = new EsMaskMatcher(null, nulls);
        assertThat(matcher.hasRules()).isFalse();
        assertThat(matcher.maskForPath("ssn")).isNull();
        assertThat(matcher.hasRuleAtOrUnder("ssn")).isFalse();
        assertThat(matcher.policiesRead(List.of("ssn"))).isNull();
        assertThat(new EsMaskMatcher(null, null).allPolicyIds()).isEmpty();
    }

    @Test
    void flagsATopLevelColumnThatHoldsAMaskedField() {
        var matcher = new EsMaskMatcher(List.of("logs.owner.ssn"),
                List.of(mask("user.email", MaskingStrategy.EMAIL, EMAIL)));
        assertThat(matcher.hasRuleAtOrUnder("user")).isTrue();
        assertThat(matcher.hasRuleAtOrUnder("owner")).isTrue();
        assertThat(matcher.hasRuleAtOrUnder("name")).isFalse();
    }
}
