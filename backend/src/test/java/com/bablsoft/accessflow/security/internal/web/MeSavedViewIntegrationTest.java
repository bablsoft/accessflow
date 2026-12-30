package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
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
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class MeSavedViewIntegrationTest {

    private static final String URI = "/api/v1/me/saved-views";

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired JwtService jwtService;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private OrganizationEntity organization;
    private UserEntity alice;
    private UserEntity bob;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Saved views");
        organization.setSlug("saved-views-" + organization.getId());
        organizationRepository.save(organization);
        alice = user("alice");
        bob = user("bob");
    }

    @AfterEach
    void tearDown() {
        userRepository.deleteAll(List.of(alice, bob));
        organizationRepository.delete(organization);
    }

    @Test
    void createsAViewAndReturnsItInTheList() {
        var state = """
                {"v":1,"filters":{"status":"FAILED","q":null},"hidden_columns":["a",null]}""";

        var created = send(HttpMethod.POST, URI, alice, view("queries", " Failed ", true, state));

        assertThat(created).hasStatus(201);
        var view = body(created);
        assertThat(view.propertyNames()).containsExactlyInAnyOrder("id", "list", "name", "is_default", "state",
                "created_at", "updated_at");
        assertThat(view.get("list").asString()).isEqualTo("queries");
        assertThat(view.get("name").asString()).isEqualTo("Failed");
        assertThat(view.get("is_default").asBoolean()).isTrue();
        assertThat(view.get("state")).isEqualTo(json(state));
        var listed = views(alice, "queries");
        assertThat(listed.size()).isEqualTo(1);
        assertThat(listed.get(0)).isEqualTo(view);
        assertThat(views(alice, "audit_log").size()).isZero();
    }

    @Test
    void putReplacesTheViewAndIgnoresAList() {
        var created = create(alice, "queries", "a", true);

        var result = send(HttpMethod.PUT, uri(created), alice, view("audit_log", "b", false, "{\"v\":2}"));

        assertThat(result).hasStatus(200);
        var updated = body(result);
        assertThat(updated.get("list").asString()).isEqualTo("queries");
        assertThat(updated.get("name").asString()).isEqualTo("b");
        assertThat(updated.get("is_default").asBoolean()).isFalse();
        assertThat(updated.get("state")).isEqualTo(json("{\"v\":2}"));
        assertThat(updated.get("created_at")).isEqualTo(created.get("created_at"));
        assertThat(views(alice, "queries").get(0)).isEqualTo(updated);
    }

    @Test
    void deleteRemovesTheViewOnce() {
        var created = create(alice, "queries", "a", false);

        assertThat(send(HttpMethod.DELETE, uri(created), alice, null)).hasStatus(204);
        assertThat(views(alice, "queries").size()).isZero();
        assertProblem(send(HttpMethod.DELETE, uri(created), alice, null), 404, "SAVED_VIEW_NOT_FOUND");
    }

    @Test
    void aNewDefaultReplacesThePreviousOneOfTheSameListOnly() {
        create(alice, "queries", "a", true);
        create(alice, "audit_log", "a", true);
        var b = create(alice, "queries", "b", false);

        assertThat(send(HttpMethod.PUT, uri(b), alice, view(null, "b", true, "{}"))).hasStatus(200);

        assertThat(defaults(alice, "queries")).containsExactly("b");
        assertThat(defaults(alice, "audit_log")).containsExactly("a");
    }

    @Test
    void savingTheDefaultAgainKeepsItTheDefault() {
        var a = create(alice, "queries", "a", true);

        assertThat(send(HttpMethod.PUT, uri(a), alice, view(null, "A", true, "{\"v\":2}"))).hasStatus(200);

        assertThat(defaults(alice, "queries")).containsExactly("A");
    }

    @Test
    void aTakenNameIsAConflictWhateverItsCase() {
        create(alice, "queries", "Failed", true);
        var other = create(alice, "queries", "other", false);

        assertProblem(send(HttpMethod.POST, URI, alice, view("queries", "fAILED", true, "{}")), 409,
                "SAVED_VIEW_NAME_CONFLICT");
        assertProblem(send(HttpMethod.PUT, uri(other), alice, view(null, "failed", true, "{}")), 409,
                "SAVED_VIEW_NAME_CONFLICT");

        assertThat(defaults(alice, "queries")).containsExactly("Failed");
        create(alice, "audit_log", "Failed", false);
        create(bob, "queries", "Failed", false);
    }

    @Test
    void theTwentyFirstViewOfAListIsRefused() {
        for (int i = 0; i < 20; i++) {
            create(alice, "queries", "view " + i, false);
        }

        var problem = assertProblem(send(HttpMethod.POST, URI, alice, view("queries", "one more", false, "{}")),
                409, "SAVED_VIEW_LIMIT_REACHED");

        assertThat(problem.get("limit").asInt()).isEqualTo(20);
        assertThat(problem.get("detail").asString()).contains("20");
        create(alice, "audit_log", "another list", false);
        create(bob, "queries", "another user", false);
    }

    @Test
    void anotherUsersViewIsIndistinguishableFromAMissingOne() {
        var foreign = create(alice, "queries", "a", false);
        var missing = "/" + UUID.randomUUID();

        for (var method : List.of(HttpMethod.PUT, HttpMethod.DELETE)) {
            var content = method == HttpMethod.PUT ? view(null, "stolen", true, "{}") : null;
            var onForeign = assertProblem(send(method, uri(foreign), bob, content), 404, "SAVED_VIEW_NOT_FOUND");
            var onMissing = assertProblem(send(method, URI + missing, bob, content), 404, "SAVED_VIEW_NOT_FOUND");
            assertThat(comparable(onForeign)).isEqualTo(comparable(onMissing));
        }

        assertThat(views(bob, "queries").size()).isZero();
        assertThat(views(alice, "queries").get(0)).isEqualTo(foreign);
    }

    // The list nests a state one level deeper than the request: at Jackson's own limit it could be saved
    // but no longer be listed.
    @Test
    void aStateThatIsAcceptedCanAlwaysBeListed() {
        var deepest = "{\"q\":" + "[".repeat(31) + "]".repeat(31) + "}";
        assertThat(send(HttpMethod.POST, URI, alice, view("queries", "deep", false, deepest))).hasStatus(201);
        for (int arrays : new int[] {32, 498}) {
            var tooDeep = "{\"q\":" + "[".repeat(arrays) + "]".repeat(arrays) + "}";
            assertThat(assertProblem(send(HttpMethod.POST, URI, alice, view("queries", "deeper", false, tooDeep)),
                    400, "SAVED_VIEW_INVALID").get("reason").asString()).isEqualTo("state_invalid");
        }

        assertThat(views(alice, "queries").get(0).get("state")).isEqualTo(json(deepest));
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                arguments("{\"name\":\"a\",\"is_default\":false,\"state\":{\"q\":\"\\u0000\"}}", "state_invalid"),
                arguments("{\"name\":\"a\",\"is_default\":false,\"state\":{\"q\":1e400}}", "state_invalid"),
                arguments("{\"name\":\"a\",\"is_default\":false,\"state\":{\"q\":\"" + "x".repeat(8192) + "\"}}",
                        "state_too_large"),
                arguments("{\"name\":\"a\\u0000\",\"is_default\":false,\"state\":{}}", "name_invalid"));
    }

    @ParameterizedTest
    @MethodSource("refusals")
    void aRefusedNameOrStateIsA400AndChangesNothing(String content, String reason) {
        var existing = create(alice, "queries", "kept", false);

        for (var result : List.of(
                send(HttpMethod.POST, URI, alice, content.replaceFirst("\\{", "{\"list\":\"queries\",")),
                send(HttpMethod.PUT, uri(existing), alice, content))) {
            assertThat(assertProblem(result, 400, "SAVED_VIEW_INVALID").get("reason").asString()).isEqualTo(reason);
        }

        assertThat(views(alice, "queries").size()).isEqualTo(1);
        assertThat(views(alice, "queries").get(0)).isEqualTo(existing);
    }

    @Test
    void anUnknownListIsA400InTheQueryAndInTheBody() {
        for (var result : List.of(send(HttpMethod.GET, URI + "?list=users", alice, null),
                send(HttpMethod.GET, URI + "?list=", alice, null),
                send(HttpMethod.POST, URI, alice, view("users", "a", false, "{}")))) {
            assertThat(assertProblem(result, 400, "SAVED_VIEW_INVALID").get("reason").asString())
                    .isEqualTo("list_unknown");
        }
        assertThat(send(HttpMethod.GET, URI, alice, null)).hasStatus(400);
    }

    static Stream<Arguments> invalidFields() {
        return Stream.of(
                arguments("{\"list\":\" \",\"name\":\"a\",\"is_default\":false,\"state\":{}}", "list", false),
                arguments("{\"list\":\"queries\",\"name\":\" \\u2003\",\"is_default\":false,\"state\":{}}", "name", true),
                arguments("{\"list\":\"queries\",\"name\":\"" + "x".repeat(81)
                        + "\",\"is_default\":false,\"state\":{}}", "name", true),
                arguments("{\"list\":\"queries\",\"name\":\"a\",\"is_default\":false}", "state", true),
                arguments("{\"list\":\"queries\",\"name\":\"a\",\"state\":{}}", "isDefault", true));
    }

    @ParameterizedTest
    @MethodSource("invalidFields")
    void aMissingOrInvalidFieldIsAValidationError(String content, String field, boolean onUpdateToo) {
        var existing = create(alice, "audit_log", "kept", false);

        assertThat(assertProblem(send(HttpMethod.POST, URI, alice, content), 400, "VALIDATION_ERROR")
                .get("fields").has(field)).isTrue();
        if (onUpdateToo) {
            assertThat(assertProblem(send(HttpMethod.PUT, uri(existing), alice, content), 400, "VALIDATION_ERROR")
                    .get("fields").has(field)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"list\":\"queries\",\"name\":\"a\",\"is_default\":false,\"state\":[1]}",
        "{\"list\":\"queries\",\"name\":\"a\",\"is_default\":false,\"state\":\"x\"}",
        "{\"list\":"})
    void anUnreadableBodyIsA400(String content) {
        assertThat(send(HttpMethod.POST, URI, alice, content)).hasStatus(400);
    }

    @Test
    void anIdThatIsNotAUuidIsA400() {
        assertThat(send(HttpMethod.DELETE, URI + "/x", alice, null)).hasStatus(400);
    }

    @Test
    void theRefusalIsInTheCallersLanguage() {
        alice.setPreferredLanguage("de");
        userRepository.save(alice);

        assertThat(body(send(HttpMethod.DELETE, URI + "/" + UUID.randomUUID(), alice, null)).get("detail").asString())
                .isEqualTo("Gespeicherte Ansicht nicht gefunden");
    }

    @Test
    void everyVerbNeedsAuthentication() {
        for (var method : List.of(HttpMethod.GET, HttpMethod.POST)) {
            assertThat(mvc.method(method).uri(URI + "?list=queries").exchange()).hasStatus(401);
        }
        for (var method : List.of(HttpMethod.PUT, HttpMethod.DELETE)) {
            assertThat(mvc.method(method).uri(URI + "/" + UUID.randomUUID()).exchange()).hasStatus(401);
        }
    }

    @Test
    void concurrentCreatesNeverExceedTheLimit() throws Exception {
        for (int i = 0; i < 17; i++) {
            create(alice, "queries", "view " + i, false);
        }

        var statuses = concurrently(8, i -> view("queries", "raced " + i, false, "{}"));

        assertThat(statuses).containsOnly(201, 409);
        assertThat(views(alice, "queries").size()).isEqualTo(20);
    }

    @Test
    void concurrentDefaultsLeaveExactlyOne() throws Exception {
        var statuses = concurrently(8, i -> view("queries", "raced " + i, true, "{}"));

        assertThat(statuses).containsOnly(201);
        assertThat(defaults(alice, "queries")).hasSize(1);
    }

    @Test
    void concurrentCreatesOfOneNameStoreItOnce() throws Exception {
        var statuses = concurrently(8, i -> view("queries", i % 2 == 0 ? "Same" : "same", false, "{}"));

        assertThat(statuses).containsOnly(201, 409);
        assertThat(statuses.stream().filter(status -> status == 201)).hasSize(1);
        assertThat(views(alice, "queries").size()).isEqualTo(1);
    }

    private List<Integer> concurrently(int writers, IntFunction<String> content) throws Exception {
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Integer>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < writers; i++) {
                var body = content.apply(i);
                results.add(executor.submit(() -> {
                    start.await();
                    return send(HttpMethod.POST, URI, alice, body).getResponse().getStatus();
                }));
            }
            start.countDown();
            var statuses = new ArrayList<Integer>();
            for (var result : results) {
                statuses.add(result.get(30, TimeUnit.SECONDS));
            }
            return statuses;
        }
    }

    private JsonNode create(UserEntity caller, String list, String name, boolean isDefault) {
        var result = send(HttpMethod.POST, URI, caller, view(list, name, isDefault, "{\"v\":1}"));
        assertThat(result).hasStatus(201);
        return body(result);
    }

    private JsonNode views(UserEntity caller, String list) {
        var result = send(HttpMethod.GET, URI + "?list=" + list, caller, null);
        assertThat(result).hasStatus(200);
        return body(result);
    }

    private List<String> defaults(UserEntity caller, String list) {
        return views(caller, list).valueStream().filter(view -> view.get("is_default").asBoolean())
                .map(view -> view.get("name").asString()).toList();
    }

    private JsonNode assertProblem(MvcTestResult result, int status, String error) {
        assertThat(result).hasStatus(status);
        var problem = body(result);
        assertThat(problem.get("error").asString()).isEqualTo(error);
        return problem;
    }

    /** Without what differs between any two requests: the time, the trace id, and the path the client itself sent. */
    private static JsonNode comparable(JsonNode problem) {
        return ((ObjectNode) problem.deepCopy()).without(
                List.of("timestamp", "traceId", "instance"));
    }

    private static String view(String list, String name, boolean isDefault, String state) {
        return "{" + (list == null ? "" : "\"list\":\"" + list + "\",") + "\"name\":\"" + name
                + "\",\"is_default\":" + isDefault + ",\"state\":" + state + "}";
    }

    private static String uri(JsonNode view) {
        return URI + "/" + view.get("id").asString();
    }

    private MvcTestResult send(HttpMethod method, String uri, UserEntity caller, String body) {
        var request = mvc.method(method).uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + token(caller));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private JsonNode body(MvcTestResult result) {
        return json(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
    }

    private JsonNode json(String text) {
        return objectMapper.readTree(text);
    }

    private UserEntity user(String name) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(name + "-" + user.getId() + "@example.com");
        user.setDisplayName(name);
        user.setRole(UserRoleType.READONLY);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private String token(UserEntity user) {
        return jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(), user.getDisplayName(),
                user.getRole(), user.getOrganization().getId(), user.isActive(), user.getAuthProvider(),
                user.getPasswordHash(), user.getLastLoginAt(), user.getPreferredLanguage(),
                user.isTotpEnabled(), user.getCreatedAt()));
    }
}
