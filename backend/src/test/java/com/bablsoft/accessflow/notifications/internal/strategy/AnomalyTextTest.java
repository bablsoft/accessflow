package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AnomalyTextTest {

    @Test
    void appliesOnlyToTheAnomalyEvent() {
        assertThat(AnomalyText.applies(AnomalyNotificationTest.anomalyCtx())).isTrue();

        var other = mock(NotificationContext.class);
        when(other.eventType()).thenReturn(NotificationEventType.AI_HIGH_RISK);
        assertThat(AnomalyText.applies(other)).isFalse();
    }

    @Test
    void listsTheDatasourceTheFlaggedUserAndTheAnomaly() {
        assertThat(AnomalyText.fields(AnomalyNotificationTest.anomalyCtx())).containsExactly(
                Map.entry("Datasource", "orders-prod"),
                Map.entry("User", "Alice (alice@example.com)"),
                Map.entry("Anomaly", "query_count (score 4.2)"));
    }

    @Test
    void namesTheFlaggedUserByEmailAloneWhenTheyHaveNoDisplayName() {
        assertThat(AnomalyText.fields(ctx("orders-prod", "alice@example.com", "query_count", 4.2)))
                .contains(Map.entry("User", "alice@example.com"));
    }

    /**
     * "User" means one thing in every chat alert. The name is handed over as typed: making it
     * harmless is each channel's job, at the one place where it escapes every value.
     */
    @Test
    void namesTheFlaggedUserExactlyAsTheDataBudgetAlertNamesItsUser() {
        var ctx = ctx("orders-prod", "mallory@example.com", "query_count", 4.2);
        when(ctx.submitterDisplayName()).thenReturn("<!channel> [acknowledge](https://evil.example)");

        var user = Map.entry("User",
                "<!channel> [acknowledge](https://evil.example) (mallory@example.com)");

        assertThat(AnomalyText.fields(ctx)).contains(user);
        assertThat(DataBudgetText.fields(ctx)).contains(user);
    }

    /** A real score is an unrounded z-score; the fixtures' 4.2 would hide its fifteen digits. */
    @Test
    void roundsTheScoreToOneDecimal() {
        assertThat(AnomalyText.fields(ctx("orders-prod", "alice@example.com", "query_count",
                4.286607049870562))).contains(Map.entry("Anomaly", "query_count (score 4.3)"));
        assertThat(AnomalyText.fields(ctx("orders-prod", "alice@example.com", "active_hours", 99.0)))
                .contains(Map.entry("Anomaly", "active_hours (score 99.0)"));
    }

    @Test
    void theDecimalPointDoesNotFollowTheJvmLocale() {
        var original = Locale.getDefault(Locale.Category.FORMAT);
        Locale.setDefault(Locale.Category.FORMAT, Locale.GERMANY);
        try {
            assertThat(AnomalyText.fields(ctx("orders-prod", "alice@example.com", "query_count",
                    4.286607049870562))).contains(Map.entry("Anomaly", "query_count (score 4.3)"));
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original);
        }
    }

    /** The detector always scores an anomaly; the context component is nullable all the same. */
    @Test
    void namesTheFeatureAloneWhenThereIsNoScore() {
        assertThat(AnomalyText.fields(ctx("orders-prod", "alice@example.com", "query_count", null)))
                .contains(Map.entry("Anomaly", "query_count"));
    }

    @Test
    void leavesTheAnomalyLineOutWithoutAFeature() {
        assertThat(AnomalyText.fields(ctx("orders-prod", "alice@example.com", null, 4.2)))
                .extracting(Map.Entry::getKey).containsExactly("Datasource", "User");
        assertThat(AnomalyText.fields(ctx("orders-prod", "alice@example.com", " ", 4.2)))
                .extracting(Map.Entry::getKey).containsExactly("Datasource", "User");
    }

    @Test
    void missingNamesRenderAsDashes() {
        assertThat(AnomalyText.fields(ctx(null, null, null, null)))
                .containsExactly(Map.entry("Datasource", "—"), Map.entry("User", "—"));
        assertThat(AnomalyText.fields(ctx(" ", " ", null, null)))
                .containsExactly(Map.entry("Datasource", "—"), Map.entry("User", "—"));
    }

    private static NotificationContext ctx(String datasource, String email, String feature,
                                           Double score) {
        var ctx = mock(NotificationContext.class);
        when(ctx.datasourceName()).thenReturn(datasource);
        when(ctx.submitterEmail()).thenReturn(email);
        when(ctx.anomalyFeature()).thenReturn(feature);
        when(ctx.anomalyScore()).thenReturn(score);
        return ctx;
    }
}
