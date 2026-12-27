package com.bablsoft.accessflow.ai;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiAnalyzerStrategy;
import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.events.ApiRequestSubmittedEvent;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.events.QuerySubmittedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.AiAnalysisRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentEnvironmentCommand;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentPipelineCommand;
import com.bablsoft.accessflow.deploygov.api.DeploymentPermissionService;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineAdminService;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestService;
import com.bablsoft.accessflow.deploygov.api.GrantDeploymentPermissionCommand;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.api.SubmitDeploymentRequestCommand;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * An AI configuration belongs to one organization, and nothing of another organization may be bound
 * to it or analysed with it: its provider key would pay for the call, and its endpoint, prompt,
 * knowledge base and tracing would see the other organization's SQL.
 *
 * <p>Two organizations share the database. The <em>home</em> organization owns the datasource,
 * connector and pipeline under test; the <em>foreign</em> one owns the AI configuration. Every test
 * uses rows of its own, so the class needs no cleanup beyond the reset between test classes.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AiConfigBindingOrganizationIntegrationTest {

    private static final String ILLEGAL_BINDING = "ILLEGAL_AI_CONFIG_BINDING";
    private static final String FOREIGN_MODEL = "foreign-organization-model";
    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {
    };

    @Autowired WebApplicationContext context;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired AiAnalysisRepository aiAnalysisRepository;
    @Autowired AiConfigRepository aiConfigRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiRequestRepository apiRequestRepository;
    @Autowired DeploymentPipelineRepository pipelineRepository;
    @Autowired DeploymentRequestRepository deploymentRequestRepository;
    @Autowired DeploymentPipelineAdminService pipelineService;
    @Autowired DeploymentPermissionService deploymentPermissionService;
    @Autowired DeploymentRequestService deploymentRequestService;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    @MockitoBean AiAnalyzerStrategy strategy;

    private MockMvcTester mvc;
    private OrganizationEntity home;
    private UserEntity homeAdmin;
    private String homeAdminToken;
    private AiConfigEntity homeConfig;
    private AiConfigEntity foreignConfig;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        home = saveOrganization("home");
        var foreign = saveOrganization("foreign");
        homeAdmin = saveUser(home, UserRoleType.ADMIN);
        homeAdminToken = jwtService.generateAccessToken(view(homeAdmin));
        homeConfig = saveAiConfig(home, "home-organization-model");
        foreignConfig = saveAiConfig(foreign, FOREIGN_MODEL);
        // A provider that answers on both overloads: a test that still reaches it fails on the
        // verification, not on a null result.
        when(strategy.analyze(any(), any(), any(), any(), any(), any())).thenReturn(lowRisk());
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(lowRisk());
    }

    // ── Write time: datasources ─────────────────────────────────────────────────────────────────

    @Test
    void creatingADatasourceBoundToAnotherOrganizationsAiConfigIsRefused() {
        var name = "ds-" + UUID.randomUUID();

        var response = post("/api/v1/datasources", datasourceBody(name, foreignConfig.getId()));

        assertIllegalBinding(response);
        assertThat(datasourceRepository.findAllByOrganization_Id(home.getId()))
                .noneMatch(datasource -> datasource.getName().equals(name));
    }

    @Test
    void updatingADatasourceToAnotherOrganizationsAiConfigIsRefused() {
        var datasource = saveDatasource(home, null);

        var response = put("/api/v1/datasources/" + datasource.getId(),
                "{\"ai_analysis_enabled\":true,\"ai_config_id\":\"%s\"}".formatted(foreignConfig.getId()));

        assertIllegalBinding(response);
        var stored = datasourceRepository.findById(datasource.getId()).orElseThrow();
        assertThat(stored.getAiConfigId()).isNull();
        assertThat(stored.isAiAnalysisEnabled()).isFalse();
    }

    @Test
    void aDatasourceAnswersTheSameForAnUnknownAiConfigAndAnotherOrganizations() {
        var foreign = post("/api/v1/datasources",
                datasourceBody("ds-" + UUID.randomUUID(), foreignConfig.getId()));
        var unknown = post("/api/v1/datasources",
                datasourceBody("ds-" + UUID.randomUUID(), UUID.randomUUID()));

        assertIllegalBinding(unknown);
        assertThat(comparable(unknown)).isEqualTo(comparable(foreign));
    }

    @Test
    void aDatasourceBindsAnAiConfigOfItsOwnOrganization() {
        var created = post("/api/v1/datasources",
                datasourceBody("ds-" + UUID.randomUUID(), homeConfig.getId()));

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.ai_config_id").asString()
                .isEqualTo(homeConfig.getId().toString());

        var datasource = saveDatasource(home, null);
        var updated = put("/api/v1/datasources/" + datasource.getId(),
                "{\"ai_analysis_enabled\":true,\"ai_config_id\":\"%s\"}".formatted(homeConfig.getId()));

        assertThat(updated).hasStatus(200);
        assertThat(datasourceRepository.findById(datasource.getId()).orElseThrow().getAiConfigId())
                .isEqualTo(homeConfig.getId());
    }

    // ── Write time: API connectors ──────────────────────────────────────────────────────────────

    @Test
    void creatingAnApiConnectorBoundToAnotherOrganizationsAiConfigIsRefused() {
        var name = "connector-" + UUID.randomUUID();

        var response = post("/api/v1/api-connectors", connectorBody(name, foreignConfig.getId()));

        assertIllegalBinding(response);
        assertThat(connectorRepository.existsByOrganizationIdAndName(home.getId(), name)).isFalse();
    }

    @Test
    void updatingAnApiConnectorToAnotherOrganizationsAiConfigIsRefused() {
        var connector = saveConnector(home, null);

        var response = put("/api/v1/api-connectors/" + connector.getId(),
                "{\"ai_config_id\":\"%s\"}".formatted(foreignConfig.getId()));

        assertIllegalBinding(response);
        assertThat(connectorRepository.findById(connector.getId()).orElseThrow().getAiConfigId())
                .isNull();
    }

    @Test
    void anApiConnectorAnswersTheSameForAnUnknownAiConfigAndAnotherOrganizations() {
        var foreign = post("/api/v1/api-connectors",
                connectorBody("connector-" + UUID.randomUUID(), foreignConfig.getId()));
        var unknown = post("/api/v1/api-connectors",
                connectorBody("connector-" + UUID.randomUUID(), UUID.randomUUID()));

        assertIllegalBinding(unknown);
        assertThat(comparable(unknown)).isEqualTo(comparable(foreign));
    }

    @Test
    void anApiConnectorBindsAnAiConfigOfItsOwnOrganization() {
        var created = post("/api/v1/api-connectors",
                connectorBody("connector-" + UUID.randomUUID(), homeConfig.getId()));

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.ai_config_id").asString()
                .isEqualTo(homeConfig.getId().toString());

        var connector = saveConnector(home, null);
        var updated = put("/api/v1/api-connectors/" + connector.getId(),
                "{\"ai_config_id\":\"%s\"}".formatted(homeConfig.getId()));

        assertThat(updated).hasStatus(200);
        assertThat(connectorRepository.findById(connector.getId()).orElseThrow().getAiConfigId())
                .isEqualTo(homeConfig.getId());
    }

    /** No foreign key: deleting a configuration leaves its id on the connector, which the form re-sends. */
    @Test
    void anApiConnectorWhoseAiConfigWasDeletedCanStillBeSaved() {
        var deleted = UUID.randomUUID();
        var connector = saveConnector(home, deleted);

        var response = put("/api/v1/api-connectors/" + connector.getId(),
                "{\"timeout_ms\":1234,\"ai_config_id\":\"%s\"}".formatted(deleted));

        assertThat(response).hasStatus(200);
        assertThat(connectorRepository.findById(connector.getId()).orElseThrow().getTimeoutMs())
                .isEqualTo(1234);
    }

    // ── Write time: deployment pipelines ────────────────────────────────────────────────────────

    @Test
    void creatingADeploymentPipelineBoundToAnotherOrganizationsAiConfigIsRefused() {
        var name = "pipeline-" + UUID.randomUUID();

        var response = post("/api/v1/deployment-pipelines", pipelineBody(name, foreignConfig.getId()));

        assertIllegalBinding(response);
        assertThat(pipelineRepository.existsByOrganizationIdAndName(home.getId(), name)).isFalse();
    }

    @Test
    void updatingADeploymentPipelineToAnotherOrganizationsAiConfigIsRefused() {
        var pipelineId = createPipeline(home, null);

        var response = put("/api/v1/deployment-pipelines/" + pipelineId,
                "{\"ai_config_id\":\"%s\"}".formatted(foreignConfig.getId()));

        assertIllegalBinding(response);
        assertThat(pipelineRepository.findById(pipelineId).orElseThrow().getAiConfigId()).isNull();
    }

    @Test
    void aDeploymentPipelineAnswersTheSameForAnUnknownAiConfigAndAnotherOrganizations() {
        var foreign = post("/api/v1/deployment-pipelines",
                pipelineBody("pipeline-" + UUID.randomUUID(), foreignConfig.getId()));
        var unknown = post("/api/v1/deployment-pipelines",
                pipelineBody("pipeline-" + UUID.randomUUID(), UUID.randomUUID()));

        assertIllegalBinding(unknown);
        assertThat(comparable(unknown)).isEqualTo(comparable(foreign));
    }

    @Test
    void aDeploymentPipelineBindsAnAiConfigOfItsOwnOrganization() {
        var created = post("/api/v1/deployment-pipelines",
                pipelineBody("pipeline-" + UUID.randomUUID(), homeConfig.getId()));

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.ai_config_id").asString()
                .isEqualTo(homeConfig.getId().toString());

        var pipelineId = createPipeline(home, null);
        var updated = put("/api/v1/deployment-pipelines/" + pipelineId,
                "{\"ai_config_id\":\"%s\"}".formatted(homeConfig.getId()));

        assertThat(updated).hasStatus(200);
        assertThat(pipelineRepository.findById(pipelineId).orElseThrow().getAiConfigId())
                .isEqualTo(homeConfig.getId());
    }

    /** No foreign key: deleting a configuration leaves its id on the pipeline, which the form re-sends. */
    @Test
    void aDeploymentPipelineWhoseAiConfigWasDeletedCanStillBeSaved() {
        var deleted = UUID.randomUUID();
        var pipelineId = createPipeline(home, null);
        jdbcTemplate.update("update deployment_pipelines set ai_analysis_enabled = true, "
                + "ai_config_id = ? where id = ?", deleted, pipelineId);

        var response = put("/api/v1/deployment-pipelines/" + pipelineId,
                "{\"project_ref\":\"renamed\",\"ai_config_id\":\"%s\"}".formatted(deleted));

        assertThat(response).hasStatus(200);
        assertThat(pipelineRepository.findById(pipelineId).orElseThrow().getProjectRef())
                .isEqualTo("renamed");
    }

    // ── Use time: a binding that is already stored ──────────────────────────────────────────────

    /** A row saved before the write-time check, or written past it, must not reach a provider. */
    @Test
    void aSubmittedQueryIsNotAnalysedWithAnotherOrganizationsAiConfig() {
        var datasource = saveDatasource(home, foreignConfig.getId());
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(homeAdmin);
        query.setSqlText("DELETE FROM users WHERE id = 1");
        query.setQueryType(QueryType.DELETE);
        query.setStatus(QueryStatus.PENDING_AI);
        queryRequestRepository.save(query);

        publish(new QuerySubmittedEvent(query.getId()));

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(queryRequestRepository.findById(query.getId()).orElseThrow().getStatus())
                        .isEqualTo(QueryStatus.PENDING_REVIEW));
        assertNeverSentToAProvider(foreignConfig.getId());
        var analysis = aiAnalysisRepository.findByQueryRequest_Id(query.getId()).orElseThrow();
        assertThat(analysis.isFailed()).isTrue();
        assertThat(analysis.getRiskLevel()).isEqualTo(RiskLevel.CRITICAL);
        // The failure row is shown to the home organization's reviewers.
        assertThat(analysis.getAiModel()).isNotEqualTo(FOREIGN_MODEL);
    }

    @Test
    void anApiRequestIsNotAnalysedWithAnotherOrganizationsAiConfig() {
        var connector = saveConnector(home, foreignConfig.getId());
        var request = new ApiRequestEntity();
        request.setId(UUID.randomUUID());
        request.setConnectorId(connector.getId());
        request.setOrganizationId(home.getId());
        request.setSubmittedBy(homeAdmin.getId());
        request.setVerb("GET");
        request.setRequestPath("/v1/things");
        request.setStatus(QueryStatus.PENDING_AI);
        apiRequestRepository.saveAndFlush(request);

        publish(new ApiRequestSubmittedEvent(request.getId()));

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(apiRequestRepository.findById(request.getId()).orElseThrow().getStatus())
                        .isEqualTo(QueryStatus.PENDING_REVIEW));
        assertNeverSentToAProvider(foreignConfig.getId());
        assertThat(apiRequestRepository.findById(request.getId()).orElseThrow().getAiAnalysisId())
                .isNull();
    }

    @Test
    void aDeploymentIsNotAnalysedWithAnotherOrganizationsAiConfig() {
        var pipelineId = createPipeline(home, null);
        pipelineService.createEnvironment(pipelineId, home.getId(),
                new CreateDeploymentEnvironmentCommand("production", 1, true, 1, null, false, null,
                        null, null, null));
        deploymentPermissionService.grantPermission(pipelineId, home.getId(), homeAdmin.getId(),
                new GrantDeploymentPermissionCommand(homeAdmin.getId(), true, false, null));
        jdbcTemplate.update("update deployment_pipelines set ai_analysis_enabled = true, "
                + "ai_config_id = ? where id = ?", foreignConfig.getId(), pipelineId);

        var submitted = deploymentRequestService.submit(new SubmitDeploymentRequestCommand(pipelineId,
                "production", home.getId(), homeAdmin.getId(), false, "2.4.1", "abc123",
                "ghcr.io/app:2.4.1", "https://ci/run/1", "run-" + UUID.randomUUID(),
                Map.of("changelog", "fix things"), "ship it", null, null, "10.0.0.1"));

        var requestId = submitted.request().id();
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(deploymentRequestRepository.findById(requestId).orElseThrow().getStatus())
                        .isEqualTo(QueryStatus.PENDING_REVIEW));
        assertNeverSentToAProvider(foreignConfig.getId());
        assertThat(deploymentRequestRepository.findById(requestId).orElseThrow().getAiAnalysisId())
                .isNull();
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────────

    /** By id rather than "no interactions": the mock is shared with whatever else the context runs. */
    private void assertNeverSentToAProvider(UUID aiConfigId) {
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), eq(aiConfigId));
        verify(strategy, never()).analyze(any(), any(), any(), any(), eq(aiConfigId));
        verify(strategy, never()).generateSql(any(), any(), any(), any(), eq(aiConfigId));
    }

    private void assertIllegalBinding(MvcTestResult response) {
        assertThat(response).hasStatus(422);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo(ILLEGAL_BINDING);
    }

    /** The response without the two fields that differ between any two calls. */
    private Map<String, Object> comparable(MvcTestResult response) {
        try {
            var body = objectMapper.readValue(response.getResponse().getContentAsString(), JSON_OBJECT);
            body.remove("timestamp");
            body.remove("traceId");
            body.put("http_status", response.getResponse().getStatus());
            return body;
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + homeAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult put(String uri, String body) {
        return mvc.put().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + homeAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private void publish(Object event) {
        // The analysis listeners run after commit, so the event needs a transaction to commit.
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> eventPublisher.publishEvent(event));
    }

    private static String datasourceBody(String name, UUID aiConfigId) {
        return """
                {
                  "name": "%s",
                  "db_type": "POSTGRESQL",
                  "host": "db.example.com",
                  "port": 5432,
                  "database_name": "appdb",
                  "username": "svc",
                  "password": "not-a-real-password",
                  "ssl_mode": "DISABLE",
                  "ai_analysis_enabled": true,
                  "ai_config_id": "%s"
                }
                """.formatted(name, aiConfigId);
    }

    private static String connectorBody(String name, UUID aiConfigId) {
        return """
                {
                  "name": "%s",
                  "protocol": "REST",
                  "base_url": "https://api.example.com",
                  "ai_analysis_enabled": true,
                  "ai_config_id": "%s"
                }
                """.formatted(name, aiConfigId);
    }

    private static String pipelineBody(String name, UUID aiConfigId) {
        return """
                {
                  "name": "%s",
                  "provider": "GITHUB_ACTIONS",
                  "ai_analysis_enabled": true,
                  "ai_config_id": "%s"
                }
                """.formatted(name, aiConfigId);
    }

    private static AiAnalysisResult lowRisk() {
        return new AiAnalysisResult(5, RiskLevel.LOW, "Looks harmless", List.of(), false, 1L,
                AiProviderType.ANTHROPIC, FOREIGN_MODEL, 10, 5, List.of());
    }

    private OrganizationEntity saveOrganization(String label) {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName(label + "-" + organization.getId());
        organization.setSlug(label + "-" + organization.getId());
        return organizationRepository.save(organization);
    }

    private UserEntity saveUser(OrganizationEntity organization, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("binding-" + user.getId() + "@example.com");
        user.setDisplayName("Binding");
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private AiConfigEntity saveAiConfig(OrganizationEntity organization, String model) {
        var config = new AiConfigEntity();
        config.setId(UUID.randomUUID());
        config.setOrganizationId(organization.getId());
        config.setName("config-" + config.getId());
        config.setProvider(AiProviderType.ANTHROPIC);
        config.setModel(model);
        config.setApiKeyEncrypted(encryptionService.encrypt("sk-test"));
        return aiConfigRepository.save(config);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity organization, UUID aiConfigId) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("ds-" + datasource.getId());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("appdb");
        datasource.setUsername("svc");
        datasource.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(aiConfigId != null);
        datasource.setAiConfigId(aiConfigId);
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }

    private ApiConnectorEntity saveConnector(OrganizationEntity organization, UUID aiConfigId) {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(organization.getId());
        connector.setName("connector-" + connector.getId());
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.example.com");
        connector.setAiAnalysisEnabled(true);
        connector.setAiConfigId(aiConfigId);
        return connectorRepository.saveAndFlush(connector);
    }

    private UUID createPipeline(OrganizationEntity organization, UUID aiConfigId) {
        return pipelineService.create(new CreateDeploymentPipelineCommand(organization.getId(),
                "pipeline-" + UUID.randomUUID(), PipelineProvider.GITHUB_ACTIONS, null, null, null,
                aiConfigId != null, aiConfigId)).id();
    }

    private static UserView view(UserEntity user) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                user.getOrganization().getId(), user.isActive(), user.getAuthProvider(),
                user.getPasswordHash(), user.getLastLoginAt(), user.getPreferredLanguage(),
                user.isTotpEnabled(), user.getCreatedAt());
    }
}
