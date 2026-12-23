package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiMaskingMatcherType;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiSchemaType;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorMaskingPolicyEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiSchemaEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorMaskingPolicyRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * Paginated fetch end to end (#980): the config endpoints against a real database, then an approved
 * request that follows three upstream pages into one masked snapshot.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@Import(PermissiveOutboundTargetGuardConfig.class)
class ApiPaginationIntegrationTest {

    private static final String READ = "GET /users/{id}";
    private static final String WRITE = "createUser";
    private static final String CURSOR = """
            {"strategy":"CURSOR","cursor_path":"meta.next","cursor_param":"cursor","items_path":"data"}
            """;

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiConnectorUserPermissionRepository permissionRepository;
    @Autowired ApiConnectorMaskingPolicyRepository maskingPolicyRepository;
    @Autowired ApiSchemaRepository schemaRepository;
    @Autowired ApiRequestRepository requestRepository;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private final List<String> upstreamQueries = new CopyOnWriteArrayList<>();

    private MockMvcTester mvc;
    private HttpServer upstream;
    private OrganizationEntity org;
    private UserEntity admin;
    private UserEntity analyst;
    private UserEntity outsider;
    private ApiConnectorEntity connector;

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            var query = exchange.getRequestURI().getQuery();
            upstreamQueries.add(String.valueOf(query));
            int page = query == null || !query.contains("cursor=") ? 1
                    : Integer.parseInt(query.replaceAll(".*cursor=p(\\d).*", "$1"));
            var body = """
                    {"data":[{"id":%d,"email":"user%d@acme.test"}],"meta":{"next":%s}}
                    """.formatted(page, page, page < 3 ? "\"p" + (page + 1) + "\"" : "null")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();

        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("ApiPagination " + suffix);
        org.setSlug("api-pagination-" + suffix);
        organizationRepository.save(org);
        admin = saveUser("admin-" + suffix, UserRoleType.ADMIN);
        analyst = saveUser("analyst-" + suffix, UserRoleType.ANALYST);
        outsider = saveUser("outsider-" + suffix, UserRoleType.ANALYST);

        connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(org.getId());
        connector.setName("pagination-" + suffix);
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("http://127.0.0.1:" + upstream.getAddress().getPort());
        connector.setAiAnalysisEnabled(false);
        connector.setCostPerCallMicros(1_000L);
        connectorRepository.save(connector);
        var schema = new ApiSchemaEntity();
        schema.setId(UUID.randomUUID());
        schema.setConnectorId(connector.getId());
        schema.setSchemaType(ApiSchemaType.OPENAPI);
        schema.setRawContent("{}");
        schema.setParsedOperations(objectMapper.writeValueAsString(List.of(
                new ApiOperation(READ, "GET", "/users/{id}", null, false, null, null),
                new ApiOperation(WRITE, "POST", "/users", null, true, null, null))));
        schemaRepository.save(schema);
        var grant = new ApiConnectorUserPermissionEntity();
        grant.setId(UUID.randomUUID());
        grant.setConnectorId(connector.getId());
        grant.setUserId(analyst.getId());
        grant.setCanRead(true);
        grant.setCreatedBy(admin.getId());
        permissionRepository.save(grant);
    }

    /** Scoped to this class's own rows — the Testcontainers database is shared. */
    @AfterEach
    void cleanup() {
        upstream.stop(0);
        jdbcTemplate.update("delete from audit_log where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from user_notifications where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from api_requests where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from api_connector_usage_daily where connector_id = ?", connector.getId());
        jdbcTemplate.update("delete from api_connector_masking_policy where connector_id = ?", connector.getId());
        jdbcTemplate.update("delete from api_operation_pagination where connector_id = ?", connector.getId());
        jdbcTemplate.update("delete from api_schemas where connector_id = ?", connector.getId());
        permissionRepository.deleteAll(permissionRepository.findByConnectorId(connector.getId()));
        connectorRepository.deleteById(connector.getId());
        userRepository.deleteAllById(List.of(admin.getId(), analyst.getId(), outsider.getId()));
        organizationRepository.deleteById(org.getId());
    }

    @Test
    void configRoundTripForAnOperationIdWithSlashes() {
        assertThat(json(get(admin, "/pagination", READ)).get("source").stringValue()).isEqualTo("NONE");

        var stored = put(admin, READ, CURSOR);
        assertThat(stored).hasStatus(200);
        assertThat(json(stored).get("operation_id").stringValue()).isEqualTo(READ);
        assertThat(json(stored).get("orphaned").booleanValue()).isFalse();
        assertThat(put(admin, READ, CURSOR.replace("\"data\"", "\"rows\""))).hasStatus(200);

        // A member with a grant on the connector may read it; one without gets a 404.
        var read = json(get(analyst, "/pagination", READ));
        assertThat(read.get("source").stringValue()).isEqualTo("OPERATION");
        assertThat(read.get("config").get("items_path").stringValue()).isEqualTo("rows");
        assertThat(get(outsider, "/pagination", READ)).hasStatus(404);

        assertThat(json(get(admin, "/pagination-overrides", null)).size()).isEqualTo(1);
        assertThat(delete(admin, READ)).hasStatus(204);
        assertThat(delete(admin, READ)).hasStatus(204);
        assertThat(json(get(admin, "/pagination", READ)).get("source").stringValue()).isEqualTo("NONE");
        assertThat(jdbcTemplate.queryForList("select action from audit_log where organization_id = ? "
                + "order by created_at", String.class, org.getId())).containsExactly(
                "API_CONNECTOR_PAGINATION_UPDATED", "API_CONNECTOR_PAGINATION_UPDATED",
                "API_CONNECTOR_PAGINATION_DELETED");
    }

    @Test
    void writesAreAdminOnlyAndInvalidConfigsAreRefused() {
        assertThat(put(analyst, READ, CURSOR)).hasStatus(403);
        assertThat(delete(analyst, READ)).hasStatus(403);
        assertThat(get(analyst, "/pagination-overrides", null)).hasStatus(403);

        for (var invalid : List.of("{}", "{\"strategy\":\"CURSOR\"}",
                "{\"strategy\":\"LINK_HEADER\",\"items_path\":\"$.data\"}")) {
            var refused = put(admin, READ, invalid);
            assertThat(refused).as(invalid).hasStatus(422);
            assertThat(json(refused).get("error").stringValue()).isEqualTo("API_PAGINATION_CONFIG_INVALID");
        }
        assertThat(put(admin, "notInTheCatalog", CURSOR)).hasStatus(422);
        assertThat(put(admin, READ, CURSOR.replace("items_path", "item_path"))).hasStatus(400);
        for (var bad : List.of(put(admin, READ, "{\"strategy\":\"TELEPATHY\"}"), put(admin, null, CURSOR))) {
            assertThat(bad).hasStatus(400);
            assertThat(json(bad).get("error").stringValue()).isEqualTo("VALIDATION_ERROR");
            assertThat(json(bad).get("detail").stringValue()).isNotBlank();
        }
        assertThat(jdbcTemplate.queryForObject("select count(*) from api_operation_pagination "
                + "where connector_id = ?", Integer.class, connector.getId())).isZero();
    }

    @Test
    void theConnectorDefaultReachesReadsOnlyAndAMisspelledKeyNeverClearsIt() {
        assertThat(putConnector("{\"pagination_defaults\":{\"strategy\":\"LINK_HEADER\",\"max_pages\":4}}"))
                .hasStatus(200);
        assertThat(putConnector("{\"pagination_defaults\":{\"stratgy\":\"CURSOR\"}}")).hasStatus(400);
        var unreadable = putConnector("{\"pagination_defaults\":{\"strategy\":\"TELEPATHY\"}}");
        assertThat(unreadable).hasStatus(400);
        assertThat(json(unreadable).get("error").stringValue()).isEqualTo("VALIDATION_ERROR");
        assertThat(putConnector("{\"timeout_ms\":4000}")).hasStatus(200);

        var operations = json(get(analyst, "", null));
        assertThat(operations.get(0).get("pagination_source").stringValue()).isEqualTo("CONNECTOR");
        assertThat(operations.get(0).get("pagination").get("max_pages").intValue()).isEqualTo(4);
        assertThat(operations.get(1).get("pagination_source").stringValue()).isEqualTo("NONE");
        assertThat(operations.get(1).has("pagination")).isFalse();

        assertThat(putConnector("{\"pagination_defaults\":{}}")).hasStatus(200);
        assertThat(json(get(analyst, "/pagination", READ)).get("source").stringValue()).isEqualTo("NONE");
    }

    @Test
    void anApprovedRequestIsFetchedPageByPageIntoOneMaskedSnapshot() {
        assertThat(put(admin, READ, CURSOR)).hasStatus(200);
        saveMask("data.email");
        var request = saveApprovedRequest();

        var executed = mvc.post().uri("/api/v1/api-requests/" + request.getId() + "/execute")
                .header(HttpHeaders.AUTHORIZATION, bearer(analyst)).exchange();

        assertThat(executed.getResponse().getStatus()).isBetween(200, 202);
        var stored = requestRepository.findById(request.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(stored.getPagesFetched()).isEqualTo(3);
        assertThat(stored.getPaginationStopReason()).isEqualTo(ApiPaginationStopReason.END);
        assertThat(stored.isResponseTruncated()).isFalse();
        assertThat(stored.getCostMicros()).isEqualTo(3_000L);
        var snapshot = objectMapper.readTree(stored.getResponseSnapshot());
        assertThat(snapshot.size()).isEqualTo(3);
        assertThat(snapshot.get(2).get("id").intValue()).isEqualTo(3);
        assertThat(stored.getResponseSnapshot()).doesNotContain("@acme.test");
        assertThat(upstreamQueries).containsExactly("null", "cursor=p2", "cursor=p3");
        assertThat(jdbcTemplate.queryForObject("select sum(calls) from api_connector_usage_daily "
                + "where connector_id = ?", Integer.class, connector.getId())).isEqualTo(3);

        var view = json(mvc.get().uri("/api/v1/api-requests/" + request.getId())
                .header(HttpHeaders.AUTHORIZATION, bearer(analyst)).exchange());
        assertThat(view.get("pages_fetched").intValue()).isEqualTo(3);
        assertThat(view.get("pagination_stop_reason").stringValue()).isEqualTo("END");
        assertThat(jdbcTemplate.queryForObject("select metadata::text from audit_log where organization_id = ? "
                + "and action = 'API_REQUEST_EXECUTED'", String.class, org.getId()))
                .contains("\"pages_fetched\": 3").contains("\"pagination_stop_reason\": \"END\"");
    }

    private ApiRequestEntity saveApprovedRequest() {
        var request = new ApiRequestEntity();
        request.setId(UUID.randomUUID());
        request.setConnectorId(connector.getId());
        request.setOrganizationId(org.getId());
        request.setSubmittedBy(analyst.getId());
        request.setOperationId(READ);
        request.setVerb("GET");
        request.setRequestPath("/users/7");
        request.setStatus(QueryStatus.APPROVED);
        return requestRepository.save(request);
    }

    private void saveMask(String path) {
        var policy = new ApiConnectorMaskingPolicyEntity();
        policy.setId(UUID.randomUUID());
        policy.setOrganizationId(org.getId());
        policy.setConnectorId(connector.getId());
        policy.setMatcherType(ApiMaskingMatcherType.JSON_PATH);
        policy.setFieldRef(path);
        policy.setStrategy(MaskingStrategy.FULL);
        policy.setEnabled(true);
        maskingPolicyRepository.save(policy);
    }

    private MvcTestResult get(UserEntity caller, String suffix, String operationId) {
        return exchange(HttpMethod.GET, caller, suffix, operationId, null);
    }

    private MvcTestResult put(UserEntity caller, String operationId, String body) {
        return exchange(HttpMethod.PUT, caller, "/pagination", operationId, body);
    }

    private MvcTestResult delete(UserEntity caller, String operationId) {
        return exchange(HttpMethod.DELETE, caller, "/pagination", operationId, null);
    }

    private MvcTestResult exchange(HttpMethod method, UserEntity caller, String suffix, String operationId,
                                   String body) {
        var request = mvc.method(method).uri("/api/v1/api-connectors/" + connector.getId() + "/operations" + suffix)
                .header(HttpHeaders.AUTHORIZATION, bearer(caller));
        if (operationId != null) {
            request.queryParam("operation_id", operationId);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private MvcTestResult putConnector(String body) {
        return mvc.put().uri("/api/v1/api-connectors/" + connector.getId())
                .header(HttpHeaders.AUTHORIZATION, bearer(admin))
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private JsonNode json(MvcTestResult result) {
        try {
            return objectMapper.readTree(result.getResponse().getContentAsString());
        } catch (java.io.UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private UserEntity saveUser(String name, UserRoleType role) {
        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail(name + "@example.com");
        entity.setDisplayName(name);
        entity.setPasswordHash("x");
        entity.setRole(role);
        entity.setAuthProvider(AuthProviderType.LOCAL);
        entity.setActive(true);
        entity.setOrganization(org);
        return userRepository.save(entity);
    }

    private String bearer(UserEntity entity) {
        return "Bearer " + jwtService.generateAccessToken(new UserView(entity.getId(), entity.getEmail(),
                entity.getDisplayName(), entity.getRole(), entity.getOrganization().getId(), entity.isActive(),
                entity.getAuthProvider(), entity.getPasswordHash(), entity.getLastLoginAt(),
                entity.getPreferredLanguage(), entity.isTotpEnabled(), entity.getCreatedAt()));
    }
}
