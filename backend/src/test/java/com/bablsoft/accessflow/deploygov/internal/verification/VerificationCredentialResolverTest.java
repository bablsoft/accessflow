package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.HttpHealthCheck;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentVerificationConfigException;
import com.bablsoft.accessflow.deploygov.api.PromqlThresholdCheck;
import com.bablsoft.accessflow.deploygov.api.VerificationCheck;
import com.bablsoft.accessflow.deploygov.api.VerificationComparator;
import com.bablsoft.accessflow.deploygov.api.VerificationCredential;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialChange;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VerificationCredentialResolverTest {

    private static final VerificationCredential STORED =
            new VerificationCredential(VerificationCredentialType.HEADER, "X-Api-Key", "enc(old)");

    private final VerificationCredentialResolver resolver = new VerificationCredentialResolver(
            new CredentialEncryptionService() {
                @Override
                public String encrypt(String plaintext) {
                    return "enc(" + plaintext + ")";
                }

                @Override
                public String decrypt(String ciphertext) {
                    throw new UnsupportedOperationException();
                }
            });

    private static DeploymentVerificationConfig config(VerificationCheck... checks) {
        return new DeploymentVerificationConfig(Duration.ofMinutes(15), Duration.ofMinutes(1), 3, 2,
                List.of(checks));
    }

    private static HttpHealthCheck http(String name, VerificationCredential credential) {
        return new HttpHealthCheck(name, "https://svc.example.com/healthz", 200, null, credential);
    }

    private static final DeploymentVerificationConfig EXISTING = config(http("health", STORED));

    private VerificationCredential resolveOne(String name, VerificationCredentialChange change,
                                              DeploymentVerificationConfig existing) {
        var changes = change == null ? Map.<String, VerificationCredentialChange>of() : Map.of(name, change);
        return resolver.resolve(config(http(name, null)), changes, existing).checks().getFirst().credential();
    }

    @Test
    void aNullConfigResolvesToNull() {
        assertThat(resolver.resolve(null, Map.of(), EXISTING)).isNull();
    }

    @Test
    void noChangeKeepsTheStoredCredential() {
        assertThat(resolveOne("health", null, EXISTING)).isEqualTo(STORED);
        assertThat(resolver.resolve(config(http("health", null)), null, EXISTING).checks().getFirst()
                .credential()).isEqualTo(STORED);
    }

    @Test
    void noChangeAndNothingStoredMeansNoCredential() {
        assertThat(resolveOne("health", null, null)).isNull();
        assertThat(resolveOne("renamed", null, EXISTING)).isNull();
    }

    @Test
    void anIncomingCheckCannotSmuggleACredentialPastTheChangeMap() {
        var smuggled = config(http("health", new VerificationCredential(
                VerificationCredentialType.BEARER, null, "attacker-ciphertext")));

        assertThat(resolver.resolve(smuggled, Map.of(), null).checks().getFirst().credential()).isNull();
    }

    @Test
    void clearDropsTheStoredCredential() {
        assertThat(resolveOne("health", new VerificationCredentialChange.Clear(), EXISTING)).isNull();
    }

    @Test
    void replaceEncryptsTheNewSecret() {
        var credential = resolveOne("health", new VerificationCredentialChange.Replace(
                VerificationCredentialType.HEADER, " X-Token ", "new"), EXISTING);

        assertThat(credential).isEqualTo(
                new VerificationCredential(VerificationCredentialType.HEADER, "X-Token", "enc(new)"));
    }

    @Test
    void aBearerCredentialDropsAnyHeaderName() {
        var credential = resolveOne("health", new VerificationCredentialChange.Replace(
                VerificationCredentialType.BEARER, "X-Ignored", "tok"), null);

        assertThat(credential).isEqualTo(
                new VerificationCredential(VerificationCredentialType.BEARER, null, "enc(tok)"));
    }

    @Test
    void retainKeepsTheCiphertextUnderTheNewTypeAndHeader() {
        var credential = resolveOne("health", new VerificationCredentialChange.Retain(
                VerificationCredentialType.BEARER, null), EXISTING);

        assertThat(credential).isEqualTo(
                new VerificationCredential(VerificationCredentialType.BEARER, null, "enc(old)"));
    }

    @Test
    void retainWithNothingStoredNeedsASecret() {
        assertReason(() -> resolveOne("renamed",
                new VerificationCredentialChange.Retain(VerificationCredentialType.BEARER, null), EXISTING),
                VerificationCredentialResolver.CREDENTIAL_SECRET_REQUIRED);
        assertReason(() -> resolveOne("health",
                new VerificationCredentialChange.Retain(VerificationCredentialType.BEARER, null), null),
                VerificationCredentialResolver.CREDENTIAL_SECRET_REQUIRED);
    }

    @Test
    void replaceWithANullSecretNeedsASecret() {
        assertReason(() -> resolveOne("health",
                new VerificationCredentialChange.Replace(VerificationCredentialType.BEARER, null, null), null),
                VerificationCredentialResolver.CREDENTIAL_SECRET_REQUIRED);
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "line\nbreak", "tab\there", "bell\u0007", "del\u007f"})
    void anInvalidSecretIsRefused(String secret) {
        assertReason(() -> resolveOne("health",
                new VerificationCredentialChange.Replace(VerificationCredentialType.BEARER, null, secret), null),
                VerificationCredentialResolver.INVALID_CREDENTIAL_SECRET);
    }

    @Test
    void aSecretIsBoundedAt4096Characters() {
        assertThat(VerificationCredentialResolver.isValidSecret("x".repeat(4096))).isTrue();
        assertThat(VerificationCredentialResolver.isValidSecret("x".repeat(4097))).isFalse();
    }

    @Test
    void credentialsMatchByNameAcrossKindsAndKeepTheConfigFields() {
        var promql = new PromqlThresholdCheck("error-rate", "https://prom.example.com", "up",
                VerificationComparator.LT, 1, true);
        var existing = config(new PromqlThresholdCheck("error-rate", "https://prom.example.com", "up",
                VerificationComparator.LT, 1, true, STORED));

        var resolved = resolver.resolve(config(promql, http("health", null)), Map.of(), existing);

        assertThat(resolved.window()).isEqualTo(Duration.ofMinutes(15));
        assertThat(resolved.pipelineFailureThreshold()).isEqualTo(2);
        assertThat(resolved.checks().get(0).credential()).isEqualTo(STORED);
        assertThat(resolved.checks().get(1).credential()).isNull();
    }

    @Test
    void secretsAreRedactedFromToString() {
        assertThat(new VerificationCredentialChange.Replace(VerificationCredentialType.BEARER, null, "s3cret"))
                .asString().doesNotContain("s3cret");
        assertThat(new VerificationCredential(VerificationCredentialType.BEARER, null, "enc(s3cret)"))
                .asString().doesNotContain("s3cret");
    }

    private static void assertReason(Runnable call, String reason) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(IllegalDeploymentVerificationConfigException.class,
                ex -> assertThat(ex.getReason()).isEqualTo(reason));
    }

    private static DeploymentVerificationConfig movedTo(String url) {
        return config(new HttpHealthCheck("health", url, 200, null));
    }

    @Test
    void aCredentialNeverFollowsTheCheckToAnotherOrigin() {
        for (var url : List.of("https://evil.example.com/healthz", "https://svc.example.com:8443/healthz",
                "http://svc.example.com/healthz")) {
            assertReason(() -> resolver.resolve(movedTo(url), Map.of(), EXISTING),
                    VerificationCredentialResolver.CREDENTIAL_SECRET_REQUIRED);
            assertReason(() -> resolver.resolve(movedTo(url), Map.of("health",
                    new VerificationCredentialChange.Retain(VerificationCredentialType.BEARER, null)), EXISTING),
                    VerificationCredentialResolver.CREDENTIAL_SECRET_REQUIRED);
        }
    }

    @Test
    void aMovedCheckMayTakeANewSecretOrDropIt() {
        var moved = movedTo("https://other.example.com/healthz");

        assertThat(resolver.resolve(moved, Map.of("health", new VerificationCredentialChange.Replace(
                VerificationCredentialType.BEARER, null, "fresh")), EXISTING).checks().getFirst().credential())
                .isEqualTo(new VerificationCredential(VerificationCredentialType.BEARER, null, "enc(fresh)"));
        assertThat(resolver.resolve(moved, Map.of("health", new VerificationCredentialChange.Clear()), EXISTING)
                .checks().getFirst().credential()).isNull();
    }

    @Test
    void aPathOrCaseChangeOnTheSameOriginKeepsTheSecret() {
        var credential = resolver.resolve(movedTo("HTTPS://SVC.example.com:443/readyz"), Map.of(), EXISTING)
                .checks().getFirst().credential();

        assertThat(credential).isEqualTo(STORED);
    }

    @Test
    void originComparison() {
        assertThat(VerificationCredentialResolver.sameOrigin("http://a", "http://a:80/x")).isTrue();
        assertThat(VerificationCredentialResolver.sameOrigin("https://a", "https://a:443")).isTrue();
        assertThat(VerificationCredentialResolver.sameOrigin(null, "https://a")).isFalse();
        assertThat(VerificationCredentialResolver.sameOrigin("not a url", "not a url")).isFalse();
        assertThat(VerificationCredentialResolver.sameOrigin("/relative", "/relative")).isFalse();
        assertThat(VerificationCredentialResolver.sameOrigin("https://a", null)).isFalse();
    }
}
