package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.PendingReviewView;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryListItemView;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Enforces the caller's network zone at the three core lookups every datasource-scoped request goes
 * through: datasource reads and admin actions ({@link DatasourceAdminService}), the effective
 * permission check that gates submission ({@link DatasourceUserPermissionLookupService}), and query
 * request reads that back detail, results, review and the query lists
 * ({@link QueryRequestLookupService}). A datasource outside the zone looks exactly like one that
 * does not exist (404), and an unknown datasource is denied.
 */
@Component
class NetworkZoneGuard implements MethodInterceptor {

    private static final ThreadLocal<Boolean> INTERNAL_LOOKUP = ThreadLocal.withInitial(() -> false);
    private static final String ENVIRONMENTS_ATTRIBUTE = NetworkZoneGuard.class.getName() + ".environments";
    private static final String RELOADED_ATTRIBUTE = NetworkZoneGuard.class.getName() + ".reloaded";
    private static final int LOOKUP_PAGE_SIZE = 100;

    private final NetworkZoneRequestContext context;
    private final ObjectProvider<DatasourceAdminService> datasourceAdminService;

    NetworkZoneGuard(NetworkZoneRequestContext context,
                     ObjectProvider<DatasourceAdminService> datasourceAdminService) {
        this.context = context;
        this.datasourceAdminService = datasourceAdminService;
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        if (Boolean.TRUE.equals(INTERNAL_LOOKUP.get())) {
            return invocation.proceed();
        }
        var zone = context.current();
        if (zone.isEmpty()) {
            return invocation.proceed();
        }
        var target = invocation.getThis();
        if (target instanceof DatasourceAdminService) {
            return guardDatasourceAdmin(invocation, zone.get());
        }
        if (target instanceof DatasourceUserPermissionLookupService) {
            return guardPermissionLookup(invocation, zone.get());
        }
        if (target instanceof QueryRequestLookupService) {
            return guardQueryLookup(invocation, zone.get());
        }
        return invocation.proceed();
    }

    private Object guardDatasourceAdmin(MethodInvocation invocation, ActiveZone zone) throws Throwable {
        var args = invocation.getArguments();
        return switch (invocation.getMethod().getName()) {
            case "listForAdmin", "listForUser" -> filterPage((PageResponse<?>) invocation.proceed(),
                    v -> zone.decision().allows(((DatasourceView) v).environment()));
            case "getForAdmin", "getForUser" -> {
                var view = (DatasourceView) invocation.proceed();
                if (view != null && !zone.decision().allows(view.environment())) {
                    throw new DatasourceNotFoundException(view.id());
                }
                yield view;
            }
            case "isVisibleToUser" -> permits(zone, (UUID) args[0]) && (boolean) invocation.proceed();
            case "create" -> invocation.proceed();
            default -> {
                if (args.length > 0 && args[0] instanceof UUID datasourceId && !permits(zone, datasourceId)) {
                    throw new DatasourceNotFoundException(datasourceId);
                }
                yield invocation.proceed();
            }
        };
    }

    private Object guardPermissionLookup(MethodInvocation invocation, ActiveZone zone) throws Throwable {
        var args = invocation.getArguments();
        return switch (invocation.getMethod().getName()) {
            case "findFor" -> permits(zone, (UUID) args[1])
                    ? invocation.proceed() : emptyLike(invocation);
            case "findBreakGlassEligible" -> filterList((List<?>) invocation.proceed(),
                    v -> permits(zone, ((DatasourceUserPermissionView) v).datasourceId()));
            default -> invocation.proceed();
        };
    }

    private Object guardQueryLookup(MethodInvocation invocation, ActiveZone zone) throws Throwable {
        return switch (invocation.getMethod().getName()) {
            case "findById", "findPendingReview", "findDetailById" ->
                    ((Optional<?>) invocation.proceed()).filter(v -> permits(zone, datasourceIdOf(v)));
            case "findPendingForReviewer", "findForOrganization" ->
                    filterPage((PageResponse<?>) invocation.proceed(), v -> permits(zone, datasourceIdOf(v)));
            case "streamForOrganization" -> {
                var args = invocation.getArguments();
                @SuppressWarnings("unchecked")
                var consumer = (Consumer<QueryListItemView>) args[2];
                args[2] = (Consumer<QueryListItemView>) item -> {
                    if (permits(zone, item.datasourceId())) {
                        consumer.accept(item);
                    }
                };
                ((ProxyMethodInvocation) invocation).setArguments(args);
                yield invocation.proceed();
            }
            default -> invocation.proceed();
        };
    }

    private static Object emptyLike(MethodInvocation invocation) {
        return List.class.isAssignableFrom(invocation.getMethod().getReturnType())
                ? List.of() : Optional.empty();
    }

    private static UUID datasourceIdOf(Object value) {
        return switch (value) {
            case QueryRequestSnapshot s -> s.datasourceId();
            case PendingReviewView p -> p.datasourceId();
            case QueryDetailView d -> d.datasourceId();
            case QueryListItemView q -> q.datasourceId();
            case null, default -> null;
        };
    }

    private static <T> PageResponse<T> filterPage(PageResponse<T> page, Predicate<Object> allowed) {
        if (page == null) {
            return null;
        }
        var kept = page.content().stream().filter(allowed).toList();
        long removed = page.content().size() - kept.size();
        return new PageResponse<>(kept, page.page(), page.size(),
                Math.max(0, page.totalElements() - removed), page.totalPages());
    }

    private static List<?> filterList(List<?> list, Predicate<Object> allowed) {
        return list == null ? null : list.stream().filter(allowed).toList();
    }

    /** Whether the datasource's environment is reachable from the zone; unknown ids are denied. */
    boolean permits(ActiveZone zone, UUID datasourceId) {
        if (datasourceId == null) {
            return false;
        }
        var environments = environments(zone, false);
        if (!environments.containsKey(datasourceId)) {
            environments = environments(zone, true);
        }
        return environments.containsKey(datasourceId)
                && zone.decision().allows(environments.get(datasourceId));
    }

    @SuppressWarnings("unchecked")
    private Map<UUID, DatasourceEnvironment> environments(ActiveZone zone, boolean reload) {
        var request = zone.request();
        var cached = (Map<UUID, DatasourceEnvironment>) request.getAttribute(ENVIRONMENTS_ATTRIBUTE);
        if (cached != null && (!reload || request.getAttribute(RELOADED_ATTRIBUTE) != null)) {
            return cached;
        }
        var loaded = loadEnvironments(zone.organizationId());
        request.setAttribute(ENVIRONMENTS_ATTRIBUTE, loaded);
        if (cached != null) {
            request.setAttribute(RELOADED_ATTRIBUTE, Boolean.TRUE);
        }
        return loaded;
    }

    private Map<UUID, DatasourceEnvironment> loadEnvironments(UUID organizationId) {
        var result = new HashMap<UUID, DatasourceEnvironment>();
        if (organizationId == null) {
            return result;
        }
        var service = datasourceAdminService.getObject();
        INTERNAL_LOOKUP.set(true);
        try {
            int page = 0;
            PageResponse<DatasourceView> response;
            do {
                response = service.listForAdmin(organizationId, PageRequest.of(page, LOOKUP_PAGE_SIZE));
                response.content().forEach(v -> result.put(v.id(), v.environment()));
                page++;
            } while (page < response.totalPages());
        } finally {
            INTERNAL_LOOKUP.remove();
        }
        return result;
    }
}
