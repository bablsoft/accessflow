package com.bablsoft.accessflow.requestgroups.api;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Narrowing of the group list. {@code submittedByUserId} null = whole org (admins only); everyone
 * else sets it to their own id. {@code status} null = any status. {@code datasourceIds} null = no
 * restriction; otherwise only groups whose every query member targets one of them are listed.
 */
public record RequestGroupListFilter(
        UUID organizationId,
        UUID submittedByUserId,
        RequestGroupStatus status,
        Set<UUID> datasourceIds) {

    public RequestGroupListFilter {
        datasourceIds = datasourceIds == null ? null : Set.copyOf(datasourceIds);
    }

    public RequestGroupListFilter(UUID organizationId, UUID submittedByUserId, RequestGroupStatus status) {
        this(organizationId, submittedByUserId, status, null);
    }

    /** This filter, further restricted to the given datasources. */
    public RequestGroupListFilter restrictedTo(Set<UUID> allowed) {
        Set<UUID> narrowed;
        if (datasourceIds == null) {
            narrowed = allowed;
        } else {
            narrowed = new HashSet<>(datasourceIds);
            narrowed.retainAll(allowed);
        }
        return new RequestGroupListFilter(organizationId, submittedByUserId, status, narrowed);
    }
}
