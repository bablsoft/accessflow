package com.bablsoft.accessflow.workflow.internal.web;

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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * The application's mapper ignores unknown properties, so a routing-policy body with its scope key
 * in the wrong case used to be saved as a policy for the whole organization. Both policy families
 * now answer 400 and store nothing; the snake_case body the clients send is unaffected.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RoutingPolicyUnknownKeyIntegrationTest {

    private static final String QUERY_POLICIES = "/api/v1/admin/routing-policies";
    private static final String DEPLOYMENT_POLICIES = "/api/v1/admin/deployment-routing-policies";

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;
    private String adminToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("RoutingKeys " + suffix);
        org.setSlug("routing-keys-" + suffix);
        org = organizationRepository.save(org);
        admin = new UserEntity();
        admin.setId(UUID.randomUUID());
        admin.setEmail("admin-routing-keys-" + suffix + "@example.com");
        admin.setDisplayName("Admin");
        admin.setPasswordHash("x");
        admin.setRole(UserRoleType.ADMIN);
        admin.setAuthProvider(AuthProviderType.LOCAL);
        admin.setActive(true);
        admin.setOrganization(org);
        admin = userRepository.save(admin);
        adminToken = jwtService.generateAccessToken(new UserView(admin.getId(), admin.getEmail(),
                admin.getDisplayName(), admin.getRole(), org.getId(), true, AuthProviderType.LOCAL,
                admin.getPasswordHash(), null, null, false, Instant.now()));
    }

    /** Scoped to this class's own rows — the Testcontainers database is shared. */
    @AfterEach
    void cleanup() {
        jdbcTemplate.update("delete from audit_log where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from routing_policy where organization_id = ?", org.getId());
        jdbcTemplate.update("delete from deployment_routing_policies where organization_id = ?",
                org.getId());
        userRepository.deleteById(admin.getId());
        organizationRepository.deleteById(org.getId());
    }

    @Test
    void aQueryRoutingPolicyWithItsDatasourceKeyInTheWrongCaseIsRefused() {
        var created = post(QUERY_POLICIES, """
                {"name":"auto-approve one datasource","datasourceId":"%s","priority":1,
                 "enabled":true,"condition":{"type":"and","children":[]},"action":"AUTO_APPROVE"}
                """.formatted(UUID.randomUUID()));

        assertThat(created).hasStatus(400);
        assertThat(count("routing_policy")).isZero();
    }

    @Test
    void aQueryRoutingPolicyInTheDocumentedShapeIsStillAccepted() {
        var created = post(QUERY_POLICIES, """
                {"name":"reject everything","priority":1,"enabled":true,
                 "condition":{"type":"and","children":[]},"action":"AUTO_REJECT","reason":"frozen"}
                """);

        assertThat(created).hasStatus(201);
        assertThat(count("routing_policy")).isEqualTo(1);

        var id = jdbcTemplate.queryForObject(
                "select id from routing_policy where organization_id = ?", UUID.class, org.getId());
        var replaced = put(QUERY_POLICIES + "/" + id, """
                {"name":"reject everything","datasource":"x","priority":1,"enabled":true,
                 "condition":{"type":"and","children":[]},"action":"AUTO_REJECT","reason":"frozen"}
                """);
        assertThat(replaced).hasStatus(400);
    }

    /** A preview of a draft the mapper quietly widened is a preview of another policy. */
    @Test
    void aSimulationWithAKeyInTheWrongCaseIsRefused() {
        var draftKey = post(QUERY_POLICIES + "/simulate", """
                {"from":"2026-01-01T00:00:00Z","to":"2026-01-08T00:00:00Z",
                 "draft":{"name":"auto-approve one datasource","datasourceId":"%s","priority":1,
                          "enabled":true,"condition":{"type":"and","children":[]},
                          "action":"AUTO_APPROVE"}}
                """.formatted(UUID.randomUUID()));
        assertThat(draftKey).hasStatus(400);

        var topLevelKey = post(QUERY_POLICIES + "/simulate", """
                {"from":"2026-01-01T00:00:00Z","to":"2026-01-08T00:00:00Z","datasourceId":"%s",
                 "draft":{"name":"auto-approve","priority":1,"enabled":true,
                          "condition":{"type":"and","children":[]},"action":"AUTO_APPROVE"}}
                """.formatted(UUID.randomUUID()));
        assertThat(topLevelKey).hasStatus(400);
    }

    @Test
    void aSimulationInTheDocumentedShapeIsStillAccepted() {
        var simulated = post(QUERY_POLICIES + "/simulate", """
                {"from":"2026-01-01T00:00:00Z","to":"2026-01-08T00:00:00Z",
                 "draft":{"name":"reject everything","priority":1,"enabled":true,
                          "condition":{"type":"and","children":[]},"action":"AUTO_REJECT",
                          "required_approvals":null,"reason":"frozen","replaces_policy_id":null,
                          "datasource_id":null},
                 "datasource_id":null}
                """);

        assertThat(simulated).hasStatus(200);
    }

    @Test
    void aDeploymentRoutingPolicyWithItsPipelineKeyInTheWrongCaseIsRefused() {
        var created = post(DEPLOYMENT_POLICIES, """
                {"pipelineId":"%s","name":"auto-approve one pipeline","action":"AUTO_APPROVE"}
                """.formatted(UUID.randomUUID()));

        assertThat(created).hasStatus(400);
        assertThat(count("deployment_routing_policies")).isZero();
    }

    @Test
    void aDeploymentRoutingPolicyInTheDocumentedShapeIsStillAccepted() {
        var created = post(DEPLOYMENT_POLICIES, """
                {"name":"two approvals","action":"REQUIRE_APPROVALS","required_approvals":2,
                 "priority":5,"enabled":true}
                """);

        assertThat(created).hasStatus(201);
        assertThat(count("deployment_routing_policies")).isEqualTo(1);

        var id = jdbcTemplate.queryForObject(
                "select id from deployment_routing_policies where organization_id = ?", UUID.class,
                org.getId());
        assertThat(put(DEPLOYMENT_POLICIES + "/" + id, "{\"requiredApprovals\":1}")).hasStatus(400);
        assertThat(jdbcTemplate.queryForObject(
                "select required_approvals from deployment_routing_policies where id = ?",
                Integer.class, id)).isEqualTo(2);
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject(
                "select count(*) from " + table + " where organization_id = ?", Integer.class,
                org.getId());
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult put(String uri, String body) {
        return mvc.put().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }
}
