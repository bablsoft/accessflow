package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.scheduled.ApiConnectorSecretAgeJob;
import com.bablsoft.accessflow.core.api.AuthProviderType;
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
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * Credential age end to end (#1019): V212's columns, the stamp on create, the stale flag and the
 * once-per-episode job guard against the real schema, a connector edit that must not overwrite the
 * guard, and the rotate endpoint's permission, validation, re-arm and audit row.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ApiConnectorCredentialRotationIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiConnectorSecretAgeJob secretAgeJob;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager transactionManager;

    private MockMvcTester mvc;
    private OrganizationEntity organization;
    private UserEntity admin;
    private UserEntity analyst;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Rotation " + suffix);
        organization.setSlug("rotation-" + suffix);
        organization = organizationRepository.save(organization);
        admin = saveUser("admin-rotation-" + suffix + "@example.com", UserRoleType.ADMIN);
        analyst = saveUser("analyst-rotation-" + suffix + "@example.com", UserRoleType.ANALYST);
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("delete from user_notifications where organization_id = ?", organization.getId());
        jdbcTemplate.update("delete from audit_log where organization_id = ?", organization.getId());
        connectorRepository.findByOrganizationId(organization.getId(), Pageable.unpaged())
                .forEach(connector -> connectorRepository.deleteById(connector.getId()));
        userRepository.deleteAllById(List.of(admin.getId(), analyst.getId()));
        organizationRepository.deleteById(organization.getId());
    }

    @Test
    void staleSecretWarnsOnceSurvivesAnEditAndIsReArmedByRotation() {
        var created = mvc.post().uri("/api/v1/api-connectors")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Billing","protocol":"REST","base_url":"https://billing.test",
                         "auth_method":"BEARER_TOKEN","credentials":{"token":"tok-1"}}""");
        assertThat(created).hasStatus(201).bodyJson().extractingPath("$.credentials_stale").isEqualTo(false);
        var id = connectorRepository.findByOrganizationId(organization.getId(), Pageable.unpaged())
                .getContent().getFirst().getId();
        assertThat(rotatedAt(id)).isNotNull();

        var aged = Instant.now().minus(Duration.ofDays(200)).truncatedTo(ChronoUnit.MILLIS);
        jdbcTemplate.update("update api_connectors set credentials_rotated_at = ? where id = ?",
                Timestamp.from(aged), id);
        assertThat(mvc.get().uri("/api/v1/api-connectors/" + id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin)))
                .hasStatusOk().bodyJson().extractingPath("$.credentials_stale").isEqualTo(true);

        secretAgeJob.run();
        var notifiedAt = notifiedAt(id);
        assertThat(notifiedAt).isNotNull();
        secretAgeJob.run();
        assertThat(notifiedAt(id)).isEqualTo(notifiedAt);

        // A non-secret edit is a whole-row save: it must not write back a cleared marker or stamp.
        assertThat(mvc.put().uri("/api/v1/api-connectors/" + id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"timeout_ms\":7000}")).hasStatusOk();
        assertThat(notifiedAt(id)).isEqualTo(notifiedAt);
        assertThat(rotatedAt(id)).isEqualTo(aged);

        var rotated = mvc.post().uri("/api/v1/api-connectors/" + id + "/rotate-credentials")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"credentials\":{\"token\":\"tok-2\"}}");
        assertThat(rotated).hasStatusOk().bodyJson().extractingPath("$.credentials_stale").isEqualTo(false);
        assertThat(notifiedAt(id)).isNull();
        assertThat(rotatedAt(id)).isAfter(aged.plus(Duration.ofDays(199)));

        // The job's guard is bound to the episode it evaluated: a stale rotated_at no longer matches.
        Integer marked = new TransactionTemplate(transactionManager).execute(status ->
                connectorRepository.markSecretStaleNotified(id, aged, Instant.now()));
        assertThat(marked).isZero();
        assertThat(notifiedAt(id)).isNull();

        var metadata = jdbcTemplate.queryForObject(
                "select metadata::text from audit_log where resource_id = ? and action = 'API_CONNECTOR_CREDENTIALS_ROTATED'",
                String.class, id);
        assertThat(metadata).contains("rotated_fields").contains("credentials").doesNotContain("tok-2");
    }

    @Test
    void rotateRequiresConnectorManageAndASecretField() {
        mvc.post().uri("/api/v1/api-connectors")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Ledger","protocol":"REST","base_url":"https://ledger.test",
                         "auth_method":"BEARER_TOKEN","credentials":{"token":"tok-1"}}""")
                .exchange();
        var id = connectorRepository.findByOrganizationId(organization.getId(), Pageable.unpaged())
                .getContent().getFirst().getId();

        assertThat(mvc.post().uri("/api/v1/api-connectors/" + id + "/rotate-credentials")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(analyst))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"credentials\":{\"token\":\"tok-2\"}}"))
                .hasStatus(403);
        assertThat(mvc.post().uri("/api/v1/api-connectors/" + id + "/rotate-credentials")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"oauth2_client_secret\":\"  \"}"))
                .hasStatus(422)
                .bodyJson().extractingPath("$.error").isEqualTo("API_CONNECTOR_ROTATION_EMPTY");
        assertThat(mvc.post().uri("/api/v1/api-connectors/" + UUID.randomUUID() + "/rotate-credentials")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"oauth2_client_secret\":\"s\"}"))
                .hasStatus(404);
    }

    private Instant rotatedAt(UUID id) {
        var ts = jdbcTemplate.queryForObject("select credentials_rotated_at from api_connectors where id = ?",
                Timestamp.class, id);
        return ts == null ? null : ts.toInstant();
    }

    private Instant notifiedAt(UUID id) {
        var ts = jdbcTemplate.queryForObject("select secret_stale_notified_at from api_connectors where id = ?",
                Timestamp.class, id);
        return ts == null ? null : ts.toInstant();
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
        entity.setOrganization(organization);
        return userRepository.save(entity);
    }

    private String token(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(), entity.getEmail(), entity.getDisplayName(), entity.getRole(),
                entity.getOrganization().getId(), entity.isActive(), entity.getAuthProvider(),
                entity.getPasswordHash(), entity.getLastLoginAt(), entity.getPreferredLanguage(),
                entity.isTotpEnabled(), entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
