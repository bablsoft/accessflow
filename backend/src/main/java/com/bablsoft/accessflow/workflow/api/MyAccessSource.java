package com.bablsoft.accessflow.workflow.api;

import com.bablsoft.accessflow.core.api.DatasourcePermissionSourceKind;

import java.time.Instant;
import java.util.UUID;

/**
 * One unexpired grant of the reader on a datasource, with its own capabilities (#1448). It carries no
 * grant id: entries refer to a source by its position in {@link MyDatasourceAccess#sources()}.
 *
 * @param groupName       the granting group, {@code null} for a direct grant
 * @param expiresAt       {@code null} when this grant never expires
 * @param accessRequestId the approved access request a direct grant came from, otherwise {@code null}
 */
public record MyAccessSource(DatasourcePermissionSourceKind kind, String groupName, boolean canRead,
                             boolean canWrite, boolean canDdl, boolean canBreakGlass,
                             Instant expiresAt, UUID accessRequestId) {
}
