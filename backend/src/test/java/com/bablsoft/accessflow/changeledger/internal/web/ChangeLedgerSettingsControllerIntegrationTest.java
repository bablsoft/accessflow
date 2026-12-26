package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.ChangeLedgerSettingsRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ChangeLedgerSettingsControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ChangeLedgerSettingsRepository settingsRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired CredentialEncryptionService encryptionService;

    private MockMvcTester mvc;
    private DatasourceEntity datasource;
    private String adminToken;
    private String analystToken;

    @AfterEach
    void cleanup() {
        settingsRepository.deleteAll();
        datasourceRepository.deleteAll();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        cleanup();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
        var org = saveOrg("Primary", "primary-ledger");
        datasource = saveDatasource(org, "Ledger-DS");
        adminToken = generateToken(saveUser(org, "admin-ledger@example.com", "Admin", UserRoleType.ADMIN));
        analystToken = generateToken(saveUser(org, "analyst-ledger@example.com", "Analyst", UserRoleType.ANALYST));
    }

    private MvcTestResult get(UUID datasourceId, String token) {
        return mvc.get().uri("/api/v1/datasources/" + datasourceId + "/change-ledger")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private MvcTestResult put(String body, String token) {
        return mvc.put().uri("/api/v1/datasources/" + datasource.getId() + "/change-ledger")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String body(boolean enabled, int maxRows, String version) {
        return """
                {"enabled":%s,"max_rows":%d,"retention_days":90,"reject_unrecordable":false,"version":%s}
                """.formatted(enabled, maxRows, version);
    }

    @Test
    void anUnconfiguredDatasourceIsOff() {
        var result = get(datasource.getId(), adminToken);

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.supported").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.enabled").asBoolean().isFalse();
        assertThat(result).bodyJson().extractingPath("$.max_rows").asNumber().isEqualTo(10_000);
        assertThat(result).bodyJson().extractingPath("$.retention_days").asNumber().isEqualTo(365);
    }

    @Test
    void savesAndThenRequiresTheVersionItReturned() {
        var first = put(body(true, 250, "null"), adminToken);
        assertThat(first).hasStatus(200);
        assertThat(first).bodyJson().extractingPath("$.version").asNumber().isEqualTo(0);

        var stale = put(body(false, 250, "null"), adminToken);
        assertThat(stale).hasStatus(409);
        assertThat(stale).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("CHANGE_LEDGER_SETTINGS_CONCURRENT_UPDATE");

        assertThat(put(body(false, 300, "0"), adminToken)).hasStatus(200);
        var stored = settingsRepository.findAll().getFirst();
        assertThat(stored.isEnabled()).isFalse();
        assertThat(stored.getMaxRows()).isEqualTo(300);
        assertThat(stored.getRetentionDays()).isEqualTo(90);
        assertThat(stored.isRejectUnrecordable()).isFalse();
    }

    @Test
    void outOfRangeOrMissingFieldsAreRejected() {
        assertThat(put(body(true, 0, "null"), adminToken)).hasStatus(400);
        assertThat(put(body(true, 100_001, "null"), adminToken)).hasStatus(400);
        assertThat(put("{\"enabled\":true}", adminToken)).hasStatus(400);
    }

    @Test
    void anUnsupportedEngineCannotBeEnabled() {
        datasource.setDbType(DbType.ORACLE);
        datasourceRepository.save(datasource);

        var result = put(body(true, 250, "null"), adminToken);

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("CHANGE_LEDGER_UNSUPPORTED_ENGINE");
        assertThat(result).bodyJson().extractingPath("$.db_type").asString().isEqualTo("ORACLE");
    }

    @Test
    void requiresRetentionPolicyManage() {
        assertThat(get(datasource.getId(), analystToken)).hasStatus(403);
        assertThat(put(body(true, 250, "null"), analystToken)).hasStatus(403);
    }

    @Test
    void anUnknownDatasourceIsNotFound() {
        assertThat(get(UUID.randomUUID(), adminToken)).hasStatus(404);
    }

    private OrganizationEntity saveOrg(String name, String slug) {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName(name);
        org.setSlug(slug);
        return organizationRepository.save(org);
    }

    private UserEntity saveUser(OrganizationEntity org, String email, String displayName,
                                UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(displayName);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity org, String name) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName(name);
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("appdb");
        ds.setUsername("svc");
        ds.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(10);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private String generateToken(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(),
                entity.getEmail(),
                entity.getDisplayName(),
                entity.getRole(),
                entity.getOrganization().getId(),
                entity.isActive(),
                entity.getAuthProvider(),
                entity.getPasswordHash(),
                entity.getLastLoginAt(),
                entity.getPreferredLanguage(),
                entity.isTotpEnabled(),
                entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
