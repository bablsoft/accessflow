package com.bablsoft.accessflow.mcp.internal.tools;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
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
import com.bablsoft.accessflow.security.api.ApiKeyService;
import com.bablsoft.accessflow.serviceaccounts.api.ServiceAccountProvisioningService;
import com.bablsoft.accessflow.serviceaccounts.api.ServiceAccountSource;
import com.bablsoft.accessflow.serviceaccounts.api.ServiceAccountToolPolicyService;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.api.QuerySubmissionService;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * Pins what a client receives over {@code /mcp} when a tool fails: HTTP 200, {@code isError: true}
 * and the documented {@code { code, message }} as the content text, one test per code
 * (docs/13-mcp.md §4). The services behind the tools are real; only the unexpected failure is
 * stubbed.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class McpToolErrorIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired ServiceAccountProvisioningService provisioningService;
    @Autowired ApiKeyService apiKeyService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;
    // The test profile initializes beans lazily; the server bean is what registers the JSON-RPC
    // handler on the transport, so it has to exist before the first /mcp request.
    @Autowired McpStatelessSyncServer mcpServer;

    // The same three spies as McpToolAllowListIntegrationTest, so both classes share one context.
    @MockitoSpyBean QuerySubmissionService querySubmissionService;
    @MockitoSpyBean ServiceAccountToolPolicyService toolPolicy;
    @MockitoSpyBean QueryLifecycleService queryLifecycleService;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity human;
    private UserEntity bot;
    private String botKey;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, b -> b.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("mcp-error-" + suffix);
        org.setSlug("mcp-error-" + suffix);
        organizationRepository.save(org);

        human = saveUser("human-" + suffix + "@example.com");

        bot = saveUser("bot-" + suffix + "@example.com");
        provisioningService.ensureRegistered(org.getId(), bot.getId(), ServiceAccountSource.UI);
        botKey = apiKeyService.issue(bot.getId(), org.getId(), "bot", null).rawKey();
    }

    @AfterEach
    void cleanup() {
        // users cascades api_keys and service_accounts; query_requests and datasources do not
        // cascade from either, so they go first.
        jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?", org.getId());
        jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id IN "
                + "(SELECT id FROM datasources WHERE organization_id = ?)", org.getId());
        jdbcTemplate.update("DELETE FROM datasource_user_permissions WHERE datasource_id IN "
                + "(SELECT id FROM datasources WHERE organization_id = ?)", org.getId());
        jdbcTemplate.update("DELETE FROM datasources WHERE organization_id = ?", org.getId());
        jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", org.getId());
        jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", org.getId());
    }

    @Test
    void submitWithoutTheNeededGrantIsPermissionDenied() {
        var datasourceId = datasourceOf(seedQuery(bot, QueryStatus.APPROVED));
        grantRead(datasourceId);

        var error = failure("submit_query", """
                {"datasourceId":"%s","sql":"DELETE FROM orders WHERE id = 1"}""".formatted(datasourceId));

        assertThat(error.path("code").asString()).isEqualTo("permission_denied");
        assertThat(error.path("message").asString()).contains("Insufficient permission for DELETE");
    }

    @Test
    void anotherUsersQueryIsPermissionDenied() {
        var queryId = seedQuery(human, QueryStatus.EXECUTED);

        assertError(failure("get_query_status", queryArguments(queryId)),
                "permission_denied", "You can only view queries you submitted");
        assertError(failure("get_query_result", queryArguments(queryId)),
                "permission_denied", "You can only view queries you submitted");
    }

    @Test
    void reviewerToolWithoutTheRoleIsPermissionDenied() {
        assertError(failure("list_pending_reviews", "{}"), "permission_denied", "Permission denied");
    }

    @Test
    void unknownIdIsNotFound() {
        assertError(failure("get_query_status", queryArguments(UUID.randomUUID())),
                "not_found", "Query request not found");
        assertError(failure("execute_query", queryArguments(UUID.randomUUID())),
                "not_found", "Query request not found");
        assertError(failure("submit_query", """
                {"datasourceId":"%s","sql":"SELECT 1"}""".formatted(UUID.randomUUID())),
                "not_found", "Datasource not found");
    }

    @Test
    void wrongStatusIsInvalidStateAndNamesTheStatus() {
        var approved = seedQuery(bot, QueryStatus.APPROVED);
        var pending = seedQuery(bot, QueryStatus.PENDING_REVIEW);

        assertError(failure("get_query_result", queryArguments(approved)), "invalid_state",
                "This action is not possible while the query has the status APPROVED");
        assertError(failure("cancel_query", queryArguments(approved)), "invalid_state",
                "This action is not possible while the query has the status APPROVED");
        assertError(failure("execute_query", queryArguments(pending)), "invalid_state",
                "This action is not possible while the query has the status PENDING_REVIEW");
    }

    @Test
    void unparseableSqlIsValidationFailed() {
        var datasourceId = datasourceOf(seedQuery(bot, QueryStatus.APPROVED));
        grantRead(datasourceId);

        var error = failure("submit_query", """
                {"datasourceId":"%s","sql":"SELEKT x"}""".formatted(datasourceId));

        assertThat(error.path("code").asString()).isEqualTo("validation_failed");
        assertThat(error.path("message").asString()).isNotBlank();
    }

    @Test
    void badArgumentIsValidationFailedWithoutInternalNames() {
        assertError(failure("list_my_queries", "{\"status\":\"NOPE\"}"),
                "validation_failed", "'NOPE' is not a valid value for 'status'");
        assertError(failure("get_audit_log", "{\"from\":\"yesterday\"}"), "validation_failed",
                "'from' must be an ISO-8601 instant, for example 2026-01-01T00:00:00Z");
        assertError(failure("get_query_status", "{\"queryId\":\"nope\"}"), "validation_failed",
                "An argument has the wrong format. Check that every id is a full UUID");
    }

    @Test
    void unexpectedFailureIsInternalErrorAndLeaksNothing() {
        doThrow(new DataIntegrityViolationException("ERROR: relation secret_table does not exist"))
                .when(queryLifecycleService).execute(any());
        assertError(failure("execute_query", queryArguments(UUID.randomUUID())),
                "internal_error", "An unexpected error occurred");

        // Without a message of its own this used to break the transport with a JSON-RPC error.
        doThrow(new NullPointerException()).when(queryLifecycleService).execute(any());
        assertError(failure("execute_query", queryArguments(UUID.randomUUID())),
                "internal_error", "An unexpected error occurred");
    }

    /** The SDK checks the input schema before any tool callback, so this one stays plain text. */
    @Test
    void schemaViolationIsAnsweredByTheSdkInPlainText() {
        var toolResult = json(callTool("submit_query", "{\"sql\":\"SELECT 1\"}")).path("result");

        assertThat(toolResult.path("isError").asBoolean(false)).isTrue();
        assertThat(toolResult.path("content").get(0).path("text").asString())
                .contains("input validation failed").contains("datasourceId");
    }

    private static void assertError(JsonNode error, String code, String message) {
        assertThat(error.path("code").asString()).isEqualTo(code);
        assertThat(error.path("message").asString()).isEqualTo(message);
    }

    /** Calls the tool as the bot and returns the structured error of an isError result. */
    private JsonNode failure(String tool, String arguments) {
        var result = callTool(tool, arguments);
        assertThat(result).hasStatus(200);
        var toolResult = json(result).path("result");
        assertThat(toolResult.path("isError").asBoolean(false)).as(toolResult.toString()).isTrue();
        var error = objectMapper.readTree(toolResult.path("content").get(0).path("text").asString());
        assertThat(error.propertyNames()).containsExactlyInAnyOrder("code", "message");
        return error;
    }

    private UUID datasourceOf(UUID queryId) {
        return queryRequestRepository.findById(queryId).orElseThrow().getDatasource().getId();
    }

    private void grantRead(UUID datasourceId) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasourceRepository.findById(datasourceId).orElseThrow());
        permission.setUser(bot);
        permission.setCanRead(true);
        permission.setCreatedBy(human);
        permissionRepository.save(permission);
    }

    private String queryArguments(UUID queryId) {
        return "{\"queryId\":\"" + queryId + "\"}";
    }

    private UUID seedQuery(UserEntity submitter, QueryStatus status) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName("mcp-error-ds-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("h");
        datasource.setPort(5432);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted("ENC");
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        datasource.setCreatedAt(Instant.now());
        datasourceRepository.save(datasource);

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(status);
        return queryRequestRepository.save(query).getId();
    }

    private MvcTestResult callTool(String tool, String arguments) {
        return mcp("""
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s","arguments":%s}}
                """.formatted(tool, arguments));
    }

    private MvcTestResult mcp(String body) {
        return mvc.post().uri("/mcp")
                .header("X-API-Key", botKey)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(body)
                .exchange();
    }

    private JsonNode json(MvcTestResult result) {
        try {
            return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private UserEntity saveUser(String email) {
        var u = new UserEntity();
        u.setId(UUID.randomUUID());
        u.setEmail(email);
        u.setDisplayName(email);
        u.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
        u.setRole(UserRoleType.ANALYST);
        u.setAuthProvider(AuthProviderType.LOCAL);
        u.setActive(true);
        u.setOrganization(org);
        return userRepository.save(u);
    }
}
