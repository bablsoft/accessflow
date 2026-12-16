package com.bablsoft.accessflow.netzone;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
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
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.io.UnsupportedEncodingException;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** End to end: the zone of the client address decides which datasources a request can see (#1423). */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NetworkZoneEnforcementIntegrationTest {

    private static final String DEV_IP = "172.20.0.7";
    private static final String PROD_IP = "172.30.0.7";

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired NetworkZoneSettingsRepository settingsRepository;
    @Autowired NetworkZoneSettingsService settingsService;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;
    private String adminToken;
    private DatasourceEntity devDatasource;
    private DatasourceEntity prodDatasource;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        cleanUp();

        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(org);

        admin = saveUser("admin@example.com", UserRoleType.ADMIN);
        adminToken = generateToken(admin);
        devDatasource = saveDatasource("dev-orders", DatasourceEnvironment.DEVELOPMENT);
        prodDatasource = saveDatasource("prod-orders", DatasourceEnvironment.PRODUCTION);
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    @Test
    void withZonesOffEveryDatasourceIsVisible() {
        var result = get("/api/v1/datasources", DEV_IP);

        assertThat(result).hasStatus(200);
        assertThat(contentOf(result)).contains("dev-orders", "prod-orders");
    }

    @Test
    void theClientZoneDecidesWhichDatasourcesAreVisible() {
        enableZones(true);

        assertThat(contentOf(get("/api/v1/datasources", DEV_IP)))
                .contains("dev-orders").doesNotContain("prod-orders");
        assertThat(contentOf(get("/api/v1/datasources", PROD_IP)))
                .contains("prod-orders").doesNotContain("dev-orders");
    }

    @Test
    void aDatasourceOutsideTheZoneLooksLikeItDoesNotExist() {
        enableZones(true);

        assertThat(get("/api/v1/datasources/" + devDatasource.getId(), DEV_IP)).hasStatus(200);
        assertThat(get("/api/v1/datasources/" + prodDatasource.getId(), DEV_IP)).hasStatus(404);
        assertThat(get("/api/v1/datasources/" + prodDatasource.getId() + "/permissions", DEV_IP))
                .hasStatus(404);
    }

    @Test
    void anUnmatchedAddressSeesNothingByDefault() {
        enableZones(true);

        assertThat(contentOf(get("/api/v1/datasources", "198.51.100.7")))
                .doesNotContain("dev-orders").doesNotContain("prod-orders");
    }

    @Test
    void adminsAreExemptWhenRestrictAdminsIsOff() {
        enableZones(false);

        assertThat(contentOf(get("/api/v1/datasources", DEV_IP))).contains("dev-orders", "prod-orders");
    }

    private void enableZones(boolean restrictAdmins) {
        settingsService.update(org.getId(), new NetworkZoneSettings(true, restrictAdmins, List.of(),
                List.of(new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT")),
                        new NetworkZoneRule("prod", List.of("172.30.0.0/16"), List.of("PRODUCTION"))),
                List.of(), null), admin.getId());
    }

    private MvcTestResult get(String uri, String clientIp) {
        return mvc.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                })
                .exchange();
    }

    private static String contentOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void cleanUp() {
        settingsRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    private DatasourceEntity saveDatasource(String name, DatasourceEnvironment environment) {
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
        ds.setEnvironment(environment);
        return datasourceRepository.save(ds);
    }

    private UserEntity saveUser(String email, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(role.name());
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String generateToken(UserEntity entity) {
        var view = new UserView(entity.getId(), entity.getEmail(), entity.getDisplayName(), entity.getRole(),
                entity.getOrganization().getId(), entity.isActive(), entity.getAuthProvider(),
                entity.getPasswordHash(), entity.getLastLoginAt(), entity.getPreferredLanguage(),
                entity.isTotpEnabled(), entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
