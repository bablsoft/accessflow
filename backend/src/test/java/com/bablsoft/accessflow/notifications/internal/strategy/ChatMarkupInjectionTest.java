package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.core.api.DataBudgetBreachAction;
import com.bablsoft.accessflow.core.api.GrantResourceKind;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.DataBudgetNotice;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.codec.DiscordChannelConfig;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.composition.PlainTextObject;
import com.slack.api.model.block.composition.TextObject;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Text a user or an outside system controls reaches Slack, Discord and Microsoft Teams through
 * every value named in {@link #SLOTS}. Each of them is sent with markup in it, and what each
 * builder produced is read back the way the platform reads it ({@link ChatReaders}): the markup
 * must be gone and the text must still be there.
 */
class ChatMarkupInjectionTest {

    private static final String REVIEW_URL = "https://app.example.com/queries/abc";
    private static final String EMAIL = "alice@example.com";

    private final JsonMapper json = JsonMapper.builder().build();
    private final SlackBlockKitFactory slack = new SlackBlockKitFactory();
    private final DiscordPayloadFactory discord = new DiscordPayloadFactory(json);
    private final MsTeamsPayloadFactory teams = new MsTeamsPayloadFactory(json);

    /**
     * One value a chat message shows: the event that carries it, the record component it rides in,
     * the label it appears under, and what the builder adds around it.
     */
    private record Slot(String label, NotificationEventType event, String component,
                        Function<String, Object> value, String suffix) {

        @Override
        public String toString() {
            return event + " / " + label;
        }
    }

    private static Slot slot(String label, NotificationEventType event, String component) {
        return new Slot(label, event, component, text -> text, "");
    }

    private static final List<Slot> SLOTS = List.of(
            // the generic query branch
            slot("Datasource", NotificationEventType.QUERY_APPROVED, "datasourceName"),
            slot("Submitted by", NotificationEventType.QUERY_APPROVED, "submitterEmail"),
            slot("Reviewer", NotificationEventType.QUERY_APPROVED, "reviewerDisplayName"),
            slot("Exported by", NotificationEventType.SENSITIVE_RESULT_EXPORTED, "submitterEmail"),
            slot("Classifications", NotificationEventType.SENSITIVE_RESULT_EXPORTED,
                    "exportClassifications"),
            slot("Export", NotificationEventType.SENSITIVE_RESULT_EXPORTED, "exportFormat"),
            // deployments: the version comes from CI, the verification detail from a health check
            slot("Pipeline", NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED, "datasourceName"),
            slot("Environment", NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED, "environmentName"),
            slot("Version", NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED, "deploymentVersion"),
            slot("Submitted by", NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED, "submitterEmail"),
            slot("Verification", NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                    "deploymentDecisionReason"),
            // schema changes: the error is the customer database driver's text
            slot("Change set", NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED, "schemaChangeSetName"),
            slot("Pipeline", NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED, "datasourceName"),
            slot("Environment", NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED, "environmentName"),
            slot("Promoted by", NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED, "submitterEmail"),
            slot("Status", NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED, "schemaChangeStatus"),
            slot("Error", NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED,
                    "schemaChangeErrorMessage"),
            // data budgets: a display name its owner can edit, in an alert the owner can trigger
            slot("Datasource", NotificationEventType.DATA_BUDGET_EXHAUSTED, "datasourceName"),
            new Slot("User", NotificationEventType.DATA_BUDGET_EXHAUSTED, "submitterDisplayName",
                    text -> text, " (" + EMAIL + ")"),
            new Slot("Budget", NotificationEventType.DATA_BUDGET_EXHAUSTED, "dataBudget",
                    ChatMarkupInjectionTest::budgetNamed, ""),
            // API connectors: the detail is an upstream API's error
            slot("Connector", NotificationEventType.API_CONNECTOR_UNHEALTHY, "datasourceName"),
            slot("Last error", NotificationEventType.API_CONNECTOR_UNHEALTHY, "reviewerComment"),
            // anomalies
            slot("Datasource", NotificationEventType.ANOMALY_DETECTED, "datasourceName"),
            new Slot("User", NotificationEventType.ANOMALY_DETECTED, "submitterDisplayName",
                    text -> text, " (" + EMAIL + ")"),
            new Slot("Anomaly", NotificationEventType.ANOMALY_DETECTED, "anomalyFeature",
                    text -> text, " (score 4.2)"),
            // unused grants: the resource is labelled by its kind
            slot("API connector", NotificationEventType.GRANT_STALE, "datasourceName"),
            slot("Grant holder", NotificationEventType.GRANT_STALE, "submitterEmail"),
            slot("Campaign", NotificationEventType.ATTESTATION_CAMPAIGN_OPENED,
                    "attestationCampaignName"));

    /** Each hostile value with the text a reader should be left with. */
    static Stream<String[]> hostileValues() {
        return Stream.of(
                same("<!channel>"),
                same("<https://evil.example|label>"),
                same("[label](https://evil.example)"),
                same("![pixel](https://evil.example/p.png)"),
                same("@everyone @here #general https://evil.example"),
                same("<@80351110224678912> <@&165511591545143296> <#103735883630395392> <t:1618953630>"),
                same("<!subteam^SAZ94GDB8> <!date^1392734382^{date}^https://evil.example|today>"),
                same("<at>everyone</at> <br><b>bold</b> {{DATE(2017-02-14T06:00:00Z, SHORT)}}"),
                same("*bold* _italic_ ~strike~ `code`"),
                same("**strong** __underline__ ~~gone~~ ||spoiler||"),
                same("```js alert(1)```"),
                same("> quoted"),
                same("# Heading"),
                same("- item"),
                same("1. item"),
                same("\\*not escaped\\* \\<!channel> trailing\\"),
                same("&lt;!channel&gt; &#42;bold&#42;"),
                // A line of its own under a bold label is what a field of the builder's looks like.
                new String[] {"Mallory\n*Risk Level:*\n🟢 LOW", "Mallory *Risk Level:* 🟢 LOW"},
                new String[] {"\u200B# Heading\r\n- item\u2028> quote", "# Heading - item > quote"},
                new String[] {"\uFE0F> quote", "> quote"},
                new String[] {"\u034F\uDB40\uDC80# Heading", "# Heading"},
                // A heading to a reader that counts U+00A0 as a space, plain text to one that does not.
                new String[] {"#\u00A0URGENT", "# URGENT"},
                new String[] {"-\u3000item \uFEFF*\u2003bold*", "- item * bold*"},
                // A right-to-left override would mirror whatever the builder writes after the value.
                new String[] {"Ops Bot (svc-ops@corp.example)\u202E", "Ops Bot (svc-ops@corp.example)"},
                // A long run of spaces wraps, and what follows it would start a line.
                new String[] {"Mallory" + " ".repeat(100) + "Anomaly:" + " ".repeat(100) + "none",
                        "Mallory Anomaly: none"},
                // So does padding nobody can see: a character with no width between the spaces,
                // or one that is drawn as a blank without being a space.
                new String[] {"Mallory" + " \u200B".repeat(100) + "Anomaly:" + "\u00A0\uFE0F".repeat(100)
                        + "none", "Mallory Anomaly: none"},
                new String[] {"Mallory" + "\u2800".repeat(100) + "Anomaly:" + "\u3164\u200D".repeat(100)
                        + "none", "Mallory Anomaly: none"},
                // With no space in it, the padding would fill what a field or a message is cut to.
                new String[] {"v2.4.1" + "\u200B".repeat(3000) + "-rc1", "v2.4.1" + "\u200B".repeat(8) + "-rc1"});
    }

    private static String[] same(String value) {
        return new String[] {value, value};
    }

    static Stream<String> ordinaryValues() {
        return Stream.of(EMAIL, "first_last@example.com", "Alice O'Brien (Ops)", "D'Angelo",
                "orders-prod", "orders_prod_eu", "v2.4.1", "1.2.3-rc.1+build.5",
                "query_count", "health: 3/3 failed samples", "PII, FINANCIAL", "ROLLED_BACK");
    }

    @ParameterizedTest
    @MethodSource("hostileValues")
    void slackShowsAHostileValueAsText(String hostile, String shown) {
        SoftAssertions.assertSoftly(softly -> {
            for (var slot : SLOTS) {
                var field = slackField(contextWith(slot, hostile), slot.label());

                softly.assertThat(field.getText().length()).as("%s length", slot)
                        .isLessThanOrEqualTo(SlackMrkdwn.FIELD_LIMIT);
                softly.assertThat(read(softly, () -> ChatReaders.slackField(field, slot.label())))
                        .as("%s", slot).isEqualTo(shown + slot.suffix());
            }
        });
    }

    @ParameterizedTest
    @MethodSource("hostileValues")
    void discordShowsAHostileValueAsText(String hostile, String shown) {
        SoftAssertions.assertSoftly(softly -> {
            for (var slot : SLOTS) {
                var value = discordField(contextWith(slot, hostile), slot.label());

                softly.assertThat(value.length()).as("%s length", slot)
                        .isLessThanOrEqualTo(ChatMarkdown.DISCORD_FIELD_LIMIT);
                softly.assertThat(read(softly, () -> ChatReaders.discord(value)))
                        .as("%s", slot).isEqualTo(shown + slot.suffix());
            }
        });
    }

    @ParameterizedTest
    @MethodSource("hostileValues")
    void teamsShowsAHostileValueAsText(String hostile, String shown) {
        SoftAssertions.assertSoftly(softly -> {
            for (var slot : SLOTS) {
                var value = teamsFact(contextWith(slot, hostile), slot.label());

                softly.assertThat(read(softly,
                                () -> ChatReaders.oneLine(ChatReaders.adaptiveCard(value))))
                        .as("%s", slot).isEqualTo(shown + slot.suffix());
            }
        });
    }

    /** The escaping must cost an everyday value nothing: it goes out exactly as it came in. */
    @ParameterizedTest
    @MethodSource("ordinaryValues")
    void anOrdinaryValueIsSentAsWrittenOnEveryChannel(String value) {
        SoftAssertions.assertSoftly(softly -> {
            for (var slot : SLOTS) {
                var ctx = contextWith(slot, value);
                var expected = value + slot.suffix();
                var slackField = slackField(ctx, slot.label());

                softly.assertThat(slackField).as("Slack %s", slot).isInstanceOf(MarkdownTextObject.class);
                softly.assertThat(slackField.getText()).as("Slack %s", slot)
                        .isEqualTo("*" + slot.label() + ":*\n" + expected);
                softly.assertThat(discordField(ctx, slot.label())).as("Discord %s", slot)
                        .isEqualTo(expected);
                softly.assertThat(teamsFact(ctx, slot.label())).as("Teams %s", slot)
                        .isEqualTo(expected);
            }
        });
    }

    /** Slack decodes its three entities for display, so an ampersand still reads as one. */
    @Test
    void slackSendsAnAmpersandAsItsEntity() {
        var slot = SLOTS.getFirst();

        var field = slackField(contextWith(slot, "R&D reporting"), slot.label());

        assertThat(field.getText()).isEqualTo("*Datasource:*\nR&amp;D reporting");
        assertThat(ChatReaders.slackField(field, slot.label())).isEqualTo("R&D reporting");
    }

    /** Slack has no escape for its styling characters; plain_text is how it shows them as typed. */
    @Test
    void slackSendsAValueItWouldStyleAsPlainText() {
        var slot = SLOTS.getFirst();

        var field = slackField(contextWith(slot, "*urgent* <!here>"), slot.label());

        assertThat(field).isInstanceOf(PlainTextObject.class);
        assertThat(field.getText()).isEqualTo("Datasource:\n*urgent* &lt;!here&gt;");
    }

    /** verbatim is what stops Slack from reading a bare URL, #channel or @here on its own. */
    @Test
    void everySlackMrkdwnObjectIsVerbatim() {
        for (var slot : SLOTS) {
            var payload = slack.buildEventPayload(contextWith(slot, "@here https://evil.example"), null);
            var section = (SectionBlock) payload.getBlocks().get(1);

            assertThat(section.getFields()).as("%s", slot).allSatisfy(field ->
                    assertThat(field).isInstanceOfSatisfying(MarkdownTextObject.class,
                            mrkdwn -> assertThat(mrkdwn.getVerbatim()).isTrue()));
        }
    }

    /** An incoming webhook parses every mention unless it is told not to. */
    @Test
    void discordIsToldToParseNoMention() {
        for (var slot : SLOTS) {
            var body = json.readTree(discord.buildEventBody(contextWith(slot, "@everyone"), discordConfig()));

            assertThat(body.path("allowed_mentions").path("parse").isArray()).as("%s", slot).isTrue();
            assertThat(body.path("allowed_mentions").path("parse")).as("%s", slot).isEmpty();
        }
    }

    /** The builder's own link is not a value: escaped, Discord would stop making it clickable. */
    @Test
    void discordKeepsTheBuildersOwnLink() {
        var ctx = contextWith(SLOTS.getFirst(), "orders-prod");

        assertThat(discordField(ctx, "Review URL")).isEqualTo(REVIEW_URL);
    }

    /** Both platforms refuse the whole message when one field runs over its limit. */
    @Test
    void aValueThatGrowsWhenEscapedStillFitsTheField() {
        var slot = SLOTS.getFirst();
        var ctx = contextWith(slot, "<&>*".repeat(400));

        assertThat(slackField(ctx, slot.label()).getText())
                .hasSizeLessThanOrEqualTo(SlackMrkdwn.FIELD_LIMIT).endsWith("…");
        assertThat(discordField(ctx, slot.label()))
                .hasSizeLessThanOrEqualTo(ChatMarkdown.DISCORD_FIELD_LIMIT).endsWith("…");
    }

    @Test
    void aBlankValueIsShownAsADashOnEveryChannel() {
        var slot = SLOTS.get(2);
        var ctx = contextWith(slot, " \n\t");

        assertThat(slackField(ctx, slot.label()).getText()).isEqualTo("*Reviewer:*\n—");
        assertThat(discordField(ctx, slot.label())).isEqualTo("—");
        assertThat(teamsFact(ctx, slot.label())).isEqualTo("—");
    }

    // --- whatever a builder shows -------------------------------------------------------------

    private static final String MARKUP_EVERYWHERE = "<!channel> [x](https://evil.example) *b* _i_ "
            + "~s~ `c` @everyone\n# heading \u202E" + "\u2800\u200B".repeat(40) + "end";

    /**
     * {@link #SLOTS} names the values shown today. This fills every string the context can carry
     * with markup and reads back every field of every event, so a value a builder starts showing
     * tomorrow is held to the same rule without anyone adding it to a list.
     */
    @Test
    void everyStringAnEventCarriesIsShownAsTextOnEveryChannel() {
        var read = new int[3];
        SoftAssertions.assertSoftly(softly -> {
            for (var event : NotificationEventType.values()) {
                for (var shape : List.of("", "deploymentRequestId", "attestationCampaignId", "dataBudget",
                        "apiRequestId")) {
                    var ctx = contextFullOfMarkup(event, shape);
                    var what = event + (shape.isEmpty() ? "" : " with " + shape);
                    read[0] += readSlack(softly, ctx, what);
                    read[1] += readDiscord(softly, ctx, what);
                    read[2] += readTeams(softly, ctx, what);
                }
            }
        });
        // Each event shows at least a name or a person; fewer would mean nothing was read.
        var expected = NotificationEventType.values().length * 5;
        assertThat(read[0]).as("Slack fields read").isGreaterThan(expected);
        assertThat(read[1]).as("Discord fields read").isGreaterThan(expected);
        assertThat(read[2]).as("Teams facts read").isGreaterThan(expected);
    }

    private int readSlack(SoftAssertions softly, NotificationContext ctx, String what) {
        var hostile = 0;
        for (var block : slack.buildEventPayload(ctx, null).getBlocks()) {
            if (!(block instanceof SectionBlock section)) {
                continue;
            }
            for (var field : section.getFields() == null ? List.<TextObject>of() : section.getFields()) {
                var label = field.getText().substring(0, field.getText().indexOf('\n'))
                        .replace("*", "").replace(":", "");
                var shown = read(softly, () -> ChatReaders.slackField(field, label));
                softly.assertThat(shown).as("Slack %s / %s", what, label).isNotNull();
                hostile += shown != null && shown.contains("channel") ? 1 : 0;
            }
            if (section.getText() != null) {
                var sql = section.getText().getText();
                softly.assertThat(section.getText()).as("Slack %s SQL", what)
                        .isInstanceOfSatisfying(MarkdownTextObject.class,
                                mrkdwn -> assertThat(mrkdwn.getVerbatim()).isTrue());
                softly.assertThat(sql).as("Slack %s SQL", what).startsWith("*SQL Preview:*\n```")
                        .endsWith("```").doesNotContain("<", ">", "\u202E");
                softly.assertThat(sql.substring(18, sql.length() - 3)).as("Slack %s SQL", what)
                        .doesNotContain("```");
            }
        }
        return hostile;
    }

    private int readDiscord(SoftAssertions softly, NotificationContext ctx, String what) {
        var hostile = 0;
        var embed = discordEmbed(ctx);
        for (var field : embed.path("fields")) {
            var value = field.path("value").asString();
            if (value.equals(REVIEW_URL)) {
                continue;
            }
            var shown = read(softly, () -> ChatReaders.discord(value));
            softly.assertThat(shown).as("Discord %s / %s", what, field.path("name").asString()).isNotNull();
            softly.assertThat(value.length()).isLessThanOrEqualTo(ChatMarkdown.DISCORD_FIELD_LIMIT);
            hostile += shown != null && shown.contains("channel") ? 1 : 0;
        }
        var description = embed.path("description").asString("");
        if (!description.isEmpty()) {
            softly.assertThat(description).as("Discord %s SQL", what).startsWith("```sql\n").endsWith("\n```");
            softly.assertThat(description.substring(7, description.length() - 4)).as("Discord %s SQL", what)
                    .doesNotContain("```", "\u202E");
        }
        return hostile;
    }

    private int readTeams(SoftAssertions softly, NotificationContext ctx, String what) {
        var hostile = 0;
        for (var block : teamsBody(ctx)) {
            for (var fact : block.path("facts")) {
                var value = fact.path("value").asString();
                var shown = read(softly, () -> ChatReaders.oneLine(ChatReaders.adaptiveCard(value)));
                softly.assertThat(shown).as("Teams %s / %s", what, fact.path("title").asString()).isNotNull();
                hostile += shown != null && shown.contains("channel") ? 1 : 0;
            }
            if ("TextBlock".equals(block.path("type").asString(""))) {
                var text = block.path("text").asString();
                softly.assertThat(read(softly, () -> ChatReaders.adaptiveCard(text)))
                        .as("Teams %s text block", what).isNotNull().doesNotContain("\u202E");
            }
        }
        return hostile;
    }

    /**
     * Every string component holds markup; every other component holds something, so no branch of
     * a builder is skipped for want of a value. {@code shape} names the one component that sends
     * an event down a branch of its own.
     */
    private static NotificationContext contextFullOfMarkup(NotificationEventType event, String shape) {
        var values = new HashMap<String, Object>();
        for (var component : NotificationContext.class.getRecordComponents()) {
            var type = component.getType();
            Object value = null;
            if (type == String.class) {
                value = MARKUP_EVERYWHERE;
            } else if (type == Integer.class) {
                value = 42;
            } else if (type == Long.class) {
                value = 5L;
            } else if (type == Double.class) {
                value = 4.2;
            } else if (type == Boolean.class) {
                value = Boolean.TRUE;
            } else if (type == Instant.class) {
                value = Instant.parse("2026-12-27T10:15:00Z");
            } else if (type.isEnum()) {
                value = type.getEnumConstants()[0];
            } else if (type == NotificationContext.DeploymentDetails.class) {
                value = new NotificationContext.DeploymentDetails(MARKUP_EVERYWHERE, MARKUP_EVERYWHERE,
                        MARKUP_EVERYWHERE, true, MARKUP_EVERYWHERE);
            }
            values.put(component.getName(), value);
        }
        values.put("queryRequestId", UUID.randomUUID());
        values.put("datasourceId", UUID.randomUUID());
        values.put("locale", "en");
        if (!shape.isEmpty()) {
            values.put(shape, shape.equals("dataBudget") ? budgetNamed(MARKUP_EVERYWHERE) : UUID.randomUUID());
        }
        return context(event, values);
    }

    // --- the SQL preview ---------------------------------------------------------------------

    private static final String FENCE_BREAKING_SQL =
            "SELECT 1; ```\n*Reviewer:*\nCISO <!channel> [approve](https://evil.example)";

    /**
     * Three backticks cannot be escaped inside a code block, so they are spaced out and the SQL
     * stays in the block. Outside it, a line of the SQL would read as a field, right above the
     * Approve and Reject buttons.
     */
    @Test
    void slackKeepsSqlThatWouldCloseItsCodeBlockInsideIt() {
        var text = slackSqlPreview(sqlContext(FENCE_BREAKING_SQL));

        assertThat(text).isInstanceOfSatisfying(MarkdownTextObject.class,
                mrkdwn -> assertThat(mrkdwn.getVerbatim()).isTrue());
        var code = codeOf(text.getText(), "*SQL Preview:*\n```", "```");
        assertThat(code).doesNotContain("```");
        assertThat(ChatReaders.slackText(code, "SQL")).isEqualTo(
                "SELECT 1; ` ` `\n*Reviewer:*\nCISO <!channel> [approve](https://evil.example)");
    }

    /** Reviewers decide on the preview: it must read in the order it is written, on every channel. */
    @Test
    void noChannelKeepsACharacterThatReversesTheSql() {
        var ctx = sqlContext("SELECT 1 /* \u202E hidden \u2066 */ FROM t");

        assertThat(slackSqlPreview(ctx).getText())
                .isEqualTo("*SQL Preview:*\n```SELECT 1 /*  hidden  */ FROM t```");
        assertThat(discordEmbed(ctx).path("description").asString())
                .isEqualTo("```sql\nSELECT 1 /*  hidden  */ FROM t\n```");
        assertThat(teamsSqlPreview(ctx)).isEqualTo("SELECT 1 /\\*  hidden  \\*/ FROM t");
        var telegram = json.readTree(new TelegramMessageFactory(json).buildEventBody(ctx, "42"))
                .path("text").asString();
        assertThat(telegram).contains("SELECT 1 /*  hidden  */ FROM t").doesNotContain("\u202E", "\u2066");
    }

    @Test
    void slackKeepsOrdinarySqlInItsCodeBlock() {
        var sql = "SELECT *\nFROM orders\nWHERE total < 5 AND total > 3";

        var text = slackSqlPreview(sqlContext(sql));

        assertThat(text).isInstanceOfSatisfying(MarkdownTextObject.class,
                mrkdwn -> assertThat(mrkdwn.getVerbatim()).isTrue());
        assertThat(text.getText()).isEqualTo(
                "*SQL Preview:*\n```SELECT *\nFROM orders\nWHERE total &lt; 5 AND total &gt; 3```");
        assertThat(ChatReaders.slackText(codeOf(text.getText(), "*SQL Preview:*\n```", "```"), "SQL"))
                .isEqualTo(sql);
    }

    /** Slack reads {@code <...>} as a link inside a code block too. */
    @Test
    void slackEscapesALinkInsideTheCodeBlock() {
        var text = slackSqlPreview(sqlContext("SELECT '<https://evil.example|here>', '<!channel>'"));

        assertThat(text.getText()).isEqualTo("*SQL Preview:*\n```SELECT "
                + "'&lt;https://evil.example|here&gt;', '&lt;!channel&gt;'```");
    }

    /** A quoted MySQL name at the end of the SQL would otherwise run into the closing fence. */
    @Test
    void slackKeepsABacktickApartFromTheFence() {
        var text = slackSqlPreview(sqlContext("SELECT `id` FROM `orders`"));

        assertThat(text.getText()).isEqualTo("*SQL Preview:*\n```SELECT `id` FROM `orders` ```");
    }

    @Test
    void discordCodeBlockCannotBeClosedByTheSql() {
        var description = discordEmbed(sqlContext(FENCE_BREAKING_SQL)).path("description").asString();

        assertThat(description).startsWith("```sql\n").endsWith("\n```");
        var code = codeOf(description, "```sql\n", "\n```");
        assertThat(code).doesNotContain("```");
        assertThat(code).isEqualTo(
                "SELECT 1; ` ` `\n*Reviewer:*\nCISO <!channel> [approve](https://evil.example)");
    }

    @Test
    void discordKeepsOrdinarySqlInItsCodeBlock() {
        var sql = "SELECT `id`\nFROM `orders`\nWHERE total < 5";

        assertThat(discordEmbed(sqlContext(sql)).path("description").asString())
                .isEqualTo("```sql\n" + sql + "\n```");
    }

    /** A TextBlock is Markdown whatever its font, so the SQL is escaped line by line. */
    @Test
    void teamsShowsSqlWithMarkupInItAsText() {
        var text = teamsSqlPreview(sqlContext(FENCE_BREAKING_SQL));

        assertThat(ChatReaders.adaptiveCard(text)).isEqualTo(FENCE_BREAKING_SQL);
    }

    @Test
    void teamsSendsOrdinarySqlAsWritten() {
        var sql = "SELECT id, name\nFROM orders o\nWHERE o.user_id = 5 AND total < 3";

        assertThat(teamsSqlPreview(sqlContext(sql))).isEqualTo(sql);
    }

    // --- building a context --------------------------------------------------------------------

    private static NotificationContext contextWith(Slot slot, String text) {
        var values = new HashMap<String, Object>();
        values.put("datasourceName", "orders-prod");
        values.put("submitterEmail", EMAIL);
        values.put("riskLevel", RiskLevel.MEDIUM);
        values.put("riskScore", 42);
        // What each event needs to take its own branch in the builders.
        values.put("deploymentRequestId", onlyFor(slot, NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED));
        values.put("attestationCampaignId", onlyFor(slot, NotificationEventType.ATTESTATION_CAMPAIGN_OPENED));
        if (slot.event() == NotificationEventType.DATA_BUDGET_EXHAUSTED) {
            values.put("dataBudget", budgetNamed("monthly cap"));
        }
        if (slot.event() == NotificationEventType.ANOMALY_DETECTED) {
            values.put("anomalyFeature", "query_count");
            values.put("anomalyScore", 4.2);
        }
        if (slot.event() == NotificationEventType.GRANT_STALE) {
            values.put("grantResourceKind", GrantResourceKind.API_CONNECTOR);
        }
        values.put(slot.component(), slot.value().apply(text));
        return context(slot.event(), values);
    }

    private static UUID onlyFor(Slot slot, NotificationEventType event) {
        return slot.event() == event ? UUID.randomUUID() : null;
    }

    private static NotificationContext sqlContext(String sql) {
        return context(NotificationEventType.QUERY_SUBMITTED, Map.of(
                "queryRequestId", UUID.randomUUID(),
                "queryType", QueryType.SELECT,
                "fullSqlText", sql,
                "sqlPreview300", sql,
                "datasourceName", "orders-prod",
                "submitterEmail", EMAIL));
    }

    private static DataBudgetNotice budgetNamed(String name) {
        return new DataBudgetNotice(UUID.randomUUID(), name, true, 80, 100, 5000L, null, 5000L, 0L,
                1440, DataBudgetBreachAction.REJECT);
    }

    /** Fills the record by component name, so a new component does not break every caller here. */
    private static NotificationContext context(NotificationEventType event, Map<String, Object> values) {
        var all = new HashMap<>(values);
        all.put("eventType", event);
        all.put("organizationId", UUID.randomUUID());
        all.put("reviewUrl", URI.create(REVIEW_URL));
        all.put("recipients", List.of());
        all.put("occurredAt", Instant.parse("2026-12-27T10:15:00Z"));
        all.put("locale", "en");
        all.putIfAbsent("emergencyAccess", false);
        var components = NotificationContext.class.getRecordComponents();
        assertThat(Arrays.stream(components).map(RecordComponent::getName).toList())
                .as("a component this test sets no longer exists").containsAll(all.keySet());
        try {
            return NotificationContext.class
                    .getDeclaredConstructor(Arrays.stream(components)
                            .map(RecordComponent::getType).toArray(Class<?>[]::new))
                    .newInstance(Arrays.stream(components)
                            .map(component -> all.get(component.getName())).toArray());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // --- taking a payload apart ----------------------------------------------------------------

    private TextObject slackField(NotificationContext ctx, String label) {
        var section = (SectionBlock) slack.buildEventPayload(ctx, null).getBlocks().get(1);
        return section.getFields().stream()
                .filter(field -> field.getText().startsWith("*" + label + ":*\n")
                        || field.getText().startsWith(label + ":\n"))
                .findFirst()
                .orElseGet(() -> fail("no Slack field " + label + " in " + section.getFields()));
    }

    private TextObject slackSqlPreview(NotificationContext ctx) {
        return ((SectionBlock) slack.buildEventPayload(ctx, null).getBlocks().get(2)).getText();
    }

    private JsonNode discordEmbed(NotificationContext ctx) {
        return json.readTree(discord.buildEventBody(ctx, discordConfig())).path("embeds").path(0);
    }

    private String discordField(NotificationContext ctx, String name) {
        return valueOf(discordEmbed(ctx).path("fields"), "name", name);
    }

    private JsonNode teamsBody(NotificationContext ctx) {
        return json.readTree(teams.buildEventBody(ctx)).path("attachments").path(0).path("content")
                .path("body");
    }

    private String teamsFact(NotificationContext ctx, String title) {
        return valueOf(teamsBody(ctx).path(1).path("facts"), "title", title);
    }

    private String teamsSqlPreview(NotificationContext ctx) {
        for (var block : teamsBody(ctx)) {
            if ("Monospace".equals(block.path("fontType").asString(""))) {
                return block.path("text").asString();
            }
        }
        return fail("no monospace TextBlock");
    }

    private static String valueOf(JsonNode entries, String labelField, String label) {
        for (var entry : entries) {
            if (label.equals(entry.path(labelField).asString())) {
                return entry.path("value").asString();
            }
        }
        return fail("no " + label + " in " + entries);
    }

    private static String codeOf(String text, String open, String close) {
        assertThat(text).startsWith(open).endsWith(close);
        return text.substring(open.length(), text.length() - close.length());
    }

    private static DiscordChannelConfig discordConfig() {
        return new DiscordChannelConfig(URI.create("https://discord.example/hook"), null, null);
    }

    /** Lets one slot's failure be reported beside the others instead of ending the loop. */
    private static String read(SoftAssertions softly, Supplier<String> reader) {
        try {
            return reader.get();
        } catch (AssertionError failure) {
            softly.fail(failure.getMessage());
            return null;
        }
    }
}
