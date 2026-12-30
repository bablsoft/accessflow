package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.access.api.AccessRequestLookupService;
import com.bablsoft.accessflow.access.api.AccessRequestService;
import com.bablsoft.accessflow.access.api.AccessRequestView;
import com.bablsoft.accessflow.access.api.AccessReviewService;
import com.bablsoft.accessflow.core.api.CreateDatasourceCommand;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceScope;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.UpdateDatasourceCommand;
import com.bablsoft.accessflow.discovery.api.DiscoveryFindingService;
import com.bablsoft.accessflow.lifecycle.api.ErasureRequestZoneLookupService;
import com.bablsoft.accessflow.lifecycle.api.ErasureReviewService;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.netzone.api.NetworkZoneEnvironmentNotReachableException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneIncompleteScopeException;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.schemachange.api.SchemaChangeZoneLookupService;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftFindingListFilter;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftFindingNotFoundException;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftFindingStatus;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftScanListFilter;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftService;
import com.bablsoft.accessflow.workflow.api.BreakGlassAdminService;
import com.bablsoft.accessflow.workflow.api.BreakGlassEventFilter;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneGuardTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID DEV_DS = UUID.randomUUID();
    private static final UUID PROD_DS = UUID.randomUUID();

    private final NetworkZoneRequestContext context = mock(NetworkZoneRequestContext.class);
    private final DatasourceLookupService lookup = mock(DatasourceLookupService.class);
    private final QueryRequestLookupService queries = mock(QueryRequestLookupService.class);
    private final DatasourceAdminService datasources = mock(DatasourceAdminService.class);
    private final AccessRequestService accessRequests = mock(AccessRequestService.class);
    private final DatasourceUserPermissionLookupService permissions = mock(DatasourceUserPermissionLookupService.class);
    private final SchemaChangeZoneLookupService schemaChanges = mock(SchemaChangeZoneLookupService.class);
    private NetworkZoneGuard guard;

    @BeforeEach
    void setUp() {
        var access = new NetworkZoneAccess(provider(lookup), provider(queries), provider(mock(RequestGroupService.class)),
                provider(mock(RetentionPolicyService.class)), provider(mock(ErasureRequestZoneLookupService.class)),
                provider(mock(AccessRequestLookupService.class)), provider(mock(BreakGlassAdminService.class)),
                provider(schemaChanges));
        guard = new NetworkZoneGuard(context, access, provider(queries), mock(PlatformTransactionManager.class),
                new NetworkZoneDenialLog(java.time.Clock.systemUTC()));
        when(context.current()).thenReturn(Optional.of(new ActiveZone(
                new NetworkZoneDecision("172.20.0.10", "dev", Set.of("DEVELOPMENT")), ORG, USER,
                new HashMap<>())));
        var dev = new DatasourceScope(DEV_DS, ORG, DatasourceEnvironment.DEVELOPMENT);
        var prod = new DatasourceScope(PROD_DS, ORG, DatasourceEnvironment.PRODUCTION);
        when(lookup.findScope(DEV_DS)).thenReturn(Optional.of(dev));
        when(lookup.findScope(PROD_DS)).thenReturn(Optional.of(prod));
        when(lookup.findScopesByOrganization(ORG)).thenReturn(List.of(dev, prod));
    }

    @Test
    void noRestrictionProceedsUntouched() throws Throwable {
        when(context.current()).thenReturn(Optional.empty());
        var inv = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"), null, PROD_DS, ORG);

        guard.invoke(inv);

        verify(inv).proceed();
        verify(lookup, never()).findScope(any());
    }

    @Test
    void theGuardsOwnLookupsAreNotGuarded() throws Throwable {
        var inv = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"), null, PROD_DS, ORG);

        GuardBypass.call(() -> invokeUnchecked(inv));

        verify(inv).proceed();
        verify(context, never()).current();
    }

    @Test
    void exemptMethodsProceedOutOfZone() throws Throwable {
        var inv = invocation(datasources, method(DatasourceAdminService.class, "revokePermission"), null,
                PROD_DS, ORG, UUID.randomUUID());

        guard.invoke(inv);

        verify(inv).proceed();
    }

    @Test
    void anOutOfZoneArgumentLooksNotFound() throws Throwable {
        var get = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"), null, PROD_DS, ORG);
        assertThatThrownBy(() -> guard.invoke(get)).isInstanceOf(DatasourceNotFoundException.class);
        verify(get, never()).proceed();

        var visible = invocation(datasources, method(DatasourceAdminService.class, "isVisibleToUser"), true,
                PROD_DS, ORG, USER);
        assertThat(guard.invoke(visible)).isEqualTo(false);

        var queryId = UUID.randomUUID();
        var snapshot = mock(QueryRequestSnapshot.class);
        when(snapshot.datasourceId()).thenReturn(PROD_DS);
        when(queries.findById(queryId)).thenReturn(Optional.of(snapshot));
        var find = invocation(queries, method(QueryRequestLookupService.class, "findById"), Optional.of(snapshot),
                queryId);
        assertThat(guard.invoke(find)).isEqualTo(Optional.empty());
        verify(find, never()).proceed();
    }

    @Test
    void anInZoneCallProceedsAndKeepsItsResult() throws Throwable {
        var view = view(DEV_DS, DatasourceEnvironment.DEVELOPMENT);
        var get = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"), view, DEV_DS, ORG);

        assertThat(guard.invoke(get)).isSameAs(view);
    }

    @Test
    void anOutOfZoneResultLooksNotFound() throws Throwable {
        var get = invocation(datasources, method(DatasourceAdminService.class, "getForUser"),
                view(PROD_DS, DatasourceEnvironment.PRODUCTION), DEV_DS, ORG, USER);

        assertThatThrownBy(() -> guard.invoke(get)).isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void anUnreachableTargetEnvironmentIsRefused() throws Throwable {
        var create = invocation(datasources, method(DatasourceAdminService.class, "create"), null,
                createCommand(DatasourceEnvironment.PRODUCTION));
        assertThatThrownBy(() -> guard.invoke(create)).isInstanceOf(NetworkZoneEnvironmentNotReachableException.class)
                .extracting("environment").isEqualTo("PRODUCTION");

        var createUnset = invocation(datasources, method(DatasourceAdminService.class, "create"), null,
                createCommand(null));
        assertThatThrownBy(() -> guard.invoke(createUnset))
                .isInstanceOf(NetworkZoneEnvironmentNotReachableException.class)
                .extracting("environment").isEqualTo(NetworkZoneDecision.UNSET);

        var clear = mock(UpdateDatasourceCommand.class);
        when(clear.clearEnvironment()).thenReturn(true);
        var update = invocation(datasources, method(DatasourceAdminService.class, "update"), null, DEV_DS, ORG, clear);
        assertThatThrownBy(() -> guard.invoke(update)).isInstanceOf(NetworkZoneEnvironmentNotReachableException.class);

        var createDev = invocation(datasources, method(DatasourceAdminService.class, "create"), null,
                createCommand(DatasourceEnvironment.DEVELOPMENT));
        guard.invoke(createDev);
        verify(createDev).proceed();
    }

    @Test
    void collectionResultsAreFiltered() throws Throwable {
        var dev = permission(DEV_DS);
        var prod = permission(PROD_DS);
        var list = invocation(permissions, method(DatasourceUserPermissionLookupService.class, "findBreakGlassEligible"),
                List.of(dev, prod), USER);
        assertThat(guard.invoke(list)).isEqualTo(List.of(dev));

        var set = invocation(permissions, method(DatasourceUserPermissionLookupService.class, "findBreakGlassEligible"),
                Set.of(dev, prod), USER);
        assertThat(guard.invoke(set)).isEqualTo(Set.of(dev));

        var optional = invocation(permissions, method(DatasourceUserPermissionLookupService.class, "findFor"),
                Optional.of(prod), USER, DEV_DS);
        assertThat(guard.invoke(optional)).isEqualTo(Optional.empty());

        var none = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"), null, DEV_DS, ORG);
        assertThat(guard.invoke(none)).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aCollectionKeepsItsShapeWhetherOrNotAnythingIsRemoved() throws Throwable {
        var dev = permission(DEV_DS);
        var prod = permission(PROD_DS);
        var findEligible = method(DatasourceUserPermissionLookupService.class, "findBreakGlassEligible");

        var untouched = List.of(dev);
        assertThat(guard.invoke(invocation(permissions, findEligible, untouched, USER))).isSameAs(untouched);
        var untouchedSet = Set.of(dev);
        assertThat(guard.invoke(invocation(permissions, findEligible, untouchedSet, USER))).isSameAs(untouchedSet);

        var dev2 = permission(DEV_DS);
        var ordered = new LinkedHashSet<>(List.of(dev2, prod, dev));
        var filtered = guard.invoke(invocation(permissions, findEligible, ordered, USER));
        assertThat(filtered).isInstanceOf(LinkedHashSet.class);
        assertThat((Set<Object>) filtered).containsExactly(dev2, dev);

        var filteredList = guard.invoke(invocation(permissions, findEligible, new ArrayList<>(List.of(prod, dev)),
                USER));
        assertThat(filteredList).isInstanceOf(ArrayList.class);
        assertThat((List<Object>) filteredList).containsExactly(dev);
    }

    @Test
    void aResultKnownToBeLongerThanTheReReadCapIsRefusedWithoutReReading() throws Throwable {
        var prod = accessRequest(PROD_DS);
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"),
                new PageResponse<>(List.of(prod), 0, 1, 10_000, 10_000), ORG, USER, null, PageRequest.of(0, 1));
        var template = mock(ProxyMethodInvocation.class);
        when(inv.invocableClone()).thenReturn(template);

        assertThatThrownBy(() -> guard.invoke(inv)).isInstanceOf(NetworkZoneIncompleteScopeException.class)
                .extracting("listTooLong").isEqualTo(true);
        verify(template, never()).invocableClone(any(), any(), any(), any());
    }

    @Test
    void aResultThatGrowsPastTheCapWhileReReadIsRefusedRatherThanCut() throws Throwable {
        var dev = accessRequest(DEV_DS);
        var prod = accessRequest(PROD_DS);
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"),
                new PageResponse<>(List.of(prod), 0, 1, 2, 2), ORG, USER, null, PageRequest.of(0, 1));
        var template = mock(ProxyMethodInvocation.class);
        when(inv.invocableClone()).thenReturn(template);
        var chunk = mock(ProxyMethodInvocation.class);
        when(template.invocableClone(any(), any(), any(), any())).thenReturn(chunk);
        when(chunk.proceed()).thenReturn(new PageResponse<>(List.of(dev, prod), 0, 100, 10_000, 100));

        assertThatThrownBy(() -> guard.invoke(inv)).isInstanceOf(NetworkZoneIncompleteScopeException.class);
        verify(template, times(NetworkZoneGuard.REFETCH_MAX_PAGES)).invocableClone(any(), any(), any(), any());
    }

    @Test
    void aWriteWhoseResultIsRefusedIsReportedAsCommitted() throws Throwable {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(NetworkZoneGuard.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var update = invocation(datasources, method(DatasourceAdminService.class, "update"),
                    view(PROD_DS, DatasourceEnvironment.PRODUCTION), DEV_DS, ORG, mock(UpdateDatasourceCommand.class));
            assertThatThrownBy(() -> guard.invoke(update)).isInstanceOf(DatasourceNotFoundException.class);
            var read = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"),
                    view(PROD_DS, DatasourceEnvironment.PRODUCTION), DEV_DS, ORG);
            assertThatThrownBy(() -> guard.invoke(read)).isInstanceOf(DatasourceNotFoundException.class);

            assertThat(appender.list).filteredOn(e -> e.getLevel() == ch.qos.logback.classic.Level.ERROR)
                    .singleElement()
                    .extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .asString().contains("DatasourceAdminService.update", "DATASOURCE " + PROD_DS);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void readsAreToldApartFromWritesByName() {
        assertThat(NetworkZoneGuard.isRead("getForAdmin")).isTrue();
        assertThat(NetworkZoneGuard.isRead("listPending")).isTrue();
        assertThat(NetworkZoneGuard.isRead("approve")).isFalse();
        assertThat(NetworkZoneGuard.isRead("update")).isFalse();
    }

    @Test
    void theReviewerQueueServiceIsLookedUpOnce() throws Throwable {
        ObjectProvider<QueryRequestLookupService> counting = provider(queries);
        var access = new NetworkZoneAccess(provider(lookup), provider(queries), provider(mock(RequestGroupService.class)),
                provider(mock(RetentionPolicyService.class)), provider(mock(ErasureRequestZoneLookupService.class)),
                provider(mock(AccessRequestLookupService.class)), provider(mock(BreakGlassAdminService.class)),
                provider(schemaChanges));
        var countingGuard = new NetworkZoneGuard(context, access, counting, mock(PlatformTransactionManager.class),
                new NetworkZoneDenialLog(java.time.Clock.systemUTC()));
        var shortQueue = Arrays.stream(QueryRequestLookupService.class.getMethods())
                .filter(m -> m.getName().equals("findPendingForReviewer") && m.getParameterCount() == 6)
                .findFirst().orElseThrow();
        var pageRequest = PageRequest.of(0, 20);

        countingGuard.invoke(invocation(queries, shortQueue, null, ORG, USER, List.of(), List.of(), true, pageRequest));
        countingGuard.invoke(invocation(queries, shortQueue, null, ORG, USER, List.of(), List.of(), true, pageRequest));

        verify(counting, times(1)).getObject();
    }

    @Test
    void aPageWithNothingToRemoveIsReturnedAsIs() throws Throwable {
        var page = new PageResponse<>(List.of(accessRequest(DEV_DS)), 0, 20, 1, 1);
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"), page,
                ORG, PageRequest.of(0, 20));

        assertThat(guard.invoke(inv)).isSameAs(page);
    }

    @Test
    void aLaterPageIsNotReReadWhenTheZoneReachesEveryDatasource() throws Throwable {
        when(context.current()).thenReturn(Optional.of(new ActiveZone(
                new NetworkZoneDecision("172.20.0.10", "all", Set.of("DEVELOPMENT", "PRODUCTION")), ORG, USER,
                new HashMap<>())));
        var page = new PageResponse<>(List.of(accessRequest(PROD_DS)), 1, 1, 3, 3);
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"), page,
                ORG, PageRequest.of(1, 1));
        var template = mock(ProxyMethodInvocation.class);
        when(inv.invocableClone()).thenReturn(template);

        assertThat(guard.invoke(inv)).isSameAs(page);
        verify(template, never()).invocableClone(any(), any(), any(), any());
    }

    @Test
    void aLaterPageWithNothingRemovedIsStillRebuiltWhenTheZoneMissesADatasource() throws Throwable {
        var dev = accessRequest(DEV_DS);
        var prod = accessRequest(PROD_DS);
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"),
                new PageResponse<>(List.of(dev), 0, 1, 2, 2), ORG, USER, null, PageRequest.of(0, 1));
        var template = mock(ProxyMethodInvocation.class);
        when(inv.invocableClone()).thenReturn(template);
        var chunk = mock(ProxyMethodInvocation.class);
        when(template.invocableClone(any(), any(), any(), any())).thenReturn(chunk);
        when(chunk.proceed()).thenReturn(new PageResponse<>(List.of(dev, prod), 0, 100, 2, 1));

        var result = (PageResponse<?>) guard.invoke(inv);

        // The other page holds a datasource the zone cannot see; the totals must not count it.
        assertThat(result.totalElements()).isEqualTo(1);
        assertThat(result.totalPages()).isEqualTo(1);
    }

    @Test
    void aFilteredPageIsRebuiltSoItsCountsRevealNothing() throws Throwable {
        var dev1 = accessRequest(DEV_DS);
        var prod = accessRequest(PROD_DS);
        var dev2 = accessRequest(DEV_DS);
        var requested = PageRequest.of(1, 1);
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"),
                new PageResponse<>(List.of(prod), 1, 1, 3, 3), ORG, USER, null, requested);
        var template = mock(ProxyMethodInvocation.class);
        when(inv.invocableClone()).thenReturn(template);
        var chunk = mock(ProxyMethodInvocation.class);
        when(template.invocableClone(any(), any(), any(), any())).thenReturn(chunk);
        when(chunk.proceed()).thenReturn(new PageResponse<>(List.of(dev1, prod, dev2), 0, 100, 3, 1));

        var result = (PageResponse<?>) guard.invoke(inv);

        assertThat(result.content()).hasSize(1).first().isSameAs(dev2);
        assertThat(result.totalElements()).isEqualTo(2);
        assertThat(result.totalPages()).isEqualTo(2);
        assertThat(result.page()).isEqualTo(1);
        verify(template).invocableClone(ORG, USER, null, PageRequest.of(0, 100));
    }

    @Test
    void aPageOfAMethodWithoutPageRequestIsFilteredInPlace() throws Throwable {
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"),
                new PageResponse<>(List.of(accessRequest(PROD_DS)), 0, 20, 1, 1), ORG, USER, null, null);

        var result = (PageResponse<?>) guard.invoke(inv);

        assertThat(result.content()).isEmpty();
        assertThat(result.totalElements()).isZero();
    }

    @Test
    void queryListsAreRestrictedInTheFilter() throws Throwable {
        var filter = new QueryListFilter(ORG, null, null, null, null, null, null, null);
        Object[] args = {filter, PageRequest.of(0, 20)};
        var inv = invocation(queries, method(QueryRequestLookupService.class, "findForOrganization"), null, args);

        guard.invoke(inv);

        assertThat(((QueryListFilter) args[0]).datasourceIds()).containsExactly(DEV_DS);
        verify(inv).proceed();
    }

    /** The zone rebuilds the filter; the text and the limit on whose SQL it searches must survive that. */
    @Test
    void aRestrictedQueryListKeepsItsTextSearch() throws Throwable {
        var filter = new QueryListFilter(ORG, null, null, null, null, null, null, null, null, false, "orders", USER);
        Object[] args = {filter, PageRequest.of(0, 20)};

        guard.invoke(invocation(queries, method(QueryRequestLookupService.class, "findForOrganization"), null, args));

        var restricted = (QueryListFilter) args[0];
        assertThat(restricted.datasourceIds()).containsExactly(DEV_DS);
        assertThat(restricted.search()).isEqualTo("orders");
        assertThat(restricted.sqlSearchSubmitterId()).isEqualTo(USER);
    }

    @Test
    void aPageNumberPastTheEndNeverOverflows() throws Throwable {
        var requested = PageRequest.of(Integer.MAX_VALUE, 100);
        var dev = accessRequest(DEV_DS);
        var inv = invocation(accessRequests, method(AccessRequestService.class, "listMine"),
                new PageResponse<>(List.of(), Integer.MAX_VALUE, 100, 300, 3), ORG, USER, null, requested);
        var template = mock(ProxyMethodInvocation.class);
        when(inv.invocableClone()).thenReturn(template);
        var chunk = mock(ProxyMethodInvocation.class);
        when(template.invocableClone(any(), any(), any(), any())).thenReturn(chunk);
        when(chunk.proceed()).thenReturn(new PageResponse<>(List.of(dev), 0, 100, 1, 1));

        var result = (PageResponse<?>) guard.invoke(inv);

        assertThat(result.content()).isEmpty();
        assertThat(result.totalElements()).isEqualTo(1);
    }

    @Test
    void requestGroupListsAreRestrictedInTheFilter() throws Throwable {
        Object[] args = {new RequestGroupListFilter(ORG, null, null), PageRequest.of(0, 20)};
        var inv = invocation(mock(RequestGroupService.class), method(RequestGroupService.class, "list"), null, args);

        guard.invoke(inv);

        assertThat(((RequestGroupListFilter) args[0]).datasourceIds()).containsExactly(DEV_DS);
        verify(inv).proceed();
    }

    @Test
    void datasourceListsAreRestrictedInTheQueryAndNeverRefusedForLength() throws Throwable {
        var long_ = new PageResponse<>(List.of(view(DEV_DS, DatasourceEnvironment.DEVELOPMENT)), 0, 1, 10_000, 10_000);
        Object[] adminArgs = {ORG, null, PageRequest.of(0, 1)};
        var admin = invocation(datasources, method(DatasourceAdminService.class, "listForAdmin", 3), long_, adminArgs);

        assertThat(guard.invoke(admin)).isSameAs(long_);
        assertThat(adminArgs[1]).isEqualTo(Set.of(DEV_DS));
        verify(admin, never()).invocableClone();

        Object[] userArgs = {ORG, USER, Set.of(DEV_DS, PROD_DS), PageRequest.of(0, 20)};
        guard.invoke(invocation(datasources, method(DatasourceAdminService.class, "listForUser", 4), null, userArgs));
        assertThat(userArgs[2]).isEqualTo(Set.of(DEV_DS));
    }

    @Test
    void searchedDatasourceListsAreRestrictedInTheQueryAndKeepTheSearchText() throws Throwable {
        Object[] adminArgs = {ORG, null, "orders", PageRequest.of(0, 20)};
        guard.invoke(invocation(datasources, method(DatasourceAdminService.class, "listForAdmin", 4), null, adminArgs));
        assertThat(adminArgs[1]).isEqualTo(Set.of(DEV_DS));
        assertThat(adminArgs[2]).isEqualTo("orders");

        Object[] userArgs = {ORG, USER, Set.of(DEV_DS, PROD_DS), "orders", PageRequest.of(0, 20)};
        guard.invoke(invocation(datasources, method(DatasourceAdminService.class, "listForUser", 5), null, userArgs));
        assertThat(userArgs[2]).isEqualTo(Set.of(DEV_DS));
        assertThat(userArgs[3]).isEqualTo("orders");
    }

    @Test
    void reviewQueuesAreRestrictedInTheQuery() throws Throwable {
        Object[] groupArgs = {mock(GroupReviewService.ReviewerContext.class), null, PageRequest.of(0, 20)};
        guard.invoke(invocation(mock(GroupReviewService.class), method(GroupReviewService.class, "listPending"),
                null, groupArgs));
        assertThat(groupArgs[1]).isEqualTo(Set.of(DEV_DS));

        Object[] erasureArgs = {mock(ErasureReviewService.ReviewerContext.class), null, PageRequest.of(0, 20)};
        guard.invoke(invocation(mock(ErasureReviewService.class), method(ErasureReviewService.class, "listPending"),
                null, erasureArgs));
        assertThat(erasureArgs[1]).isEqualTo(Set.of(DEV_DS));

        Object[] accessArgs = {mock(AccessReviewService.ReviewerContext.class), Set.of(PROD_DS), PageRequest.of(0, 20)};
        var access = invocation(mock(AccessReviewService.class),
                method(AccessReviewService.class, "listPendingForReviewer"), null, accessArgs);
        guard.invoke(access);
        assertThat(accessArgs[1]).isEqualTo(Set.of());
        verify(access).proceed();
    }

    @Test
    void theBreakGlassLogIsRestrictedInTheFilter() throws Throwable {
        Object[] args = {ORG, BreakGlassEventFilter.empty(), PageRequest.of(0, 20)};
        guard.invoke(invocation(mock(BreakGlassAdminService.class), method(BreakGlassAdminService.class, "list"),
                null, args));

        assertThat(((BreakGlassEventFilter) args[1]).datasourceIds()).containsExactly(DEV_DS);
    }

    @Test
    void discoveryFindingsAreRestrictedInTheCallRatherThanCheckedByArgument() throws Throwable {
        Object[] args = {PROD_DS, ORG, null, null, PageRequest.of(0, 20)};
        var inv = invocation(mock(DiscoveryFindingService.class), method(DiscoveryFindingService.class, "find"),
                null, args);

        guard.invoke(inv);

        // The service answers the out-of-zone datasource itself, with its not-found error.
        assertThat(args[3]).isEqualTo(Set.of(DEV_DS));
        verify(inv).proceed();
    }

    @Test
    void theRestrictedArgumentIsTheFilterElseDatasourceIds() throws Exception {
        var findForOrganization = method(QueryRequestLookupService.class, "findForOrganization");
        var filter = new QueryListFilter(ORG, null, null, null, null, null, null, null);
        assertThat(NetworkZoneGuard.restrictedArgument(findForOrganization, new Object[] {filter, null})).isZero();
        assertThatThrownBy(() -> NetworkZoneGuard.restrictedArgument(findForOrganization, new Object[] {null, null}))
                .isInstanceOf(IllegalStateException.class);
        assertThat(NetworkZoneGuard.restrictedArgument(method(DatasourceAdminService.class, "listForAdmin", 3),
                new Object[] {ORG, null, null})).isEqualTo(1);
        assertThatThrownBy(() -> NetworkZoneGuard.restrictedArgument(Object.class.getMethod("toString"),
                new Object[0])).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void driftScanListsAreRestrictedInTheFilter() throws Throwable {
        Object[] args = {ORG, new SchemaDriftScanListFilter(null, null), PageRequest.of(0, 20)};
        var inv = invocation(mock(SchemaDriftService.class), method(SchemaDriftService.class, "listScans"), null, args);

        guard.invoke(inv);

        assertThat(((SchemaDriftScanListFilter) args[1]).datasourceIds()).containsExactly(DEV_DS);
        verify(inv).proceed();
    }

    @Test
    void driftFindingListsAreRestrictedInTheFilter() throws Throwable {
        Object[] args = {ORG, new SchemaDriftFindingListFilter(null, null, SchemaDriftFindingStatus.OPEN),
                PageRequest.of(0, 20)};
        var inv = invocation(mock(SchemaDriftService.class), method(SchemaDriftService.class, "listFindings"), null,
                args);

        guard.invoke(inv);

        var restricted = (SchemaDriftFindingListFilter) args[1];
        assertThat(restricted.datasourceIds()).containsExactly(DEV_DS);
        assertThat(restricted.status()).isEqualTo(SchemaDriftFindingStatus.OPEN);
        verify(inv).proceed();
    }

    @Test
    void anOutOfZoneDriftFindingCannotBeAcknowledged() throws Throwable {
        var findingId = UUID.randomUUID();
        when(schemaChanges.findDriftFindingDatasources(ORG, findingId)).thenReturn(Optional.of(Set.of(PROD_DS)));
        var inv = invocation(mock(SchemaDriftService.class), method(SchemaDriftService.class, "acknowledge"), null,
                ORG, USER, findingId);

        assertThatThrownBy(() -> guard.invoke(inv)).isInstanceOf(SchemaDriftFindingNotFoundException.class);
        verify(inv, never()).proceed();
    }

    @Test
    void aReportOverTheWholeOrganizationIsRefusedWhenTheZoneMissesADatasource() throws Throwable {
        var findForPeriod = method(QuerySnapshotService.class, "findForPeriod");
        var snapshots = mock(QuerySnapshotService.class);
        var from = Instant.parse("2026-01-01T00:00:00Z");
        var to = Instant.parse("2026-02-01T00:00:00Z");

        assertThatThrownBy(() -> guard.invoke(invocation(snapshots, findForPeriod, List.of(),
                ORG, from, to, null, Set.of(), 10))).isInstanceOf(NetworkZoneIncompleteScopeException.class);
        assertThatThrownBy(() -> guard.invoke(invocation(snapshots, findForPeriod, List.of(),
                ORG, from, to, PROD_DS, Set.of(), 10))).isInstanceOf(NetworkZoneIncompleteScopeException.class);

        var narrowed = invocation(snapshots, findForPeriod, List.of(), ORG, from, to, DEV_DS, Set.of(), 10);
        guard.invoke(narrowed);
        verify(narrowed).proceed();
    }

    @Test
    void aReportOverTheWholeOrganizationRunsWhenTheZoneReachesEveryDatasource() throws Throwable {
        when(context.current()).thenReturn(Optional.of(new ActiveZone(
                new NetworkZoneDecision("172.20.0.10", "all", Set.of("DEVELOPMENT", "PRODUCTION")), ORG, USER,
                new HashMap<>())));
        var inv = invocation(mock(QuerySnapshotService.class), method(QuerySnapshotService.class, "findForPeriod"),
                List.of(), ORG, Instant.EPOCH, Instant.EPOCH, null, Set.of(), 10);

        guard.invoke(inv);

        verify(inv).proceed();
    }

    @Test
    void theQueryCsvExportIsCompleteOrRefused() throws Throwable {
        var count = method(QueryRequestLookupService.class, "countForOrganization");
        var whole = new QueryListFilter(ORG, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> guard.invoke(invocation(queries, count, 0L, whole)))
                .isInstanceOf(NetworkZoneIncompleteScopeException.class);

        var onDev = new QueryListFilter(ORG, null, DEV_DS, null, null, null, null, null);
        var inv = invocation(queries, count, 0L, onDev);
        guard.invoke(inv);
        verify(inv).proceed();
        assertThat(inv.getArguments()[0]).as("never narrowed").isSameAs(onDev);
    }

    @Test
    void aQueryListWithoutFilterIsRefused() throws Throwable {
        var inv = invocation(queries, method(QueryRequestLookupService.class, "findForOrganization"), null,
                null, PageRequest.of(0, 20));

        assertThatThrownBy(() -> guard.invoke(inv)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theReviewerQueueIsRestrictedInTheQuery() throws Throwable {
        var full = fullPendingForReviewer();
        Object[] unrestrictedArgs = {ORG, USER, List.of(), List.of(), false, null, PageRequest.of(0, 20)};
        guard.invoke(invocation(queries, full, null, unrestrictedArgs));
        assertThat(unrestrictedArgs[5]).isEqualTo(Set.of(DEV_DS));

        Object[] narrowedArgs = {ORG, USER, List.of(), List.of(), false, Set.of(DEV_DS, PROD_DS), PageRequest.of(0, 20)};
        guard.invoke(invocation(queries, full, null, narrowedArgs));
        assertThat(narrowedArgs[5]).isEqualTo(Set.of(DEV_DS));
    }

    @Test
    void theShortReviewerQueueOverloadGoesThroughTheRestrictedOne() throws Throwable {
        var shortForm = QueryRequestLookupService.class.getMethod("findPendingForReviewer", UUID.class, UUID.class,
                List.class, List.class, boolean.class, PageRequest.class);
        var pageRequest = PageRequest.of(0, 20);
        var inv = invocation(queries, shortForm, null, ORG, USER, List.of(), List.of(), true, pageRequest);

        guard.invoke(inv);

        verify(queries).findPendingForReviewer(ORG, USER, List.of(), List.of(), true, Set.of(DEV_DS), pageRequest);
        verify(inv, never()).proceed();
    }

    @Test
    void aFailureOfTheShortReviewerQueueReachesTheCaller() throws Throwable {
        var shortForm = QueryRequestLookupService.class.getMethod("findPendingForReviewer", UUID.class, UUID.class,
                List.class, List.class, boolean.class, PageRequest.class);
        var pageRequest = PageRequest.of(0, 20);
        when(queries.findPendingForReviewer(ORG, USER, List.of(), List.of(), true, Set.of(DEV_DS), pageRequest))
                .thenThrow(new IllegalArgumentException("bad page"))
                .thenThrow(new AssertionError("boom"));

        assertThatThrownBy(() -> guard.invoke(invocation(queries, shortForm, null, ORG, USER, List.of(), List.of(),
                true, pageRequest))).isInstanceOf(IllegalArgumentException.class).hasMessage("bad page");
        assertThatThrownBy(() -> guard.invoke(invocation(queries, shortForm, null, ORG, USER, List.of(), List.of(),
                true, pageRequest))).isInstanceOf(AssertionError.class).hasMessage("boom");
    }

    @Test
    void theReviewerQueueDatasourceSetIsFoundByName() throws Exception {
        assertThat(NetworkZoneGuard.datasourceIdsIndex(fullPendingForReviewer())).isEqualTo(5);
        assertThatThrownBy(() -> NetworkZoneGuard.datasourceIdsIndex(Object.class.getMethod("toString")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aMethodOfNoGuardedInterfaceIsRefused() throws Exception {
        var toString = Object.class.getMethod("toString");

        assertThatThrownBy(() -> NetworkZoneGuard.GuardedMethod.of(toString, datasources))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> NetworkZoneGuard.GuardedMethod.of(toString, null))
                .isInstanceOf(IllegalStateException.class);
    }

    private static Method fullPendingForReviewer() throws NoSuchMethodException {
        return QueryRequestLookupService.class.getMethod("findPendingForReviewer", UUID.class, UUID.class,
                List.class, List.class, boolean.class, Set.class, PageRequest.class);
    }

    private Object invokeUnchecked(ProxyMethodInvocation inv) {
        try {
            return guard.invoke(inv);
        } catch (Throwable ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static CreateDatasourceCommand createCommand(DatasourceEnvironment environment) {
        var command = mock(CreateDatasourceCommand.class);
        when(command.environment()).thenReturn(environment);
        return command;
    }

    private static DatasourceUserPermissionView permission(UUID datasourceId) {
        var view = mock(DatasourceUserPermissionView.class);
        when(view.datasourceId()).thenReturn(datasourceId);
        return view;
    }

    private static ProxyMethodInvocation invocation(Object target, Method method, Object result, Object... args)
            throws Throwable {
        var inv = mock(ProxyMethodInvocation.class);
        when(inv.getThis()).thenReturn(target);
        when(inv.getMethod()).thenReturn(method);
        when(inv.getArguments()).thenReturn(args);
        when(inv.proceed()).thenReturn(result);
        return inv;
    }

    private static Method method(Class<?> type, String name, int parameterCount) {
        for (var m : type.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == parameterCount) {
                return m;
            }
        }
        throw new IllegalArgumentException(name + "/" + parameterCount);
    }

    private static Method method(Class<?> type, String name) {
        for (var m : type.getMethods()) {
            if (m.getName().equals(name)) {
                return m;
            }
        }
        throw new IllegalArgumentException(name);
    }

    private static AccessRequestView accessRequest(UUID datasourceId) {
        var view = mock(AccessRequestView.class);
        when(view.datasourceId()).thenReturn(datasourceId);
        return view;
    }

    private static DatasourceView view(UUID id, DatasourceEnvironment environment) {
        var view = mock(DatasourceView.class);
        when(view.id()).thenReturn(id);
        when(view.environment()).thenReturn(environment);
        return view;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(bean);
        return provider;
    }
}
