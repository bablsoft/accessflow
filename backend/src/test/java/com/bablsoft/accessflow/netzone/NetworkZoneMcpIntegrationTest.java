package com.bablsoft.accessflow.netzone;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.security.api.ApiKeyService;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * MCP tool calls over the real stateless transport are bound to the network zone of the request
 * (#1423, #1538): the transport runs tools on the servlet thread, so the guard sees the same client
 * address a REST call from that network would. Out of zone, a tool answers like a missing record.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NetworkZoneMcpIntegrationTest {

    private static final String DEV_IP = "172.20.0.7";

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired NetworkZoneSettingsService settingsService;
    @Autowired ApiKeyService apiKeyService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;
    // The test profile initializes beans lazily; the server bean registers the JSON-RPC handler.
    @Autowired McpStatelessSyncServer mcpServer;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity analyst;
    private String apiKey;
    private DatasourceEntity devDatasource;
    private DatasourceEntity prodDatasource;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, b -> b.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("mcp-zone-" + suffix);
        org.setSlug("mcp-zone-" + suffix);
        organizationRepository.save(org);

        analyst = saveUser("analyst-" + suffix + "@example.com");
        devDatasource = saveDatasource("dev-orders-" + suffix, DatasourceEnvironment.DEVELOPMENT);
        prodDatasource = saveDatasource("prod-orders-" + suffix, DatasourceEnvironment.PRODUCTION);
        grantRead(devDatasource);
        grantRead(prodDatasource);
        apiKey = apiKeyService.issue(analyst.getId(), org.getId(), "agent", null).rawKey();
        settingsService.update(org.getId(), new NetworkZoneSettings(true, false, List.of(),
                List.of(new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT")),
                        new NetworkZoneRule("prod", List.of("172.30.0.0/16"), List.of("PRODUCTION"))),
                List.of(), null, null), analyst.getId(), null);
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?", org.getId());
        jdbcTemplate.update("DELETE FROM network_zone_settings WHERE organization_id = ?", org.getId());
        jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id IN "
                + "(SELECT id FROM datasources WHERE organization_id = ?)", org.getId());
        jdbcTemplate.update("DELETE FROM datasource_user_permissions WHERE datasource_id IN "
                + "(SELECT id FROM datasources WHERE organization_id = ?)", org.getId());
        jdbcTemplate.update("DELETE FROM datasources WHERE organization_id = ?", org.getId());
        jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", org.getId());
        jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", org.getId());
    }

    @Test
    void listDatasourcesShowsOnlyTheZone() {
        var text = toolResultText(callTool("list_datasources", "{}"));

        assertThat(text).contains(devDatasource.getName()).doesNotContain(prodDatasource.getName());
    }

    @Test
    void submitQueryOnAnOutOfZoneDatasourceIsRefusedAndRecordsNothing() {
        var refused = toolError(callTool("submit_query", submitArguments(prodDatasource)));

        assertThat(refused).containsIgnoringCase("not found");
        assertThat(queriesOn(prodDatasource)).isZero();

        var accepted = objectMapper.readTree(toolResultText(callTool("submit_query", submitArguments(devDatasource))));
        assertThat(accepted.path("status").asString()).isNotBlank();
        assertThat(queriesOn(devDatasource)).isOne();
    }

    @Test
    void getQueryStatusOfAnOutOfZoneQueryLooksLikeItDoesNotExist() {
        var prodQuery = saveQuery(prodDatasource, QueryStatus.PENDING_REVIEW);
        var devQuery = saveQuery(devDatasource, QueryStatus.PENDING_REVIEW);

        assertThat(toolError(callTool("get_query_status", queryArguments(prodQuery)))).containsIgnoringCase("not found");
        assertThat(toolResultText(callTool("get_query_status", queryArguments(devQuery))))
                .contains(devQuery.toString());
    }

    @Test
    void executeQueryOnAnOutOfZoneQueryRunsNothing() {
        var prodQuery = saveQuery(prodDatasource, QueryStatus.APPROVED);

        assertThat(toolError(callTool("execute_query", queryArguments(prodQuery)))).containsIgnoringCase("not found");
        var stored = queryRequestRepository.findById(prodQuery).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(stored.getExecutionStartedAt()).isNull();
    }

    private String submitArguments(DatasourceEntity datasource) {
        return "{\"datasourceId\":\"" + datasource.getId() + "\",\"sql\":\"SELECT 1\"}";
    }

    private static String queryArguments(UUID queryId) {
        return "{\"queryId\":\"" + queryId + "\"}";
    }

    private int queriesOn(DatasourceEntity datasource) {
        var count = jdbcTemplate.queryForObject("SELECT count(*) FROM query_requests WHERE datasource_id = ?",
                Integer.class, datasource.getId());
        return count == null ? 0 : count;
    }

    private MvcTestResult callTool(String tool, String arguments) {
        return mvc.post().uri("/mcp")
                .header("X-API-Key", apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content("""
                        {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s","arguments":%s}}
                        """.formatted(tool, arguments))
                .with(request -> {
                    request.setRemoteAddr(DEV_IP);
                    return request;
                })
                .exchange();
    }

    private String toolResultText(MvcTestResult result) {
        var body = json(result);
        assertThat(body.path("error").isMissingNode()).as(body.toString()).isTrue();
        assertThat(body.path("result").path("isError").asBoolean(false)).as(body.toString()).isFalse();
        return body.path("result").path("content").get(0).path("text").asString();
    }

    private String toolError(MvcTestResult result) {
        var body = json(result);
        assertThat(body.path("result").path("isError").asBoolean(false)).as(body.toString()).isTrue();
        return body.path("result").path("content").get(0).path("text").asString();
    }

    private JsonNode json(MvcTestResult result) {
        assertThat(result).hasStatus(200);
        try {
            return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private UUID saveQuery(DatasourceEntity datasource, QueryStatus status) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(analyst);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(status);
        query.setSubmissionReason(SubmissionReason.USER_SUBMITTED);
        query.setCreatedAt(Instant.now());
        query.setUpdatedAt(Instant.now());
        return queryRequestRepository.save(query).getId();
    }

    private void grantRead(DatasourceEntity datasource) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(analyst);
        permission.setCanRead(true);
        permission.setCreatedBy(analyst);
        permissionRepository.save(permission);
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
        ds.setConnectionPoolSize(2);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        ds.setEnvironment(environment);
        return datasourceRepository.save(ds);
    }

    private UserEntity saveUser(String email) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(email);
        user.setPasswordHash("hashed");
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }
}
