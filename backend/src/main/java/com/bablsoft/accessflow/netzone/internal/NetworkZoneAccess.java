package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.access.api.AccessRequestLookupService;
import com.bablsoft.accessflow.access.api.AccessRequestNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceScope;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.lifecycle.api.DeletionRequestNotFoundException;
import com.bablsoft.accessflow.lifecycle.api.ErasureRequestZoneLookupService;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyNotFoundException;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.netzone.api.NetworkZoneEnvironmentNotReachableException;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemView;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupNotFoundException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.schemachange.api.SchemaChangeEnvironmentNotFoundException;
import com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionNotFoundException;
import com.bablsoft.accessflow.schemachange.api.SchemaChangeZoneLookupService;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftFindingNotFoundException;
import com.bablsoft.accessflow.workflow.api.BreakGlassAdminService;
import com.bablsoft.accessflow.workflow.api.BreakGlassEventNotFoundException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Resolves references to the datasources they touch and decides them against the caller's zone.
 * Lookups are cached on the request, so a page of results touching the same datasources costs one
 * read per datasource. Each service is looked up on first use and kept, so the guard never forces
 * the services it reads to be created before they are proxied, and never pays for a bean-factory
 * lookup again. A reference that cannot be resolved, or that resolves to another
 * organization, is denied.
 */
@Component
class NetworkZoneAccess {

    private static final String CACHE_ATTRIBUTE = NetworkZoneAccess.class.getName() + ".cache";

    private final Lazy<DatasourceLookupService> datasources;
    private final Lazy<QueryRequestLookupService> queries;
    private final Lazy<RequestGroupService> groups;
    private final Lazy<RetentionPolicyService> retentionPolicies;
    private final Lazy<ErasureRequestZoneLookupService> erasureRequests;
    private final Lazy<AccessRequestLookupService> accessRequests;
    private final Lazy<BreakGlassAdminService> breakGlassEvents;
    private final Lazy<SchemaChangeZoneLookupService> schemaChanges;

    NetworkZoneAccess(ObjectProvider<DatasourceLookupService> datasources,
                      ObjectProvider<QueryRequestLookupService> queries,
                      ObjectProvider<RequestGroupService> groups,
                      ObjectProvider<RetentionPolicyService> retentionPolicies,
                      ObjectProvider<ErasureRequestZoneLookupService> erasureRequests,
                      ObjectProvider<AccessRequestLookupService> accessRequests,
                      ObjectProvider<BreakGlassAdminService> breakGlassEvents,
                      ObjectProvider<SchemaChangeZoneLookupService> schemaChanges) {
        this.datasources = new Lazy<>(datasources);
        this.queries = new Lazy<>(queries);
        this.groups = new Lazy<>(groups);
        this.retentionPolicies = new Lazy<>(retentionPolicies);
        this.erasureRequests = new Lazy<>(erasureRequests);
        this.accessRequests = new Lazy<>(accessRequests);
        this.breakGlassEvents = new Lazy<>(breakGlassEvents);
        this.schemaChanges = new Lazy<>(schemaChanges);
    }

    /** Why a set of references is out of zone, or {@code null} when every one is reachable. */
    Denial firstDenial(ActiveZone zone, References references) {
        var decision = zone.decision();
        if (references.unsetEnvironment() && !decision.allows(null)) {
            return Denial.environment(NetworkZoneDecision.UNSET);
        }
        for (var environment : references.environments()) {
            if (!decision.allows(environment)) {
                return Denial.environment(environment.name());
            }
        }
        for (var ref : references.refs()) {
            var touched = resolve(zone, ref);
            if (touched.isEmpty() || !touched.get().stream().allMatch(id -> allowsDatasource(zone, id))) {
                return new Denial(ref.kind(), ref.id(), null);
            }
        }
        return null;
    }

    boolean allows(ActiveZone zone, References references) {
        return firstDenial(zone, references) == null;
    }

    /** Every datasource of the caller's organization that the zone reaches. */
    Set<UUID> reachableDatasourceIds(ActiveZone zone) {
        var cache = cache(zone);
        if (cache.reachable == null) {
            var scopes = GuardBypass.call(() -> datasources.get().findScopesByOrganization(zone.organizationId()));
            scopes.forEach(scope -> cache.scopes.put(scope.id(), Optional.of(scope)));
            cache.organizationSize = scopes.size();
            cache.reachable = scopes.stream()
                    .filter(scope -> zone.decision().allows(scope.environment()))
                    .map(DatasourceScope::id)
                    .collect(Collectors.toUnmodifiableSet());
        }
        return cache.reachable;
    }

    /** Whether the zone reaches every datasource of the caller's organization. */
    boolean reachesWholeOrganization(ActiveZone zone) {
        var reachable = reachableDatasourceIds(zone);
        return cache(zone).organizationSize == reachable.size();
    }

    boolean allowsDatasource(ActiveZone zone, UUID datasourceId) {
        var scope = cache(zone).scopes.computeIfAbsent(datasourceId,
                id -> GuardBypass.call(() -> datasources.get().findScope(id)));
        return scope.filter(s -> Objects.equals(s.organizationId(), zone.organizationId()))
                .map(s -> zone.decision().allows(s.environment()))
                .orElse(false);
    }

    private Optional<Set<UUID>> resolve(ActiveZone zone, References.Ref ref) {
        if (ref.kind() == ReferenceKind.DATASOURCE) {
            return Optional.of(Set.of(ref.id()));
        }
        return cache(zone).resolved.computeIfAbsent(ref, r -> GuardBypass.call(() -> lookup(zone, r)));
    }

    private Optional<Set<UUID>> lookup(ActiveZone zone, References.Ref ref) {
        var organizationId = zone.organizationId();
        try {
            return switch (ref.kind()) {
                case DATASOURCE -> Optional.of(Set.of(ref.id()));
                case QUERY_REQUEST -> queries.get().findById(ref.id())
                        .map(q -> Set.of(q.datasourceId()));
                case REQUEST_GROUP -> Optional.of(groups.get()
                        .get(ref.id(), organizationId, zone.userId(), true).items().stream()
                        .map(RequestGroupItemView::datasourceId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toUnmodifiableSet()));
                case RETENTION_POLICY -> Optional.of(Set.of(
                        retentionPolicies.get().get(ref.id(), organizationId).datasourceId()));
                // Whoever submitted it: a reviewer's decision is placed like the requester's own read.
                case ERASURE_REQUEST -> erasureRequests.get().findDatasourceId(ref.id(), organizationId)
                        .map(Set::of);
                case ACCESS_REQUEST -> accessRequests.get().findById(ref.id())
                        .filter(a -> Objects.equals(a.organizationId(), organizationId))
                        .map(a -> a.datasourceId() == null ? Set.<UUID>of() : Set.of(a.datasourceId()));
                case BREAK_GLASS_EVENT -> {
                    // API and deployment break-glass rows touch no datasource.
                    var event = breakGlassEvents.get().get(organizationId, ref.id());
                    yield Optional.of(event.datasourceId() == null ? Set.<UUID>of() : Set.of(event.datasourceId()));
                }
                // An environment that binds no datasource touches none; the service answers for it.
                case DEPLOYMENT_ENVIRONMENT -> schemaChanges.get()
                        .findEnvironmentDatasources(organizationId, ref.id());
                case SCHEMA_DRIFT_FINDING -> schemaChanges.get()
                        .findDriftFindingDatasources(organizationId, ref.id());
                case SCHEMA_CHANGE_PROMOTION -> schemaChanges.get()
                        .findPromotionDatasources(organizationId, ref.id());
            };
        } catch (RequestGroupNotFoundException | RetentionPolicyNotFoundException
                 | BreakGlassEventNotFoundException ex) {
            return Optional.empty();
        }
    }

    private static Cache cache(ActiveZone zone) {
        return (Cache) zone.scratch().computeIfAbsent(CACHE_ATTRIBUTE, key -> new Cache());
    }

    private static final class Cache {
        private final Map<UUID, Optional<DatasourceScope>> scopes = new HashMap<>();
        private final Map<References.Ref, Optional<Set<UUID>>> resolved = new HashMap<>();
        private Set<UUID> reachable;
        private int organizationSize;
    }

    /** The reference that put a call out of zone, and the not-found error that hides it. */
    record Denial(ReferenceKind kind, UUID id, String environment) {

        static Denial environment(String environment) {
            return new Denial(null, null, environment);
        }

        RuntimeException toException() {
            if (kind == null) {
                return new NetworkZoneEnvironmentNotReachableException(environment);
            }
            return switch (kind) {
                case DATASOURCE -> new DatasourceNotFoundException(id);
                case QUERY_REQUEST -> new QueryRequestNotFoundException(id);
                case REQUEST_GROUP -> new RequestGroupNotFoundException(id);
                case RETENTION_POLICY -> new RetentionPolicyNotFoundException(id);
                case ERASURE_REQUEST -> new DeletionRequestNotFoundException(id);
                case ACCESS_REQUEST -> new AccessRequestNotFoundException(id);
                case BREAK_GLASS_EVENT -> new BreakGlassEventNotFoundException(id);
                case DEPLOYMENT_ENVIRONMENT -> new SchemaChangeEnvironmentNotFoundException(id);
                case SCHEMA_DRIFT_FINDING -> new SchemaDriftFindingNotFoundException(id);
                case SCHEMA_CHANGE_PROMOTION -> new SchemaChangePromotionNotFoundException(id);
            };
        }
    }

    /** A bean resolved from its provider on first use and kept. */
    static final class Lazy<T> {

        private final ObjectProvider<T> provider;
        private final AtomicReference<T> resolved = new AtomicReference<>();

        Lazy(ObjectProvider<T> provider) {
            this.provider = provider;
        }

        T get() {
            var current = resolved.get();
            if (current == null) {
                current = provider.getObject();
                resolved.compareAndSet(null, current);
            }
            return current;
        }
    }
}
