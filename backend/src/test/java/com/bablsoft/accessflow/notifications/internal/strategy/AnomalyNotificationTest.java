package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.RecipientView;
import com.bablsoft.accessflow.notifications.internal.codec.DiscordChannelConfig;
import com.bablsoft.accessflow.notifications.internal.codec.PagerDutyChannelConfig;
import com.bablsoft.accessflow.notifications.internal.codec.PagerDutySeverity;
import com.bablsoft.accessflow.notifications.internal.codec.PagerDutyTrigger;
import com.bablsoft.accessflow.notifications.internal.codec.TicketingTrigger;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.thymeleaf.context.Context;
import org.thymeleaf.messageresolver.StandardMessageResolver;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.messageresolver.SpringMessageResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Covers the ANOMALY_DETECTED fan-out (UBA, AF-383) on every channel. Until its listener was given
 * {@code fallbackExecution} the event never reached the dispatcher, so nothing had rendered these
 * payloads; this class shows each channel can carry an anomaly.
 */
class AnomalyNotificationTest {

    private static final UUID ANOMALY_ID = UUID.fromString("7a0c5d1e-3b8f-4f2a-9c64-2e1d0b9a8f73");

    private final JsonMapper json = JsonMapper.builder().build();

    /** An anomaly context as {@code NotificationContextBuilder.buildAnomaly} shapes it. */
    private static NotificationContext anomalyCtx() {
        return new NotificationContext(
                NotificationEventType.ANOMALY_DETECTED,
                UUID.randomUUID(),
                null, null, null, null, null, null, null,
                "Sudden spike in query volume",
                UUID.randomUUID(),
                "orders-prod",
                UUID.randomUUID(),
                "alice@example.com",
                "Alice",
                null, null, null, null,
                URI.create("https://app.example.com/admin/anomalies"),
                List.of(new RecipientView(UUID.randomUUID(), "admin@example.com", "Admin")),
                Instant.parse("2026-03-10T11:00:30Z"),
                "en",
                null,
                ANOMALY_ID,
                "query_count",
                4.2,
                200.0,
                5.0,
                "Alice",
                null,
                null, null, null,
                null);
    }

    @Test
    void slackCarriesTheDatasourceFeatureAndScore() {
        var payload = new SlackBlockKitFactory().buildEventPayload(anomalyCtx(), null);
        var text = payload.getText() + "\n" + payload.getBlocks().toString();

        assertThat(text).contains("Behavioral Anomaly Detected").contains("orders-prod")
                .contains("query_count (score 4.2)");
    }

    @Test
    void discordCarriesTheAnomalyTitleAndDatasource() {
        var body = new DiscordPayloadFactory(json).buildEventBody(anomalyCtx(),
                new DiscordChannelConfig(URI.create("https://discord.example/hook"), null, null));

        assertThat(body).contains("Behavioral Anomaly Detected").contains("orders-prod");
    }

    @Test
    void teamsCarriesTheAnomalyTitleAndDatasource() {
        var body = new MsTeamsPayloadFactory(json).buildEventBody(anomalyCtx());

        assertThat(body).contains("Behavioral Anomaly Detected").contains("orders-prod");
    }

    @Test
    void telegramCarriesTheAnomalyTitleAndDatasource() {
        var body = new TelegramMessageFactory(json).buildEventBody(anomalyCtx(), "42");

        assertThat(body.replace("\\\\", "")).contains("Behavioral Anomaly Detected")
                .contains("orders-prod");
    }

    /** One incident per anomaly: the dedup key falls back to the anomaly id, there being no query. */
    @Test
    void pagerDutyPagesThroughTheAnomalyTriggerWithOneIncidentPerAnomaly() {
        var body = json.readTree(new PagerDutyPayloadFactory(json).buildEventBody(anomalyCtx(),
                new PagerDutyChannelConfig("KEY", PagerDutySeverity.WARNING,
                        EnumSet.allOf(PagerDutyTrigger.class))));

        assertThat(PagerDutyTrigger.forEvent(NotificationEventType.ANOMALY_DETECTED))
                .contains(PagerDutyTrigger.ANOMALY);
        assertThat(body.path("dedup_key").asString()).contains(ANOMALY_ID.toString());
        assertThat(body.path("payload").path("summary").asString())
                .isEqualTo("AccessFlow: behavioral anomaly detected on orders-prod");
        var details = body.path("payload").path("custom_details");
        assertThat(details.path("anomaly_id").asString()).isEqualTo(ANOMALY_ID.toString());
        assertThat(details.path("anomaly_feature").asString()).isEqualTo("query_count");
        assertThat(details.path("anomaly_score").asDouble()).isEqualTo(4.2);
        assertThat(details.path("anomaly_user").asString()).isEqualTo("Alice");
    }

    @Test
    void webhookCarriesTheAdditiveAnomalyBlock() {
        var tree = json.readTree(new WebhookPayloadFactory(json).buildBody(anomalyCtx()));

        assertThat(tree.path("event").asString()).isEqualTo("ANOMALY_DETECTED");
        var block = tree.path("anomaly");
        assertThat(block.path("id").asString()).isEqualTo(ANOMALY_ID.toString());
        assertThat(block.path("feature").asString()).isEqualTo("query_count");
        assertThat(block.path("score").asDouble()).isEqualTo(4.2);
        assertThat(block.path("observed_value").asDouble()).isEqualTo(200.0);
        assertThat(block.path("baseline_mean").asDouble()).isEqualTo(5.0);
        assertThat(block.path("user").asString()).isEqualTo("Alice");
        // The query block stays, with no query in it.
        assertThat(tree.path("query_request").path("id").isNull()).isTrue();
        assertThat(tree.path("query_request").path("datasource_name").asString())
                .isEqualTo("orders-prod");
    }

    /** An anomaly is triaged on its own page, not through a change ticket. */
    @Test
    void neverOpensATicket() {
        assertThat(TicketingTrigger.forEvent(NotificationEventType.ANOMALY_DETECTED)).isEmpty();
    }

    @Test
    void routesToItsOwnEmailTemplate() {
        assertThat(EmailNotificationStrategy.hasTemplateFor(NotificationEventType.ANOMALY_DETECTED))
                .isTrue();
        assertThat(EmailNotificationStrategy.hasTemplateFor(anomalyCtx())).isTrue();
    }

    @Test
    void templateRendersTheUserFeatureAndBaseline() {
        var html = buildEngine().process("email/anomaly-detected", templateContext(Locale.ENGLISH));

        assertThat(html)
                .contains("A behavioral anomaly was detected")
                .contains("Alice")
                .contains("orders-prod")
                .contains("query_count")
                .contains("4.2")
                .contains("(observed 200.0)")
                .contains("Sudden spike in query volume")
                .contains("https://app.example.com/admin/anomalies");
    }

    @Test
    void templateRendersInEveryShippedLocale() {
        var engine = buildEngine();
        for (var locale : new String[]{"de", "es", "fr", "hy", "ko", "ru", "zh-CN"}) {
            var html = engine.process("email/anomaly-detected",
                    templateContext(Locale.forLanguageTag(locale)));
            assertThat(html)
                    .as("locale %s renders without an unresolved message key", locale)
                    .doesNotContain("??notification.email");
        }
    }

    /** The variables {@code EmailNotificationStrategy.renderHtml} sets for this event. */
    private static Context templateContext(Locale locale) {
        var ctx = anomalyCtx();
        var context = new Context(locale);
        context.setVariable("anomalyUserLabel", ctx.anomalyUserLabel());
        context.setVariable("datasourceName", ctx.datasourceName());
        context.setVariable("anomalyFeature", ctx.anomalyFeature());
        context.setVariable("anomalyScore", ctx.anomalyScore());
        context.setVariable("anomalyBaselineMean", ctx.anomalyBaselineMean());
        context.setVariable("anomalyObservedValue", ctx.anomalyObservedValue());
        context.setVariable("aiSummary", ctx.aiSummary());
        context.setVariable("reviewUrl", ctx.reviewUrl().toString());
        return context;
    }

    private static SpringTemplateEngine buildEngine() {
        var resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resolver.setCacheable(false);

        var messages = new ReloadableResourceBundleMessageSource();
        messages.setBasename("classpath:i18n/messages");
        messages.setDefaultEncoding(StandardCharsets.UTF_8.name());
        messages.setFallbackToSystemLocale(false);

        var springResolver = new SpringMessageResolver();
        springResolver.setMessageSource(messages);

        var engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        engine.setMessageResolvers(Set.of(springResolver, new StandardMessageResolver()));
        return engine;
    }
}
