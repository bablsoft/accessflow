package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Filter parameters for {@link QueryRequestLookupService#findForOrganization}. All fields are
 * optional except {@code organizationId}; non-null fields are AND-combined.
 * {@code applicationName} (#938) is an exact match on the recorded calling application.
 * {@code datasourceIds} (#1423), when not {@code null}, keeps only queries against those
 * datasources; an empty set matches nothing. Network zones narrow it, so a hidden datasource never
 * contributes to a page or a count.
 * {@code excludeOccurrences} (#1836) leaves out the runs of recurring series, which would otherwise bury a
 * submitter's other queries; the series itself stays.
 * {@code search} (#1477) keeps the rows whose id starts with the text or whose SQL contains it, under the
 * {@link TextSearch} rule. {@code sqlSearchSubmitterId} limits the SQL match, and only that, to the queries
 * of one submitter; {@code null} lets it search every row. A caller who may list queries but not open them
 * must set it to themselves, or the search tells them what SQL they cannot read contains.
 */
public record QueryListFilter(
        UUID organizationId,
        UUID submittedByUserId,
        UUID datasourceId,
        QueryStatus status,
        QueryType queryType,
        Instant from,
        Instant to,
        String applicationName,
        Set<UUID> datasourceIds,
        boolean excludeOccurrences,
        String search,
        UUID sqlSearchSubmitterId) {

    public QueryListFilter {
        datasourceIds = datasourceIds == null ? null : Set.copyOf(datasourceIds);
    }

    /** Constructor without the #1477 text search. */
    public QueryListFilter(UUID organizationId, UUID submittedByUserId, UUID datasourceId,
                           QueryStatus status, QueryType queryType, Instant from, Instant to,
                           String applicationName, Set<UUID> datasourceIds, boolean excludeOccurrences) {
        this(organizationId, submittedByUserId, datasourceId, status, queryType, from, to, applicationName,
                datasourceIds, excludeOccurrences, null, null);
    }

    /** Constructor without the #1423 datasource restriction; keeps the runs of recurring series. */
    public QueryListFilter(UUID organizationId, UUID submittedByUserId, UUID datasourceId,
                           QueryStatus status, QueryType queryType, Instant from, Instant to,
                           String applicationName) {
        this(organizationId, submittedByUserId, datasourceId, status, queryType, from, to, applicationName, null,
                false);
    }

    /** Backward-compatible constructor without the #938 application filter. */
    public QueryListFilter(UUID organizationId, UUID submittedByUserId, UUID datasourceId,
                           QueryStatus status, QueryType queryType, Instant from, Instant to) {
        this(organizationId, submittedByUserId, datasourceId, status, queryType, from, to, null, null, false);
    }

    /** This filter, further restricted to the given datasources. */
    public QueryListFilter restrictedTo(Set<UUID> allowed) {
        Set<UUID> narrowed;
        if (datasourceIds == null) {
            narrowed = allowed;
        } else {
            narrowed = new HashSet<>(datasourceIds);
            narrowed.retainAll(allowed);
        }
        return new QueryListFilter(organizationId, submittedByUserId, datasourceId, status, queryType, from, to,
                applicationName, narrowed, excludeOccurrences, search, sqlSearchSubmitterId);
    }
}
