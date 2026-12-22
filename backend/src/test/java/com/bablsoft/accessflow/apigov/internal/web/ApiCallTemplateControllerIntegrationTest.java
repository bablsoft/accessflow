package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiSchemaType;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiSchemaEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaRepository;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** API call templates end to end on real PostgreSQL (#978). */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ApiCallTemplateControllerIntegrationTest {

    private static final String BASE = "/api/v1/api-call-templates";

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiSchemaRepository schemaRepository;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private OrganizationEntity otherOrg;
    private UserEntity owner;
    private UserEntity colleague;
    private UserEntity reader;
    private UserEntity outsider;
    private ApiConnectorEntity connector;
    private ApiConnectorEntity foreignConnector;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = saveOrg("api-templates-" + suffix);
        otherOrg = saveOrg("api-templates-other-" + suffix);
        owner = saveUser(org, "owner-" + suffix, UserRoleType.ANALYST);
        colleague = saveUser(org, "colleague-" + suffix, UserRoleType.ANALYST);
        reader = saveUser(org, "reader-" + suffix, UserRoleType.READONLY);
        outsider = saveUser(otherOrg, "outsider-" + suffix, UserRoleType.ANALYST);
        connector = saveConnector(org, "orders-" + suffix);
        foreignConnector = saveConnector(otherOrg, "foreign-" + suffix);
    }

    /** Scoped to this class's own rows: the Testcontainers database is shared. */
    @AfterEach
    void cleanup() {
        for (var id : List.of(org.getId(), otherOrg.getId())) {
            jdbcTemplate.update("delete from audit_log where organization_id = ?", id);
            jdbcTemplate.update("delete from api_call_templates where organization_id = ?", id);
            jdbcTemplate.update("delete from api_connectors where organization_id = ?", id);
            jdbcTemplate.update("delete from users where organization_id = ?", id);
        }
        organizationRepository.deleteAllById(List.of(org.getId(), otherOrg.getId()));
    }

    private static String body(String name, String visibility, String extra) {
        return """
                {"name":"%s","visibility":"%s","verb":"GET","request_path":"/orders"%s}
                """.formatted(name, visibility, extra);
    }

    private String createdId(String name, String visibility, String extra) {
        var result = send(HttpMethod.POST, "", owner, body(name, visibility, extra));
        assertThat(result).hasStatus(201);
        return json(result).get("id").stringValue();
    }

    private long versionCount(String id) {
        return json(send(HttpMethod.GET, "/" + id + "/versions", owner, null)).get("total_elements").longValue();
    }

    @Test
    void roundTripThroughEveryEndpointWithItsAuditTrail() {
        var full = """
                ,"description":"Open orders","tags":["finance"],"connector_id":"%s",
                "request_headers":{"X-Team":"ops","Accept":"application/json"},
                "query_params":{"status":"open"},"body_type":"FORM_DATA",
                "form_fields":[{"key":"k","type":"TEXT","value":"v"}]""".formatted(connector.getId());
        var created = send(HttpMethod.POST, "", owner, body("Weekly", "TEAM", full));
        assertThat(created).hasStatus(201);
        var view = json(created);
        var id = view.get("id").stringValue();
        assertThat(created.getResponse().getHeader(HttpHeaders.LOCATION)).endsWith(BASE + "/" + id);
        assertThat(view.get("version_number").intValue()).isEqualTo(1);
        assertThat(view.get("editable").booleanValue()).isTrue();
        assertThat(view.get("owner_display_name").stringValue()).isEqualTo(owner.getDisplayName());
        assertThat(view.get("request_headers").get("X-Team").stringValue()).isEqualTo("ops");
        assertThat(view.get("form_fields").get(0).get("key").stringValue()).isEqualTo("k");

        // Same content with the header keys in another order: jsonb must not turn it into a change.
        var resaved = send(HttpMethod.PUT, "/" + id, owner, body("Weekly", "TEAM", full.replace(
                "\"X-Team\":\"ops\",\"Accept\":\"application/json\"",
                "\"Accept\":\"application/json\",\"X-Team\":\"ops\"")));
        assertThat(resaved).hasStatus(200);
        assertThat(json(resaved).get("version_number").intValue()).isEqualTo(1);

        var updated = send(HttpMethod.PUT, "/" + id, owner, body("Weekly v2", "PRIVATE", ""));
        assertThat(updated).hasStatus(200);
        assertThat(json(updated).get("version_number").intValue()).isEqualTo(2);
        assertThat(json(updated).has("connector_id")).isFalse();
        assertThat(json(updated).get("request_headers").isEmpty()).isTrue();

        var versions = json(send(HttpMethod.GET, "/" + id + "/versions", owner, null)).get("content");
        assertThat(versions.size()).isEqualTo(2);
        assertThat(versions.get(0).get("change_type").stringValue()).isEqualTo("UPDATED");
        var firstVersion = versions.get(1).get("id").stringValue();
        var snapshot = json(send(HttpMethod.GET, "/" + id + "/versions/" + firstVersion, owner, null));
        assertThat(snapshot.get("name").stringValue()).isEqualTo("Weekly");
        assertThat(snapshot.get("author_display_name").stringValue()).isEqualTo(owner.getDisplayName());

        var restored = send(HttpMethod.POST, "/" + id + "/versions/" + firstVersion + "/restore", owner, null);
        assertThat(restored).hasStatus(200);
        assertThat(json(restored).get("version_number").intValue()).isEqualTo(3);
        var current = json(send(HttpMethod.GET, "/" + id, owner, null));
        assertThat(current.get("name").stringValue()).isEqualTo("Weekly");
        assertThat(current.get("connector_id").stringValue()).isEqualTo(connector.getId().toString());
        assertThat(versionCount(id)).isEqualTo(3);

        assertThat(send(HttpMethod.DELETE, "/" + id, owner, null)).hasStatus(204);
        assertThat(send(HttpMethod.GET, "/" + id, owner, null)).hasStatus(404);
        assertThat(jdbcTemplate.queryForObject("select count(*) from api_call_template_versions "
                + "where template_id = ?", Long.class, UUID.fromString(id))).isZero();

        var audit = jdbcTemplate.queryForList("select action || ' ' || (metadata->>'visibility') || ' ' "
                + "|| (metadata->>'version_number') || ' ' || coalesce(metadata->>'connector_id', '-') "
                + "from audit_log where resource_type = 'api_call_template' and resource_id = ? "
                + "order by created_at", String.class, UUID.fromString(id));
        var pinned = " " + connector.getId();
        assertThat(audit).containsExactly(
                "API_CALL_TEMPLATE_CREATED TEAM 1" + pinned,
                "API_CALL_TEMPLATE_UPDATED TEAM 1" + pinned,
                "API_CALL_TEMPLATE_UPDATED PRIVATE 2 -",
                "API_CALL_TEMPLATE_RESTORED TEAM 3" + pinned,
                "API_CALL_TEMPLATE_DELETED TEAM 3" + pinned);
        assertThat(jdbcTemplate.queryForObject("select metadata->>'restored_version_id' from audit_log "
                + "where action = 'API_CALL_TEMPLATE_RESTORED' and resource_id = ?", String.class,
                UUID.fromString(id))).isEqualTo(firstVersion);
    }

    @Test
    void concurrentSavesQueueUpAndNumberTheirVersionsWithoutGaps() throws Exception {
        var id = createdId("Busy", "PRIVATE", "");
        int saves = 8;
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Integer>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < saves; i++) {
                var name = "Busy " + i;
                results.add(executor.submit(() -> {
                    start.await();
                    return send(HttpMethod.PUT, "/" + id, owner, body(name, "PRIVATE", ""))
                            .getResponse().getStatus();
                }));
            }
            start.countDown();
            for (var result : results) {
                assertThat(result.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            }
        }

        assertThat(jdbcTemplate.queryForList("select version_number from api_call_template_versions "
                + "where template_id = ? order by version_number", Integer.class, UUID.fromString(id)))
                .containsExactlyElementsOf(IntStream.rangeClosed(1, saves + 1).boxed().toList());
    }

    @Test
    void aPrivateTemplateIsNotFoundForEveryoneElse() {
        var id = createdId("Mine", "PRIVATE", "");
        var version = json(send(HttpMethod.GET, "/" + id + "/versions", owner, null))
                .get("content").get(0).get("id").stringValue();
        for (var other : List.of(colleague, outsider)) {
            assertError(send(HttpMethod.GET, "/" + id, other, null), 404, "API_CALL_TEMPLATE_NOT_FOUND");
            assertError(send(HttpMethod.PUT, "/" + id, other, body("x", "TEAM", "")), 404,
                    "API_CALL_TEMPLATE_NOT_FOUND");
            assertError(send(HttpMethod.DELETE, "/" + id, other, null), 404, "API_CALL_TEMPLATE_NOT_FOUND");
            assertError(send(HttpMethod.GET, "/" + id + "/versions", other, null), 404,
                    "API_CALL_TEMPLATE_NOT_FOUND");
            var snapshot = "/" + id + "/versions/" + version;
            assertError(send(HttpMethod.GET, snapshot, other, null), 404, "API_CALL_TEMPLATE_NOT_FOUND");
            assertError(send(HttpMethod.POST, snapshot + "/restore", other, null), 404,
                    "API_CALL_TEMPLATE_NOT_FOUND");
        }
    }

    @Test
    void aTeamTemplateIsReadableInTheOrganizationButOnlyTheOwnerChangesIt() {
        var id = createdId("Shared", "TEAM", "");
        var version = json(send(HttpMethod.GET, "/" + id + "/versions", reader, null))
                .get("content").get(0).get("id").stringValue();

        var read = send(HttpMethod.GET, "/" + id, reader, null);
        assertThat(read).hasStatus(200);
        assertThat(json(read).get("editable").booleanValue()).isFalse();
        assertError(send(HttpMethod.PUT, "/" + id, colleague, body("x", "TEAM", "")), 403,
                "API_CALL_TEMPLATE_FORBIDDEN");
        assertError(send(HttpMethod.DELETE, "/" + id, colleague, null), 403, "API_CALL_TEMPLATE_FORBIDDEN");
        assertError(send(HttpMethod.POST, "/" + id + "/versions/" + version + "/restore", colleague, null), 403,
                "API_CALL_TEMPLATE_FORBIDDEN");
        assertError(send(HttpMethod.GET, "/" + id, outsider, null), 404, "API_CALL_TEMPLATE_NOT_FOUND");
    }

    @Test
    void creatingNeedsThePermissionAndEverythingNeedsASignIn() {
        assertThat(send(HttpMethod.POST, "", reader, body("x", "TEAM", ""))).hasStatus(403);
        assertThat(mvc.get().uri(BASE).exchange()).hasStatus(401);
    }

    @Test
    void anUnknownVersionIsNotFound() {
        var path = "/" + createdId("Mine", "PRIVATE", "") + "/versions/" + UUID.randomUUID();
        assertError(send(HttpMethod.GET, path, owner, null), 404, "API_CALL_TEMPLATE_VERSION_NOT_FOUND");
        assertError(send(HttpMethod.POST, path + "/restore", owner, null), 404,
                "API_CALL_TEMPLATE_VERSION_NOT_FOUND");
    }

    @Test
    void namesAreUniquePerOwnerIgnoringCase() {
        createdId("Weekly", "PRIVATE", "");
        var second = createdId("Other", "PRIVATE", "");

        assertError(send(HttpMethod.POST, "", owner, body("WEEKLY", "PRIVATE", "")), 409,
                "API_CALL_TEMPLATE_NAME_CONFLICT");
        assertError(send(HttpMethod.PUT, "/" + second, owner, body("weekly", "PRIVATE", "")), 409,
                "API_CALL_TEMPLATE_NAME_CONFLICT");
        assertThat(send(HttpMethod.PUT, "/" + second, owner, body("OTHER", "PRIVATE", ""))).hasStatus(200);
        assertThat(send(HttpMethod.POST, "", colleague, body("Weekly", "PRIVATE", ""))).hasStatus(201);
    }

    @Test
    void aForeignOrUnknownConnectorIsNotFound() {
        for (var id : List.of(foreignConnector.getId(), UUID.randomUUID())) {
            assertError(send(HttpMethod.POST, "", owner, body("x", "TEAM", ",\"connector_id\":\"" + id + "\"")),
                    404, "API_CONNECTOR_NOT_FOUND");
        }
    }

    @Test
    void theOperationMustBeInThePinnedConnectorsCatalog() {
        var schema = new ApiSchemaEntity();
        schema.setId(UUID.randomUUID());
        schema.setConnectorId(connector.getId());
        schema.setSchemaType(ApiSchemaType.OPENAPI);
        schema.setRawContent("{}");
        schema.setParsedOperations(objectMapper.writeValueAsString(List.of(
                new ApiOperation("listOrders", "GET", "/orders", null, false, null, null))));
        schemaRepository.saveAndFlush(schema);
        var pin = ",\"connector_id\":\"" + connector.getId() + "\",\"operation_id\":";

        assertThat(send(HttpMethod.POST, "", owner, body("known", "TEAM", pin + "\"listOrders\""))).hasStatus(201);
        assertError(send(HttpMethod.POST, "", owner, body("unknown", "TEAM", pin + "\"gone\"")), 422,
                "API_REQUEST_VALIDATION_ERROR");
    }

    @Test
    void invalidBinaryContentIs422() {
        assertError(send(HttpMethod.POST, "", owner,
                        body("x", "TEAM", ",\"body_type\":\"BINARY\",\"request_body\":\"not base64!\"")), 422,
                "API_REQUEST_VALIDATION_ERROR");
    }

    @Test
    void restoreSurvivesTheConnectorsDeletion() {
        var id = createdId("Pinned", "PRIVATE", ",\"connector_id\":\"" + connector.getId() + "\"");
        var version = json(send(HttpMethod.GET, "/" + id + "/versions", owner, null))
                .get("content").get(0).get("id").stringValue();
        connectorRepository.deleteById(connector.getId());

        var restored = send(HttpMethod.POST, "/" + id + "/versions/" + version + "/restore", owner, null);

        assertThat(restored).hasStatus(200);
        assertThat(json(restored).has("connector_id")).isFalse();
        assertThat(versionCount(id)).isEqualTo(2);
    }

    @Test
    void theListFiltersAndIgnoresAnUnknownSort() {
        createdId("Finance", "PRIVATE", ",\"tags\":[\"finance\"],\"connector_id\":\"" + connector.getId() + "\"");
        createdId("Ops", "TEAM", ",\"tags\":[\"ops\"],\"description\":\"Nightly job\"");

        assertThat(names("", owner)).containsExactly("Ops", "Finance");
        assertThat(names("", colleague)).containsExactly("Ops");
        assertThat(names("?tag=finance", owner)).containsExactly("Finance");
        assertThat(names("?visibility=TEAM", owner)).containsExactly("Ops");
        assertThat(names("?connector_id=" + connector.getId(), owner)).containsExactly("Finance");
        assertThat(names("?q=NIGHTLY", owner)).containsExactly("Ops");
        assertThat(names("?sort=bogus,asc", owner)).hasSize(2);
        var page = json(send(HttpMethod.GET, "?size=1&page=1", owner, null));
        assertThat(page.get("total_elements").longValue()).isEqualTo(2);
        assertThat(page.get("total_pages").intValue()).isEqualTo(2);
        assertThat(json(send(HttpMethod.GET, "?size=500", owner, null)).get("size").intValue()).isEqualTo(100);
    }

    private List<String> names(String query, UserEntity user) {
        return json(send(HttpMethod.GET, query, user, null)).get("content").valueStream()
                .map(t -> t.get("name").stringValue()).toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{'visibility':'TEAM','verb':'GET','request_path':'/x'}",
            "{'name':' ','visibility':'TEAM','verb':'GET','request_path':'/x'}",
            "{'name':'N129','visibility':'TEAM','verb':'GET','request_path':'/x'}",
            "{'name':'x','verb':'GET','request_path':'/x'}",
            "{'name':'x','visibility':'TEAM','request_path':'/x'}",
            "{'name':'x','visibility':'TEAM','verb':'ABCDEFGHIJKLMNOPQ','request_path':'/x'}",
            "{'name':'x','visibility':'TEAM','verb':'GET'}",
            "{'name':'x','visibility':'TEAM','verb':'GET','request_path':'/x','description':'D1001'}",
            "{'name':'x','visibility':'TEAM','verb':'GET','request_path':'/x','tags':['T33']}",
            "{'name':'x','visibility':'TEAM','verb':'GET','request_path':'/x',"
                    + "'tags':['1','2','3','4','5','6','7','8','9','10','11']}",
            "{'name':'x','visibility':'TEAM','verb':'GET','request_path':'/x','variable_overrides':{'a':'b'}}",
            "{'name':'x','visibility':'EVERYONE','verb':'GET','request_path':'/x'}",
            "{'name':'x','visibility':'TEAM','verb':'GET','request_path':'/x','connector_id':'nope'}"})
    void anInvalidBodyIs400OnCreateAndUpdate(String template) {
        var invalid = template.replace('\'', '"').replace("N129", "n".repeat(129))
                .replace("D1001", "d".repeat(1001)).replace("T33", "t".repeat(33));
        var id = createdId("Existing", "PRIVATE", "");

        assertError(send(HttpMethod.POST, "", owner, invalid), 400, "VALIDATION_ERROR");
        assertError(send(HttpMethod.PUT, "/" + id, owner, invalid), 400, "VALIDATION_ERROR");
        assertThat(versionCount(id)).isEqualTo(1);
    }

    private static void assertError(MvcTestResult result, int status, String error) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.error").asString().isEqualTo(error);
    }

    private MvcTestResult send(HttpMethod method, String path, UserEntity user, String body) {
        var request = mvc.method(method).uri(BASE + path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(user));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private JsonNode json(MvcTestResult result) {
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private OrganizationEntity saveOrg(String slug) {
        var entity = new OrganizationEntity();
        entity.setId(UUID.randomUUID());
        entity.setName(slug);
        entity.setSlug(slug);
        return organizationRepository.save(entity);
    }

    private UserEntity saveUser(OrganizationEntity organization, String name, UserRoleType role) {
        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail(name + "@example.com");
        entity.setDisplayName(name);
        entity.setPasswordHash("x");
        entity.setRole(role);
        entity.setAuthProvider(AuthProviderType.LOCAL);
        entity.setActive(true);
        entity.setOrganization(organization);
        return userRepository.save(entity);
    }

    private ApiConnectorEntity saveConnector(OrganizationEntity organization, String name) {
        var entity = new ApiConnectorEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organization.getId());
        entity.setName(name);
        entity.setProtocol(ApiProtocol.REST);
        entity.setBaseUrl("https://api.invalid");
        entity.setAuthMethod(ApiAuthMethod.NONE);
        entity.setActive(true);
        return connectorRepository.save(entity);
    }

    private String token(UserEntity user) {
        return jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(),
                user.getDisplayName(), user.getRole(), user.getOrganization().getId(), user.isActive(),
                user.getAuthProvider(), user.getPasswordHash(), user.getLastLoginAt(),
                user.getPreferredLanguage(), user.isTotpEnabled(), user.getCreatedAt()));
    }
}
