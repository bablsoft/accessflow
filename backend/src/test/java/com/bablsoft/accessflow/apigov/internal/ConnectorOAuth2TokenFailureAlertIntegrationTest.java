package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiExecutionException;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * A connector whose OAuth2 token endpoint keeps failing must alert the organization's admins. The
 * token is fetched the way {@code ApiExecutionService} fetches it — with no transaction, since no
 * database connection may be held during an outbound call — which is the condition under which an
 * after-commit-only listener never runs.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ConnectorOAuth2TokenFailureAlertIntegrationTest {

    /** {@code accessflow.apigov.oauth2-token-failure-alert-threshold}, left at its default. */
    private static final int ALERT_THRESHOLD = 3;

    private static HttpServer tokenEndpoint;

    @Autowired ConnectorOAuth2TokenService tokenService;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void startFailingTokenEndpoint() throws Exception {
        tokenEndpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        tokenEndpoint.createContext("/token", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        tokenEndpoint.start();
    }

    @AfterAll
    static void stopTokenEndpoint() {
        tokenEndpoint.stop(0);
    }

    @Test
    void repeatedTokenFailuresAlertTheAdmins() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Token failures");
        organization.setSlug("token-failures-" + organization.getId());
        organizationRepository.save(organization);
        var admin = new UserEntity();
        admin.setId(UUID.randomUUID());
        admin.setEmail("token-failures-" + admin.getId() + "@example.com");
        admin.setDisplayName("Token failures admin");
        admin.setPasswordHash("hash");
        admin.setRole(UserRoleType.ADMIN);
        admin.setAuthProvider(AuthProviderType.LOCAL);
        admin.setActive(true);
        admin.setOrganization(organization);
        userRepository.save(admin);
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(organization.getId());
        connector.setName("connector-" + connector.getId());
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.example.com");
        connector.setAuthMethod(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS);
        connector.setOauth2TokenUri("http://127.0.0.1:" + tokenEndpoint.getAddress().getPort()
                + "/token");
        connector.setOauth2ClientId("client");
        connectorRepository.save(connector);

        for (int attempt = 0; attempt < ALERT_THRESHOLD; attempt++) {
            assertThatThrownBy(() -> tokenService.accessToken(connector))
                    .isInstanceOf(ApiExecutionException.class);
        }

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM user_notifications
                         WHERE user_id = ? AND event_type = 'API_CONNECTOR_OAUTH2_TOKEN_FAILED'
                        """, Integer.class, admin.getId())).isEqualTo(1));
    }
}
