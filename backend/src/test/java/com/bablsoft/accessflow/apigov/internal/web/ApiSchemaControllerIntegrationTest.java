package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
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
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * Pins the operation-filter wire contract: raw snake_case JSON in, snake_case JSON out, through the
 * application's own Jackson configuration. Jackson ignores unknown properties, so a body in any
 * other casing would silently import the whole catalog — which is how the SPA lost every filter.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ApiSchemaControllerIntegrationTest {

    private static final String SPEC = """
            {"openapi":"3.0.0","info":{"title":"Pets","version":"1"},"paths":{
              "/pets":{
                "get":{"operationId":"listPets","tags":["pets"],"responses":{"200":{"description":"ok"}}},
                "post":{"operationId":"createPet","tags":["pets"],"responses":{"201":{"description":"ok"}}}},
              "/pets/{id}":{
                "delete":{"operationId":"deletePet","tags":["pets"],"deprecated":true,
                          "responses":{"204":{"description":"ok"}}}},
              "/internal/health":{
                "get":{"operationId":"internalHealth","tags":["internal"],"responses":{"200":{"description":"ok"}}}},
              "/admin/reindex":{
                "post":{"operationId":"adminReindex","tags":["admin"],"responses":{"202":{"description":"ok"}}}}}}
            """;

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiSchemaRepository schemaRepository;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;
    private ApiConnectorEntity connector;
    private String adminToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Filter " + suffix);
        org.setSlug("filter-" + suffix);
        org = organizationRepository.save(org);
        admin = saveAdmin("admin-filter-" + suffix + "@example.com");
        adminToken = token(admin);
        connector = saveConnector();
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("delete from audit_log where organization_id = ?", org.getId());
        schemaRepository.deleteAll(schemaRepository.findByConnectorIdOrderByCreatedAtDesc(connector.getId()));
        connectorRepository.deleteById(connector.getId());
        userRepository.deleteById(admin.getId());
        organizationRepository.deleteById(org.getId());
    }

    @Test
    void uploadAppliesASnakeCaseFilterAndEchoesItBack() {
        var result = upload("""
                {"exclude_paths":["/internal/**"],"exclude_tags":["admin"]}
                """);

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.total_operation_count").asNumber().isEqualTo(5);
        assertThat(result).bodyJson().extractingPath("$.operation_count").asNumber().isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$.operation_filter.exclude_paths").asArray()
                .containsExactly("/internal/**");
        assertThat(result).bodyJson().extractingPath("$.operation_filter.exclude_tags").asArray()
                .containsExactly("admin");
        assertThat(result).bodyJson().extractingPath("$.operation_filter.exclude_deprecated").asBoolean().isFalse();
        assertThat(result).bodyJson().extractingPath("$.operation_filter").asMap().containsOnlyKeys(
                "include_paths", "exclude_paths", "include_verbs", "exclude_verbs", "include_operation_ids",
                "exclude_operation_ids", "include_tags", "exclude_tags", "exclude_deprecated");

        var listed = get("/api/v1/api-connectors/%s/schemas".formatted(connector.getId()));
        assertThat(listed).hasStatus(200);
        assertThat(listed).bodyJson().extractingPath("$[0].operation_filter.exclude_paths").asArray()
                .containsExactly("/internal/**");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyFilterField")
    void previewBindsEverySnakeCaseFilterField(String field, String value, List<String> excluded) {
        var preview = mvc.post().uri("/api/v1/api-connectors/%s/schemas/preview".formatted(connector.getId()))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"schema_type\":\"OPENAPI\",\"raw_content\":%s,\"filter\":{\"%s\":%s}}"
                        .formatted(quote(SPEC), field, value))
                .exchange();

        assertThat(preview).hasStatus(200);
        assertThat(preview).bodyJson().extractingPath("$.total_count").asNumber().isEqualTo(5);
        assertThat(preview).bodyJson().extractingPath("$.kept_count").asNumber().isEqualTo(5 - excluded.size());
        assertThat(preview).bodyJson().extractingPath("$.excluded[*].operation_id").asArray()
                .containsExactlyInAnyOrderElementsOf(excluded);
        assertThat(schemaRepository.findByConnectorIdOrderByCreatedAtDesc(connector.getId())).isEmpty();
    }

    static Stream<Arguments> everyFilterField() {
        return Stream.of(
                Arguments.of("include_paths", "[\"/pets*\"]", List.of("internalHealth", "adminReindex")),
                Arguments.of("exclude_paths", "[\"/internal/**\"]", List.of("internalHealth")),
                Arguments.of("include_verbs", "[\"GET\"]", List.of("createPet", "deletePet", "adminReindex")),
                Arguments.of("exclude_verbs", "[\"delete\"]", List.of("deletePet")),
                Arguments.of("include_operation_ids", "[\"*Pet*\"]", List.of("internalHealth", "adminReindex")),
                Arguments.of("exclude_operation_ids", "[\"admin*\"]", List.of("adminReindex")),
                Arguments.of("include_tags", "[\"internal\"]",
                        List.of("listPets", "createPet", "deletePet", "adminReindex")),
                Arguments.of("exclude_tags", "[\"pets\"]", List.of("listPets", "createPet", "deletePet")),
                Arguments.of("exclude_deprecated", "true", List.of("deletePet")));
    }

    @Test
    void updateFilterReplacesTheStoredFilterFromASnakeCaseBody() {
        assertThat(upload("{\"exclude_paths\":[\"/internal/**\"]}")).hasStatus(201);
        var schemaId = schemaRepository.findFirstByConnectorIdOrderByCreatedAtDesc(connector.getId())
                .orElseThrow().getId();

        var updated = mvc.put().uri("/api/v1/api-connectors/%s/schemas/%s/filter"
                        .formatted(connector.getId(), schemaId))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"exclude_operation_ids":["admin*"],"exclude_deprecated":true}
                        """)
                .exchange();

        assertThat(updated).hasStatus(200);
        assertThat(updated).bodyJson().extractingPath("$.operation_count").asNumber().isEqualTo(3);
        assertThat(updated).bodyJson().extractingPath("$.operation_filter.exclude_operation_ids").asArray()
                .containsExactly("admin*");
        assertThat(updated).bodyJson().extractingPath("$.operation_filter.exclude_deprecated").asBoolean().isTrue();
        assertThat(updated).bodyJson().extractingPath("$.operation_filter.exclude_paths").asArray().isEmpty();
        var operations = get("/api/v1/api-connectors/%s/operations".formatted(connector.getId()));
        assertThat(operations).bodyJson().extractingPath("$[*].operation_id").asArray()
                .containsExactlyInAnyOrder("listPets", "createPet", "internalHealth");
    }

    private MvcTestResult upload(String filterJson) {
        return mvc.post().uri("/api/v1/api-connectors/%s/schemas".formatted(connector.getId()))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"schema_type\":\"OPENAPI\",\"raw_content\":%s,\"filter\":%s}"
                        .formatted(quote(SPEC), filterJson.strip()))
                .exchange();
    }

    private MvcTestResult get(String uri) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken).exchange();
    }

    private ApiConnectorEntity saveConnector() {
        var entity = new ApiConnectorEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(org.getId());
        entity.setName("pets-" + UUID.randomUUID().toString().substring(0, 8));
        entity.setProtocol(ApiProtocol.REST);
        entity.setBaseUrl("https://api.invalid");
        entity.setAuthMethod(ApiAuthMethod.NONE);
        entity.setActive(true);
        entity.setRequireReviewReads(false);
        entity.setRequireReviewWrites(true);
        return connectorRepository.save(entity);
    }

    private UserEntity saveAdmin(String email) {
        var entity = new UserEntity();
        entity.setId(UUID.randomUUID());
        entity.setEmail(email);
        entity.setDisplayName(email);
        entity.setPasswordHash("x");
        entity.setRole(UserRoleType.ADMIN);
        entity.setAuthProvider(AuthProviderType.LOCAL);
        entity.setActive(true);
        entity.setOrganization(org);
        return userRepository.save(entity);
    }

    private String token(UserEntity entity) {
        var view = new UserView(entity.getId(), entity.getEmail(), entity.getDisplayName(), entity.getRole(),
                entity.getOrganization().getId(), entity.isActive(), entity.getAuthProvider(),
                entity.getPasswordHash(), entity.getLastLoginAt(), entity.getPreferredLanguage(),
                entity.isTotpEnabled(), entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }

    private static String quote(String raw) {
        return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }
}
