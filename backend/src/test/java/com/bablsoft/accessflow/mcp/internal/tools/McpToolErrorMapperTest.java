package com.bablsoft.accessflow.mcp.internal.tools;

import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import com.bablsoft.accessflow.core.api.DataBudgetExhaustedException;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DriverResolutionException;
import com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.QuotaType;
import com.bablsoft.accessflow.core.api.SecretProviderDisabledException;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.TableNotFoundException;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneIncompleteScopeException;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordableException;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.proxy.api.QueryConcurrencyLimitExceededException;
import com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException;
import com.bablsoft.accessflow.workflow.api.QueryNotCancellableException;
import com.bablsoft.accessflow.workflow.api.QueryNotExecutableException;
import com.bablsoft.accessflow.workflow.api.QueryNotPendingReviewException;
import com.bablsoft.accessflow.workflow.api.ReviewerNotEligibleException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Runs against the real English bundle, so a key that does not exist fails here. */
class McpToolErrorMapperTest {

    private static final UUID ID = UUID.randomUUID();

    private McpToolErrorMapper mapper;

    @BeforeEach
    void setUp() {
        var messages = new ResourceBundleMessageSource();
        messages.setBasename("i18n/messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        mapper = new McpToolErrorMapper(messages);
        LocaleContextHolder.setLocale(Locale.ENGLISH);
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    static Stream<Arguments> mapped() {
        return Stream.of(
                Arguments.of(McpToolException.permissionDenied("error.mcp.query_not_visible"),
                        "permission_denied", "You can only view queries you submitted"),
                Arguments.of(new McpAuthenticationException("principal is class X"),
                        "permission_denied", "MCP requests require authentication via API key or JWT"),
                Arguments.of(new AuthorizationDeniedException("Access Denied", new AuthorizationDecision(false)),
                        "permission_denied", "Permission denied"),
                Arguments.of(new AccessDeniedException("Table orders is not allowed"),
                        "permission_denied", "Table orders is not allowed"),
                Arguments.of(new AccessDeniedException(null), "permission_denied", "Permission denied"),
                Arguments.of(new ReviewerNotEligibleException(ID, ID), "permission_denied",
                        "You are not eligible to review this query at the current stage"),
                Arguments.of(new NetworkZoneIncompleteScopeException(), "permission_denied",
                        "This report or export covers datasources your network zone cannot reach. Narrow it to "
                                + "reachable datasources, or run it from a network that reaches them all."),
                Arguments.of(NetworkZoneIncompleteScopeException.forList(), "permission_denied",
                        "This list is too long to filter by your network zone. Narrow it with a filter, or open "
                                + "it from a network that reaches every datasource."),
                Arguments.of(new QueryRequestNotFoundException(ID), "not_found", "Query request not found"),
                Arguments.of(new DatasourceNotFoundException(ID), "not_found", "Datasource not found"),
                Arguments.of(new TableNotFoundException(ID, "t"), "not_found", "Table not found"),
                Arguments.of(new QueryNotExecutableException(ID, QueryStatus.REJECTED), "invalid_state",
                        "This action is not possible while the query has the status REJECTED"),
                Arguments.of(new QueryNotExecutableException(ID, QueryStatus.APPROVED), "invalid_state",
                        "This query is APPROVED but cannot be executed by hand, because it belongs to a "
                                + "recurring series or a break-glass request"),
                Arguments.of(new DriverResolutionException(DbType.MYSQL,
                                DriverResolutionException.Reason.DOWNLOAD_FAILED, "source: http://mirror.internal"),
                        "invalid_state", "Driver for MYSQL is unavailable"),
                Arguments.of(new SecretResolutionException("vault", "vault:kv/orders#password", "no answer"),
                        "invalid_state", "Failed to resolve the credential through the vault secret store"),
                Arguments.of(new QueryNotCancellableException(ID, QueryStatus.EXECUTED), "invalid_state",
                        "This action is not possible while the query has the status EXECUTED"),
                Arguments.of(new IllegalQueryStatusTransitionException(ID, QueryStatus.FAILED, QueryStatus.APPROVED),
                        "invalid_state", "This action is not possible while the query has the status FAILED"),
                Arguments.of(new QueryNotPendingReviewException(ID, QueryStatus.APPROVED), "invalid_state",
                        "Query is not pending review"),
                Arguments.of(new QueryExecutionInProgressException(ID), "invalid_state",
                        "This query is already being executed. Wait for it to finish, then check its status."),
                Arguments.of(new QueryExecutionTimeoutException("x", Duration.ofSeconds(30), null),
                        "invalid_state", "Query execution timed out after 30 seconds"),
                Arguments.of(new QueryExecutionFailedException("Query execution failed", "host db-7", "42P01", 0, null),
                        "invalid_state", "Query execution failed"),
                Arguments.of(new DatasourceUnavailableException("Datasource is inactive"),
                        "invalid_state", "Datasource is inactive"),
                Arguments.of(new QueryConcurrencyLimitExceededException("Too many queries"),
                        "invalid_state", "Too many queries"),
                Arguments.of(new DataBudgetExhaustedException("Budget used up", null),
                        "invalid_state", "Budget used up"),
                Arguments.of(new InvalidSqlException("Cannot parse"), "validation_failed", "Cannot parse"),
                Arguments.of(new DataChangeUnrecordableException(
                        DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT, "Cannot record"),
                        "validation_failed", "Cannot record"),
                Arguments.of(new UnrewritableRowSecurityException("Cannot filter"),
                        "validation_failed", "Cannot filter"));
    }

    @ParameterizedTest
    @MethodSource("mapped")
    void mapsToTheDocumentedCode(RuntimeException thrown, String code, String message) {
        var direct = mapper.map("a_tool", thrown);
        assertThat(direct.code()).isEqualTo(code);
        assertThat(direct.message()).isEqualTo(message);

        // Spring AI wraps whatever the tool method threw.
        assertThat(mapper.map("a_tool", wrapped(thrown))).isEqualTo(direct);
    }

    @ParameterizedTest
    @EnumSource(ConnectionFailureReason.class)
    void connectionFailureShowsTheReasonAndNeverTheDriverText(ConnectionFailureReason reason) {
        var error = mapper.map("a_tool", new DatasourceConnectionTestException("FATAL: user root@db-7", reason));
        assertThat(error.code()).isEqualTo("invalid_state");
        assertThat(error.message()).isNotBlank().doesNotContain("db-7");
    }

    @Test
    void disabledSecretProviderIsInvalidState() {
        var error = mapper.map("a_tool", new SecretProviderDisabledException("vault"));
        assertThat(error.code()).isEqualTo("invalid_state");
        assertThat(error.message()).contains("vault");
    }

    @ParameterizedTest
    @EnumSource(QuotaType.class)
    void quotaNamesTheLimit(QuotaType type) {
        var error = mapper.map("a_tool", new QuotaExceededException(type, ID, 7, 7));
        assertThat(error.code()).isEqualTo("invalid_state");
        assertThat(error.message()).contains("7").doesNotContain(ID.toString());
    }

    // The keys the tools throw themselves: a missing one would surface as a raw lookup failure.
    @ParameterizedTest
    @ValueSource(strings = {"error.mcp.query_has_no_results", "error.mcp.query_status_not_allowed",
            "error.mcp.argument_unknown_value", "error.mcp.argument_not_instant",
            "error.mcp.decision_required", "validation.review_comment.max"})
    void everyKeyAToolThrowsExists(String key) {
        var error = mapper.map("a_tool", McpToolException.validationFailed(key, "one", "two"));
        assertThat(error.code()).isEqualTo("validation_failed");
        assertThat(error.message()).isNotBlank().isNotEqualTo(key);
    }

    @Test
    void argumentThatDoesNotConvertIsValidationFailedWithoutParserText() {
        var failure = catchThrowableOfType(RuntimeException.class,
                () -> new ObjectMapper().convertValue("nope", UUID.class));

        var error = mapper.map("a_tool", wrapped(failure));

        assertThat(error.code()).isEqualTo("validation_failed");
        assertThat(error.message()).doesNotContain("java.util");
    }

    @Test
    void anythingElseIsInternalErrorWithAGenericMessage() {
        for (var thrown : new RuntimeException[] {
                new IllegalStateException("relation secret_table"), new IllegalArgumentException("class X"),
                new NullPointerException(), wrapped(new StackOverflowError()),
                new ToolExecutionException(definition(), new RuntimeException("relation secret_table"))}) {
            var error = mapper.map("a_tool", thrown);
            assertThat(error.code()).isEqualTo("internal_error");
            assertThat(error.message()).isEqualTo("An unexpected error occurred");
        }
    }

    @Test
    void messageFollowsTheCallersLocale() {
        LocaleContextHolder.setLocale(Locale.GERMAN);
        assertThat(mapper.map("a_tool", new IllegalStateException("x")).message())
                .isEqualTo("Ein unerwarteter Fehler ist aufgetreten");
    }

    private static ToolExecutionException wrapped(Throwable cause) {
        return new ToolExecutionException(definition(), cause);
    }

    private static DefaultToolDefinition definition() {
        return (DefaultToolDefinition) DefaultToolDefinition.builder()
                .name("a_tool").description("d").inputSchema("{}").build();
    }
}
