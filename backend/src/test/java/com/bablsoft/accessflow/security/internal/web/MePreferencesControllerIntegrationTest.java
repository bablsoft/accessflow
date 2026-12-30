package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserPreferenceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class MePreferencesControllerIntegrationTest {

    private static final String URI = "/api/v1/me/preferences";

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired UserPreferenceRepository preferenceRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired JwtService jwtService;
    @Autowired ObjectMapper objectMapper;
    @Value("${accessflow.cors.allowed-origin}") String allowedOrigin;

    private MockMvcTester mvc;
    private UserEntity alice;
    private UserEntity bob;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        userRepository.deleteAll();
        organizationRepository.deleteAll();
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Acme");
        org.setSlug("acme");
        organizationRepository.save(org);
        alice = user(org, "alice@example.com");
        bob = user(org, "bob@example.com");
    }

    @Test
    void aUserWhoNeverWroteGetsAnEmptyDocument() {
        assertThat(body(send(HttpMethod.GET, alice, null))).isEqualTo(json("{\"preferences\":{}}"));
        assertThat(preferenceRepository.findById(alice.getId())).isEmpty();
    }

    @Test
    void putStoresTheDocumentWithItsNestedNulls() {
        var preferences = """
                {"ui.theme":"dark","dashboard.layout":{"size":null,"rows":[{"id":"a","w":null},null],"n":1.5}}""";

        var written = body(send(HttpMethod.PUT, alice, preferences));
        var read = body(send(HttpMethod.GET, alice, null));

        assertThat(written.get("preferences")).isEqualTo(json(preferences));
        assertThat(read).isEqualTo(written);
        assertThat(read.get("updated_at").asString()).isNotBlank();
    }

    @Test
    void putReplacesAndAnEmptyMapResets() {
        send(HttpMethod.PUT, alice, "{\"ui.theme\":\"dark\",\"nav.sidebar\":true}");

        send(HttpMethod.PUT, alice, "{\"ui.density\":\"compact\"}");
        assertThat(stored(alice)).isEqualTo(json("{\"ui.density\":\"compact\"}"));

        send(HttpMethod.PUT, alice, "{}");
        assertThat(stored(alice)).isEqualTo(json("{}"));
    }

    @Test
    void patchSetsOneKeyRemovesAnotherAndLeavesTheRest() {
        send(HttpMethod.PUT, alice, """
                {"ui.theme":"light","nav.sidebar":true,"dashboard.layout":{"size":null,"order":[2,1]}}""");

        var patched = body(send(HttpMethod.PATCH, alice, "{\"ui.theme\":\"dark\",\"nav.sidebar\":null}"));

        var expected = json("{\"ui.theme\":\"dark\",\"dashboard.layout\":{\"size\":null,\"order\":[2,1]}}");
        assertThat(patched.get("preferences")).isEqualTo(expected);
        assertThat(stored(alice)).isEqualTo(expected);
    }

    private static String tooManyKeys() {
        return IntStream.range(0, 65).mapToObj(i -> "\"ui.k" + i + "\":1")
                .collect(Collectors.joining(",", "{", "}"));
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                arguments("{\"theme\":1}", "key_invalid", "theme"),
                arguments("{\"ui.language\":\"de\"}", "key_invalid", "ui.language"),
                arguments("{\"other.key\":1}", "namespace_unknown", "other.key"),
                arguments("{\"ui.x\":{\"a\":\"\\u0000\"}}", "value_invalid", "ui.x"),
                arguments("{\"ui.x\":\"\\ud83d\"}", "value_invalid", "ui.x"),
                arguments("{\"ui.x\":1e400}", "value_invalid", "ui.x"),
                arguments("{\"ui.x\":\"" + "a".repeat(16 * 1024) + "\"}", "value_too_large", "ui.x"),
                arguments(tooManyKeys(), "document_too_large", null));
    }

    @ParameterizedTest
    @MethodSource("refusals")
    void aRefusedWriteIsA400AndChangesNothing(String preferences, String reason, String key) {
        send(HttpMethod.PUT, alice, "{\"nav.sidebar\":true}");

        for (var method : new HttpMethod[] {HttpMethod.PUT, HttpMethod.PATCH}) {
            var result = send(method, alice, preferences);

            assertThat(result).hasStatus(400);
            var problem = body(result);
            assertThat(problem.get("error").asString()).isEqualTo("USER_PREFERENCE_INVALID");
            assertThat(problem.get("reason").asString()).isEqualTo(reason);
            assertThat(problem.path("key").asString(null)).isEqualTo(key);
            assertThat(stored(alice)).isEqualTo(json("{\"nav.sidebar\":true}"));
        }
    }

    // The document caps are checked after the row was created: only a rollback takes it away again.
    @Test
    void aRefusedFirstPatchLeavesNoRow() {
        assertThat(send(HttpMethod.PATCH, alice, tooManyKeys())).hasStatus(400);

        assertThat(preferenceRepository.findById(alice.getId())).isEmpty();
    }

    @Test
    void aStoredDocumentIsNoLargerThanItWasMeasured() {
        var numbers = IntStream.range(0, 50).mapToObj(i -> "1e308").collect(Collectors.joining(",", "[", "]"));
        assertThat(send(HttpMethod.PUT, alice, "{\"ui.a\":" + numbers + ",\"ui.b\":" + numbers
                + ",\"ui.c\":" + numbers + ",\"ui.d\":" + numbers + "}")).hasStatus(200);

        assertThat(send(HttpMethod.PATCH, alice, "{\"ui.theme\":\"dark\"}")).hasStatus(200);
        assertThat(send(HttpMethod.PATCH, alice, "{\"ui.e\":[" + "1e308,".repeat(1999) + "1]}")).hasStatus(400);
    }

    @Test
    void theRefusalIsInTheCallersLanguage() {
        alice.setPreferredLanguage("de");
        userRepository.save(alice);

        assertThat(body(send(HttpMethod.PATCH, alice, "{\"theme\":1}")).get("detail").asString())
                .isEqualTo("Der Einstellungsschlüssel ist ungültig");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"preferences\":null}", "{\"ui.theme\":\"dark\"}", "{\"preferences\":[1]}"})
    void aBodyWithoutPreferencesIsA400(String body) {
        for (var method : new HttpMethod[] {HttpMethod.PUT, HttpMethod.PATCH}) {
            var result = sendRaw(method, alice, body);

            assertThat(result).hasStatus(400);
            assertThat(body(result).get("error").asString()).isEqualTo("VALIDATION_ERROR");
        }
    }

    @Test
    void everyVerbNeedsAuthentication() {
        for (var method : new HttpMethod[] {HttpMethod.GET, HttpMethod.PUT, HttpMethod.PATCH}) {
            assertThat(mvc.method(method).uri(URI).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"preferences\":{}}").exchange()).hasStatus(401);
        }
    }

    @Test
    void usersNeverSeeOrChangeEachOthersDocument() {
        send(HttpMethod.PUT, alice, "{\"ui.theme\":\"dark\"}");
        send(HttpMethod.PATCH, bob, "{\"ui.theme\":\"light\",\"nav.sidebar\":true}");
        send(HttpMethod.PATCH, bob, "{\"ui.theme\":null}");

        assertThat(stored(alice)).isEqualTo(json("{\"ui.theme\":\"dark\"}"));
        assertThat(stored(bob)).isEqualTo(json("{\"nav.sidebar\":true}"));
    }

    @Test
    void concurrentPatchesOfDifferentKeysAllPersistEvenAsTheFirstWrite() throws Exception {
        int writers = 8;
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Integer>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < writers; i++) {
                var change = "{\"ui.k" + i + "\":" + i + "}";
                results.add(executor.submit(() -> {
                    start.await();
                    return send(HttpMethod.PATCH, alice, change).getResponse().getStatus();
                }));
            }
            start.countDown();
            for (var result : results) {
                assertThat(result.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            }
        }

        assertThat(stored(alice).size()).isEqualTo(writers);
    }

    @Test
    void aCrossOriginPatchIsAllowedFromTheConfiguredOriginOnly() {
        assertThat(preflight(allowedOrigin)).hasStatus(200)
                .hasHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, allowedOrigin)
                .headers().hasHeaderSatisfying(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS,
                        values -> assertThat(String.join(",", values)).contains("PATCH"));
        assertThat(preflight("https://elsewhere.example")).hasStatus(403)
                .doesNotContainHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
    }

    private MvcTestResult preflight(String origin) {
        return mvc.options().uri(URI)
                .header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PATCH")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type")
                .exchange();
    }

    private MvcTestResult send(HttpMethod method, UserEntity caller, String preferences) {
        return sendRaw(method, caller, preferences == null ? null : "{\"preferences\":" + preferences + "}");
    }

    private MvcTestResult sendRaw(HttpMethod method, UserEntity caller, String body) {
        var request = mvc.method(method).uri(URI)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(caller));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private JsonNode stored(UserEntity user) {
        return body(send(HttpMethod.GET, user, null)).get("preferences");
    }

    private JsonNode body(MvcTestResult result) {
        return json(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private JsonNode json(String text) {
        return objectMapper.readTree(text);
    }

    private UserEntity user(OrganizationEntity org, String email) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(email);
        user.setRole(UserRoleType.READONLY);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String token(UserEntity user) {
        return jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(), user.getDisplayName(),
                user.getRole(), user.getOrganization().getId(), user.isActive(), user.getAuthProvider(),
                user.getPasswordHash(), user.getLastLoginAt(), user.getPreferredLanguage(),
                user.isTotpEnabled(), user.getCreatedAt()));
    }
}
