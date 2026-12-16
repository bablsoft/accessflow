package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiRoutingAction;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRoutingPolicyEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRoutingPolicyRepository;
import com.bablsoft.accessflow.apigov.internal.routing.ApiRoutingPolicyEngine;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * API routing policy CRUD end to end (#1330): the permission gate, org scoping, write-time
 * validation, optimistic locking, the audit rows, and that a policy created through the API is the
 * one the routing engine then applies.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AdminApiRoutingPolicyControllerIntegrationTest {

    private static final String BASE = "/api/v1/admin/api-routing-policies";

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiRoutingPolicyRepository routingPolicyRepository;
    @Autowired ApiRoutingPolicyEngine engine;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private OrganizationEntity otherOrg;
    private ApiConnectorEntity connector;
    private ApiConnectorEntity foreignConnector;
    private UserEntity admin;
    private UserEntity analyst;
    private String adminToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = saveOrg("ApiRouting " + suffix, "api-routing-" + suffix);
        otherOrg = saveOrg("ApiRoutingOther " + suffix, "api-routing-other-" + suffix);
        admin = saveUser("admin-apiroute-" + suffix + "@example.com", UserRoleType.ADMIN);
        analyst = saveUser("analyst-apiroute-" + suffix + "@example.com", UserRoleType.ANALYST);
        connector = saveConnector(org, "billing-api-" + suffix);
        foreignConnector = saveConnector(otherOrg, "foreign-api-" + suffix);
        adminToken = generateToken(admin);
    }

    /** Scoped to this class's own rows — the Testcontainers database is shared. */
    @AfterEach
    void cleanup() {
        jdbcTemplate.update("delete from audit_log where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from api_routing_policies where organization_id in (?, ?)",
                org.getId(), otherOrg.getId());
        connectorRepository.deleteAllById(List.of(connector.getId(), foreignConnector.getId()));
        userRepository.deleteAllById(List.of(admin.getId(), analyst.getId()));
        organizationRepository.deleteAllById(List.of(org.getId(), otherOrg.getId()));
    }

    @Test
    void createReadUpdateDeleteRoundTrip() throws Exception {
        var created = post("""
                {"connector_id":"%s","name":"Stop on budget","action":"AUTO_REJECT","priority":10,
                 "conditions":{"write":true,"verbs":["post"],"operations":["createInvoice"],
                               "min_risk_level":"HIGH","budget_exhausted":true,
                               "min_budget_used_percent":80}}
                """.formatted(connector.getId()));
        assertThat(created).hasStatus(201);
        var body = json(created);
        var id = body.get("id").stringValue();
        assertThat(created.getResponse().getHeader(HttpHeaders.LOCATION)).endsWith(BASE + "/" + id);
        assertThat(body.get("version").longValue()).isZero();
        assertThat(body.get("enabled").booleanValue()).isTrue();
        assertThat(body.get("conditions").get("verbs").get(0).stringValue()).isEqualTo("POST");
        assertThat(body.get("conditions").get("min_risk_level").stringValue()).isEqualTo("HIGH");
        assertThat(body.get("unknown_condition_keys").isEmpty()).isTrue();

        var stored = routingPolicyRepository.findById(UUID.fromString(id)).orElseThrow();
        assertThat(objectMapper.readTree(stored.getConditions()).propertyNames())
                .containsExactlyInAnyOrder("write", "verbs", "operations", "minRiskLevel",
                        "budgetExhausted", "minBudgetUsedPercent");

        assertThat(get(BASE + "/" + id)).hasStatus(200);
        var listed = json(get(BASE + "?connector_id=" + connector.getId()));
        assertThat(listed.size()).isEqualTo(1);

        var updated = put(id, """
                {"name":"Review writes","action":"REQUIRE_APPROVALS","required_approvals":2,
                 "priority":20,"enabled":false,"version":0}
                """);
        assertThat(updated).hasStatus(200);
        var after = json(updated);
        assertThat(after.get("version").longValue()).isEqualTo(1);
        assertThat(after.has("connector_id")).isFalse();
        assertThat(after.get("required_approvals").intValue()).isEqualTo(2);
        assertThat(after.get("conditions").has("write")).isFalse();
        assertThat(Instant.parse(after.get("updated_at").stringValue()))
                .isAfterOrEqualTo(Instant.parse(after.get("created_at").stringValue()));

        var stale = put(id, """
                {"name":"Lost update","action":"AUTO_APPROVE","priority":20,"enabled":true,"version":0}
                """);
        assertThat(stale).hasStatus(409);
        assertThat(stale).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("API_ROUTING_POLICY_CONCURRENT_UPDATE");

        assertThat(mvc.delete().uri(BASE + "/" + id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken).exchange()).hasStatus(204);
        var gone = get(BASE + "/" + id);
        assertThat(gone).hasStatus(404);
        assertThat(gone).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("API_ROUTING_POLICY_NOT_FOUND");

        var actions = jdbcTemplate.queryForList(
                "select action from audit_log where organization_id = ? and resource_type = "
                        + "'api_routing_policy' and resource_id = ? order by created_at",
                String.class, org.getId(), UUID.fromString(id));
        assertThat(actions).containsExactly("API_ROUTING_POLICY_CREATED", "API_ROUTING_POLICY_UPDATED",
                "API_ROUTING_POLICY_DELETED");
    }

    @Test
    void aPolicyCreatedThroughTheApiIsTheOneTheEngineApplies() {
        assertThat(post("""
                {"connector_id":"%s","name":"Reject deletes","action":"AUTO_REJECT","priority":5,
                 "conditions":{"verbs":["DELETE"]}}
                """.formatted(connector.getId()))).hasStatus(201);

        var delete = engine.evaluate(org.getId(), connector.getId(),
                new ApiRoutingPolicyEngine.RoutingContext("DELETE", true, "deletePet", RiskLevel.LOW, null));
        var read = engine.evaluate(org.getId(), connector.getId(),
                new ApiRoutingPolicyEngine.RoutingContext("GET", false, "listPets", RiskLevel.LOW, null));

        assertThat(delete).isNotNull();
        assertThat(delete.action()).isEqualTo(ApiRoutingAction.AUTO_REJECT);
        assertThat(read).isNull();
    }

    @Test
    void equalPrioritiesAreEvaluatedOldestFirst() {
        var now = Instant.now();
        savePolicy("newer", ApiRoutingAction.AUTO_APPROVE, now);
        savePolicy("older", ApiRoutingAction.AUTO_REJECT, now.minusSeconds(60));

        var match = engine.evaluate(org.getId(), connector.getId(),
                new ApiRoutingPolicyEngine.RoutingContext("GET", false, null, null, null));

        assertThat(match.policyName()).isEqualTo("older");
        var listed = json(get(BASE));
        assertThat(listed.get(0).get("name").stringValue()).isEqualTo("older");
    }

    @Test
    void theConnectorListingIncludesOrgWidePoliciesButNotAnotherConnectors() {
        var second = saveConnector(org, "second-api-" + UUID.randomUUID().toString().substring(0, 8));
        try {
            post("{\"name\":\"global\",\"action\":\"AUTO_APPROVE\",\"priority\":1}");
            post("{\"connector_id\":\"%s\",\"name\":\"mine\",\"action\":\"AUTO_APPROVE\",\"priority\":2}"
                    .formatted(connector.getId()));
            post("{\"connector_id\":\"%s\",\"name\":\"theirs\",\"action\":\"AUTO_APPROVE\",\"priority\":3}"
                    .formatted(second.getId()));

            var scoped = json(get(BASE + "?connector_id=" + connector.getId()));
            var all = json(get(BASE));

            assertThat(scoped.size()).isEqualTo(2);
            assertThat(scoped.get(0).get("name").stringValue()).isEqualTo("global");
            assertThat(scoped.get(1).get("name").stringValue()).isEqualTo("mine");
            assertThat(all.size()).isEqualTo(3);
        } finally {
            jdbcTemplate.update("delete from api_routing_policies where connector_id = ?", second.getId());
            connectorRepository.deleteById(second.getId());
        }
    }

    @Test
    void deletingAConnectorRemovesItsScopedPoliciesAndKeepsOrgWideOnes() {
        post("{\"name\":\"global\",\"action\":\"AUTO_APPROVE\",\"priority\":1}");
        post("{\"connector_id\":\"%s\",\"name\":\"mine\",\"action\":\"AUTO_APPROVE\",\"priority\":2}"
                .formatted(connector.getId()));

        assertThat(mvc.delete().uri("/api/v1/api-connectors/" + connector.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken).exchange()).hasStatus(204);

        var remaining = json(get(BASE));
        assertThat(remaining.size()).isEqualTo(1);
        assertThat(remaining.get(0).get("name").stringValue()).isEqualTo("global");
    }

    @Test
    void aMisspelledConditionKeyIsRefusedNotIgnored() {
        var result = post("""
                {"name":"typo","action":"AUTO_APPROVE","conditions":{"wirte":true}}
                """);

        assertThat(result).hasStatus(400);
        assertThat(routingPolicyRepository.findByOrganizationIdOrderByPriorityAscCreatedAtAscIdAsc(
                org.getId())).isEmpty();
    }

    @Test
    void aMisspelledTopLevelFieldIsRefusedNotIgnored() {
        assertThat(post("""
                {"conector_id":"%s","name":"typo","action":"AUTO_APPROVE"}
                """.formatted(connector.getId()))).hasStatus(400);
    }

    @Test
    void beanValidationFailuresAre400() {
        assertThat(post("{\"action\":\"AUTO_APPROVE\"}")).hasStatus(400);
        assertThat(post("{\"name\":\"x\"}")).hasStatus(400);
        assertThat(post("{\"name\":\"x\",\"action\":\"AUTO_APPROVE\",\"priority\":-1}")).hasStatus(400);
        assertThat(post("{\"name\":\"x\",\"action\":\"REQUIRE_APPROVALS\",\"required_approvals\":0}"))
                .hasStatus(400);
        assertThat(post("""
                {"name":"x","action":"AUTO_APPROVE","conditions":{"min_budget_used_percent":0}}
                """)).hasStatus(400);
        assertThat(post("""
                {"name":"x","action":"AUTO_APPROVE","conditions":{"min_risk_level":"SEVERE"}}
                """)).hasStatus(400);
    }

    @Test
    void domainValidationFailuresAre422() {
        var missingApprovals = post("{\"name\":\"x\",\"action\":\"ESCALATE\"}");
        assertThat(missingApprovals).hasStatus(422);
        assertThat(missingApprovals).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("ILLEGAL_API_ROUTING_POLICY");
    }

    @Test
    void aProtocolVerbRoutesAGraphQlMutation() {
        assertThat(post("""
                {"connector_id":"%s","name":"Review mutations","action":"REQUIRE_APPROVALS",
                 "required_approvals":1,"conditions":{"verbs":["mutation"]}}
                """.formatted(connector.getId()))).hasStatus(201);

        var mutation = engine.evaluate(org.getId(), connector.getId(),
                new ApiRoutingPolicyEngine.RoutingContext("mutation", true, "createUser", null, null));
        var query = engine.evaluate(org.getId(), connector.getId(),
                new ApiRoutingPolicyEngine.RoutingContext("query", false, "users", null, null));

        assertThat(mutation).isNotNull();
        assertThat(query).isNull();
    }

    @Test
    void anOverlongVerbIs400() {
        assertThat(post("""
                {"name":"x","action":"AUTO_APPROVE","conditions":{"verbs":["%s"]}}
                """.formatted("v".repeat(256)))).hasStatus(400);
    }

    @Test
    void aForeignOrUnknownConnectorIs404NeverForbidden() {
        for (var id : List.of(foreignConnector.getId(), UUID.randomUUID())) {
            var created = post("{\"connector_id\":\"%s\",\"name\":\"x\",\"action\":\"AUTO_APPROVE\"}"
                    .formatted(id));
            assertThat(created).hasStatus(404);
            assertThat(created).bodyJson().extractingPath("$.error").asString()
                    .isEqualTo("API_CONNECTOR_NOT_FOUND");
            assertThat(get(BASE + "?connector_id=" + id)).hasStatus(404);
        }
    }

    @Test
    void anotherOrganizationsPolicyIsNotFound() {
        var foreign = new ApiRoutingPolicyEntity();
        foreign.setId(UUID.randomUUID());
        foreign.setOrganizationId(otherOrg.getId());
        foreign.setName("foreign");
        foreign.setAction(ApiRoutingAction.AUTO_APPROVE);
        routingPolicyRepository.save(foreign);

        assertThat(get(BASE + "/" + foreign.getId())).hasStatus(404);
        assertThat(put(foreign.getId().toString(), """
                {"name":"hijack","action":"AUTO_APPROVE","priority":1,"enabled":true,"version":0}
                """)).hasStatus(404);
        assertThat(mvc.delete().uri(BASE + "/" + foreign.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken).exchange()).hasStatus(404);
        assertThat(json(get(BASE)).size()).isZero();
    }

    @Test
    void aHandSeededRowReportsItsUnknownKeys() {
        var seeded = savePolicy("seeded", ApiRoutingAction.AUTO_APPROVE, Instant.now());
        jdbcTemplate.update("update api_routing_policies set conditions = ?::jsonb where id = ?",
                "{\"wirte\":true,\"verbs\":[\"GET\"]}", seeded.getId());

        var body = json(get(BASE + "/" + seeded.getId()));

        assertThat(body.get("unknown_condition_keys").get(0).stringValue()).isEqualTo("wirte");
        assertThat(body.get("conditions").get("verbs").get(0).stringValue()).isEqualTo("GET");
    }

    @Test
    void theEndpointsNeedTheConnectorManagePermission() {
        var analystToken = generateToken(analyst);
        assertThat(mvc.get().uri(BASE).header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange()).hasStatus(403);
        assertThat(mvc.post().uri(BASE).header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\",\"action\":\"AUTO_APPROVE\"}").exchange()).hasStatus(403);
        assertThat(mvc.get().uri(BASE).exchange()).hasStatus(401);
    }

    private MvcTestResult post(String body) {
        return mvc.post().uri(BASE)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult put(String id, String body) {
        return mvc.put().uri(BASE + "/" + id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult get(String uri) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken).exchange();
    }

    private JsonNode json(MvcTestResult result) {
        try {
            return objectMapper.readTree(result.getResponse().getContentAsString());
        } catch (java.io.UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private ApiRoutingPolicyEntity savePolicy(String name, ApiRoutingAction action, Instant createdAt) {
        var entity = new ApiRoutingPolicyEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(org.getId());
        entity.setConnectorId(connector.getId());
        entity.setName(name);
        entity.setAction(action);
        entity.setCreatedAt(createdAt);
        return routingPolicyRepository.save(entity);
    }

    private OrganizationEntity saveOrg(String name, String slug) {
        var entity = new OrganizationEntity();
        entity.setId(UUID.randomUUID());
        entity.setName(name);
        entity.setSlug(slug);
        return organizationRepository.save(entity);
    }

    private UserEntity saveUser(String email, UserRoleType role) {
        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail(email);
        entity.setDisplayName(email);
        entity.setPasswordHash("x");
        entity.setRole(role);
        entity.setAuthProvider(AuthProviderType.LOCAL);
        entity.setActive(true);
        entity.setOrganization(org);
        return userRepository.save(entity);
    }

    private ApiConnectorEntity saveConnector(OrganizationEntity owner, String name) {
        var entity = new ApiConnectorEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(owner.getId());
        entity.setName(name);
        entity.setProtocol(ApiProtocol.REST);
        entity.setBaseUrl("https://api.invalid");
        entity.setAuthMethod(ApiAuthMethod.NONE);
        entity.setActive(true);
        entity.setRequireReviewReads(false);
        entity.setRequireReviewWrites(true);
        return connectorRepository.save(entity);
    }

    private String generateToken(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(), entity.getEmail(), entity.getDisplayName(), entity.getRole(),
                entity.getOrganization().getId(), entity.isActive(), entity.getAuthProvider(),
                entity.getPasswordHash(), entity.getLastLoginAt(), entity.getPreferredLanguage(),
                entity.isTotpEnabled(), entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
