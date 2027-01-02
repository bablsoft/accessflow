package com.bablsoft.accessflow.core.api;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface DatasourceAdminService {

    /**
     * The organization's datasources. {@code datasourceIds}, when not {@code null}, keeps only
     * those; an empty set lists none. Network zones narrow it (#1541), so the page and its counts
     * come from the query itself. {@code q} keeps only the datasources whose name contains it,
     * under the {@link TextSearch} rule. Without a sort the order is newest first, then by id.
     */
    PageResponse<DatasourceView> listForAdmin(UUID organizationId, Set<UUID> datasourceIds, String q,
                                              PageRequest pageRequest);

    /** {@link #listForAdmin(UUID, Set, String, PageRequest)} without a text filter. */
    PageResponse<DatasourceView> listForAdmin(UUID organizationId, Set<UUID> datasourceIds, PageRequest pageRequest);

    /** The datasources {@code userId} may see, narrowed, filtered and ordered like the admin list. */
    PageResponse<DatasourceView> listForUser(UUID organizationId, UUID userId, Set<UUID> datasourceIds, String q,
                                             PageRequest pageRequest);

    /** {@link #listForUser(UUID, UUID, Set, String, PageRequest)} without a text filter. */
    PageResponse<DatasourceView> listForUser(UUID organizationId, UUID userId, Set<UUID> datasourceIds,
                                             PageRequest pageRequest);

    DatasourceView getForAdmin(UUID id, UUID organizationId);

    DatasourceView getForUser(UUID id, UUID organizationId, UUID userId);

    /**
     * The same visibility predicate {@link #getForUser} enforces, as a question rather than an
     * exception (AF-859). The access explainer has to report "not visible to this user" as one step
     * of a trace, and catching {@code DatasourceNotFoundException} from a transactional method marks
     * the caller's transaction rollback-only even when the exception is handled.
     */
    boolean isVisibleToUser(UUID id, UUID organizationId, UUID userId);

    DatasourceView create(CreateDatasourceCommand command);

    DatasourceView update(UUID id, UUID organizationId, UpdateDatasourceCommand command);

    void deactivate(UUID id, UUID organizationId);

    ConnectionTestResult test(UUID id, UUID organizationId);

    /**
     * Tests connectivity to a candidate read-replica using the supplied {@code command} values. The
     * datasource id is used to resolve the same JDBC driver as the primary (replicas share the
     * driver class). When {@code command.password()} is {@code null}, the persisted replica
     * password is used; if neither is available, a {@link DatasourceConnectionTestException} is
     * thrown.
     */
    ConnectionTestResult testReplica(UUID id, UUID organizationId, TestReplicaCommand command);

    /**
     * Introspects the datasource as the caller may see it (#936): an admin gets every table; any
     * other caller needs an effective permission and gets only the tables its allow-list covers,
     * without its denied columns or foreign keys that would name either.
     *
     * @throws DatasourceNotFoundException when the caller cannot see the datasource or holds no
     *         effective permission on it
     */
    DatabaseSchemaView introspectSchema(UUID id, UUID organizationId, UUID userId, boolean isAdmin);

    /** Unfiltered introspection for system-actor paths — never exposed to a user as-is. */
    DatabaseSchemaView introspectSchemaForSystem(UUID id, UUID organizationId);

    List<DatasourcePermissionView> listPermissions(UUID datasourceId, UUID organizationId);

    DatasourcePermissionView grantPermission(UUID datasourceId, UUID organizationId,
                                             UUID grantedByUserId, CreatePermissionCommand command);

    void revokePermission(UUID datasourceId, UUID organizationId, UUID permissionId);

    /**
     * Like {@link #revokePermission}, for a caller whose own transaction must survive a permission
     * that is already gone: it answers {@code false} instead of throwing, because an exception that
     * leaves this method marks the caller's transaction rollback-only even when it is caught.
     */
    boolean revokePermissionIfPresent(UUID datasourceId, UUID organizationId, UUID permissionId);

    List<DatasourceGroupPermissionView> listGroupPermissions(UUID datasourceId, UUID organizationId);

    DatasourceGroupPermissionView grantGroupPermission(UUID datasourceId, UUID organizationId,
                                                       UUID grantedByUserId,
                                                       CreateDatasourceGroupPermissionCommand command);

    void revokeGroupPermission(UUID datasourceId, UUID organizationId, UUID permissionId);
}
