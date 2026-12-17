package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRules.Rule;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Enforces the caller's network zone on every method of the services in {@link NetworkZoneRules}.
 * Arguments are checked before the call: a datasource, query, request group, retention policy,
 * erasure request or access request outside the zone answers exactly like one that does not exist
 * (empty, {@code false}, or the owning module's not-found error), and creating or moving a
 * datasource into an unreachable environment is refused. Results are filtered after the call; a
 * filtered page is rebuilt from the full result so its counts never reveal what was removed.
 */
@Component
class NetworkZoneGuard implements MethodInterceptor {

    static final int REFETCH_PAGE_SIZE = 100;
    static final int REFETCH_MAX_PAGES = 50;

    private final NetworkZoneRequestContext context;
    private final NetworkZoneAccess access;
    private final ObjectProvider<QueryRequestLookupService> queryLookup;
    private final Map<Method, GuardedMethod> methods = new ConcurrentHashMap<>();

    NetworkZoneGuard(NetworkZoneRequestContext context, NetworkZoneAccess access,
                     ObjectProvider<QueryRequestLookupService> queryLookup) {
        this.context = context;
        this.access = access;
        this.queryLookup = queryLookup;
    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        if (GuardBypass.active()) {
            return invocation.proceed();
        }
        var zone = context.current();
        if (zone.isEmpty()) {
            return invocation.proceed();
        }
        var guarded = methods.computeIfAbsent(invocation.getMethod(),
                m -> GuardedMethod.of(m, invocation.getThis()));
        return switch (guarded.rule()) {
            case EXEMPT -> invocation.proceed();
            case CHECKED -> checked(invocation, guarded, zone.get());
            case QUERY_LIST_FILTER -> queryListFilter(invocation, zone.get());
            case PENDING_FOR_REVIEWER -> pendingForReviewer(invocation, zone.get());
        };
    }

    private Object checked(MethodInvocation invocation, GuardedMethod guarded, ActiveZone zone) throws Throwable {
        var references = new References();
        var parameters = guarded.declared().getParameters();
        var args = invocation.getArguments();
        for (int i = 0; i < args.length; i++) {
            ReferenceCollector.collectArgument(parameters[i].getName(), args[i],
                    NetworkZoneRules.parameterNames(guarded.type()),
                    NetworkZoneRules.componentNames(guarded.type()), references);
        }
        var denial = access.firstDenial(zone, references);
        if (denial != null) {
            return denied(guarded.declared().getReturnType(), denial);
        }
        // A clone taken before proceeding still sits at this interceptor, so a page re-read
        // through it passes the rest of the chain (transactions included).
        var template = PageResponse.class.isAssignableFrom(guarded.declared().getReturnType())
                && invocation instanceof ProxyMethodInvocation proxyInvocation
                ? proxyInvocation.invocableClone() : null;
        return filterResult(template, invocation.getArguments(), invocation.proceed(), zone);
    }

    private static Object denied(Class<?> returnType, NetworkZoneAccess.Denial denial) {
        if (returnType == Optional.class) {
            return Optional.empty();
        }
        if (returnType == boolean.class || returnType == Boolean.class) {
            return false;
        }
        throw denial.toException();
    }

    private Object filterResult(MethodInvocation template, Object[] args, Object result, ActiveZone zone)
            throws Throwable {
        return switch (result) {
            case null -> null;
            case Optional<?> optional -> optional.filter(v -> allows(zone, v));
            case PageResponse<?> page -> filterPage(template, args, page, zone);
            case List<?> list -> list.stream().filter(v -> allows(zone, v)).toList();
            case Set<?> set -> Set.copyOf(set.stream().filter(v -> allows(zone, v)).toList());
            case Collection<?> collection -> collection.stream().filter(v -> allows(zone, v)).toList();
            case Record record -> {
                var denial = access.firstDenial(zone, ReferenceCollector.collectResult(record));
                if (denial != null) {
                    throw denial.toException();
                }
                yield record;
            }
            default -> result;
        };
    }

    private boolean allows(ActiveZone zone, Object value) {
        return access.allows(zone, ReferenceCollector.collectResult(value));
    }

    /**
     * A page with nothing to remove is returned as it is. Otherwise the call is repeated over the
     * whole result, at most {@link #REFETCH_MAX_PAGES} pages of {@link #REFETCH_PAGE_SIZE}, and the
     * requested page is cut from what the zone may see, with totals that match it.
     */
    private PageResponse<?> filterPage(MethodInvocation template, Object[] args, PageResponse<?> page,
                                       ActiveZone zone) throws Throwable {
        var kept = page.content().stream().filter(v -> allows(zone, v)).toList();
        if (kept.size() == page.content().size() && page.totalPages() <= 1) {
            return page;
        }
        int pageIndex = indexOf(args, PageRequest.class);
        if (pageIndex < 0 || !(template instanceof ProxyMethodInvocation proxyInvocation)) {
            return new PageResponse<>(kept, page.page(), page.size(), kept.size(), kept.isEmpty() ? 0 : 1);
        }
        var requested = (PageRequest) args[pageIndex];
        var visible = new ArrayList<Object>();
        for (int p = 0; p < REFETCH_MAX_PAGES; p++) {
            var cloneArgs = args.clone();
            cloneArgs[pageIndex] = new PageRequest(p, REFETCH_PAGE_SIZE, requested.sort());
            var chunk = (PageResponse<?>) proxyInvocation.invocableClone(cloneArgs).proceed();
            chunk.content().stream().filter(v -> allows(zone, v)).forEach(visible::add);
            if (p + 1 >= chunk.totalPages()) {
                break;
            }
        }
        int from = Math.min(visible.size(), requested.page() * requested.size());
        int to = Math.min(visible.size(), from + requested.size());
        int totalPages = (visible.size() + requested.size() - 1) / requested.size();
        return new PageResponse<>(List.copyOf(visible.subList(from, to)), requested.page(), requested.size(),
                visible.size(), totalPages);
    }

    private Object queryListFilter(MethodInvocation invocation, ActiveZone zone) throws Throwable {
        var args = invocation.getArguments();
        int index = indexOf(args, QueryListFilter.class);
        if (index < 0 || !(invocation instanceof ProxyMethodInvocation proxyInvocation)) {
            throw new IllegalStateException("No query filter to restrict on " + invocation.getMethod());
        }
        args[index] = ((QueryListFilter) args[index]).restrictedTo(access.reachableDatasourceIds(zone));
        proxyInvocation.setArguments(args);
        return invocation.proceed();
    }

    /**
     * The reviewer queue is restricted in the query itself, so its paging and counts are exact.
     * The short overload is answered through the full one.
     */
    @SuppressWarnings("unchecked")
    private Object pendingForReviewer(MethodInvocation invocation, ActiveZone zone) throws Throwable {
        var args = invocation.getArguments();
        var reachable = access.reachableDatasourceIds(zone);
        if (args.length == 6) {
            return GuardBypass.call(() -> queryLookup.getObject().findPendingForReviewer(
                    (UUID) args[0], (UUID) args[1], (List<UUID>) args[2], (List<String>) args[3],
                    (Boolean) args[4], reachable, (PageRequest) args[5]));
        }
        var requested = (Set<UUID>) args[5];
        Set<UUID> restricted;
        if (requested == null) {
            restricted = reachable;
        } else {
            restricted = new HashSet<>(requested);
            restricted.retainAll(reachable);
        }
        args[5] = restricted;
        ((ProxyMethodInvocation) invocation).setArguments(args);
        return invocation.proceed();
    }

    private static int indexOf(Object[] args, Class<?> type) {
        for (int i = 0; i < args.length; i++) {
            if (type.isInstance(args[i])) {
                return i;
            }
        }
        return -1;
    }

    /** A proxied method, the guarded interface that declares it, and its rule. */
    record GuardedMethod(Class<?> type, Method declared, Rule rule) {

        static GuardedMethod of(Method method, Object target) {
            for (var type : NetworkZoneRules.guarded()) {
                if (target == null || !type.isInstance(target)) {
                    continue;
                }
                try {
                    var declared = type.getMethod(method.getName(), method.getParameterTypes());
                    var rule = NetworkZoneRules.rule(type, method.getName());
                    if (rule == null) {
                        throw new IllegalStateException("Network zone rule missing for " + declared);
                    }
                    return new GuardedMethod(type, declared, rule);
                } catch (NoSuchMethodException ex) {
                    // declared by another guarded interface of the same bean
                }
            }
            throw new IllegalStateException("Not a guarded method: " + method);
        }
    }
}
