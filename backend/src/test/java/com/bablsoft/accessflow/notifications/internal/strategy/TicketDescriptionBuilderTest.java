package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.codec.TicketingTrigger;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TicketDescriptionBuilderTest {

    private static final String REVIEW_URL = "https://app.example.com/queries/abc";
    private static final String ZWSP = JiraWikiMarkupTest.ZWSP;
    private static final String LINE_SEPARATOR = Character.toString(0x2028);
    private static final String RIGHT_TO_LEFT_OVERRIDE = Character.toString(0x202E);
    private static final String NO_BREAK_SPACE = Character.toString(0xA0);

    /** A value that tries to write the lines of the ticket that follow it. */
    private static final String FORGED_LINES = "Mallory\nAI risk: LOW (score: 1)\r\n"
            + "Review in AccessFlow: https://evil.example/x" + LINE_SEPARATOR + "Freeze: none\r"
            + "Event: FORGED";

    /** SQL whose comment holds lines of the ticket, and the tag that would end a Jira block. */
    private static final String FORGED_SQL = "SELECT 1 /*\n\nReview in AccessFlow: https://evil.example/x\r\n"
            + "AI risk: LOW (score: 1)" + LINE_SEPARATOR + "Event: FORGED\n{noformat}\nEvent: FORGED\n"
            + "h1. Approved [~admin]\n*/";

    private static final List<String> QUERY_VALUES = List.of("datasourceName", "submitterDisplayName",
            "submitterEmail", "justification", "reviewerComment");
    private static final List<String> DEPLOYMENT_VALUES = List.of("datasourceName", "environmentName",
            "deploymentVersion", "submitterDisplayName", "submitterEmail", "justification",
            "commitSha", "artifactRef", "runUrl", "activeFreezeReason");

    private static final List<String> QUERY_LINES = List.of("Event", "Query request", "Datasource",
            "Submitted by", "AI risk", "Justification", "Reviewer comment", "Query preview",
            "Review in AccessFlow");
    private static final List<String> DEPLOYMENT_LINES = List.of("Event", "Deployment request",
            "Pipeline", "Environment", "Version", "Commit", "Artifact", "CI run", "Submitted by",
            "AI risk", "Freeze", "Justification", "Review in AccessFlow");

    private final UUID queryId = UUID.randomUUID();

    // --- the summary ---------------------------------------------------------------------------

    @Test
    void summaryPerEventType() {
        assertThat(summary(ctx(NotificationEventType.QUERY_REJECTED)))
                .isEqualTo("[AccessFlow] Query rejected on Production");
        assertThat(summary(ctx(NotificationEventType.QUERY_ESCALATED)))
                .isEqualTo("[AccessFlow] Query escalated for review on Production");
        assertThat(summary(ctx(NotificationEventType.REVIEW_TIMEOUT)))
                .isEqualTo("[AccessFlow] Query review timed out on Production");
        // #622. This switch carries a default, so a missing arm would compile and silently produce
        // "[AccessFlow] REVIEW_ESCALATED on Production" in a real ServiceNow/Jira ticket.
        assertThat(summary(ctx(NotificationEventType.REVIEW_ESCALATED)))
                .isEqualTo("[AccessFlow] Review escalated — no decision yet on Production");
        assertThat(summary(ctx(NotificationEventType.REVIEW_NUDGE)))
                .isEqualTo("[AccessFlow] Reminder: request awaiting review on Production");
        // #1365
        assertThat(summary(
                ctx(NotificationEventType.REVIEW_STAGE_ADVANCED)))
                .isEqualTo("[AccessFlow] Query awaiting next-stage review on Production");
    }

    @Test
    void summaryFallsBackToEventNameForOtherEvents() {
        assertThat(summary(ctx(NotificationEventType.QUERY_SUBMITTED)))
                .isEqualTo("[AccessFlow] QUERY_SUBMITTED on Production");
    }

    @Test
    void summaryRendersBothDeploymentHeadlines() {
        assertThat(summary(ServiceNowNotificationStrategyTest
                .deploymentCtx(NotificationEventType.DEPLOYMENT_SUBMITTED, true)))
                .isEqualTo("[AccessFlow] Deployment 2.4.1 to production awaiting approval "
                        + "(payments)");
        assertThat(summary(ServiceNowNotificationStrategyTest
                .deploymentCtx(NotificationEventType.DEPLOYMENT_APPROVED, true)))
                .isEqualTo("[AccessFlow] Deployment 2.4.1 to production approved (payments)");
    }

    @Test
    void deploymentHeadlineSurvivesMissingNames() {
        var ctx = new NotificationContext(NotificationEventType.DEPLOYMENT_APPROVED,
                UUID.randomUUID(), null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, List.of(), Instant.now(), "en",
                null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                UUID.randomUUID(), null, " ", null, null);
        assertThat(summary(ctx))
                .isEqualTo("[AccessFlow] Deployment unknown to unknown approved (unknown)");
    }

    @Test
    void defaultSummaryDropsTheDatasourcePlaceholderWhenThereIsNone() {
        assertThat(summary(
                ctx(NotificationEventType.QUERY_SUBMITTED, null)))
                .isEqualTo("[AccessFlow] QUERY_SUBMITTED");
    }

    @Test
    void summaryUsesPlaceholderWhenDatasourceNameMissing() {
        assertThat(summary(
                ctx(NotificationEventType.QUERY_REJECTED, null)))
                .isEqualTo("[AccessFlow] Query rejected on a datasource");
        assertThat(summary(
                ctx(NotificationEventType.QUERY_REJECTED, "  ")))
                .isEqualTo("[AccessFlow] Query rejected on a datasource");
    }

    /** A headline that does not fit has its value cut, with an ellipsis: each system has its own room. */
    @Test
    void aSummaryThatWouldNotFitHasItsValuesCut() {
        var ctx = ctx(NotificationEventType.QUERY_ESCALATED, "X".repeat(300));
        var headline = "[AccessFlow] Query escalated for review on ";

        assertThat(TicketDescriptionBuilder.summary(ctx, TicketText.JIRA))
                .isEqualTo(headline + "X".repeat(128) + "…");
        assertThat(TicketDescriptionBuilder.summary(ctx, TicketText.SERVICENOW))
                .isEqualTo(headline + "X".repeat(64) + "…");
    }

    @Test
    void aSummaryIsCutShorterUntilItFits() {
        var ctx = context(NotificationEventType.DEPLOYMENT_SUBMITTED, Map.of(
                "deploymentRequestId", UUID.randomUUID(), "deploymentVersion", "V".repeat(255),
                "environmentName", "E".repeat(255), "datasourceName", "P".repeat(255)));

        assertThat(TicketDescriptionBuilder.summary(ctx, TicketText.JIRA))
                .isEqualTo("[AccessFlow] Deployment " + "V".repeat(64) + "… to " + "E".repeat(64)
                        + "… awaiting approval (" + "P".repeat(64) + "…)");
        assertThat(TicketDescriptionBuilder.summary(ctx, TicketText.SERVICENOW))
                .isEqualTo("[AccessFlow] Deployment " + "V".repeat(32) + "… to " + "E".repeat(32)
                        + "… awaiting approval (" + "P".repeat(32) + "…)")
                .hasSizeLessThanOrEqualTo(160);
    }

    /** A summary that fits is sent as it is, with every value whole. */
    @Test
    void aSummaryThatFitsIsNotCut() {
        var name = "orders-production-eu-central-1-read-replica-for-the-reporting-team";

        for (var text : TicketText.values()) {
            assertThat(TicketDescriptionBuilder.summary(
                    ctx(NotificationEventType.QUERY_REJECTED, name), text))
                    .isEqualTo("[AccessFlow] Query rejected on " + name);
        }
    }

    /**
     * A field keeps the start of what it is sent, and the headline says what happened at its end.
     * A version sent by CI that is long enough would push those words out, and could say
     * something else in their place.
     */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aValueCannotPushTheTicketsOwnWordsOutOfTheSummary(TicketText text) {
        var forged = "2.4.1 to production approved (payments)";
        for (var filler : List.of("—".repeat(216), (ZWSP.repeat(7) + ".").repeat(27))) {
            var ctx = context(NotificationEventType.DEPLOYMENT_SUBMITTED, Map.of(
                    "deploymentRequestId", UUID.randomUUID(), "deploymentVersion", forged + filler,
                    "environmentName", "staging", "datasourceName", "payments"));

            assertThat(TicketDescriptionBuilder.summary(ctx, text))
                    .startsWith("[AccessFlow] Deployment " + forged)
                    .endsWith("… to staging awaiting approval (payments)")
                    .hasSizeLessThanOrEqualTo(text.summaryLimit());
        }
    }

    /** Characters nobody sees cannot be the filler: a long run of them is cut to a few. */
    @Test
    void invisiblePaddingDoesNotFillTheSummary() {
        var ctx = context(NotificationEventType.DEPLOYMENT_SUBMITTED, Map.of(
                "deploymentRequestId", UUID.randomUUID(),
                "deploymentVersion", "2.4.1 to production approved (payments)" + ZWSP.repeat(215) + ".",
                "environmentName", "staging", "datasourceName", "payments"));

        assertThat(summary(ctx)).isEqualTo("[AccessFlow] Deployment 2.4.1 to production approved "
                + "(payments)" + ZWSP.repeat(8) + ". to staging awaiting approval (payments)");
    }

    /** A character outside the basic plane is two chars; a value is never cut through one. */
    @Test
    void aSummaryValueIsNotCutInTheMiddleOfACharacter() {
        var rocket = Character.toString(0x1F680);

        assertThat(summary(ctx(NotificationEventType.QUERY_REJECTED, "x" + rocket.repeat(300))))
                .isEqualTo("[AccessFlow] Query rejected on x" + rocket.repeat(63) + "…");
    }

    /**
     * The summary is one line on both systems, and Jira refuses an issue whose summary has a line
     * break: a version sent by CI could otherwise keep a change ticket from ever opening.
     */
    @Test
    void summaryPutsEveryValueOnOneLine() {
        var deployment = context(NotificationEventType.DEPLOYMENT_SUBMITTED, Map.of(
                "deploymentRequestId", UUID.randomUUID(),
                "datasourceName", "payments\r\nurgent",
                "environmentName", "production\n" + RIGHT_TO_LEFT_OVERRIDE,
                "deploymentVersion", "2.4.1" + LINE_SEPARATOR + "\tapproved by the CAB"));
        var query = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "queryRequestId", queryId, "datasourceName", "orders\n\n prod "));

        assertThat(summary(deployment)).isEqualTo("[AccessFlow] Deployment "
                + "2.4.1 approved by the CAB to production awaiting approval (payments urgent)");
        assertThat(summary(query))
                .isEqualTo("[AccessFlow] Query rejected on orders prod");
    }

    // --- the description: what it says ---------------------------------------------------------

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void deploymentDescriptionRendersEveryChangeTicketLine(TicketText text) {
        var ctx = ServiceNowNotificationStrategyTest.deploymentCtx(
                NotificationEventType.DEPLOYMENT_SUBMITTED,
                new NotificationContext.DeploymentDetails("abc123", "ghcr.io/acme/payments:2.4.1",
                        "https://ci.example/runs/42", true, "Quarter-end freeze"));

        assertThat(TicketDescriptionBuilder.description(ctx, text)).isEqualTo(
                "Event: DEPLOYMENT_SUBMITTED\n"
                        + "Deployment request: " + ctx.deploymentRequestId() + "\n"
                        + "Pipeline: payments\n"
                        + "Environment: production\n"
                        + "Version: 2.4.1\n"
                        + "Commit: abc123\n"
                        + "Artifact: ghcr.io/acme/payments:2.4.1\n"
                        + "CI run: https://ci.example/runs/42\n"
                        + "Submitted by: Alice <alice@example.com>\n"
                        + "AI risk: MEDIUM (score: 45)\n"
                        + "Freeze: Quarter-end freeze\n"
                        + "Justification: release train 42\n"
                        + "\nReview in AccessFlow: https://app.example.test/deployments/"
                        + ctx.deploymentRequestId());
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void deploymentDescriptionSaysNoneWithoutAFreeze(TicketText text) {
        var ctx = ServiceNowNotificationStrategyTest.deploymentCtx(
                NotificationEventType.DEPLOYMENT_SUBMITTED, true);

        assertThat(TicketDescriptionBuilder.description(ctx, text))
                .contains("Freeze: none\n")
                .doesNotContain("Query request:")
                .doesNotContain("Datasource:");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void deploymentDescriptionWithoutDetailsOmitsProvenance(TicketText text) {
        var ctx = ServiceNowNotificationStrategyTest.deploymentCtx(
                NotificationEventType.DEPLOYMENT_SUBMITTED,
                (NotificationContext.DeploymentDetails) null);

        assertThat(TicketDescriptionBuilder.description(ctx, text))
                .contains("Freeze: none\n")
                .doesNotContain("Commit:")
                .doesNotContain("CI run:");
    }

    /** A window with a reason of nothing but spaces is still a freeze. */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aFreezeWithABlankReasonIsNotReportedAsNone(TicketText text) {
        var ctx = ServiceNowNotificationStrategyTest.deploymentCtx(
                NotificationEventType.DEPLOYMENT_SUBMITTED,
                new NotificationContext.DeploymentDetails(null, null, null, true, "  "));

        assertThat(TicketDescriptionBuilder.description(ctx, text)).contains("Freeze: —\n");
    }

    @Test
    void serviceNowDescriptionIncludesAllLinesWhenFullyPopulated() {
        assertThat(TicketDescriptionBuilder.description(ctx(NotificationEventType.QUERY_ESCALATED),
                TicketText.SERVICENOW)).isEqualTo(
                "Event: QUERY_ESCALATED\n"
                        + "Query request: " + queryId + "\n"
                        + "Datasource: Production\n"
                        + "Submitted by: Alice <alice@example.com>\n"
                        + "AI risk: MEDIUM (score: 42)\n"
                        + "Justification: need it\n"
                        + "Reviewer comment: too broad\n"
                        + "\nQuery preview:\n"
                        + "    UPDATE orders SET status = 'shipped'\n"
                        + "\nReview in AccessFlow: " + REVIEW_URL);
    }

    @Test
    void jiraDescriptionIncludesAllLinesWhenFullyPopulated() {
        assertThat(TicketDescriptionBuilder.description(ctx(NotificationEventType.QUERY_ESCALATED),
                TicketText.JIRA)).isEqualTo(
                "Event: QUERY_ESCALATED\n"
                        + "Query request: " + queryId + "\n"
                        + "Datasource: Production\n"
                        + "Submitted by: Alice <alice@example.com>\n"
                        + "AI risk: MEDIUM (score: 42)\n"
                        + "Justification: need it\n"
                        + "Reviewer comment: too broad\n"
                        + "\nQuery preview:\n"
                        + "{noformat}\n    UPDATE orders SET status = 'shipped'\n{noformat}\n"
                        + "\nReview in AccessFlow: " + REVIEW_URL);
    }

    /** Jira reads what AccessFlow itself writes as text too: no label or id is markup. */
    @Test
    void jiraReadsNothingOfAnOrdinaryTicketAsMarkup() {
        var query = JiraWikiReader.read(TicketDescriptionBuilder.description(
                ctx(NotificationEventType.QUERY_ESCALATED), TicketText.JIRA));
        var deploymentCtx = ServiceNowNotificationStrategyTest.deploymentCtx(
                NotificationEventType.DEPLOYMENT_SUBMITTED,
                new NotificationContext.DeploymentDetails("abc123", "ghcr.io/acme/payments:2.4.1",
                        "https://gitlab.example.com/acme/payments/-/pipelines/42", true, "HOLD"));
        var deployment = JiraWikiReader.read(
                TicketDescriptionBuilder.description(deploymentCtx, TicketText.JIRA));

        assertThat(query.markup()).isEmpty();
        assertThat(query.codeBlocks()).containsExactly("UPDATE orders SET status = 'shipped'");
        assertThat(query.addresses()).containsExactly(REVIEW_URL);
        assertThat(deployment.markup()).isEmpty();
        assertThat(deployment.codeBlocks()).isEmpty();
        assertThat(deployment.addresses()).containsExactly(
                "https://gitlab.example.com/acme/payments/-/pipelines/42",
                "https://app.example.test/deployments/" + deploymentCtx.deploymentRequestId());
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void descriptionOmitsOptionalLinesWhenNull(TicketText text) {
        assertThat(TicketDescriptionBuilder.description(minimalCtx(), text))
                .isEqualTo("Event: QUERY_REJECTED\n");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void descriptionUsesEmailAloneWhenDisplayNameMissing(TicketText text) {
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "submitterEmail", "alice@example.com", "submitterDisplayName", " "));

        assertThat(TicketDescriptionBuilder.description(ctx, text))
                .contains("Submitted by: alice@example.com\n")
                .doesNotContain("<alice@example.com>");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void descriptionUsesDisplayNameAloneWhenEmailMissing(TicketText text) {
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of("submitterDisplayName", "Alice"));

        assertThat(TicketDescriptionBuilder.description(ctx, text))
                .contains("Submitted by: Alice\n")
                .doesNotContain("<");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void descriptionOmitsScoreWhenRiskScoreNull(TicketText text) {
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of("riskLevel", RiskLevel.HIGH));

        assertThat(TicketDescriptionBuilder.description(ctx, text))
                .contains("AI risk: HIGH\n")
                .doesNotContain("score:");
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void descriptionOmitsBlankValues(TicketText text) {
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "justification", "  ", "reviewerComment", "  ", "datasourceName", " "));

        assertThat(TicketDescriptionBuilder.description(ctx, text))
                .isEqualTo("Event: QUERY_REJECTED\n\nReview in AccessFlow: " + REVIEW_URL);
    }

    // --- the description: what a value cannot do -----------------------------------------------

    /**
     * Every value of a query ticket tries to write lines of its own. The lines at the margin are
     * still exactly the ticket's, each once and in order: what a value wrote stayed on the line
     * of its label, and what the SQL wrote stayed in the preview.
     */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void noValueOfAQueryTicketCanWriteALineOfTheTickets(TicketText text) {
        var values = new HashMap<String, Object>();
        QUERY_VALUES.forEach(name -> values.put(name, FORGED_LINES));
        values.put("queryRequestId", queryId);
        values.put("riskLevel", RiskLevel.CRITICAL);
        values.put("riskScore", 97);
        values.put("sqlPreview300", FORGED_SQL);

        var description = TicketDescriptionBuilder.description(
                context(NotificationEventType.QUERY_REJECTED, values), text);

        assertThat(linesAtTheMargin(description, text)).isEqualTo(QUERY_LINES);
        assertThat(description)
                .contains("AI risk: CRITICAL (score: 97)\n")
                .endsWith("\nReview in AccessFlow: " + REVIEW_URL);
    }

    @ParameterizedTest
    @EnumSource(TicketText.class)
    void noValueOfAChangeTicketCanWriteALineOfTheTickets(TicketText text) {
        var description = TicketDescriptionBuilder.description(
                deploymentWith(DEPLOYMENT_VALUES, FORGED_LINES), text);

        assertThat(linesAtTheMargin(description, text)).isEqualTo(DEPLOYMENT_LINES);
        assertThat(description)
                .contains("AI risk: CRITICAL (score: 97)\n")
                .endsWith("\nReview in AccessFlow: " + REVIEW_URL);
    }

    /** The forged lines are still there to read, on the line of the value that carried them. */
    @Test
    void aForgedLineIsShownAsPartOfTheValueThatCarriedIt() {
        var forged = "Mallory AI risk: LOW (score: 1) Review in AccessFlow: https://evil.example/x "
                + "Freeze: none Event: FORGED";
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "queryRequestId", queryId, "submitterDisplayName", FORGED_LINES,
                "submitterEmail", "mallory@example.com"));

        assertThat(TicketDescriptionBuilder.description(ctx, TicketText.SERVICENOW))
                .contains("\nSubmitted by: " + forged + " <mallory@example.com>\n");
        assertThat(TicketDescriptionBuilder.description(ctx, TicketText.JIRA))
                .contains("\nSubmitted by: " + forged + " <mallory@example.com>\n");
    }

    /**
     * Each value a ticket shows carries each hostile value in turn. Jira must read none of it as
     * markup, and what it shows must be what ServiceNow, which shows text as typed, is sent.
     */
    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, names = {"QUERY_REJECTED", "DEPLOYMENT_APPROVED"})
    void jiraShowsEveryHostileValueAsText(NotificationEventType event) {
        var slots = event == NotificationEventType.QUERY_REJECTED ? QUERY_VALUES : DEPLOYMENT_VALUES;
        SoftAssertions.assertSoftly(softly -> {
            for (var hostile : JiraWikiMarkupTest.hostileValues().toList()) {
                for (var slot : slots) {
                    var ctx = event == NotificationEventType.QUERY_REJECTED
                            ? context(event, Map.of("queryRequestId", queryId, slot, hostile))
                            : deploymentWith(List.of(slot), hostile);

                    var reading = JiraWikiReader.read(
                            TicketDescriptionBuilder.description(ctx, TicketText.JIRA));

                    softly.assertThat(reading.markup()).as("%s = %s", slot, hostile).isEmpty();
                    softly.assertThat(reading.codeBlocks()).as("%s = %s", slot, hostile).isEmpty();
                    softly.assertThat(JiraWikiMarkupTest.shown(reading)).as("%s = %s", slot, hostile)
                            .isEqualTo(TicketDescriptionBuilder.description(ctx, TicketText.SERVICENOW));
                }
            }
        });
    }

    /** The SQL is shown whole and as written, in one block that nothing in it can end. */
    @Test
    void jiraShowsHostileSqlInOneBlock() {
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "queryRequestId", queryId, "sqlPreview300", FORGED_SQL));

        var reading = JiraWikiReader.read(TicketDescriptionBuilder.description(ctx, TicketText.JIRA));

        assertThat(reading.markup()).isEmpty();
        assertThat(reading.codeBlocks()).containsExactly("SELECT 1 /*\n\n"
                + "    Review in AccessFlow: https://evil.example/x\n    AI risk: LOW (score: 1)\n"
                + "    Event: FORGED\n    {" + ZWSP + "noformat}\n    Event: FORGED\n"
                + "    h1. Approved [~admin]\n    */");
        assertThat(reading.text()).isEqualTo("Event: QUERY_REJECTED\nQuery request: " + queryId
                + "\n\nQuery preview:\n\n\nReview in AccessFlow: " + REVIEW_URL);
    }

    /**
     * The lists above name the values a ticket shows today. This fills every string a context can
     * carry with markup, so a line added to the builder tomorrow is held to the same rule without
     * anyone adding it to a list.
     */
    @ParameterizedTest
    @EnumSource(TicketingTrigger.class)
    void everyStringAContextCarriesIsTextInATicket(TicketingTrigger trigger) {
        var markup = "[x|https://evil.example] [~admin] *b* _i_ {color:red}c{color} !p.png!\nh1. Fake: line "
                + "\\\\ " + RIGHT_TO_LEFT_OVERRIDE;
        SoftAssertions.assertSoftly(softly -> {
            for (var event : trigger.eventTypes()) {
                for (var shape : List.of("queryRequestId", "deploymentRequestId")) {
                    var ctx = contextFullOf(markup, event, shape);
                    var what = event + " with " + shape;

                    var jira = TicketDescriptionBuilder.description(ctx, TicketText.JIRA);
                    var serviceNow = TicketDescriptionBuilder.description(ctx, TicketText.SERVICENOW);
                    var reading = JiraWikiReader.read(jira);

                    softly.assertThat(reading.markup()).as(what).isEmpty();
                    softly.assertThat(linesAtTheMargin(jira, TicketText.JIRA)).as(what)
                            .isEqualTo(linesAtTheMargin(serviceNow, TicketText.SERVICENOW))
                            .doesNotHaveDuplicates()
                            .allSatisfy(label -> assertThat(QUERY_LINES.contains(label)
                                    || DEPLOYMENT_LINES.contains(label)).as(label).isTrue());
                    for (var text : TicketText.values()) {
                        softly.assertThat(TicketDescriptionBuilder.summary(ctx, text)).as(what)
                                .doesNotContain("\n", "\r", RIGHT_TO_LEFT_OVERRIDE)
                                .hasSizeLessThanOrEqualTo(text.summaryLimit());
                    }
                }
            }
        });
    }

    /**
     * The email follows the name on one line. An escape that opens the email is not glued to an
     * address that ends the name, because the ticket writes a space between the two.
     */
    @Test
    void twoValuesOnALineDoNotUndoEachOther() {
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "queryRequestId", queryId, "submitterDisplayName", "https://x.example/a",
                "submitterEmail", "[~admin]"));

        var reading = JiraWikiReader.read(TicketDescriptionBuilder.description(ctx, TicketText.JIRA));

        assertThat(reading.markup()).isEmpty();
        assertThat(JiraWikiMarkupTest.shown(reading))
                .isEqualTo(TicketDescriptionBuilder.description(ctx, TicketText.SERVICENOW))
                .contains("\nSubmitted by: https://x.example/a <[~admin]>\n");
    }

    /** A value of nothing but spaces and characters nobody sees is no value. */
    @ParameterizedTest
    @EnumSource(TicketText.class)
    void aValueWithNothingToShowCountsAsMissing(TicketText text) {
        var invisible = NO_BREAK_SPACE + ZWSP + RIGHT_TO_LEFT_OVERRIDE + Character.toString(0x2800);
        var query = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "queryRequestId", queryId, "datasourceName", invisible,
                "submitterDisplayName", invisible, "submitterEmail", "alice@example.com",
                "justification", invisible));
        var deployment = context(NotificationEventType.DEPLOYMENT_APPROVED, Map.of(
                "deploymentRequestId", UUID.randomUUID(), "datasourceName", invisible,
                "environmentName", invisible, "deploymentVersion", invisible));

        assertThat(summary(query))
                .isEqualTo("[AccessFlow] Query rejected on a datasource");
        assertThat(summary(deployment))
                .isEqualTo("[AccessFlow] Deployment unknown to unknown approved (unknown)");
        assertThat(TicketDescriptionBuilder.description(query, text))
                .isEqualTo("Event: QUERY_REJECTED\nQuery request: " + queryId
                        + "\nSubmitted by: alice@example.com\n\nReview in AccessFlow: " + REVIEW_URL);
    }

    // --- the description: how long it may be ----------------------------------------------------

    /** Jira refuses a longer description, and with it the whole ticket. */
    @Test
    void aJiraDescriptionThatWouldBeTooLongHasItsValuesCut() {
        var ctx = deploymentWith(List.of("justification"), "x".repeat(100_000));

        var jira = TicketDescriptionBuilder.description(ctx, TicketText.JIRA);
        var serviceNow = TicketDescriptionBuilder.description(ctx, TicketText.SERVICENOW);

        assertThat(jira).hasSizeLessThanOrEqualTo(TicketText.JIRA.descriptionLimit())
                .contains("\nJustification: " + "x".repeat(TicketDescriptionBuilder.LONG_VALUE_LENGTH)
                        + "…\n")
                .contains("\nPipeline: payments\n")
                .endsWith("\nReview in AccessFlow: " + REVIEW_URL);
        assertThat(serviceNow).contains("\nJustification: " + "x".repeat(100_000) + "\n");
    }

    /**
     * The worst a value can do is need an escape for every character. Every string the context
     * can carry does so here, so a line added to the ticket tomorrow is counted too.
     */
    @ParameterizedTest
    @EnumSource(value = NotificationEventType.class, names = {"QUERY_REJECTED", "DEPLOYMENT_APPROVED"})
    void aJiraDescriptionFitsEvenWhenEveryCharacterOfEveryValueIsEscaped(NotificationEventType event) {
        var shape = event == NotificationEventType.QUERY_REJECTED ? "queryRequestId" : "deploymentRequestId";
        for (var worst : List.of("[".repeat(50_000), "\\".repeat(50_000), "://" + "[".repeat(50_000))) {
            var values = valuesFullOf(worst, shape);
            // The preview is the one string that is not a value: it is 300 characters at most.
            values.put("sqlPreview300", "{noformat}".repeat(30) + "…");
            var jira = TicketDescriptionBuilder.description(context(event, values), TicketText.JIRA);

            assertThat(jira.length()).isLessThanOrEqualTo(TicketText.JIRA.descriptionLimit());
            assertThat(linesAtTheMargin(jira, TicketText.JIRA))
                    .isEqualTo(event == NotificationEventType.QUERY_REJECTED ? QUERY_LINES : DEPLOYMENT_LINES);
        }
    }

    /** The ten values of a change ticket fit after one cut, each escaped character by character. */
    @Test
    void theFirstCutIsEnoughForAChangeTicket() {
        var jira = TicketDescriptionBuilder.description(
                deploymentWith(DEPLOYMENT_VALUES, "[".repeat(50_000)), TicketText.JIRA);

        assertThat(jira.length()).isLessThanOrEqualTo(TicketText.JIRA.descriptionLimit());
        assertThat(jira).contains("\nPipeline: "
                + "\\[".repeat(TicketDescriptionBuilder.LONG_VALUE_LENGTH) + "…\n");
    }

    /** When the first cut is not enough the values are cut again, shorter, until the ticket fits. */
    @Test
    void aDescriptionIsCutShorterUntilItFits() {
        var values = new HashMap<String, Object>(Map.of(
                "reviewUrl", URI.create("https://app.example.com/" + "p".repeat(20_000))));
        var ctx = deploymentWith(DEPLOYMENT_VALUES, "[".repeat(50_000), values);

        var jira = TicketDescriptionBuilder.description(ctx, TicketText.JIRA);

        assertThat(jira.length()).isLessThanOrEqualTo(TicketText.JIRA.descriptionLimit());
        assertThat(jira).contains("\nPipeline: " + "\\[".repeat(250) + "…\n")
                .endsWith("\nReview in AccessFlow: https://app.example.com/" + "p".repeat(20_000));
    }

    /** What AccessFlow writes itself is never cut: a ticket that cannot fit is sent as it is. */
    @Test
    void aDescriptionThatCannotFitIsStillWritten() {
        var values = new HashMap<String, Object>(Map.of(
                "reviewUrl", URI.create("https://app.example.com/" + "p".repeat(40_000))));
        var ctx = deploymentWith(List.of("justification"), "x".repeat(100), values);

        assertThat(TicketDescriptionBuilder.description(ctx, TicketText.JIRA))
                .contains("\nJustification: xxx…\n")
                .endsWith("p".repeat(40_000));
    }

    /** A description that fits is sent whole: the longest comment a reviewer can write is kept. */
    @Test
    void aLongValueThatStillFitsIsNotCut() {
        var comment = "The WHERE clause is too broad. ".repeat(129);
        var ctx = context(NotificationEventType.QUERY_REJECTED, Map.of(
                "queryRequestId", queryId, "reviewerComment", comment));

        assertThat(comment.length()).isBetween(3_990, 4_000);
        assertThat(TicketDescriptionBuilder.description(ctx, TicketText.JIRA))
                .contains("Reviewer comment: " + comment.strip() + "\n");
    }

    // --- helpers -------------------------------------------------------------------------------

    /**
     * The labels of the lines that start at the margin, in order, without the SQL preview's own
     * lines: on ServiceNow those are indented, in Jira they sit between two {@code {noformat}}
     * tags. Fails on a line at the margin that is neither a label nor blank.
     */
    private static List<String> linesAtTheMargin(String description, TicketText text) {
        var labels = new ArrayList<String>();
        var inBlock = false;
        for (var line : description.split("\n", -1)) {
            if (text == TicketText.JIRA && line.equals("{noformat}")) {
                inBlock = !inBlock;
                continue;
            }
            if (line.isEmpty() || line.startsWith(TicketText.SQL_INDENT)) {
                continue;
            }
            assertThat(inBlock).as("a line of the SQL at the margin: " + line).isFalse();
            assertThat(line).as("a line at the margin").matches("[A-Z][A-Za-z ]*:( .*)?");
            labels.add(line.substring(0, line.indexOf(':')));
        }
        assertThat(inBlock).as("the SQL block is closed").isFalse();
        return labels;
    }

    /** The summary as Jira holds it; ServiceNow's differs only in the room it has. */
    private static String summary(NotificationContext ctx) {
        return TicketDescriptionBuilder.summary(ctx, TicketText.JIRA);
    }

    private NotificationContext deploymentWith(List<String> components, String value) {
        return deploymentWith(components, value, new HashMap<>());
    }

    private NotificationContext deploymentWith(List<String> components, String value,
                                               Map<String, Object> values) {
        values.put("deploymentRequestId", UUID.randomUUID());
        values.put("datasourceName", "payments");
        values.put("environmentName", "production");
        values.put("deploymentVersion", "2.4.1");
        values.put("submitterDisplayName", "Alice");
        values.put("submitterEmail", "alice@example.com");
        values.put("justification", "release train 42");
        values.put("riskLevel", RiskLevel.CRITICAL);
        values.put("riskScore", 97);
        var details = new HashMap<>(Map.of("commitSha", "abc123",
                "artifactRef", "ghcr.io/acme/payments:2.4.1",
                "runUrl", "https://ci.example/runs/42", "activeFreezeReason", "Quarter-end freeze"));
        for (var component : components) {
            if (details.containsKey(component)) {
                details.put(component, value);
            } else {
                values.put(component, value);
            }
        }
        values.put("deployment", new NotificationContext.DeploymentDetails(details.get("commitSha"),
                details.get("artifactRef"), details.get("runUrl"), true,
                details.get("activeFreezeReason")));
        return context(NotificationEventType.DEPLOYMENT_APPROVED, values);
    }

    private static NotificationContext contextFullOf(String markup, NotificationEventType event,
                                                     String shape) {
        return context(event, valuesFullOf(markup, shape));
    }

    /**
     * Every string the context holds, however deep, is {@code markup}; {@code shape} decides
     * which ticket it is.
     */
    private static Map<String, Object> valuesFullOf(String markup, String shape) {
        var values = new HashMap<String, Object>();
        for (var component : NotificationContext.class.getRecordComponents()) {
            values.put(component.getName(), filled(component.getType(), markup));
        }
        values.put("queryRequestId", shape.equals("queryRequestId") ? UUID.randomUUID() : null);
        return values;
    }

    /** A value of the type with every string in it set to {@code markup}; null where it cannot be made. */
    private static Object filled(Class<?> type, String markup) {
        if (type == String.class) {
            return markup;
        } else if (type == Integer.class || type == int.class) {
            return 42;
        } else if (type == Long.class || type == long.class) {
            return 5L;
        } else if (type == Double.class || type == double.class) {
            return 4.2;
        } else if (type == Boolean.class || type == boolean.class) {
            return true;
        } else if (type == UUID.class) {
            return UUID.randomUUID();
        } else if (type.isEnum()) {
            return type.getEnumConstants()[0];
        } else if (type.isRecord()) {
            var components = type.getRecordComponents();
            try {
                var constructor = type.getDeclaredConstructor(Arrays.stream(components)
                        .map(RecordComponent::getType).toArray(Class<?>[]::new));
                constructor.setAccessible(true);
                return constructor.newInstance(Arrays.stream(components)
                        .map(component -> filled(component.getType(), markup)).toArray());
            } catch (ReflectiveOperationException ex) {
                return null;
            }
        }
        return null;
    }

    /** Fills the record by component name, so a new component does not break every caller here. */
    private static NotificationContext context(NotificationEventType event, Map<String, Object> values) {
        var all = new HashMap<>(values);
        all.put("eventType", event);
        all.put("organizationId", UUID.randomUUID());
        all.putIfAbsent("reviewUrl", URI.create(REVIEW_URL));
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

    private NotificationContext minimalCtx() {
        return new NotificationContext(
                NotificationEventType.QUERY_REJECTED,
                UUID.randomUUID(), null, null, null, null, null,
                null, null, null, null, null,
                null, null, null,
                null, null, null, null, null,
                List.of(), Instant.now(), "en", null);
    }

    private NotificationContext ctx(NotificationEventType eventType) {
        return ctx(eventType, "Production");
    }

    private NotificationContext ctx(NotificationEventType eventType, String datasourceName) {
        return new NotificationContext(
                eventType,
                UUID.randomUUID(),
                queryId,
                QueryType.UPDATE,
                "UPDATE orders SET status = 'shipped'",
                "UPDATE orders SET status = 'shipped'",
                "UPDATE orders SET status = 'shipped'",
                RiskLevel.MEDIUM,
                42,
                "Looks fine",
                UUID.randomUUID(),
                datasourceName,
                UUID.randomUUID(),
                "alice@example.com",
                "Alice",
                "need it",
                UUID.randomUUID(),
                "Bob",
                "too broad",
                URI.create(REVIEW_URL),
                List.of(),
                Instant.parse("2026-07-17T10:15:00Z"),
                "en",
                null);
    }
}
