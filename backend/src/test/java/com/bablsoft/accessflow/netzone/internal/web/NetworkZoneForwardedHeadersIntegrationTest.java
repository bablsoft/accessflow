package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.netzone.internal.persistence.entity.NetworkZoneSettingsEntity;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs on a real Tomcat with a cloud platform detected — the case where Spring Boot would switch
 * on {@code RemoteIpValve} and rewrite the client address from {@code X-Forwarded-For} before any
 * application code runs. The pinned {@code server.forward-headers-strategy=none} must keep a
 * client-written header from choosing the zone.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.main.cloud-platform=kubernetes")
@ImportTestcontainers(TestcontainersConfig.class)
class NetworkZoneForwardedHeadersIntegrationTest {

    @LocalServerPort int port;
    @Autowired ServerProperties serverProperties;
    @Autowired ObjectMapper objectMapper;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired NetworkZoneSettingsRepository settingsRepository;
    @Autowired JwtService jwtService;

    @Test
    void aClientWrittenForwardedForHeaderCannotPickTheZone() throws Exception {
        var org = saveOrganization();
        saveSettings(org.getId());
        var token = token(saveAdmin(org));

        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/network-zone/me"))
                    .header("Authorization", "Bearer " + token)
                    .header("X-Forwarded-For", "172.30.0.9, 172.20.0.7")
                    .GET()
                    .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).isEqualTo(200);
            var json = objectMapper.readTree(response.body());
            assertThat(json.get("remote_address").asString()).isEqualTo("127.0.0.1");
            assertThat(json.get("client_ip").asString())
                    .as("the peer is not a trusted proxy, so its X-Forwarded-For is ignored")
                    .isEqualTo("127.0.0.1");
            assertThat(json.has("zone")).isFalse();
            assertThat(json.get("allowed_environments").isEmpty()).isTrue();
        }
        assertThat(serverProperties.getForwardHeadersStrategy())
                .isEqualTo(ServerProperties.ForwardHeadersStrategy.NONE);
    }

    private OrganizationEntity saveOrganization() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Forwarded headers");
        org.setSlug("forwarded-" + UUID.randomUUID());
        return organizationRepository.save(org);
    }

    private void saveSettings(UUID organizationId) {
        var settings = new NetworkZoneSettingsEntity();
        settings.setId(UUID.randomUUID());
        settings.setOrganizationId(organizationId);
        settings.setEnabled(true);
        settings.setRestrictAdmins(true);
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
