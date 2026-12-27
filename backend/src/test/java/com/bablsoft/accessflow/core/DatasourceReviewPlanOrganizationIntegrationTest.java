package com.bablsoft.accessflow.core;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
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
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * A review plan belongs to one organization, and a datasource of another organization may not be
 * governed by it: the plan names who approves the datasource's queries and settles whether a human
 * is asked at all.
 *
 * <p>Two organizations share the database. The <em>home</em> organization owns the datasource under
 * test; the <em>foreign</em> one owns the review plan. Every test uses rows of its own, so the class
 * needs no cleanup beyond the reset between test classes.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DatasourceReviewPlanOrganizationIntegrationTest {

    private static final String REVIEW_PLAN_NOT_FOUND = "REVIEW_PLAN_NOT_FOUND";
    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {
    };

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private OrganizationEntity home;
    private String homeAdminToken;
    private ReviewPlanEntity homePlan;
    private ReviewPlanEntity foreignPlan;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        home = saveOrganization("home");
        var foreign = saveOrganization("foreign");
        homeAdminToken = jwtService.generateAccessToken(view(saveUser(home, UserRoleType.ADMIN)));
        homePlan = saveReviewPlan(home);
        foreignPlan = saveReviewPlan(foreign);
    }

    @Test
    void creatingADatasourceWithAnotherOrganizationsReviewPlanIsRefused() {
        var name = "ds-" + UUID.randomUUID();

        var response = post("/api/v1/datasources", datasourceBody(name, foreignPlan.getId()));

        assertReviewPlanNotFound(response);
        assertThat(datasourceRepository.findAllByOrganization_Id(home.getId()))
                .noneMatch(datasource -> datasource.getName().equals(name));
    }

    @Test
    void updatingADatasourceToAnotherOrganizationsReviewPlanIsRefused() {
        var datasource = saveDatasource(home, homePlan);

        var response = put("/api/v1/datasources/" + datasource.getId(),
                "{\"max_rows_per_query\":77,\"review_plan_id\":\"%s\"}"
                        .formatted(foreignPlan.getId()));

        assertReviewPlanNotFound(response);
        assertThat(storedReviewPlanId(datasource)).isEqualTo(homePlan.getId());
        // The settings form sends every field: nothing else of a refused save is kept either.
        assertThat(jdbcTemplate.queryForObject(
                "SELECT max_rows_per_query FROM datasources WHERE id = ?", Integer.class,
                datasource.getId())).isEqualTo(1000);
    }

    @Test
    void creatingADatasourceAnswersTheSameForAnUnknownReviewPlanAndAnotherOrganizations() {
        var foreign = post("/api/v1/datasources",
                datasourceBody("ds-" + UUID.randomUUID(), foreignPlan.getId()));
        var unknown = post("/api/v1/datasources",
                datasourceBody("ds-" + UUID.randomUUID(), UUID.randomUUID()));

        assertReviewPlanNotFound(unknown);
        assertThat(comparable(unknown)).isEqualTo(comparable(foreign));
    }

    @Test
    void updatingADatasourceAnswersTheSameForAnUnknownReviewPlanAndAnotherOrganizations() {
        var datasource = saveDatasource(home, null);
        var uri = "/api/v1/datasources/" + datasource.getId();

        var foreign = put(uri, reviewPlanBody(foreignPlan.getId()));
        var unknown = put(uri, reviewPlanBody(UUID.randomUUID()));

        assertReviewPlanNotFound(unknown);
        assertThat(comparable(unknown)).isEqualTo(comparable(foreign));
        assertThat(storedReviewPlanId(datasource)).isNull();
    }

    @Test
    void aDatasourceTakesAReviewPlanOfItsOwnOrganization() {
        var created = post("/api/v1/datasources",
                datasourceBody("ds-" + UUID.randomUUID(), homePlan.getId()));

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.review_plan_id").asString()
                .isEqualTo(homePlan.getId().toString());

        var datasource = saveDatasource(home, null);
        var updated = put("/api/v1/datasources/" + datasource.getId(),
                reviewPlanBody(homePlan.getId()));

        assertThat(updated).hasStatus(200);
        assertThat(storedReviewPlanId(datasource)).isEqualTo(homePlan.getId());
    }

    private void assertReviewPlanNotFound(MvcTestResult response) {
        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo(REVIEW_PLAN_NOT_FOUND);
    }

    /** The response without the two fields that differ between any two calls. */
    private Map<String, Object> comparable(MvcTestResult response) {
        try {
            var body = objectMapper.readValue(response.getResponse().getContentAsString(), JSON_OBJECT);
            body.remove("timestamp");
            body.remove("traceId");
            body.put("http_status", response.getResponse().getStatus());
            return body;
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private UUID storedReviewPlanId(DatasourceEntity datasource) {
        return jdbcTemplate.queryForObject("SELECT review_plan_id FROM datasources WHERE id = ?",
                UUID.class, datasource.getId());
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + homeAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult put(String uri, String body) {
        return mvc.put().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + homeAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private static String reviewPlanBody(UUID reviewPlanId) {
        return "{\"review_plan_id\":\"%s\"}".formatted(reviewPlanId);
    }

    private static String datasourceBody(String name, UUID reviewPlanId) {
        return """
                {
                  "name": "%s",
                  "db_type": "POSTGRESQL",
                  "host": "db.example.com",
                  "port": 5432,
                  "database_name": "appdb",
                  "username": "svc",
                  "password": "not-a-real-password",
                  "ssl_mode": "DISABLE",
                  "ai_analysis_enabled": false,
                  "review_plan_id": "%s"
                }
                """.formatted(name, reviewPlanId);
    }

    private OrganizationEntity saveOrganization(String label) {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName(label + "-" + organization.getId());
        organization.setSlug(label + "-" + organization.getId());
        return organizationRepository.save(organization);
    }

    private UserEntity saveUser(OrganizationEntity organization, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("plan-binding-" + user.getId() + "@example.com");
        user.setDisplayName("Plan binding");
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private ReviewPlanEntity saveReviewPlan(OrganizationEntity organization) {
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(organization);
        plan.setName("plan-" + plan.getId());
        return reviewPlanRepository.save(plan);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity organization, ReviewPlanEntity plan) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("ds-" + datasource.getId());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("appdb");
        datasource.setUsername("svc");
        datasource.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(false);
        datasource.setReviewPlan(plan);
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }

    private static UserView view(UserEntity user) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                user.getOrganization().getId(), user.isActive(), user.getAuthProvider(),
                user.getPasswordHash(), user.getLastLoginAt(), user.getPreferredLanguage(),
                user.isTotpEnabled(), user.getCreatedAt());
    }
}
