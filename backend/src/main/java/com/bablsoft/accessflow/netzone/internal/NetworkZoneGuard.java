package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneIncompleteScopeException;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRules.Rule;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftFindingListFilter;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftScanListFilter;
import com.bablsoft.accessflow.workflow.api.BreakGlassEventFilter;
import lombok.extern.slf4j.Slf4j;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Enforces the caller's network zone on every method of the services in {@link NetworkZoneRules}.
 * Arguments are checked before the call: a datasource, query, request group, retention policy,
 * erasure request or access request outside the zone answers exactly like one that does not exist
 * (empty, {@code false}, or the owning module's not-found error), and creating or moving a
 * datasource into an unreachable environment is refused. Results are filtered after the call; a
 * filtered page is rebuilt from the full result so its counts never reveal what was removed.
 */
@Component
@Slf4j
class NetworkZoneGuard implements MethodInterceptor {

    static final int REFETCH_PAGE_SIZE = 100;
    static final int REFETCH_MAX_PAGES = 50;
    private static final List<String> READ_PREFIXES = List.of("get", "find", "list", "is", "count", "stream",
            "preview", "introspect");
    private static final Method FULL_REVIEWER_QUEUE = fullReviewerQueue();
    private static final int REVIEWER_QUEUE_DATASOURCE_IDS = datasourceIdsIndex(FULL_REVIEWER_QUEUE);
    /** The filter types {@link Rule#LIST_FILTER} rewrites. */
    static final Set<Class<?>> LIST_FILTER_TYPES = Set.of(QueryListFilter.class, RequestGroupListFilter.class,
            BreakGlassEventFilter.class, SchemaDriftScanListFilter.class, SchemaDriftFindingListFilter.class);

    private final NetworkZoneRequestContext context;
    private final NetworkZoneAccess access;
    private final NetworkZoneAccess.Lazy<QueryRequestLookupService> queryLookup;
    private final TransactionTemplate readOnly;
    private final NetworkZoneDenialLog denialLog;
    private final Map<Method, GuardedMethod> methods = new ConcurrentHashMap<>();

    NetworkZoneGuard(NetworkZoneRequestContext context, NetworkZoneAccess access,
                     ObjectProvider<QueryRequestLookupService> queryLookup,
                     @Qualifier("transactionManager") PlatformTransactionManager transactionManager,
                     NetworkZoneDenialLog denialLog) {
        this.context = context;
        this.access = access;
        this.queryLookup = new NetworkZoneAccess.Lazy<>(queryLookup);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.denialLog = denialLog;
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
            case LIST_FILTER -> listFilter(invocation, guarded, zone.get());
            case PENDING_FOR_REVIEWER -> pendingForReviewer(invocation, zone.get());
            case PENDING_FOR_REVIEWER_SHORT -> pendingForReviewerShort(invocation, zone.get());
            case COMPLETE_OR_REFUSE -> completeOrRefuse(invocation, guarded, zone.get());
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
            denialLog.record(zone, guarded.declared(), denial);
            return denied(guarded.declared().getReturnType(), denial);
        }
        // A clone taken before proceeding still sits at this interceptor, so a page re-read
        // through it passes the rest of the chain (transactions included).
        var template = PageResponse.class.isAssignableFrom(guarded.declared().getReturnType())
                && invocation instanceof ProxyMethodInvocation proxyInvocation
                ? proxyInvocation.invocableClone() : null;
        return filterResult(guarded.declared(), template, invocation.getArguments(), invocation.proceed(), zone);
    }

    /**
     * The guard sits outside the transaction advisor, so a result refused after a write has
     * already been committed. That is only safe because every write names what it touches in its
     * arguments, which are checked before the call; the result check is a second line for reads.
     * A write refused here means an argument check missed a reference, so it is logged loudly
     * rather than passing as an ordinary denial.
     */
    private static void reportCommittedWrite(Method declared, NetworkZoneAccess.Denial denial) {
        if (!isRead(declared.getName())) {
            log.error("Network zone refused the result of {}.{} after it ran: its arguments did not name "
                            + "{} {}, so the change was committed",
                    declared.getDeclaringClass().getSimpleName(), declared.getName(), denial.kind(), denial.id());
        }
    }

    /** Advisory: a name-prefix heuristic that only chooses whether a refused result is logged at ERROR. */
    static boolean isRead(String methodName) {
        return READ_PREFIXES.stream().anyMatch(methodName::startsWith);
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

    private Object filterResult(Method declared, MethodInvocation template, Object[] args, Object result,
                                ActiveZone zone) throws Throwable {
        return switch (result) {
            case null -> null;
            case Optional<?> optional -> optional.filter(v -> allows(zone, v));
            case PageResponse<?> page -> filterPage(template, args, page, zone);
            case List<?> list -> filterCollection(list, zone, ArrayList::new);
            case Set<?> set -> filterCollection(set, zone, LinkedHashSet::new);
            case Collection<?> collection -> filterCollection(collection, zone, ArrayList::new);
            case Record record -> {
                var denial = access.firstDenial(zone, ReferenceCollector.collectResult(record));
                if (denial != null) {
                    denialLog.record(zone, null, denial);
                    reportCommittedWrite(declared, denial);
                    throw denial.toException();
                }
                yield record;
            }
            default -> result;
        };
    }

    /**
     * The collection itself when nothing is out of zone, otherwise a mutable copy of the same kind
     * in the same order, so a caller sees one shape whether or not a zone is active.
     */
    private <C extends Collection<?>> Object filterCollection(C values, ActiveZone zone,
                                                             Supplier<Collection<Object>> copy) {
        if (values.stream().allMatch(v -> allows(zone, v))) {
            return values;
        }
        var kept = copy.get();
        values.stream().filter(v -> allows(zone, v)).forEach(kept::add);
        return kept;
    }

    private boolean allows(ActiveZone zone, Object value) {
        return access.allows(zone, ReferenceCollector.collectResult(value));
    }

    /**
     * A page with nothing to remove is returned as it is when it is the only page, or when the
     * zone reaches every datasource of the organization. Otherwise the
     * call is repeated over the whole result in one read-only transaction, at most
     * {@link #REFETCH_MAX_PAGES} pages of {@link #REFETCH_PAGE_SIZE}, and the requested page is cut
     * from what the zone may see, with totals that match it. Lists that grow with the organization
     * are restricted in their query instead ({@link Rule#LIST_FILTER},
     * {@link Rule#PENDING_FOR_REVIEWER}); what comes through here is a user's own requests or the
     * retention policies. A result longer than the cap is refused with
     * {@link NetworkZoneIncompleteScopeException} rather than listed in part, since a truncated list
     * would look complete.
     */
    private PageResponse<?> filterPage(MethodInvocation template, Object[] args, PageResponse<?> page,
                                       ActiveZone zone) throws Throwable {
        var kept = page.content().stream().filter(v -> allows(zone, v)).toList();
        // Nothing was removed here, and nothing can be on another page either: it is the only
        // page, or the zone reaches every datasource of the organization.
        if (kept.size() == page.content().size()
                && (page.totalPages() <= 1 || access.reachesWholeOrganization(zone))) {
            return page;
        }
        int pageIndex = indexOf(args, PageRequest.class);
        if (pageIndex < 0 || !(template instanceof ProxyMethodInvocation proxyInvocation)) {
            return new PageResponse<>(kept, page.page(), page.size(), kept.size(), kept.isEmpty() ? 0 : 1);
        }
        // Known too long before any re-read: refuse without paying for 5,000 rows.
        if (page.totalElements() > (long) REFETCH_MAX_PAGES * REFETCH_PAGE_SIZE) {
            throw listTooLong(zone, proxyInvocation.getMethod());
        }
        var requested = (PageRequest) args[pageIndex];
        var visible = readVisible(proxyInvocation, args, pageIndex, requested, zone);
        int size = Math.max(1, requested.size());
        long from = Math.min(visible.size(), (long) Math.max(0, requested.page()) * size);
        long to = Math.min(visible.size(), from + size);
        int totalPages = (int) ((visible.size() + (long) size - 1) / size);
        return new PageResponse<>(List.copyOf(visible.subList((int) from, (int) to)), requested.page(), size,
                visible.size(), totalPages);
    }

    private List<Object> readVisible(ProxyMethodInvocation proxyInvocation, Object[] args, int pageIndex,
                                     PageRequest requested, ActiveZone zone) throws Throwable {
        try {
            return readOnly.execute(status -> {
                var visible = new ArrayList<Object>();
                for (int p = 0; p < REFETCH_MAX_PAGES; p++) {
                    var cloneArgs = args.clone();
                    cloneArgs[pageIndex] = new PageRequest(p, REFETCH_PAGE_SIZE, requested.sort());
                    var chunk = (PageResponse<?>) proceed(proxyInvocation.invocableClone(cloneArgs));
                    chunk.content().stream().filter(v -> allows(zone, v)).forEach(visible::add);
                    if (p + 1 >= chunk.totalPages()) {
                        return visible;
                    }
                }
                // Grew past the cap while it was being read.
                throw listTooLong(zone, proxyInvocation.getMethod());
            });
        } catch (ProceedFailure failure) {
            throw failure.getCause();
        }
    }

    /** Refused through the per-organization denial log, so a list that stays too long cannot flood it. */
    private NetworkZoneIncompleteScopeException listTooLong(ActiveZone zone, Method method) {
        denialLog.record(zone, method, null);
        return NetworkZoneIncompleteScopeException.forList();
    }

    private static Object proceed(MethodInvocation invocation) {
        try {
            return invocation.proceed();
        } catch (RuntimeException | Error ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new ProceedFailure(ex);
        }
    }

    /** Carries a checked failure of a re-read out of the transaction callback. */
    private static final class ProceedFailure extends RuntimeException {
        ProceedFailure(Throwable cause) {
            super(cause);
        }
    }

    /**
     * Runs a report or export only when every datasource it covers is reachable. What it covers
     * is the {@code datasourceId} argument or the filter's datasources when given, otherwise the
     * whole organization.
     */
    private Object completeOrRefuse(MethodInvocation invocation, GuardedMethod guarded, ActiveZone zone)
            throws Throwable {
        var covered = coveredDatasources(guarded.declared(), invocation.getArguments());
        var reachable = access.reachableDatasourceIds(zone);
        boolean complete = covered == null
                ? access.reachesWholeOrganization(zone)
                : reachable.containsAll(covered);
        if (!complete) {
            denialLog.record(zone, guarded.declared(), null);
            throw new NetworkZoneIncompleteScopeException();
        }
        return invocation.proceed();
    }

    private static Set<UUID> coveredDatasources(Method declared, Object[] args) {
        var parameters = declared.getParameters();
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof QueryListFilter filter) {
                if (filter.datasourceId() != null) {
                    return filter.datasourceIds() == null || filter.datasourceIds().contains(filter.datasourceId())
                            ? Set.of(filter.datasourceId()) : Set.of();
                }
                return filter.datasourceIds();
            }
            if (args[i] instanceof UUID id && "datasourceId".equals(parameters[i].getName())) {
                return Set.of(id);
            }
        }
        return null;
    }

    /**
     * Narrows the list filter argument, or failing that the {@code Set<UUID> datasourceIds}
     * parameter, to the datasources the zone reaches, so the query itself pages and counts only
     * what the zone may see. A method with neither is refused rather than run unrestricted.
     */
    private Object listFilter(MethodInvocation invocation, GuardedMethod guarded, ActiveZone zone) throws Throwable {
        var args = invocation.getArguments();
        if (!(invocation instanceof ProxyMethodInvocation proxyInvocation)) {
            throw new IllegalStateException("Cannot restrict " + invocation.getMethod());
        }
        var reachable = access.reachableDatasourceIds(zone);
        int index = restrictedArgument(guarded.declared(), args);
        args[index] = restrict(args[index], reachable);
        proxyInvocation.setArguments(args);
        return invocation.proceed();
    }

    /** Where the list of {@code method} is restricted: its filter argument, else {@code datasourceIds}. */
    static int restrictedArgument(Method method, Object[] args) {
        for (int i = 0; i < args.length; i++) {
            if (isListFilter(args[i])) {
                return i;
            }
        }
        var parameters = method.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            if (LIST_FILTER_TYPES.contains(parameters[i].getType())) {
                // the filter parameter, passed as null
                throw new IllegalStateException("No list filter to restrict on " + method);
            }
        }
        return datasourceIdsIndex(method);
    }

    private static boolean isListFilter(Object arg) {
        return arg != null && LIST_FILTER_TYPES.contains(arg.getClass());
    }

    @SuppressWarnings("unchecked")
    private static Object restrict(Object arg, Set<UUID> reachable) {
        return switch (arg) {
            case QueryListFilter filter -> filter.restrictedTo(reachable);
            case RequestGroupListFilter filter -> filter.restrictedTo(reachable);
            case BreakGlassEventFilter filter -> filter.restrictedTo(reachable);
            case SchemaDriftScanListFilter filter -> filter.restrictedTo(reachable);
            case SchemaDriftFindingListFilter filter -> filter.restrictedTo(reachable);
            case null -> reachable;
            case Set<?> requested -> narrowed((Set<UUID>) requested, reachable);
            default -> throw new IllegalStateException("Cannot restrict " + arg.getClass());
        };
    }

    private static Set<UUID> narrowed(Set<UUID> requested, Set<UUID> reachable) {
        if (requested == null) {
            return reachable;
        }
        var restricted = new HashSet<>(requested);
        restricted.retainAll(reachable);
        return restricted;
    }

    /**
     * The short reviewer queue overload delegates to the full one inside the target, past this
     * guard, so it is answered through the full one with the zone's datasources: the short
     * arguments in order, with the reachable set inserted where the full one takes
     * {@code datasourceIds}.
     */
    private Object pendingForReviewerShort(MethodInvocation invocation, ActiveZone zone) {
        var args = new ArrayList<Object>(Arrays.asList(invocation.getArguments()));
        args.add(REVIEWER_QUEUE_DATASOURCE_IDS, access.reachableDatasourceIds(zone));
        return GuardBypass.call(() -> invokeFullReviewerQueue(args.toArray()));
    }

    private Object invokeFullReviewerQueue(Object[] args) {
        try {
            return FULL_REVIEWER_QUEUE.invoke(queryLookup.get(), args);
        } catch (InvocationTargetException ex) {
            if (ex.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (ex.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Reviewer queue failed", ex.getCause());
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Cannot call " + FULL_REVIEWER_QUEUE, ex);
        }
    }

    /** The reviewer queue is restricted in the query itself, so its paging and counts are exact. */
    @SuppressWarnings("unchecked")
    private Object pendingForReviewer(MethodInvocation invocation, ActiveZone zone) throws Throwable {
        var args = invocation.getArguments();
        int index = REVIEWER_QUEUE_DATASOURCE_IDS;
        args[index] = narrowed((Set<UUID>) args[index], access.reachableDatasourceIds(zone));
        ((ProxyMethodInvocation) invocation).setArguments(args);
        return invocation.proceed();
    }

    /** Where {@code method} takes the {@code Set<UUID> datasourceIds} the reviewer queue is restricted by. */
    static int datasourceIdsIndex(Method method) {
        var parameters = method.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            if ("datasourceIds".equals(parameters[i].getName()) && parameters[i].getType() == Set.class) {
                return i;
            }
        }
        throw new IllegalStateException("No datasourceIds parameter on " + method);
    }

    private static Method fullReviewerQueue() {
        return Arrays.stream(QueryRequestLookupService.class.getMethods())
                .filter(m -> NetworkZoneRules.rule(QueryRequestLookupService.class, m) == Rule.PENDING_FOR_REVIEWER)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No full reviewer queue method"));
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
                    var rule = NetworkZoneRules.rule(type, declared);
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
