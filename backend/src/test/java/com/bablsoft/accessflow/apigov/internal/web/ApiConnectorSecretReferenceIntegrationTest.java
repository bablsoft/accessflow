package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.PermissiveOutboundTargetGuardConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiInlineExecutionService;
import com.bablsoft.accessflow.apigov.api.ApiInlineExecutionService.ApiInlineExecutionCommand;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.vault.VaultContainer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * Connector secret references end to end against a real Vault dev server (#1018): a bearer token stored
 * as a {@code vault:} reference is kept verbatim, fetched from Vault on each call, sent upstream
 * resolved and audited on the connector — plus the {@code secret-providers} endpoint and the write-time
 * rejection of a disabled provider.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@Import(PermissiveOutboundTargetGuardConfig.class)
class ApiConnectorSecretReferenceIntegrationTest {

    private static final String ROOT_TOKEN = "connector-it-root-token";
    private static final String REFERENCE = "vault:secret/connectors/billing#token";

    private static final VaultContainer<?> VAULT = new VaultContainer<>("hashicorp/vault:2.0")
            .withVaultToken(ROOT_TOKEN)
            .withInitCommand("kv put secret/connectors/billing token=tok-from-vault");

    @DynamicPropertySource
    static void vaultProperties(DynamicPropertyRegistry registry) {
        VAULT.start();
        registry.add("accessflow.secrets.vault.enabled", () -> "true");
        registry.add("accessflow.secrets.vault.uri", VAULT::getHttpHostAddress);
        registry.add("accessflow.secrets.vault.token", () -> ROOT_TOKEN);
    }

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiInlineExecutionService inlineExecutionService;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    private MockMvcTester mvc;
    private HttpServer upstream;
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private OrganizationEntity organization;
    private UserEntity admin;
    private UserEntity analyst;

    @BeforeEach
    void setUp() throws IOException {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        upstream.start();

        var suffix = UUID.randomUUID().toString().substring(0, 8);
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Secrets " + suffix);
        organization.setSlug("secrets-" + suffix);
        organization = organizationRepository.save(organization);
        admin = saveUser("admin-secrets-" + suffix + "@example.com", UserRoleType.ADMIN);
        analyst = saveUser("analyst-secrets-" + suffix + "@example.com", UserRoleType.ANALYST);
    }

    @AfterEach
    void cleanup() {
        upstream.stop(0);
        jdbcTemplate.update("delete from audit_log where organization_id = ?", organization.getId());
        connectorRepository.findByOrganizationId(organization.getId(), Pageable.unpaged())
                .forEach(connector -> connectorRepository.deleteById(connector.getId()));
        userRepository.deleteAllById(List.of(admin.getId(), analyst.getId()));
        organizationRepository.deleteById(organization.getId());
    }

    @Test
    void referencedBearerTokenIsResolvedFromVaultOnEveryCall() {
        var created = mvc.post().uri("/api/v1/api-connectors")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Billing","protocol":"REST","base_url":"http://127.0.0.1:%d",
                         "auth_method":"BEARER_TOKEN","credentials":{"token":"%s"}}"""
                        .formatted(upstream.getAddress().getPort(), REFERENCE));
        assertThat(created).hasStatus(201);
        var connector = connectorRepository.findByOrganizationId(organization.getId(),
                Pageable.unpaged()).getContent().getFirst();
        assertThat(connector.getAuthCredentialsEncrypted()).doesNotContain("vault:");

        for (int i = 0; i < 2; i++) {
            var result = inlineExecutionService.executeInline(new ApiInlineExecutionCommand(connector.getId(),
                    organization.getId(), admin.getId(), null, "GET", "/invoices", null, null, ApiBodyType.RAW, null, null,
                    null, null, false));
            assertThat(result.success()).isTrue();
        }

        assertThat(authorizations).containsExactly("Bearer tok-from-vault", "Bearer tok-from-vault");
        Integer resolvedRows = jdbcTemplate.queryForObject(
                "select count(*) from audit_log where resource_id = ? and action = 'API_CONNECTOR_SECRET_RESOLVED'"
                        + " and resource_type = 'api_connector'",
                Integer.class, connector.getId());
        assertThat(resolvedRows).isEqualTo(2);
    }

    @Test
    void secretProvidersListsVaultAndIsNotRoutedAsAConnectorId() {
        assertThat(mvc.get().uri("/api/v1/api-connectors/secret-providers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin)))
                .hasStatusOk()
                .bodyJson().extractingPath("$.providers").asArray().containsExactly("vault");
        assertThat(mvc.get().uri("/api/v1/api-connectors/secret-providers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(analyst)))
                .hasStatus(403);
    }

    @Test
    void referenceToADisabledProviderIsRejectedAtWriteTime() {
        assertThat(mvc.post().uri("/api/v1/api-connectors")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Ledger","protocol":"REST","base_url":"https://ledger.test",
                         "auth_method":"BEARER_TOKEN","credentials":{"token":"aws:prod/ledger"}}"""))
                .hasStatus(400)
                .bodyJson().extractingPath("$.error").isEqualTo("SECRET_PROVIDER_DISABLED");
    }

    @Test
    void malformedReferenceIsRejectedAtWriteTime() {
        assertThat(mvc.post().uri("/api/v1/api-connectors")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Ledger","protocol":"REST","base_url":"https://ledger.test",
                         "auth_method":"BEARER_TOKEN","credentials":{"token":"vault:secret/ledger"}}"""))
                .hasStatus(400)
                .bodyJson().extractingPath("$.error").isEqualTo("INVALID_SECRET_REFERENCE");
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
