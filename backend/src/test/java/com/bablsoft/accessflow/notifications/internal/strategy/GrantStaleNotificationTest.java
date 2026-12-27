package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.access.api.GrantUsageRecommendation;
import com.bablsoft.accessflow.core.api.GrantResourceKind;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Covers the #625 GRANT_STALE fan-out sites the compiler cannot: the Thymeleaf template, the four
 * chat bodies (one field set, {@link GrantStaleText}, so each is held to the same lines), and the
 * two trigger registries whose {@code default} branches would otherwise let the event page an
 * on-call engineer or open a ticket without anyone noticing.
 */
class GrantStaleNotificationTest {

    private static final String REPORT_URL = "https://app.example.com/admin/over-provisioned-access";

    private final JsonMapper json = JsonMapper.builder().build();

    /** A stale datasource grant as {@code NotificationContextBuilder.buildGrantStale} shapes it. */
    static NotificationContext staleGrantCtx() {
        return grantCtx(GrantResourceKind.DATASOURCE, "analytics-prod", 94L,
                GrantUsageRecommendation.STALE, URI.create(REPORT_URL));
    }

    private static NotificationContext grantCtx(GrantResourceKind kind, String resourceName,
                                                Long daysSinceLastUse,
                                                GrantUsageRecommendation recommendation,
                                                URI reviewUrl) {
        return new NotificationContext(
                NotificationEventType.GRANT_STALE,
                UUID.randomUUID(),
                null, null, null, null, null, null, null, null,
                UUID.randomUUID(),
                resourceName,
                UUID.randomUUID(),
                "dev@example.com",
                null,
                null, null, null, null,
                reviewUrl,
                List.of(new RecipientView(UUID.randomUUID(), "admin@example.com", "Admin")),
                Instant.parse("2026-08-12T09:00:00Z"),
                "en",
                null,
                null, null, null, null, null, null, null,
                null, null, null, null,
                null, null, null,
                kind,
                daysSinceLastUse,
                recommendation);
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

    private static Context context(Long daysSinceLastUse) {
        var ctx = new Context(Locale.ENGLISH);
        ctx.setVariable("submitterEmail", "dev@example.com");
        ctx.setVariable("datasourceName", "analytics-prod");
        ctx.setVariable("grantResourceKind", "DATASOURCE");
        ctx.setVariable("grantDaysSinceLastUse", daysSinceLastUse);
        ctx.setVariable("grantRecommendation", "STALE");
        ctx.setVariable("reviewUrl", "https://app.example.com/admin/over-provisioned-access");
        return ctx;
    }

    @Test
    void templateRendersTheGrantHolderResourceAndIdleDays() {
        var html = buildEngine().process("email/grant-stale", context(94L));

        assertThat(html)
                .contains("An access grant looks unused")
                .contains("dev@example.com")
                .contains("analytics-prod")
                .contains("Datasource")
                .doesNotContain("DATASOURCE")
                .contains("Days since last use:")
                .contains("94")
                .contains("Stale")
                .doesNotContain(">STALE<")
                .contains("https://app.example.com/admin/over-provisioned-access");
    }

    /**
     * "Never used" must read as a sentence, not as "0 days" — a zero would be indistinguishable from
     * "used today", which is the opposite conclusion.
     */
    @Test
    void templateRendersNeverUsedAsASentenceNotZeroDays() {
        var html = buildEngine().process("email/grant-stale", context(null));

        assertThat(html)
                .contains("This grant has never been used.")
                .doesNotContain("Days since last use:");
    }

    @Test
    void templateRendersInEveryShippedLocale() {
        var engine = buildEngine();
        for (var locale : new String[]{"de", "es", "fr", "hy", "ko", "ru", "zh-CN"}) {
            var ctx = context(31L);
            var localised = new Context(Locale.forLanguageTag(locale));
            ctx.getVariableNames().forEach(n -> localised.setVariable(n, ctx.getVariable(n)));
            var html = engine.process("email/grant-stale", localised);
            assertThat(html)
                    .as("locale %s renders without an unresolved message key", locale)
                    .doesNotContain("??notification.email.grant_stale");
        }
    }

    @Test
    void slackNamesTheResourceTheGrantHolderAndTheFinding() {
        var payload = new SlackBlockKitFactory().buildEventPayload(staleGrantCtx(), null);

        assertThat(payload.getText()).isEqualTo("🧹 Unused Access Grant");
        assertThat(slackFields(payload)).containsExactly("*Datasource:*\nanalytics-prod",
                "*Grant holder:*\ndev@example.com", "*Last used:*\n94 days ago",
                "*Recommendation:*\nStale");
        var button = (ButtonElement) ((ActionsBlock) payload.getBlocks().get(2)).getElements().get(0);
        assertThat(button.getUrl()).isEqualTo(REPORT_URL);
    }

    @Test
    void discordNamesTheResourceTheGrantHolderAndTheFinding() {
        var embed = discordEmbed(staleGrantCtx());

        assertThat(embed.path("title").asString()).isEqualTo("🧹 Unused Access Grant");
        assertThat(pairs(embed.path("fields"), "name")).containsExactly(
                "Datasource=analytics-prod", "Grant holder=dev@example.com",
                "Last used=94 days ago", "Recommendation=Stale", "Review URL=" + REPORT_URL);
        assertThat(embed.path("url").asString()).isEqualTo(REPORT_URL);
    }

    @Test
    void teamsNamesTheResourceTheGrantHolderAndTheFinding() {
        var card = teamsCard(staleGrantCtx());

        assertThat(card.path("body").path(0).path("text").asString())
                .isEqualTo("🧹 Unused Access Grant");
        assertThat(pairs(card.path("body").path(1).path("facts"), "title")).containsExactly(
                "Datasource=analytics-prod", "Grant holder=dev@example.com",
                "Last used=94 days ago", "Recommendation=Stale");
        assertThat(card.path("actions").path(0).path("title").asString())
                .isEqualTo("View in AccessFlow");
        assertThat(card.path("actions").path(0).path("url").asString()).isEqualTo(REPORT_URL);
    }

    /**
     * Telegram refuses a MarkdownV2 message with an unescaped {@code -} or {@code .}, and one
     * backslash too many turns the link into text, so the message is held to what is sent.
     */
    @Test
    void telegramNamesTheResourceTheGrantHolderAndTheFinding() {
        assertThat(telegramText(staleGrantCtx())).isEqualTo("*🧹 Unused Access Grant*\n\n"
                + "*Datasource:* analytics\\-prod\n*Grant holder:* dev@example\\.com\n"
                + "*Last used:* 94 days ago\n*Recommendation:* Stale\n"
                + "\n[View in AccessFlow](" + REPORT_URL + ")");
    }

    /**
     * Never used is a null day count. It must read as that on every channel, and not as a number
     * of days: zero would be the opposite conclusion.
     */
    @Test
    void everyChatChannelSaysThatAGrantWasNeverUsed() {
        var ctx = grantCtx(GrantResourceKind.DATASOURCE, "analytics-prod", null,
                GrantUsageRecommendation.NEVER_USED, URI.create(REPORT_URL));

        assertThat(chatLines(ctx)).allSatisfy((channel, lines) -> assertThat(lines).as(channel)
                .containsExactly("Datasource=analytics-prod", "Grant holder=dev@example.com",
                        "Last used=Never used", "Recommendation=Never used"));
    }

    /** The granted resource rides in the datasource fields even when it is an API connector. */
    @Test
    void everyChatChannelLabelsAnApiConnectorGrantAsOne() {
        var ctx = grantCtx(GrantResourceKind.API_CONNECTOR, "billing", 31L,
                GrantUsageRecommendation.STALE, URI.create(REPORT_URL));

        assertThat(chatLines(ctx)).allSatisfy((channel, lines) -> assertThat(lines).as(channel)
                .containsExactly("API connector=billing", "Grant holder=dev@example.com",
                        "Last used=31 days ago", "Recommendation=Stale"));
    }

    /** {@code buildGrantStale} always sets the link; without one the fields still render. */
    @Test
    void chatChannelsKeepTheirFieldsWithoutAReviewUrl() {
        var ctx = grantCtx(GrantResourceKind.DATASOURCE, "analytics-prod", 94L,
                GrantUsageRecommendation.STALE, null);

        assertThat(chatLines(ctx)).allSatisfy((channel, lines) -> assertThat(lines).as(channel)
                .containsExactly("Datasource=analytics-prod", "Grant holder=dev@example.com",
                        "Last used=94 days ago", "Recommendation=Stale"));
        assertThat(new SlackBlockKitFactory().buildEventPayload(ctx, null).getBlocks())
                .as("Slack blocks: header and summary, no button").hasSize(2);
        var embed = discordEmbed(ctx);
        assertThat(pairs(embed.path("fields"), "name")).as("Discord").hasSize(4);
        assertThat(embed.has("url")).as("Discord embed link").isFalse();
        assertThat(teamsCard(ctx).has("actions")).as("Teams action").isFalse();
        assertThat(telegramText(ctx)).as("Telegram").endsWith("*Recommendation:* Stale\n");
    }

    /** A stale grant is a hygiene finding, not an outage — it must never page an on-call engineer. */
    @Test
    void neverPages() {
        assertThat(PagerDutyTrigger.forEvent(NotificationEventType.GRANT_STALE)).isEmpty();
    }

    /** Nor open a ticket: nothing is broken and nothing needs a work item. */
    @Test
    void neverOpensATicket() {
        assertThat(TicketingTrigger.forEvent(NotificationEventType.GRANT_STALE)).isEmpty();
    }

    @Test
    void routesToItsOwnEmailTemplate() {
        assertThat(EmailNotificationStrategy.hasTemplateFor(NotificationEventType.GRANT_STALE))
                .isTrue();
    }

    /**
     * The lines each chat channel renders, as {@code label=value} in message order and without the
     * link, so one expectation can be held against all four.
     */
    private Map<String, List<String>> chatLines(NotificationContext ctx) {
        var lines = new LinkedHashMap<String, List<String>>();
        lines.put("Slack", slackFields(new SlackBlockKitFactory().buildEventPayload(ctx, null))
                .stream().map(field -> field.replaceFirst("^\\*(.+?):\\*\n", "$1=")).toList());
        lines.put("Discord", pairs(discordEmbed(ctx).path("fields"), "name").stream()
                .filter(field -> !field.startsWith("Review URL=")).toList());
        lines.put("Teams", pairs(teamsCard(ctx).path("body").path(1).path("facts"), "title"));
        lines.put("Telegram", telegramText(ctx).replace("\\", "").lines()
                .filter(line -> line.matches("\\*.+?:\\* .*"))
                .map(line -> line.replaceFirst("^\\*(.+?):\\* ", "$1=")).toList());
        return lines;
    }

    private static List<String> slackFields(Payload payload) {
        return ((SectionBlock) payload.getBlocks().get(1)).getFields().stream()
                .map(field -> ((MarkdownTextObject) field).getText())
                .toList();
    }

    private JsonNode discordEmbed(NotificationContext ctx) {
        return json.readTree(new DiscordPayloadFactory(json).buildEventBody(ctx, discordConfig()))
                .path("embeds").path(0);
    }

    private JsonNode teamsCard(NotificationContext ctx) {
        return json.readTree(new MsTeamsPayloadFactory(json).buildEventBody(ctx))
                .path("attachments").path(0).path("content");
    }

    private String telegramText(NotificationContext ctx) {
        return json.readTree(new TelegramMessageFactory(json).buildEventBody(ctx, "42"))
                .path("text").asString();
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
}
