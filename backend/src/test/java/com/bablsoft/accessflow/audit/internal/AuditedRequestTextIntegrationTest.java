package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.internal.persistence.entity.AccessGrantRequestEntity;
import com.bablsoft.accessflow.access.internal.persistence.repo.AccessGrantRequestRepository;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditLogRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Three audited actions that copy request text into the row's metadata without storing the same
 * text themselves, driven over HTTP on a real Tomcat against PostgreSQL. {@code audit_log.metadata}
 * is {@code jsonb}, which has no way to hold U+0000, and each of these controllers logs a failed
 * audit write and carries on — so the row has to survive whatever the text holds.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class AuditedRequestTextIntegrationTest {

    @LocalServerPort int port;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired AccessGrantRequestRepository accessGrantRequestRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuditLogService auditLogService;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired AuditChainHasher hasher;

    private OrganizationEntity org;
    private UserEntity admin;
    private String adminToken;

    @BeforeEach
    void setUp() {
        // A fresh organization per test: each one has its own hash chain to verify.
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Request text " + org.getId());
        org.setSlug("request-text-" + org.getId());
        organizationRepository.save(org);
        admin = saveUser(UserRoleType.ADMIN);
        adminToken = token(admin);
    }

    @Test
    void theAccessReportIsAuditedWhenTheTableParameterHoldsANul() throws Exception {
        var datasource = saveDatasource();

        var response = send(request("/api/v1/admin/effective-access?datasource_id=" + datasource.getId()
                + "&table=public.orders%00&capability=READ").GET());

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(auditRows()).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("action", "ACCESS_SIMULATION_RUN")
                    .containsEntry("resource_id", datasource.getId());
            assertThat(row.get("metadata")).asString().contains("\"table\": \"public.orders\uFFFD\"");
        });
        assertChainVerifies(1);
    }

    @Test
    void aClassificationTagIsAuditedWhenItsFieldReferenceHoldsANul() throws Exception {
        var connector = saveConnector();

        var response = send(request("/api/v1/api-connectors/" + connector.getId() + "/classification-tags")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"matcher_type":"JSON_PATH","field_ref":"user.email\\u0000",
                         "classifications":["PII"],"apply_masking":false}
                        """)));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        assertThat(jdbcTemplate.queryForList(
                "SELECT field_ref FROM api_connector_classification_tag WHERE connector_id = ?",
                String.class, connector.getId()))
                .as("the tag itself is stored trimmed, which is what drops the NUL")
                .containsExactly("user.email");
        assertThat(auditRows()).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("action", "API_CONNECTOR_CLASSIFICATION_TAG_ADDED")
                    .containsEntry("resource_id", connector.getId());
            assertThat(row.get("metadata")).asString().contains("\"field_ref\": \"user.email\uFFFD\"");
        });
        assertChainVerifies(1);
    }

    @Test
    void aRevokedGrantIsAuditedWhenTheCommentHoldsANul() throws Exception {
        var grant = saveApprovedGrant(saveDatasource());

        var response = send(request("/api/v1/admin/access-requests/" + grant.getId() + "/revoke")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"comment":"no longer needed\\u0000"}
                        """)));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(accessGrantRequestRepository.findById(grant.getId()).orElseThrow().getStatus())
                .isEqualTo(AccessGrantStatus.REVOKED);
        assertThat(auditRows()).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("action", "ACCESS_GRANT_REVOKED")
                    .containsEntry("resource_id", grant.getId());
            assertThat(row.get("metadata")).asString().contains("\"comment\": \"no longer needed\uFFFD\"");
        });
        assertChainVerifies(1);
    }

    private HttpRequest.Builder request(String pathAndQuery) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + pathAndQuery))
                .header("Authorization", "Bearer " + adminToken);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private List<Map<String, Object>> auditRows() {
        return jdbcTemplate.queryForList(
                "SELECT action, resource_id, metadata::text AS metadata FROM audit_log "
                        + "WHERE organization_id = ? ORDER BY created_at, id", org.getId());
    }

    private void assertChainVerifies(long rows) {
        var verification = auditLogService.verify(org.getId(), null, null);
        assertThat(verification.firstBadReason()).isNull();
        assertThat(verification.ok()).isTrue();
        assertThat(verification.rowsChecked()).isEqualTo(rows);
        // verify() also accepts one earlier spelling of an IPv6 address, so each hash is held to
        // its row exactly as the row is read back.
        assertThat(auditLogRepository.findAll(
                (root, query, builder) -> builder.equal(root.get("organizationId"), org.getId())))
                .hasSize((int) rows)
                .allSatisfy(row -> assertThat(hasher.hash(row, row.getPreviousHash()))
                        .isEqualTo(row.getCurrentHash()));
    }

    private UserEntity saveUser(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("request-text-" + user.getId() + "@example.com");
        user.setDisplayName("Request Text");
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String token(UserEntity user) {
        return jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(),
                user.getDisplayName(), user.getRole(), null, user.roleName(), org.getId(),
                user.isActive(), user.getAuthProvider(), user.getPasswordHash(), user.getLastLoginAt(),
                user.getPreferredLanguage(), user.isTotpEnabled(), user.isPlatformAdmin(),
                user.getCreatedAt()));
    }

    private DatasourceEntity saveDatasource() {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName("request-text-" + datasource.getId());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("appdb");
        datasource.setUsername("svc");
        datasource.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(2);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }

    private ApiConnectorEntity saveConnector() {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(org.getId());
        connector.setName("request-text-" + connector.getId());
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.invalid");
        connector.setAuthMethod(ApiAuthMethod.NONE);
        connector.setActive(true);
        connector.setRequireReviewReads(false);
        connector.setRequireReviewWrites(true);
        return connectorRepository.save(connector);
    }

    private AccessGrantRequestEntity saveApprovedGrant(DatasourceEntity datasource) {
        var grant = new AccessGrantRequestEntity();
        grant.setId(UUID.randomUUID());
        grant.setOrganizationId(org.getId());
        grant.setRequesterId(saveUser(UserRoleType.ANALYST).getId());
        grant.setDatasourceId(datasource.getId());
        grant.setCanRead(true);
        grant.setRequestedDuration("PT8H");
        grant.setJustification("incident follow-up");
        grant.setStatus(AccessGrantStatus.APPROVED);
        return accessGrantRequestRepository.save(grant);
    }
}
