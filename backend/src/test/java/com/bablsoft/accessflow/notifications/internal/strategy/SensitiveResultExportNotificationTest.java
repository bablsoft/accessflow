package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.RecipientView;
import com.bablsoft.accessflow.notifications.internal.codec.DiscordChannelConfig;
import com.bablsoft.accessflow.notifications.internal.codec.PagerDutyTrigger;
import com.bablsoft.accessflow.notifications.internal.codec.TicketingTrigger;
import com.slack.api.model.block.ActionsBlock;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.element.ButtonElement;
import com.slack.api.webhook.Payload;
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
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * Covers the #626 SENSITIVE_RESULT_EXPORTED fan-out sites the compiler cannot: the Thymeleaf
 * template, the chat-factory bodies (the classification/format fields ride on {@code default}-free
 * title switches but field assembly is runtime-only, and the person line must name an exporter,
 * not a submitter), and the two trigger registries whose {@code default} branches would otherwise
 * let the event page an on-call engineer or open a ticket without anyone noticing.
 */
class SensitiveResultExportNotificationTest {

    private static final String QUERY_URL = "https://app.example.com/queries/abc";

    private final JsonMapper json = JsonMapper.builder().build();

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

    private static Context templateContext(String trigger) {
        var ctx = new Context(Locale.ENGLISH);
        ctx.setVariable("submitterEmail", "analyst@example.com");
        ctx.setVariable("datasourceName", "analytics-prod");
        ctx.setVariable("exportClassifications", "PCI, PHI");
        ctx.setVariable("exportFormat", "CSV");
        ctx.setVariable("exportTrigger", trigger);
        ctx.setVariable("executionRowsAffected", 128L);
        ctx.setVariable("reviewUrl", "https://app.example.com/queries/abc");
        return ctx;
    }

    private static NotificationContext eventContext() {
        return eventContext("endpoint");
    }

    private static NotificationContext eventContext(String trigger) {
        return new NotificationContext(
                NotificationEventType.SENSITIVE_RESULT_EXPORTED,
                UUID.randomUUID(),
                UUID.randomUUID(),
                null, null, null, null, null, null, null,
                UUID.randomUUID(),
                "analytics-prod",
                UUID.randomUUID(),
                "analyst@example.com",
                null,
                null, null, null, null,
                URI.create(QUERY_URL),
                List.of(new RecipientView(UUID.randomUUID(), "admin@example.com", "Admin")),
                Instant.now(),
                "en",
                null,
                null, null, null, null, null, null, null,
                null, null, null, null,
                null, 128L, null,
                null, null, null,
                "CSV",
                "PCI, PHI",
                trigger);
    }

    @Test
    void templateRendersExporterDatasourceClassificationsAndFormat() {
        var html = buildEngine().process("email/sensitive-result-exported",
                templateContext("endpoint"));

        assertThat(html)
                .contains("Classified query results were exported")
                .contains("analyst@example.com")
                .contains("analytics-prod")
                .contains("PCI, PHI")
                .contains("CSV")
                .contains("128")
                .doesNotContain("recurring-execution email")
                .contains("https://app.example.com/queries/abc");
    }

    @Test
    void templateNamesTheEmailAttachmentTriggerWhenApplicable() {
        var html = buildEngine().process("email/sensitive-result-exported",
                templateContext("email_attachment"));

        assertThat(html).contains("recurring-execution email");
    }

    @Test
    void templateRendersInEveryShippedLocale() {
        var engine = buildEngine();
        for (var locale : new String[]{"de", "es", "fr", "hy", "ko", "ru", "zh-CN"}) {
            var ctx = templateContext("endpoint");
            var localised = new Context(Locale.forLanguageTag(locale));
            ctx.getVariableNames().forEach(n -> localised.setVariable(n, ctx.getVariable(n)));
            var html = engine.process("email/sensitive-result-exported", localised);
            assertThat(html)
                    .as("locale %s renders without an unresolved message key", locale)
                    .doesNotContain("??notification.email.sensitive_result_exported");
        }
    }

    /**
     * The exporter may not be the query's submitter, so every channel names them as the exporter.
     * The classification list and the format / row-count summary are the lines #626 added.
     */
    @Test
    void slackNamesTheExporterTheClassificationsAndTheExport() {
        var payload = new SlackBlockKitFactory().buildEventPayload(eventContext(), null);

        assertThat(payload.getText()).isEqualTo("📤 Sensitive Data Exported");
        assertThat(slackFields(payload))
                .containsExactly("*Datasource:*\nanalytics-prod",
                        "*Exported by:*\nanalyst@example.com", "*Classifications:*\nPCI, PHI",
                        "*Export:*\nCSV · 128 rows");
        var button = (ButtonElement) ((ActionsBlock) payload.getBlocks().get(2)).getElements().get(0);
        assertThat(button.getUrl()).isEqualTo(QUERY_URL);
    }

    @Test
    void discordNamesTheExporterTheClassificationsAndTheExport() {
        var embed = discordEmbed(eventContext());

        assertThat(embed.path("title").asString()).isEqualTo("📤 Sensitive Data Exported");
        assertThat(pairs(embed.path("fields"), "name")).containsExactly(
                "Datasource=analytics-prod", "Exported by=analyst@example.com",
                "Classifications=PCI, PHI", "Export=CSV · 128 rows", "Review URL=" + QUERY_URL);
        assertThat(embed.path("url").asString()).isEqualTo(QUERY_URL);
    }

    @Test
    void teamsNamesTheExporterTheClassificationsAndTheExport() {
        var card = teamsCard(eventContext());

        assertThat(card.path("body").path(0).path("text").asString())
                .isEqualTo("📤 Sensitive Data Exported");
        assertThat(pairs(card.path("body").path(1).path("facts"), "title")).containsExactly(
                "Datasource=analytics-prod", "Exported by=analyst@example.com",
                "Classifications=PCI, PHI", "Export=CSV · 128 rows");
        assertThat(card.path("actions").path(0).path("title").asString())
                .isEqualTo("View in AccessFlow");
        assertThat(card.path("actions").path(0).path("url").asString()).isEqualTo(QUERY_URL);
    }

    /**
     * Telegram separates the format from the row count with a hyphen. It refuses a MarkdownV2
     * message with an unescaped {@code -} or {@code .}, and one backslash too many turns the link
     * into text, so the message is held to what is sent.
     */
    @Test
    void telegramNamesTheExporterTheClassificationsAndTheExport() {
        assertThat(telegramText(eventContext())).isEqualTo("*📤 Sensitive Data Exported*\n\n"
                + "*Datasource:* analytics\\-prod\n*Exported by:* analyst@example\\.com\n"
                + "*Classifications:* PCI, PHI\n*Export:* CSV \\- 128 rows\n"
                + "\n[View in AccessFlow](" + QUERY_URL + ")");
    }

    /**
     * A mailed attachment was downloaded by nobody: the person under "Exported by" is the mail's
     * recipient. Every channel says so in a fifth line, after the lines it shows for any export.
     */
    @Test
    void everyChatChannelSaysWhenTheResultLeftAsAnEmailAttachment() {
        var ctx = eventContext("email_attachment");
        var slack = slackFields(new SlackBlockKitFactory().buildEventPayload(ctx, null));

        assertSoftly(softly -> {
            softly.assertThat(slack).as("Slack").containsExactly("*Datasource:*\nanalytics-prod",
                    "*Exported by:*\nanalyst@example.com", "*Classifications:*\nPCI, PHI",
                    "*Export:*\nCSV · 128 rows",
                    "*Delivered as:*\nResults attachment on a recurring-execution email");
            softly.assertThat(pairs(discordEmbed(ctx).path("fields"), "name")).as("Discord")
                    .containsExactly("Datasource=analytics-prod", "Exported by=analyst@example.com",
                            "Classifications=PCI, PHI", "Export=CSV · 128 rows",
                            "Delivered as=Results attachment on a recurring-execution email",
                            "Review URL=" + QUERY_URL);
            softly.assertThat(pairs(teamsCard(ctx).path("body").path(1).path("facts"), "title"))
                    .as("Teams")
                    .containsExactly("Datasource=analytics-prod", "Exported by=analyst@example.com",
                            "Classifications=PCI, PHI", "Export=CSV · 128 rows",
                            "Delivered as=Results attachment on a recurring-execution email");
            softly.assertThat(telegramText(ctx)).as("Telegram")
                    .isEqualTo("*📤 Sensitive Data Exported*\n\n"
                            + "*Datasource:* analytics\\-prod\n"
                            + "*Exported by:* analyst@example\\.com\n"
                            + "*Classifications:* PCI, PHI\n*Export:* CSV \\- 128 rows\n"
                            + "*Delivered as:* Results attachment on a recurring\\-execution email\n"
                            + "\n[View in AccessFlow](" + QUERY_URL + ")");
        });
    }

    /** A policy-permitted export is oversight, not an outage — it must never page on-call. */
    @Test
    void neverPages() {
        assertThat(PagerDutyTrigger.forEvent(NotificationEventType.SENSITIVE_RESULT_EXPORTED))
                .isEmpty();
    }

    /** Nor open a ticket: the export was allowed; the audit row is the system of record. */
    @Test
    void neverOpensATicket() {
        assertThat(TicketingTrigger.forEvent(NotificationEventType.SENSITIVE_RESULT_EXPORTED))
                .isEmpty();
    }

    @Test
    void routesToItsOwnEmailTemplate() {
        assertThat(EmailNotificationStrategy
                .hasTemplateFor(NotificationEventType.SENSITIVE_RESULT_EXPORTED))
                .isTrue();
    }

    private static List<String> slackFields(Payload payload) {
        return ((SectionBlock) payload.getBlocks().get(1)).getFields().stream()
                .map(field -> ((MarkdownTextObject) field).getText())
                .toList();
    }

    private JsonNode discordEmbed(NotificationContext ctx) {
        return json.readTree(new DiscordPayloadFactory(json).buildEventBody(ctx,
                new DiscordChannelConfig(URI.create("https://discord.com/api/webhooks/x"), null,
                        null))).path("embeds").path(0);
    }

    private JsonNode teamsCard(NotificationContext ctx) {
        return json.readTree(new MsTeamsPayloadFactory(json).buildEventBody(ctx))
                .path("attachments").path(0).path("content");
    }

    private String telegramText(NotificationContext ctx) {
        return json.readTree(new TelegramMessageFactory(json).buildEventBody(ctx, "chat-1"))
                .path("text").asString();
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
}
