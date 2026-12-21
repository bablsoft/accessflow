package com.bablsoft.accessflow.workflow.api;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Filter for {@link BreakGlassAdminService#list}. All fields optional; null means "no filter on
 * this field". {@code from}/{@code to} bound {@code created_at}. {@code datasourceIds} (#1541),
 * when not {@code null}, keeps events without a datasource (API and deployment break-glass) and
 * events against one of those datasources; an empty set keeps only the former. Network zones
 * narrow it, so a hidden datasource never contributes to a page or a count.
 */
public record BreakGlassEventFilter(
        BreakGlassStatus status,
        UUID datasourceId,
        UUID submittedByUserId,
        Instant from,
        Instant to,
        Set<UUID> datasourceIds) {

    public BreakGlassEventFilter {
        datasourceIds = datasourceIds == null ? null : Set.copyOf(datasourceIds);
    }

    /** Constructor without the #1541 datasource restriction. */
    public BreakGlassEventFilter(BreakGlassStatus status, UUID datasourceId, UUID submittedByUserId,
                                 Instant from, Instant to) {
        this(status, datasourceId, submittedByUserId, from, to, null);
    }

    public static BreakGlassEventFilter empty() {
        return new BreakGlassEventFilter(null, null, null, null, null, null);
    }

    /** This filter, further restricted to the given datasources. */
    public BreakGlassEventFilter restrictedTo(Set<UUID> allowed) {
        Set<UUID> narrowed;
        if (datasourceIds == null) {
            narrowed = allowed;
        } else {
            narrowed = new HashSet<>(datasourceIds);
            narrowed.retainAll(allowed);
        }
        return new BreakGlassEventFilter(status, datasourceId, submittedByUserId, from, to, narrowed);
    }
}
