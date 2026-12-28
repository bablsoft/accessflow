package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.workflow.api.StatementCapability;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The per-user datasource permission gate shared by query submission and the per-occurrence
 * fail-closed recheck of recurring series (#627): an active (unexpired) permission row must exist,
 * grant the capability matching the query type, cover every referenced table with its
 * schema/table allow-list, and the query must reference no column on its deny list (#935).
 * Extracted verbatim from {@code DefaultQuerySubmissionService} so the recurring path re-evaluates
 * the exact same rules with current permission state.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class DatasourcePermissionVerifier {

    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final MessageSource messageSource;
    private final Clock clock;

    /**
     * @throws DatasourceAccessDeniedException when the user has no active permission on the
     *         datasource, the permission is expired, lacks the capability for {@code queryType}, any
     *         referenced table falls outside the allow-list or is denied, any referenced column is
     *         denied, or the query has a denied shape.
     */
    void verify(UUID userId, UUID datasourceId, QueryType queryType, SqlParseResult parsed) {
        var request = new Request(userId, datasourceId, queryType, parsed);
        var permission = permissionLookupService.findFor(userId, datasourceId).orElse(null);
        if (permission == null) {
            throw denied(request, null, DatasourceAccessDenialReason.NO_ACTIVE_GRANT,
                    msg("error.permission.no_active_grant"), List.of());
        }
        if (permission.expiresAt() != null && permission.expiresAt().isBefore(clock.instant())) {
            throw denied(request, permission, DatasourceAccessDenialReason.GRANT_EXPIRED,
                    msg("error.permission.grant_expired"), List.of());
        }
        if (!DatasourcePermissionChecker.hasCapability(permission, queryType)) {
            throw denied(request, permission, DatasourceAccessDenialReason.MISSING_CAPABILITY,
                    msg("error.permission.capability_missing", requiredCapability(queryType).name()),
                    List.of());
        }
        verifyAllowedTables(request, permission);
        verifyDeniedTables(request, permission);
        verifyDeniedColumns(request, permission);
        verifyDeniedShapes(request, permission);
    }

    private void verifyAllowedTables(Request request, DatasourceUserPermissionView permission) {
        var rejected = DatasourcePermissionChecker.rejectedTables(permission,
                request.parsed().referencedTables());
        if (!rejected.isEmpty()) {
            log.warn("Allow-list rejection on datasource {} for user {}: tables {} not allowed",
                    request.datasourceId(), permission.userId(), rejected);
            throw denied(request, permission, DatasourceAccessDenialReason.TABLE_NOT_ALLOWED,
                    msg("error.permission.table_not_allowed", String.join(", ", rejected)), rejected);
        }
    }

    private void verifyDeniedTables(Request request, DatasourceUserPermissionView permission) {
        var rejected = DatasourcePermissionChecker.deniedTables(permission,
                request.parsed().referencedTables());
        if (!rejected.isEmpty()) {
            log.warn("Table deny rejection on datasource {} for user {}: tables {} denied",
                    request.datasourceId(), permission.userId(), rejected);
            throw denied(request, permission, DatasourceAccessDenialReason.TABLE_DENIED,
                    msg("error.permission.table_denied", String.join(", ", rejected)), rejected);
        }
    }

    private void verifyDeniedColumns(Request request, DatasourceUserPermissionView permission) {
        var rejected = DatasourcePermissionChecker.rejectedColumns(permission, request.parsed());
        if (!rejected.isEmpty()) {
            log.warn("Column deny rejection on datasource {} for user {}: columns {} denied",
                    request.datasourceId(), permission.userId(), rejected);
            throw denied(request, permission, DatasourceAccessDenialReason.COLUMN_DENIED,
                    msg("error.permission.column_not_allowed", String.join(", ", rejected)), rejected);
        }
    }

    private void verifyDeniedShapes(Request request, DatasourceUserPermissionView permission) {
        var rejected = DatasourcePermissionChecker.rejectedShapes(permission, request.parsed());
        if (!rejected.isEmpty()) {
            log.warn("Query shape rejection on datasource {} for user {}: shapes {} denied",
                    request.datasourceId(), permission.userId(), rejected);
            var names = DatasourcePermissionChecker.shapeNames(rejected);
            throw denied(request, permission, DatasourceAccessDenialReason.SHAPE_DENIED,
                    msg("error.permission.shape_denied", String.join(", ", names)), names);
        }
    }

    private DatasourceAccessDeniedException denied(Request request,
                                                   DatasourceUserPermissionView permission,
                                                   DatasourceAccessDenialReason reason,
                                                   String message, Collection<String> objects) {
        return new DatasourceAccessDeniedException(message, reason, request.datasourceId(),
                requiredCapability(request.queryType()), objects, isRequestable(request, permission));
    }

    /**
     * Whether an approved JIT request could cure the refusal. Approval fails over a standing direct
     * grant, and it carries the replaced direct row's denials over to the new one (see
     * {@code AccessGrantMaterializer}), so a statement any deny-list reaches would be refused again.
     */
    private boolean isRequestable(Request request, DatasourceUserPermissionView permission) {
        if (request.queryType() == QueryType.OTHER || hitsDenyList(permission, request.parsed())) {
            return false;
        }
        // Includes an expired row, which the effective permission leaves out.
        var direct = permissionLookupService.findDirectFor(request.userId(), request.datasourceId())
                .orElse(null);
        return direct == null
                || (direct.expiresAt() != null && !hitsDenyList(direct, request.parsed()));
    }

    private static boolean hitsDenyList(DatasourceUserPermissionView permission,
                                        SqlParseResult parsed) {
        return permission != null
                && !(DatasourcePermissionChecker.deniedTables(permission, parsed.referencedTables()).isEmpty()
                && DatasourcePermissionChecker.rejectedColumns(permission, parsed).isEmpty()
                && DatasourcePermissionChecker.rejectedShapes(permission, parsed).isEmpty());
    }

    /**
     * The capability {@link DatasourcePermissionChecker#hasCapability} asks for. No capability covers
     * {@code OTHER}, which submission refuses as unsupported before it gets here; it reads as a write.
     */
    private static StatementCapability requiredCapability(QueryType queryType) {
        return switch (queryType) {
            case SELECT -> StatementCapability.READ;
            case INSERT, UPDATE, DELETE, OTHER -> StatementCapability.WRITE;
            case DDL -> StatementCapability.DDL;
        };
    }

    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, args, LocaleContextHolder.getLocale());
    }

    private record Request(UUID userId, UUID datasourceId, QueryType queryType,
                           SqlParseResult parsed) {
    }
}
