package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.access.api.GrantUsageRecommendation;
import com.bablsoft.accessflow.core.api.GrantResourceKind;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GrantStaleTextTest {

    @Test
    void appliesOnlyToTheStaleGrantEvent() {
        assertThat(GrantStaleText.applies(GrantStaleNotificationTest.staleGrantCtx())).isTrue();

        var other = mock(NotificationContext.class);
        when(other.eventType()).thenReturn(NotificationEventType.ACCESS_GRANT_EXPIRED);
        assertThat(GrantStaleText.applies(other)).isFalse();
    }

    @Test
    void listsTheResourceTheGrantHolderTheIdleTimeAndTheRecommendation() {
        assertThat(GrantStaleText.fields(GrantStaleNotificationTest.staleGrantCtx())).containsExactly(
                Map.entry("Datasource", "analytics-prod"),
                Map.entry("Grant holder", "dev@example.com"),
                Map.entry("Last used", "94 days ago"),
                Map.entry("Recommendation", "Stale"));
    }

    /** The granted resource rides in the datasource fields whatever it is; only the kind tells. */
    @Test
    void labelsTheResourceByItsKind() {
        assertThat(GrantStaleText.fields(ctx(GrantResourceKind.DATASOURCE, "orders", 94L,
                GrantUsageRecommendation.STALE)))
                .first().isEqualTo(Map.entry("Datasource", "orders"));
        assertThat(GrantStaleText.fields(ctx(GrantResourceKind.API_CONNECTOR, "billing", 94L,
                GrantUsageRecommendation.STALE)))
                .first().isEqualTo(Map.entry("API connector", "billing"));
        assertThat(GrantStaleText.fields(ctx(null, "billing", 94L, GrantUsageRecommendation.STALE)))
                .first().isEqualTo(Map.entry("Resource", "billing"));
    }

    /** A null day count is "never", not a number of days: zero would read as "used today". */
    @Test
    void aGrantThatWasNeverUsedSaysSoInsteadOfCountingDays() {
        var fields = GrantStaleText.fields(ctx(GrantResourceKind.DATASOURCE, "orders", null,
                GrantUsageRecommendation.NEVER_USED));

        assertThat(fields).contains(Map.entry("Last used", "Never used"),
                Map.entry("Recommendation", "Never used"));
        assertThat(fields).extracting(Map.Entry::getValue).noneMatch(value -> value.contains("days"));
    }

    @Test
    void countsOneDayInTheSingular() {
        assertThat(lastUsed(1L)).isEqualTo("1 day ago");
        assertThat(lastUsed(0L)).isEqualTo("0 days ago");
        assertThat(lastUsed(2L)).isEqualTo("2 days ago");
        assertThat(lastUsed(400L)).isEqualTo("400 days ago");
    }

    /** Named as the over-provisioned access report names them, never by the enum constant. */
    @Test
    void namesEveryRecommendation() {
        assertThat(recommendation(GrantUsageRecommendation.INSUFFICIENT_DATA))
                .isEqualTo("Insufficient data");
        assertThat(recommendation(GrantUsageRecommendation.NEVER_USED)).isEqualTo("Never used");
        assertThat(recommendation(GrantUsageRecommendation.STALE)).isEqualTo("Stale");
        assertThat(recommendation(GrantUsageRecommendation.OVER_SCOPED)).isEqualTo("Over-scoped");
        assertThat(recommendation(GrantUsageRecommendation.ACTIVE)).isEqualTo("Active");
    }

    /** The aggregation job always sends one; the context component is nullable all the same. */
    @Test
    void leavesTheRecommendationOutWhenThereIsNone() {
        assertThat(GrantStaleText.fields(ctx(GrantResourceKind.DATASOURCE, "orders", 94L, null)))
                .extracting(Map.Entry::getKey)
                .containsExactly("Datasource", "Grant holder", "Last used");
    }

    @Test
    void missingNamesRenderAsDashes() {
        var blank = ctx(GrantResourceKind.DATASOURCE, " ", 94L, null);
        when(blank.submitterEmail()).thenReturn(" ");
        assertThat(GrantStaleText.fields(blank)).contains(Map.entry("Datasource", "—"),
                Map.entry("Grant holder", "—"));

        var missing = ctx(GrantResourceKind.API_CONNECTOR, null, 94L, null);
        when(missing.submitterEmail()).thenReturn(null);
        assertThat(GrantStaleText.fields(missing)).contains(Map.entry("API connector", "—"),
                Map.entry("Grant holder", "—"));
    }

    private static String lastUsed(Long days) {
        return valueOf("Last used", ctx(GrantResourceKind.DATASOURCE, "orders", days,
                GrantUsageRecommendation.STALE));
    }

    private static String recommendation(GrantUsageRecommendation recommendation) {
        return valueOf("Recommendation", ctx(GrantResourceKind.DATASOURCE, "orders", 94L,
                recommendation));
    }

    private static String valueOf(String label, NotificationContext ctx) {
        return GrantStaleText.fields(ctx).stream()
                .filter(field -> field.getKey().equals(label))
                .map(Map.Entry::getValue)
                .findFirst().orElseThrow();
    }

    private static NotificationContext ctx(GrantResourceKind kind, String resource, Long days,
                                           GrantUsageRecommendation recommendation) {
        var ctx = mock(NotificationContext.class);
        when(ctx.grantResourceKind()).thenReturn(kind);
        when(ctx.datasourceName()).thenReturn(resource);
        when(ctx.submitterEmail()).thenReturn("dev@example.com");
        when(ctx.grantDaysSinceLastUse()).thenReturn(days);
        when(ctx.grantRecommendation()).thenReturn(recommendation);
        return ctx;
    }
}
