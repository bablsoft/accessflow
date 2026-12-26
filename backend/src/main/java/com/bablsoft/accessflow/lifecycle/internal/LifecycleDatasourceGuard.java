package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.lifecycle.api.InvalidRetentionPolicyException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * A retention policy or an erasure request names its datasource by id, and that id comes from the
 * caller. Its masks, soft-delete rewrite and deletes are then applied to that datasource, so it
 * must be one of the caller's own organization: checked when the policy or request is written, and
 * again before anything is deleted, for a row written before the check existed.
 */
@Component
@RequiredArgsConstructor
class LifecycleDatasourceGuard {

    /**
     * The datasources the proxy runs over JDBC, where it rewrites the statement itself. An
     * allow-list: a new {@link DbType} is outside it until it is added here.
     */
    private static final Set<DbType> SQL_FAMILY = EnumSet.of(
            DbType.POSTGRESQL, DbType.MYSQL, DbType.MARIADB, DbType.ORACLE, DbType.MSSQL, DbType.CUSTOM);

    private final DatasourceLookupService datasourceLookupService;

    static boolean isSqlFamily(DbType dbType) {
        return dbType != null && SQL_FAMILY.contains(dbType);
    }

    /**
     * @throws DatasourceNotFoundException when the datasource does not exist or belongs to another
     *     organization — the same answer for both, so an id cannot be probed
     */
    void requireInOrganization(UUID datasourceId, UUID organizationId) {
        var owned = datasourceId != null && organizationId != null
                && datasourceLookupService.findById(datasourceId)
                        .filter(datasource -> organizationId.equals(datasource.organizationId()))
                        .isPresent();
        if (!owned) {
            throw new DatasourceNotFoundException(datasourceId);
        }
    }

    /**
     * Only the JDBC path turns a {@code DELETE} into a marker update. An engine plugin runs the
     * delete as it was written, so a soft-delete policy there would remove the rows it promises to
     * keep.
     *
     * @throws InvalidRetentionPolicyException when the datasource is not a SQL-family one; an
     *     unknown datasource is refused by {@link #requireInOrganization} before this is asked
     */
    void requireSoftDeleteSupported(UUID datasourceId) {
        var supported = datasourceLookupService.findById(datasourceId)
                .map(datasource -> isSqlFamily(datasource.dbType()))
                .orElse(false);
        if (!supported) {
            throw new InvalidRetentionPolicyException(
                    InvalidRetentionPolicyException.Reason.SOFT_DELETE_UNSUPPORTED_DATASOURCE);
        }
    }
}
