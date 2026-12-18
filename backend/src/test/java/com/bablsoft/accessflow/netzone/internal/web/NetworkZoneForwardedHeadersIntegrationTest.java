package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.OrganizationLookupService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.netzone.internal.persistence.entity.NetworkZoneSettingsEntity;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import com.bablsoft.accessflow.security.api.OAuth2ProviderType;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.security.internal.persistence.entity.OAuth2ConfigEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.OAuth2ConfigRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

/**
 * Runs on a real Tomcat with a cloud platform detected, so Spring Boot switches {@code RemoteIpValve}
 * on: it keeps applying {@code X-Forwarded-Proto} / {@code -Host} to URLs built from the request,
 * while network zones read the socket peer and {@code X-Forwarded-For} as received, ahead of it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.main.cloud-platform=kubernetes")
@ImportTestcontainers(TestcontainersConfig.class)
class NetworkZoneForwardedHeadersIntegrationTest {

    private static final String PUBLIC_HOST = "accessflow.example.com";

    @LocalServerPort int port;
    @Autowired ObjectMapper objectMapper;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired NetworkZoneSettingsRepository settingsRepository;
    @Autowired OAuth2ConfigRepository oauth2ConfigRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @MockitoSpyBean OrganizationLookupService organizationLookupService;

    @Test
    void aClientWrittenForwardedForCannotPickTheZoneWhileProtoAndHostStillApply() throws Exception {
        var org = saveOrganization();
        saveSettings(org.getId(), "[]");
        saveOAuth2Config(org.getId());
        doReturn(org.getId()).when(organizationLookupService).singleOrganization();
        var token = token(saveAdmin(org));

        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var me = client.send(get("/api/v1/network-zone/me")
                    .header("Authorization", "Bearer " + token)
                    .header("X-Forwarded-For", "172.30.0.9, 172.20.0.7")
                    .build(), HttpResponse.BodyHandlers.ofString());

            assertThat(me.statusCode()).isEqualTo(200);
            var json = objectMapper.readTree(me.body());
            assertThat(json.get("remote_address").asString())
                    .as("the socket peer, although RemoteIpValve rewrote getRemoteAddr()")
                    .isEqualTo("127.0.0.1");
            assertThat(json.get("client_ip").asString())
                    .as("the peer is not a trusted proxy, so its X-Forwarded-For is ignored")
                    .isEqualTo("127.0.0.1");
            assertThat(json.get("forwarded_for_ignored").asBoolean()).isTrue();
            assertThat(json.has("zone")).isFalse();
            assertThat(json.get("allowed_environments").isEmpty()).isTrue();

            var authorize = client.send(get("/api/v1/auth/oauth2/authorize/github")
                    .header("X-Forwarded-Proto", "https")
                    .header("X-Forwarded-Host", PUBLIC_HOST)
                    .header("X-Forwarded-For", "172.30.0.9")
                    .build(), HttpResponse.BodyHandlers.discarding());

            assertThat(authorize.statusCode()).isEqualTo(302);
            var location = URLDecoder.decode(authorize.headers().firstValue("Location").orElseThrow(),
                    StandardCharsets.UTF_8);
            assertThat(location).contains("redirect_uri=https://" + PUBLIC_HOST
                    + "/api/v1/auth/oauth2/callback/github");
        }
    }

    @Test
    void behindATrustedProxyTheWholeHeaderIsReadNotWhatRemoteIpValveLeftOfIt() throws Exception {
        var org = saveOrganization();
        saveSettings(org.getId(), "[\"127.0.0.1\"]");
        var token = token(saveAdmin(org));

        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var me = client.send(get("/api/v1/network-zone/me")
                    .header("Authorization", "Bearer " + token)
                    .header("X-Forwarded-For", "172.30.0.9, 172.20.0.7")
                    .build(), HttpResponse.BodyHandlers.ofString());

            var json = objectMapper.readTree(me.body());
            assertThat(json.get("client_ip").asString()).isEqualTo("172.20.0.7");
            assertThat(json.get("zone").asString()).isEqualTo("dev");
        }
    }

    private HttpRequest.Builder get(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
    }

    private void saveOAuth2Config(UUID organizationId) {
        var config = new OAuth2ConfigEntity();
        config.setId(UUID.randomUUID());
        config.setOrganizationId(organizationId);
        config.setProvider(OAuth2ProviderType.GITHUB);
        config.setClientId("client-id");
        config.setClientSecretEncrypted(encryptionService.encrypt("client-secret"));
        config.setActive(true);
        oauth2ConfigRepository.save(config);
    }

    private OrganizationEntity saveOrganization() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Forwarded headers");
        org.setSlug("forwarded-" + UUID.randomUUID());
        return organizationRepository.save(org);
    }

    private void saveSettings(UUID organizationId, String trustedProxiesJson) {
        var settings = new NetworkZoneSettingsEntity();
        settings.setId(UUID.randomUUID());
        settings.setOrganizationId(organizationId);
        settings.setEnabled(true);
        settings.setRestrictAdmins(true);
        settings.setTrustedProxies(objectMapper.readValue(trustedProxiesJson, String[].class));
        settings.setZones("""
                [{"name":"dev","cidrs":["172.20.0.0/16"],"environments":["DEVELOPMENT"]},
                 {"name":"prod","cidrs":["172.30.0.0/16"],"environments":["PRODUCTION"]}]
                """);
        settings.setCreatedAt(Instant.now());
        settings.setUpdatedAt(Instant.now());
        settingsRepository.save(settings);
    }

    private UserEntity saveAdmin(OrganizationEntity org) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("zones-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName("Admin");
        user.setPasswordHash("hashed");
        user.setRole(UserRoleType.ADMIN);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String token(UserEntity entity) {
        return jwtService.generateAccessToken(new UserView(entity.getId(), entity.getEmail(),
                entity.getDisplayName(), entity.getRole(), entity.getOrganization().getId(), entity.isActive(),
                entity.getAuthProvider(), entity.getPasswordHash(), entity.getLastLoginAt(),
                entity.getPreferredLanguage(), entity.isTotpEnabled(), entity.getCreatedAt()));
    }
}
