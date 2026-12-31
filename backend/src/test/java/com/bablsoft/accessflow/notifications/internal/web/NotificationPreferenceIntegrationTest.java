package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** The preference endpoints (#1483) through the real security chain and on the real schema. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NotificationPreferenceIntegrationTest {

    private static final String URI = "/api/v1/me/notification-preferences";

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwtService;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private UUID organization;
    private UUID alice;
    private UUID bob;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        EscalationFixtures.cleanup(jdbc);
        organization = EscalationFixtures.organization(jdbc);
        alice = EscalationFixtures.user(jdbc, organization);
        bob = EscalationFixtures.user(jdbc, organization);
    }

    @AfterEach
    void tearDown() {
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void aFreshAccountGetsTheDefaultsAndNoRow() {
        var body = read(alice);

        assertThat(body.has("timezone")).isFalse();
        assertThat(body.has("quiet_hours")).isFalse();
        assertThat(body.get("digest_hour").asInt()).isEqualTo(8);
        assertThat(body.get("version").asLong()).isZero();
        assertThat(body.get("slack_dm_available").asBoolean()).isFalse();
        assertThat(body.get("categories")).extracting(category -> category.get("category").asString())
                .containsExactly("REVIEW_REQUESTS", "REVIEW_REMINDERS", "MY_REQUESTS", "ACCESS_AND_LIMITS",
                        "OPERATIONAL_ALERTS", "SECURITY_ALERTS");
        assertThat(body.get("categories").get(5)).isEqualTo(objectMapper.readTree("""
                {"category":"SECURITY_ALERTS","in_app":true,"email_mode":"IMMEDIATE","push":true,
                 "slack_dm":false,"locked":true,"digestible":false,"push_supported":false}"""));
        assertThat(rows("user_notification_preferences", alice)).isZero();
    }

    @Test
    void whatIsPutIsReadBackAndTheResponseCanBeSentAgain() {
        var written = saved(alice, """
                {"timezone":"Europe/Berlin","quiet_hours":{"start":"22:00","end":"07:00"},"digest_hour":17,
                 "version":0,"categories":[
                   {"category":"MY_REQUESTS","in_app":false,"email_mode":"DAILY_DIGEST","push":false,"slack_dm":false},
                   {"category":"ACCESS_AND_LIMITS","in_app":true,"email_mode":"IMMEDIATE","push":true,"slack_dm":false},
                   {"category":"SECURITY_ALERTS","in_app":true,"email_mode":"IMMEDIATE","push":true,"slack_dm":true}]}""");

        assertThat(read(alice)).isEqualTo(written);
        assertThat(written.get("version").asLong()).isEqualTo(1);
        assertThat(written.get("timezone").asString()).isEqualTo("Europe/Berlin");
        assertThat(written.get("quiet_hours")).isEqualTo(
                objectMapper.readTree("{\"start\":\"22:00\",\"end\":\"07:00\"}"));
        assertThat(category(written, "MY_REQUESTS").get("email_mode").asString()).isEqualTo("DAILY_DIGEST");
        assertThat(category(written, "SECURITY_ALERTS").get("slack_dm").asBoolean()).isTrue();
        assertThat(rows("user_notification_category_preferences", alice))
                .as("a category equal to its default is not stored").isEqualTo(2);

        var again = saved(alice, written.toString());
        assertThat(again.get("version").asLong()).isEqualTo(2);
        assertThat(again.get("categories")).isEqualTo(written.get("categories"));
    }

    @Test
    void aChangeToTheCategoriesAloneMovesTheVersionAndAnOmittedOneIsReset() {
        saved(alice, body(0, "MY_REQUESTS", true, "OFF"));

        var second = saved(alice, body(1, "REVIEW_REMINDERS", true, "OFF"));

        assertThat(second.get("version").asLong()).isEqualTo(2);
        assertThat(category(second, "MY_REQUESTS").get("email_mode").asString()).isEqualTo("IMMEDIATE");
        assertThat(category(read(alice), "MY_REQUESTS").get("email_mode").asString()).isEqualTo("IMMEDIATE");
        assertThat(category(read(alice), "REVIEW_REMINDERS").get("email_mode").asString()).isEqualTo("OFF");
    }

    @Test
    void aStaleVersionIsA409EvenForTheVersionReadBeforeTheFirstSave() {
        saved(alice, body(0, "MY_REQUESTS", true, "OFF"));

        var refused = send(HttpMethod.PUT, alice, body(0, "MY_REQUESTS", true, "DAILY_DIGEST"));

        assertThat(refused).hasStatus(409);
        assertThat(json(refused).get("error").asString())
                .isEqualTo("NOTIFICATION_PREFERENCES_CONCURRENT_UPDATE");
        assertThat(category(read(alice), "MY_REQUESTS").get("email_mode").asString()).isEqualTo("OFF");
    }

    @ParameterizedTest
    @CsvSource({"0", "1"})
    void ofConcurrentSavesExactlyOneWins(int version) throws Exception {
        if (version == 1) {
            saved(alice, body(0, "MY_REQUESTS", true, "OFF"));
        }
        int writers = 6;
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Integer>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < writers; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return send(HttpMethod.PUT, alice, body(version, "MY_REQUESTS", true, "DAILY_DIGEST"))
                            .getResponse().getStatus();
                }));
            }
            start.countDown();
            var statuses = new ArrayList<Integer>();
            for (var result : results) {
                statuses.add(result.get(30, TimeUnit.SECONDS));
            }
            assertThat(statuses).containsOnly(200, 409).containsOnlyOnce(200);
        }
        assertThat(read(alice).get("version").asLong()).isEqualTo(version + 1L);
    }

    @ParameterizedTest
    @CsvSource({
            "MY_REQUESTS, false, OFF, no_delivery_path",
            "REVIEW_REQUESTS, true, DAILY_DIGEST, digest_not_allowed",
            "SECURITY_ALERTS, true, OFF, locked_category"})
    void aRefusedSaveIsA422AndChangesNothing(String category, boolean inApp, String emailMode, String reason) {
        saved(alice, body(0, "MY_REQUESTS", true, "OFF"));
        var before = read(alice);

        var refused = send(HttpMethod.PUT, alice, body(1, category, inApp, emailMode));

        assertThat(refused).hasStatus(422);
        assertThat(json(refused).get("error").asString()).isEqualTo("NOTIFICATION_PREFERENCES_INVALID");
        assertThat(json(refused).get("reason").asString()).isEqualTo(reason);
        assertThat(read(alice)).isEqualTo(before);
    }

    /** The JSON pattern does not apply to a time sent as an array. */
    @Test
    void quietHoursThatDifferBySecondsAreEmpty() {
        var refused = send(HttpMethod.PUT, alice, """
                {"digest_hour":8,"version":0,"categories":[],
                 "quiet_hours":{"start":[22,0],"end":[22,0,30]}}""");

        assertThat(refused).hasStatus(422);
        assertThat(json(refused).get("reason").asString()).isEqualTo("quiet_hours_empty");
    }

    @Test
    void theDatabaseAlsoRefusesACategoryWithoutBellAndEmail() {
        saved(alice, body(0, "MY_REQUESTS", true, "OFF"));

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE user_notification_category_preferences SET in_app = FALSE WHERE user_id = ?", alice))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_user_notification_category_preferences_reachable");
    }

    @Test
    void aBrokenConstraintNamesTheFieldInTheCallersLanguage() {
        jdbc.update("UPDATE users SET preferred_language = 'de' WHERE id = ?", alice);

        var refused = send(HttpMethod.PUT, alice, "{\"digest_hour\":24,\"version\":0,\"categories\":[]}");

        assertThat(refused).hasStatus(400);
        assertThat(json(refused).get("error").asString()).isEqualTo("VALIDATION_ERROR");
        assertThat(json(refused).get("fields").toString())
                .contains("Die Stunde der Zusammenfassung muss zwischen 0 und 23 liegen");
    }

    @Test
    void aMissingBooleanIsAValidationError() {
        var refused = send(HttpMethod.PUT, alice, """
                {"digest_hour":8,"version":0,"categories":[
                  {"category":"MY_REQUESTS","email_mode":"OFF","push":true,"slack_dm":false}]}""");

        assertThat(refused).hasStatus(400);
        assertThat(json(refused).get("error").asString()).isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void usersNeverSeeOrChangeEachOthersPreferences() {
        saved(alice, body(0, "MY_REQUESTS", true, "OFF"));
        saved(bob, body(0, "MY_REQUESTS", true, "DAILY_DIGEST"));

        assertThat(category(read(alice), "MY_REQUESTS").get("email_mode").asString()).isEqualTo("OFF");
        assertThat(category(read(bob), "MY_REQUESTS").get("email_mode").asString()).isEqualTo("DAILY_DIGEST");
    }

    @Test
    void aSlackMessageIsAvailableWhileTheAppIsActiveAndTheAccountIsLinked() {
        jdbc.update("INSERT INTO slack_app_config (id, organization_id, app_id, bot_token_encrypted, "
                + "signing_secret_encrypted, default_channel_id) VALUES (?, ?, ?, 'no longer decrypts', 'nor this', "
                + "'C1')", UUID.randomUUID(), organization, "A-" + organization);
        assertThat(read(alice).get("slack_dm_available").asBoolean()).isFalse();

        jdbc.update("INSERT INTO user_slack_mapping (id, organization_id, user_id, slack_user_id) "
                + "VALUES (?, ?, ?, 'U-alice')", UUID.randomUUID(), organization, alice);

        assertThat(read(alice).get("slack_dm_available").asBoolean()).isTrue();
        assertThat(saved(alice, body(0, "MY_REQUESTS", true, "OFF")).get("slack_dm_available").asBoolean())
                .isTrue();
        assertThat(read(bob).get("slack_dm_available").asBoolean()).isFalse();

        assertThat(mvc.delete().uri("/api/v1/integrations/slack/link")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(alice)).exchange()).hasStatus(204);

        assertThat(read(alice).get("slack_dm_available").asBoolean()).isFalse();
    }

    @Test
    void bothVerbsNeedAuthentication() {
        for (var method : new HttpMethod[] {HttpMethod.GET, HttpMethod.PUT}) {
            assertThat(mvc.method(method).uri(URI).contentType(MediaType.APPLICATION_JSON)
                    .content(body(0, "MY_REQUESTS", true, "OFF")).exchange()).hasStatus(401);
        }
    }

    private static String body(long version, String category, boolean inApp, String emailMode) {
        return """
                {"digest_hour":8,"version":%d,"categories":[
                  {"category":"%s","in_app":%s,"email_mode":"%s","push":true,"slack_dm":false}]}"""
                .formatted(version, category, inApp, emailMode);
    }

    private JsonNode read(UUID user) {
        var result = send(HttpMethod.GET, user, null);
        assertThat(result).hasStatus(200);
        return json(result);
    }

    private JsonNode saved(UUID user, String body) {
        var result = send(HttpMethod.PUT, user, body);
        assertThat(result).hasStatus(200);
        return json(result);
    }

    private MvcTestResult send(HttpMethod method, UUID user, String body) {
        var request = mvc.method(method).uri(URI)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(user));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private static JsonNode category(JsonNode body, String name) {
        for (var category : body.get("categories")) {
            if (name.equals(category.get("category").asString())) {
                return category;
            }
        }
        throw new AssertionError("No category " + name);
    }

    private int rows(String table, UUID user) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE user_id = ?", Integer.class, user);
    }

    private JsonNode json(MvcTestResult result) {
        return objectMapper.readTree(
                new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private String token(UUID user) {
        var email = user + "@example.com";
        return jwtService.generateAccessToken(new UserView(user, email, email, UserRoleType.REVIEWER,
                organization, true, AuthProviderType.LOCAL, null, null, null, false, Instant.now()));
    }
}
