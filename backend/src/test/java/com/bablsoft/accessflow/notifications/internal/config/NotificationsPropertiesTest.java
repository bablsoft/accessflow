package com.bablsoft.accessflow.notifications.internal.config;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationsPropertiesTest {

    @Test
    void retryDefaultsAppliedWhenAllFieldsNull() {
        var defaults = NotificationsProperties.Retry.defaults();
        assertThat(defaults.first()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.second()).isEqualTo(Duration.ofMinutes(2));
        assertThat(defaults.third()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void retryFillsIndividualNullsButPreservesProvidedValues() {
        var partial = new NotificationsProperties.Retry(Duration.ofSeconds(1), null, null);
        assertThat(partial.first()).isEqualTo(Duration.ofSeconds(1));
        assertThat(partial.second()).isEqualTo(Duration.ofMinutes(2));
        assertThat(partial.third()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void retryAcceptsAllExplicitValues() {
        var explicit = new NotificationsProperties.Retry(
                Duration.ofSeconds(5), Duration.ofSeconds(7), Duration.ofSeconds(9));
        assertThat(explicit.first()).isEqualTo(Duration.ofSeconds(5));
        assertThat(explicit.second()).isEqualTo(Duration.ofSeconds(7));
        assertThat(explicit.third()).isEqualTo(Duration.ofSeconds(9));
    }

    @Test
    void propertiesFallsBackToDefaultRetryWhenNull() {
        var props = new NotificationsProperties(
                URI.create("https://app.example.test"), null, null, null, null);
        assertThat(props.retry()).isNotNull();
        assertThat(props.retry().first()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void propertiesPreservesProvidedRetry() {
        var custom = new NotificationsProperties.Retry(
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3));
        var props = new NotificationsProperties(
                URI.create("https://app.example.test"), custom, null, null, null);
        assertThat(props.retry()).isSameAs(custom);
    }

    @Test
    void telegramBaseUrlDefaultsToPublicApi() {
        var props = new NotificationsProperties(
                URI.create("https://app.example.test"), null, null, null, null);
        assertThat(props.telegramApiBaseUrl().toString()).isEqualTo("https://api.telegram.org/");
    }

    @Test
    void telegramBaseUrlAppendsTrailingSlash() {
        var props = new NotificationsProperties(URI.create("https://app.example.test"), null,
                URI.create("https://proxy.example/tg"), null, null);
        assertThat(props.telegramApiBaseUrl().toString()).isEqualTo("https://proxy.example/tg/");
    }

    @Test
    void telegramBaseUrlPreservesExistingTrailingSlash() {
        var props = new NotificationsProperties(URI.create("https://app.example.test"), null,
                URI.create("https://proxy.example/tg/"), null, null);
        assertThat(props.telegramApiBaseUrl().toString()).isEqualTo("https://proxy.example/tg/");
    }

    @Test
    void pagerDutyBaseUrlDefaultsToPublicApi() {
        var props = new NotificationsProperties(
                URI.create("https://app.example.test"), null, null, null, null);
        assertThat(props.pagerDutyApiBaseUrl().toString())
                .isEqualTo("https://events.pagerduty.com/");
    }

    @Test
    void pagerDutyBaseUrlAppendsTrailingSlash() {
        var props = new NotificationsProperties(URI.create("https://app.example.test"), null,
                null, URI.create("https://proxy.example/pd"), null);
        assertThat(props.pagerDutyApiBaseUrl().toString()).isEqualTo("https://proxy.example/pd/");
    }

    @Test
    void pagerDutyBaseUrlPreservesExistingTrailingSlash() {
        var props = new NotificationsProperties(URI.create("https://app.example.test"), null,
                null, URI.create("https://proxy.example/pd/"), null);
        assertThat(props.pagerDutyApiBaseUrl().toString()).isEqualTo("https://proxy.example/pd/");
    }

    @Test
    void digestDefaultsToFiveMinutesAndSevenDays() {
        var props = new NotificationsProperties(
                URI.create("https://app.example.test"), null, null, null, null);
        assertThat(props.digest().pollInterval()).isEqualTo(Duration.ofMinutes(5));
        assertThat(props.digest().maxAge()).isEqualTo(Duration.ofDays(7));
    }

    @Test
    void digestKeepsExplicitValues() {
        var custom = new NotificationsProperties.Digest(Duration.ofSeconds(1), Duration.ofDays(2));
        var props = new NotificationsProperties(
                URI.create("https://app.example.test"), null, null, null, custom);
        assertThat(props.digest()).isSameAs(custom);
        assertThat(custom.pollInterval()).isEqualTo(Duration.ofSeconds(1));
        assertThat(custom.maxAge()).isEqualTo(Duration.ofDays(2));
    }

    /** It would drop every email the moment it is due. */
    @Test
    void aDigestMaxAgeThatIsNotPositiveFallsBackToTheDefault() {
        assertThat(new NotificationsProperties.Digest(null, Duration.ZERO).maxAge())
                .isEqualTo(Duration.ofDays(7));
        assertThat(new NotificationsProperties.Digest(null, Duration.ofDays(-1)).maxAge())
                .isEqualTo(Duration.ofDays(7));
    }
}
