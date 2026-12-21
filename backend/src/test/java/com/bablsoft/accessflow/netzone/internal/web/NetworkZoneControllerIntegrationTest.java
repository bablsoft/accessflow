package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NetworkZoneControllerIntegrationTest {

    private static final String SETTINGS = """
            {"enabled":true,"restrict_admins":false,"trusted_proxies":["10.0.0.5"],
             "zones":[{"name":"dev","cidrs":["172.20.0.0/16"],"environments":["development","TEST"]},
                      {"name":"prod","cidrs":["172.30.0.0/16"],"environments":["PRODUCTION"]}],
             "unmatched_environments":[]}
            """;
    private static final String DISABLE_AT_VERSION_0 = """
            {"enabled":false,"restrict_admins":true,"version":0}
            """;

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired NetworkZoneSettingsRepository settingsRepository;
    @Autowired JwtService jwtService;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private String adminToken;
    private String analystToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        settingsRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();

        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(org);

        adminToken = generateToken(saveUser("admin@example.com", UserRoleType.ADMIN));
        analystToken = generateToken(saveUser("analyst@example.com", UserRoleType.ANALYST));
    }

    @Test
    void getReturnsDefaultsBeforeFirstUpdate() {
        var result = mvc.get().uri("/api/v1/admin/network-zones")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.enabled").asBoolean().isFalse();
        assertThat(result).bodyJson().extractingPath("$.restrict_admins").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.zones").asArray().isEmpty();
        assertThat(result).bodyJson().doesNotHavePath("$.version");
        assertThat(result).bodyJson().extractingPath("$.warnings").asArray().isEmpty();
    }

    @Test
    void aVeryBroadTrustedProxyIsSavedWithAWarningOnPutAndGet() {
        var result = put(adminToken, """
                {"enabled":false,"restrict_admins":true,"trusted_proxies":["10.0.0.0/7"]}
                """);

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.warnings[0].code").asString()
                .isEqualTo("TRUSTED_PROXY_BROAD");
        assertThat(result).bodyJson().extractingPath("$.warnings[0].value").asString().isEqualTo("10.0.0.0/7");
        var reread = mvc.get().uri("/api/v1/admin/network-zones")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(reread).bodyJson().extractingPath("$.warnings[0].value").asString().isEqualTo("10.0.0.0/7");
    }

    @Test
    void trustedProxiesThatTogetherCoverEveryAddressAreRejected() {
        var result = put(adminToken, """
                {"enabled":false,"restrict_admins":true,"trusted_proxies":["0.0.0.0/1","128.0.0.0/1"]}
                """);

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.reason").asString().isEqualTo("TRUSTED_PROXY_TOO_BROAD");
        assertThat(result).bodyJson().extractingPath("$.value").asString().isEqualTo("0.0.0.0/1, 128.0.0.0/1");
        assertThat(settingsRepository.findByOrganizationId(org.getId())).isEmpty();
    }

    @Test
    void putStoresNormalizedSettings() {
        var result = put(adminToken, SETTINGS);

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.zones[0].environments").asArray()
                .containsExactly("DEVELOPMENT", "TEST");
        var stored = settingsRepository.findByOrganizationId(org.getId()).orElseThrow();
        assertThat(stored.isEnabled()).isTrue();
        assertThat(stored.isRestrictAdmins()).isFalse();
        assertThat(stored.getTrustedProxies()).containsExactly("10.0.0.5");

        var reread = mvc.get().uri("/api/v1/admin/network-zones")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(reread).bodyJson().extractingPath("$.zones[1].name").asString().isEqualTo("prod");
        assertThat(reread).bodyJson().extractingPath("$.version").asNumber().isEqualTo(0);
    }

    @Test
    void aStaleVersionIsRejectedWith409() {
        put(adminToken, SETTINGS);
        assertThat(put(adminToken, DISABLE_AT_VERSION_0)).hasStatus(200);

        var stale = put(adminToken, DISABLE_AT_VERSION_0);
        assertThat(stale).hasStatus(409);
        assertThat(stale).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE");

        var firstSaveAgain = put(adminToken, SETTINGS);
        assertThat(firstSaveAgain).as("a client that read the defaults sends no version").hasStatus(409);
        assertThat(settingsRepository.findByOrganizationId(org.getId()).orElseThrow().getVersion()).isEqualTo(1);
    }

    @Test
    void theSameCidrInTwoZonesIsRejected() {
        var result = put(adminToken, """
                {"enabled":true,"restrict_admins":true,
                 "zones":[{"name":"dev","cidrs":["172.20.0.0/16"],"environments":["DEVELOPMENT"]},
                          {"name":"prod","cidrs":["172.20.0.0/16"],"environments":["PRODUCTION"]}]}
                """);

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.reason").asString().isEqualTo("DUPLICATE_CIDR");
    }

    @Test
    void putRejectsAMalformedCidrWith422() {
        var result = put(adminToken, """
                {"enabled":true,"restrict_admins":true,
                 "zones":[{"name":"dev","cidrs":["172.20.0.0/40"],"environments":["DEVELOPMENT"]}]}
                """);

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("NETWORK_ZONE_SETTINGS_INVALID");
        assertThat(result).bodyJson().extractingPath("$.reason").asString().isEqualTo("INVALID_CIDR");
        assertThat(result).bodyJson().extractingPath("$.value").asString().isEqualTo("172.20.0.0/40");
        assertThat(settingsRepository.findByOrganizationId(org.getId())).isEmpty();
    }

    @Test
    void putRejectsAMissingFlagWith400() {
        var result = put(adminToken, "{\"restrict_admins\":true}");

        assertThat(result).hasStatus(400);
    }

    @Test
    void nonAdminsCannotReadOrChangeSettings() {
        assertThat(mvc.get().uri("/api/v1/admin/network-zones")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange()).hasStatus(403);
        assertThat(put(analystToken, SETTINGS)).hasStatus(403);
    }

    @Test
    void meReportsTheClassificationBehindATrustedProxy() {
        put(adminToken, SETTINGS);

        var result = mvc.get().uri("/api/v1/network-zone/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .header("X-Forwarded-For", "172.30.0.9, 172.20.0.7")
                .with(request -> {
                    request.setRemoteAddr("10.0.0.5");
                    return request;
                })
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.restricted").asBoolean().isTrue();
        assertThat(result).bodyJson().as("only managers see the address").doesNotHavePath("$.client_ip");
        assertThat(result).bodyJson().extractingPath("$.zone").asString().isEqualTo("dev");
        assertThat(result).bodyJson().extractingPath("$.allowed_environments").asArray()
                .containsExactly("DEVELOPMENT", "TEST");
        assertThat(result).bodyJson().doesNotHavePath("$.remote_address");
        assertThat(result).bodyJson().doesNotHavePath("$.forwarded_for_ignored");
    }

    @Test
    void meShowsThePeerAddressToNetworkZoneManagers() {
        var result = mvc.get().uri("/api/v1/network-zone/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .header("X-Forwarded-For", "172.20.0.7")
                .with(request -> {
                    request.setRemoteAddr("192.0.2.10");
                    return request;
                })
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.remote_address").asString().isEqualTo("192.0.2.10");
        assertThat(result).bodyJson().extractingPath("$.forwarded_for_ignored").asBoolean().isTrue();
    }

    @Test
    void meRequiresAuthentication() {
        assertThat(mvc.get().uri("/api/v1/network-zone/me").exchange()).hasStatus(401);
    }

    private MvcTestResult put(String token, String body) {
        return mvc.put().uri("/api/v1/admin/network-zones")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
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
        var view = new UserView(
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
