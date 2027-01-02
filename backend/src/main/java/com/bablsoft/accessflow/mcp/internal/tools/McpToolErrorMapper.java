package com.bablsoft.accessflow.mcp.internal.tools;

import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import com.bablsoft.accessflow.core.api.DataBudgetExhaustedException;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DriverResolutionException;
import com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.SecretProviderDisabledException;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.SqlParsingException;
import com.bablsoft.accessflow.core.api.TableNotFoundException;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.mcp.internal.tools.dto.McpToolError;
import com.bablsoft.accessflow.netzone.api.NetworkZoneIncompleteScopeException;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordableException;
import com.bablsoft.accessflow.proxy.api.DatasourcePoolException;
import com.bablsoft.accessflow.proxy.api.QueryConcurrencyLimitExceededException;
import com.bablsoft.accessflow.workflow.api.QueryExecutionInProgressException;
import com.bablsoft.accessflow.workflow.api.QueryNotCancellableException;
import com.bablsoft.accessflow.workflow.api.QueryNotExecutableException;
import com.bablsoft.accessflow.workflow.api.QueryNotPendingReviewException;
import com.bablsoft.accessflow.workflow.api.ReviewerNotEligibleException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DatabindException;

import java.util.Locale;

/**
 * Maps what a tool threw to the {@code { code, message }} errors documented in docs/13-mcp.md §4.
 *
 * <p>Only listed exceptions may show a message of their own, and only where it is written for the
 * user at the throw site. Everything else is logged and answered as {@code internal_error} with a
 * generic text, because an arbitrary exception message can quote SQL, hosts or class names.
 */
@Component
@RequiredArgsConstructor
public class McpToolErrorMapper {

    private static final Logger log = LoggerFactory.getLogger(McpToolErrorMapper.class);
    private static final String STATUS_NOT_ALLOWED = "error.mcp.query_status_not_allowed";

    private final MessageSource messageSource;

    McpToolError map(String toolName, RuntimeException thrown) {
        var failure = thrown instanceof ToolExecutionException && thrown.getCause() != null
                ? thrown.getCause() : thrown;
        var error = switch (failure) {
            case McpToolException ex -> error(ex.code(), ex.messageKey(), ex.args());
            case McpAuthenticationException _ -> permissionDenied("error.mcp.unauthenticated");
            // @PreAuthorize carries only the framework's own text.
            case AuthorizationDeniedException _ -> permissionDenied("error.mcp.permission_denied");
            case AccessDeniedException ex ->
                    written(McpToolError.PERMISSION_DENIED, ex, "error.mcp.permission_denied");
            case ReviewerNotEligibleException _ -> permissionDenied("error.reviewer_not_eligible");
            case NetworkZoneIncompleteScopeException ex -> permissionDenied(ex.isListTooLong()
                    ? "error.network_zone_list_too_long" : "error.network_zone_incomplete_scope");
            case QueryRequestNotFoundException _ -> notFound("error.query_request_not_found");
            case DatasourceNotFoundException _ -> notFound("error.datasource_not_found");
            case TableNotFoundException _ -> notFound("error.table_not_found");
            // An APPROVED query is refused only when it is not run by hand, so the status is no reason.
            case QueryNotExecutableException ex when ex.currentStatus() == QueryStatus.APPROVED ->
                    invalidState("error.mcp.query_not_run_by_hand");
            case QueryNotExecutableException ex -> wrongStatus(ex.currentStatus());
            case QueryNotCancellableException ex -> wrongStatus(ex.currentStatus());
            case IllegalQueryStatusTransitionException ex -> wrongStatus(ex.actual());
            case QueryNotPendingReviewException _ -> invalidState("error.query_not_pending_review");
            case QueryExecutionInProgressException _ -> invalidState("error.query_execution_in_progress");
            case QueryExecutionTimeoutException ex ->
                    invalidState("error.query_execution_timeout", ex.timeout().toSeconds());
            case QuotaExceededException ex -> invalidState(quotaKey(ex), ex.limit());
            case DatasourceConnectionTestException ex -> invalidState(connectionKey(ex));
            // Its message can name a cache path or a download URL: logged, not shown.
            case DriverResolutionException ex -> {
                log.warn("MCP tool {} found no usable driver", toolName, ex);
                yield invalidState("error.datasource_driver_unavailable.unavailable", ex.dbType().name());
            }
            case SecretResolutionException ex ->
                    invalidState("error.secret_resolution_failed", ex.provider());
            case SecretProviderDisabledException ex ->
                    invalidState("error.secret_provider_disabled", ex.provider());
            case QueryExecutionFailedException ex -> invalidState(ex);
            case DatasourcePoolException ex -> invalidState(ex);
            case QueryConcurrencyLimitExceededException ex -> invalidState(ex);
            case DataBudgetExhaustedException ex -> invalidState(ex);
            case SqlParsingException ex ->
                    written(McpToolError.VALIDATION_FAILED, ex, "error.mcp.validation_failed");
            case DataChangeUnrecordableException ex ->
                    written(McpToolError.VALIDATION_FAILED, ex, "error.mcp.validation_failed");
            case UnrewritableRowSecurityException ex ->
                    written(McpToolError.VALIDATION_FAILED, ex, "error.mcp.validation_failed");
            // An argument that passed the input schema but not its Java type, such as a bad UUID.
            case DatabindException ex -> {
                log.warn("MCP tool {} got an argument it could not read", toolName, ex);
                yield error(McpToolError.VALIDATION_FAILED, "error.mcp.argument_unreadable");
            }
            default -> {
                log.error("MCP tool {} failed unexpectedly", toolName, failure);
                yield error(McpToolError.INTERNAL_ERROR, "error.internal");
            }
        };
        log.debug("MCP tool {} answered {}", toolName, error.code());
        return error;
    }

    private McpToolError permissionDenied(String key) {
        return error(McpToolError.PERMISSION_DENIED, key);
    }

    private McpToolError notFound(String key) {
        return error(McpToolError.NOT_FOUND, key);
    }

    private McpToolError invalidState(String key, Object... args) {
        return error(McpToolError.INVALID_STATE, key, args);
    }

    private McpToolError invalidState(RuntimeException ex) {
        return written(McpToolError.INVALID_STATE, ex, "error.mcp.invalid_state");
    }

    private McpToolError wrongStatus(QueryStatus status) {
        return invalidState(STATUS_NOT_ALLOWED, status);
    }

    /** For exceptions whose message is already user-facing text, as their REST handlers assume. */
    private McpToolError written(String code, RuntimeException ex, String fallbackKey) {
        var message = ex.getMessage();
        return message == null || message.isBlank()
                ? error(code, fallbackKey) : new McpToolError(code, message);
    }

    private McpToolError error(String code, String key, Object... args) {
        return new McpToolError(code,
                messageSource.getMessage(key, args, LocaleContextHolder.getLocale()));
    }

    private static String quotaKey(QuotaExceededException ex) {
        return switch (ex.quotaType()) {
            case DATASOURCE -> "error.quota_exceeded_datasources";
            case USER -> "error.quota_exceeded_users";
            case QUERIES_PER_DAY -> "error.quota_exceeded_queries_per_day";
        };
    }

    // The driver's own message names hosts and users, so only the classified reason is shown.
    private static String connectionKey(DatasourceConnectionTestException ex) {
        return ex.reason() == ConnectionFailureReason.UNKNOWN
                ? "error.datasource_connection_test_failed"
                : "error.datasource_connection_test_failed." + ex.reason().name().toLowerCase(Locale.ROOT);
    }
}
