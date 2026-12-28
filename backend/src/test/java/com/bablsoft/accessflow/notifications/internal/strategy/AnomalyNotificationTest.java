package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.RecipientView;
import com.bablsoft.accessflow.notifications.internal.codec.DiscordChannelConfig;
import com.bablsoft.accessflow.notifications.internal.codec.PagerDutyChannelConfig;
import com.bablsoft.accessflow.notifications.internal.codec.PagerDutySeverity;
import com.bablsoft.accessflow.notifications.internal.codec.PagerDutyTrigger;
import com.bablsoft.accessflow.notifications.internal.codec.TicketingTrigger;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.thymeleaf.context.Context;
import org.thymeleaf.messageresolver.StandardMessageResolver;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.messageresolver.SpringMessageResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * Covers the ANOMALY_DETECTED fan-out (UBA, AF-383) on every channel. Until its listener was given
 * {@code fallbackExecution} the event never reached the dispatcher, so nothing had rendered these
 * payloads; this class shows each channel can carry an anomaly. The four chat channels share one
 * field set ({@link AnomalyText}), so each is held to the same three lines.
 */
class AnomalyNotificationTest {

    private static final UUID ANOMALY_ID = UUID.fromString("7a0c5d1e-3b8f-4f2a-9c64-2e1d0b9a8f73");
    private static final String ANOMALIES_URL = "https://app.example.com/admin/anomalies";

    private final JsonMapper json = JsonMapper.builder().build();

    /** An anomaly context as {@code NotificationContextBuilder.buildAnomaly} shapes it. */
    static NotificationContext anomalyCtx() {
        return anomalyCtx(URI.create(ANOMALIES_URL), "Alice");
    }

    /** {@code displayName} is also the user label, as it is whenever the user has a name. */
    private static NotificationContext anomalyCtx(URI reviewUrl, String displayName) {
        return new NotificationContext(
                NotificationEventType.ANOMALY_DETECTED,
                UUID.randomUUID(),
                null, null, null, null, null, null, null,
                "Sudden spike in query volume",
                UUID.randomUUID(),
                "orders-prod",
                UUID.randomUUID(),
                "alice@example.com",
                displayName,
                null, null, null, null,
                reviewUrl,
                List.of(new RecipientView(UUID.randomUUID(), "admin@example.com", "Admin")),
                Instant.parse("2026-03-10T11:00:30Z"),
                "en",
                null,
                ANOMALY_ID,
                "query_count",
                4.2,
                200.0,
                5.0,
                displayName,
                null,
                null, null, null,
                null);
    }

    @Test
    void slackNamesTheDatasourceTheFlaggedUserAndTheAnomaly() {
        var payload = new SlackBlockKitFactory().buildEventPayload(anomalyCtx(), null);

        assertThat(payload.getText()).contains("Behavioral Anomaly Detected");
        var summary = (SectionBlock) payload.getBlocks().get(1);
        assertThat(summary.getFields()).extracting(field -> ((MarkdownTextObject) field).getText())
                .containsExactly("*Datasource:*\norders-prod", "*User:*\nAlice (alice@example.com)",
                        "*Anomaly:*\nquery_count (score 4.2)");
        assertThat(payload.getBlocks().toString()).contains(ANOMALIES_URL);
    }

    @Test
    void discordNamesTheDatasourceTheFlaggedUserAndTheAnomaly() {
        var embed = json.readTree(new DiscordPayloadFactory(json).buildEventBody(anomalyCtx(),
                discordConfig())).path("embeds").path(0);

        assertThat(embed.path("title").asString()).contains("Behavioral Anomaly Detected");
        assertThat(pairs(embed.path("fields"), "name")).containsExactly(
                "Datasource=orders-prod", "User=Alice (alice@example.com)",
                "Anomaly=query_count (score 4.2)", "Review URL=" + ANOMALIES_URL);
        assertThat(embed.path("url").asString()).isEqualTo(ANOMALIES_URL);
    }

    @Test
    void teamsNamesTheDatasourceTheFlaggedUserAndTheAnomaly() {
        var card = json.readTree(new MsTeamsPayloadFactory(json).buildEventBody(anomalyCtx()))
                .path("attachments").path(0).path("content");

        assertThat(card.path("body").path(0).path("text").asString())
                .contains("Behavioral Anomaly Detected");
        assertThat(pairs(card.path("body").path(1).path("facts"), "title")).containsExactly(
                "Datasource=orders-prod", "User=Alice (alice@example.com)",
                "Anomaly=query_count (score 4.2)");
        assertThat(card.path("actions").path(0).path("title").asString())
                .isEqualTo("View in AccessFlow");
        assertThat(card.path("actions").path(0).path("url").asString()).isEqualTo(ANOMALIES_URL);
    }

    /**
     * Telegram refuses a MarkdownV2 message with an unescaped {@code _}, {@code (} or {@code .},
     * and the anomaly line holds all three.
     */
    @Test
    void telegramNamesTheDatasourceTheFlaggedUserAndTheAnomaly() {
        var text = json.readTree(new TelegramMessageFactory(json).buildEventBody(anomalyCtx(), "42"))
                .path("text").asString();

        assertThat(text).contains("*Anomaly:* query\\_count \\(score 4\\.2\\)");
        assertThat(text.replace("\\", "")).contains("Behavioral Anomaly Detected")
                .contains("*Datasource:* orders-prod\n*User:* Alice (alice@example.com)\n"
                        + "*Anomaly:* query_count (score 4.2)\n")
                .contains("[View in AccessFlow](" + ANOMALIES_URL + ")")
                .doesNotContain("Submitted by");
    }

    /** {@code buildAnomaly} always sets the link; without one the fields still render. */
    @Test
    void chatChannelsKeepTheirFieldsWithoutAReviewUrl() {
        var ctx = anomalyCtx(null, "Alice");

        var embed = json.readTree(new DiscordPayloadFactory(json).buildEventBody(ctx,
                discordConfig())).path("embeds").path(0);
        assertThat(pairs(embed.path("fields"), "name")).as("Discord").containsExactly(
                "Datasource=orders-prod", "User=Alice (alice@example.com)",
                "Anomaly=query_count (score 4.2)");
        assertThat(embed.has("url")).as("Discord embed link").isFalse();

        var card = json.readTree(new MsTeamsPayloadFactory(json).buildEventBody(ctx))
                .path("attachments").path(0).path("content");
        assertThat(pairs(card.path("body").path(1).path("facts"), "title")).as("Teams")
                .containsExactly("Datasource=orders-prod", "User=Alice (alice@example.com)",
                        "Anomaly=query_count (score 4.2)");
        assertThat(card.has("actions")).as("Teams action").isFalse();

        var text = json.readTree(new TelegramMessageFactory(json).buildEventBody(ctx, "42"))
                .path("text").asString().replace("\\", "");
        assertThat(text).as("Telegram").endsWith("*Anomaly:* query_count (score 4.2)\n")
                .doesNotContain("View in AccessFlow");
    }

    /**
     * A display name is free text its owner can edit, and it is in the alert about its owner. Each
     * channel escapes it like any other value, so it is read here as the platform reads it
     * ({@link ChatReaders}): a mention and a link went in, and only their text comes out.
     */
    @Test
    void theFlaggedUsersDisplayNameCannotAddMarkupOnAnyChannel() {
        var name = "<!channel> [acknowledge](https://evil.example)";
        var shown = name + " (alice@example.com)";
        var ctx = anomalyCtx(URI.create(ANOMALIES_URL), name);
        var slack = (SectionBlock) new SlackBlockKitFactory().buildEventPayload(ctx, null)
                .getBlocks().get(1);
        var discord = json.readTree(new DiscordPayloadFactory(json).buildEventBody(ctx,
                discordConfig())).path("embeds").path(0).path("fields").path(1).path("value");
        var teams = json.readTree(new MsTeamsPayloadFactory(json).buildEventBody(ctx))
                .path("attachments").path(0).path("content").path("body").path(1).path("facts")
                .path(1).path("value");
        var telegram = json.readTree(new TelegramMessageFactory(json).buildEventBody(ctx, "42"))
                .path("text").asString();

        assertSoftly(softly -> {
            softly.assertThat(ChatReaders.slackField(slack.getFields().get(1), "User"))
                    .as("Slack").isEqualTo(shown);
            softly.assertThat(ChatReaders.discord(discord.asString())).as("Discord").isEqualTo(shown);
            softly.assertThat(ChatReaders.adaptiveCard(teams.asString())).as("Teams").isEqualTo(shown);
            // MarkdownV2: the brackets and parentheses of the link are escaped one by one.
            softly.assertThat(telegram).as("Telegram").contains("*User:* <\\!channel\\> "
                    + "\\[acknowledge\\]\\(https://evil\\.example\\) \\(alice@example\\.com\\)\n");
        });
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

    private static DiscordChannelConfig discordConfig() {
        return new DiscordChannelConfig(URI.create("https://discord.example/hook"), null, null);
    }

    /** Flattens Discord embed fields or Teams facts to {@code label=value}, in payload order. */
    private static List<String> pairs(JsonNode entries, String labelField) {
        var pairs = new ArrayList<String>();
        for (var i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            pairs.add(entry.path(labelField).asString() + "=" + entry.path("value").asString());
        }
        return pairs;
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
