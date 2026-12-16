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
import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneGuardTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DEV_DS = UUID.randomUUID();
    private static final UUID PROD_DS = UUID.randomUUID();
    private static final UUID UNKNOWN_DS = UUID.randomUUID();

    private final NetworkZoneRequestContext context = mock(NetworkZoneRequestContext.class);
    private final DatasourceAdminService datasources = mock(DatasourceAdminService.class);
    private final DatasourceUserPermissionLookupService permissions = mock(DatasourceUserPermissionLookupService.class);
    private final QueryRequestLookupService queries = mock(QueryRequestLookupService.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<DatasourceAdminService> provider = mock(ObjectProvider.class);
    private NetworkZoneGuard guard;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        when(provider.getObject()).thenReturn(datasources);
        guard = new NetworkZoneGuard(context, provider);
        request = new MockHttpServletRequest();
        when(context.current()).thenReturn(Optional.of(new ActiveZone(
                new NetworkZoneDecision("172.20.0.10", "dev", Set.of("DEVELOPMENT")), ORG, request)));
        var index = page(List.of(
                view(DEV_DS, DatasourceEnvironment.DEVELOPMENT), view(PROD_DS, DatasourceEnvironment.PRODUCTION)));
        when(datasources.listForAdmin(eq(ORG), any())).thenReturn(index);
    }

    @Test
    void noRestrictionProceedsUntouched() throws Throwable {
        when(context.current()).thenReturn(Optional.empty());
        var inv = invocation(queries, method(QueryRequestLookupService.class, "findById"), Optional.empty(), PROD_DS);

        guard.invoke(inv);

        verify(inv).proceed();
        verify(datasources, never()).listForAdmin(any(), any());
    }

    @Test
    void datasourceListsKeepOnlyReachableEnvironments() throws Throwable {
        var listed = page(List.of(view(DEV_DS, DatasourceEnvironment.DEVELOPMENT),
                view(PROD_DS, DatasourceEnvironment.PRODUCTION)));
        var inv = invocation(datasources, method(DatasourceAdminService.class, "listForUser"), listed,
                ORG, UUID.randomUUID(), PageRequest.of(0, 20));

        @SuppressWarnings("unchecked")
        var result = (PageResponse<DatasourceView>) guard.invoke(inv);

        assertThat(result.content()).extracting(DatasourceView::id).containsExactly(DEV_DS);
        assertThat(result.totalElements()).isEqualTo(1);
    }

    @Test
    void datasourceGetOutsideTheZoneLooksMissing() throws Throwable {
        var inv = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"),
                view(PROD_DS, DatasourceEnvironment.PRODUCTION), PROD_DS, ORG);
        assertThatThrownBy(() -> guard.invoke(inv)).isInstanceOf(DatasourceNotFoundException.class);

        var ok = invocation(datasources, method(DatasourceAdminService.class, "getForUser"),
                view(DEV_DS, DatasourceEnvironment.DEVELOPMENT), DEV_DS, ORG, UUID.randomUUID());
        assertThat(guard.invoke(ok)).isNotNull();
    }

    @Test
    void datasourceActionsByIdAreRefusedBeforeTheyRun() throws Throwable {
        var test = invocation(datasources, method(DatasourceAdminService.class, "test"), null, PROD_DS, ORG);
        assertThatThrownBy(() -> guard.invoke(test)).isInstanceOf(DatasourceNotFoundException.class);
        verify(test, never()).proceed();

        var allowed = invocation(datasources, method(DatasourceAdminService.class, "test"), null, DEV_DS, ORG);
        guard.invoke(allowed);
        verify(allowed).proceed();

        var create = invocation(datasources, method(DatasourceAdminService.class, "create"), null, (Object) null);
        guard.invoke(create);
        verify(create).proceed();
    }

    @Test
    void visibilityQuestionAnswersFalseOutsideTheZone() throws Throwable {
        var prod = invocation(datasources, method(DatasourceAdminService.class, "isVisibleToUser"), true,
                PROD_DS, ORG, UUID.randomUUID());
        assertThat(guard.invoke(prod)).isEqualTo(false);
        var dev = invocation(datasources, method(DatasourceAdminService.class, "isVisibleToUser"), true,
                DEV_DS, ORG, UUID.randomUUID());
        assertThat(guard.invoke(dev)).isEqualTo(true);
    }

    @Test
    void effectivePermissionDisappearsOutsideTheZone() throws Throwable {
        var permission = mock(DatasourceUserPermissionView.class);
        var prod = invocation(permissions, method(DatasourceUserPermissionLookupService.class, "findFor"),
                Optional.of(permission), UUID.randomUUID(), PROD_DS);
        assertThat(guard.invoke(prod)).isEqualTo(Optional.empty());
        verify(prod, never()).proceed();

        var dev = invocation(permissions, method(DatasourceUserPermissionLookupService.class, "findFor"),
                Optional.of(permission), UUID.randomUUID(), DEV_DS);
        assertThat(guard.invoke(dev)).isEqualTo(Optional.of(permission));

        var other = invocation(permissions, method(DatasourceUserPermissionLookupService.class, "findDirectFor"),
                Optional.of(permission), UUID.randomUUID(), PROD_DS);
        assertThat(guard.invoke(other)).isEqualTo(Optional.of(permission));
    }

    @Test
    @SuppressWarnings("unchecked")
    void breakGlassEligibilityIsFiltered() throws Throwable {
        var dev = mock(DatasourceUserPermissionView.class);
        when(dev.datasourceId()).thenReturn(DEV_DS);
        var prod = mock(DatasourceUserPermissionView.class);
        when(prod.datasourceId()).thenReturn(PROD_DS);
        var inv = invocation(permissions, method(DatasourceUserPermissionLookupService.class,
                "findBreakGlassEligible"), List.of(dev, prod), UUID.randomUUID());

        assertThat((List<Object>) guard.invoke(inv)).containsExactly(dev);
    }

    @Test
    void queryReadsOutsideTheZoneLookMissing() throws Throwable {
        var snapshot = mock(QueryRequestSnapshot.class);
        when(snapshot.datasourceId()).thenReturn(PROD_DS);
        var byId = invocation(queries, method(QueryRequestLookupService.class, "findById"),
                Optional.of(snapshot), UUID.randomUUID());
        assertThat(guard.invoke(byId)).isEqualTo(Optional.empty());

        var pending = mock(PendingReviewView.class);
        when(pending.datasourceId()).thenReturn(DEV_DS);
        var review = invocation(queries, method(QueryRequestLookupService.class, "findPendingReview"),
                Optional.of(pending), UUID.randomUUID());
        assertThat(guard.invoke(review)).isEqualTo(Optional.of(pending));

        var detail = mock(QueryDetailView.class);
        when(detail.datasourceId()).thenReturn(UNKNOWN_DS);
        var detailInv = invocation(queries, method(QueryRequestLookupService.class, "findDetailById"),
                Optional.of(detail), UUID.randomUUID(), ORG);
        assertThat(guard.invoke(detailInv)).isEqualTo(Optional.empty());
        // The unknown id triggered exactly one reload of the environment index.
        verify(datasources, times(2)).listForAdmin(eq(ORG), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void queryListsAndReviewQueueAreFiltered() throws Throwable {
        var devItem = mock(QueryListItemView.class);
        when(devItem.datasourceId()).thenReturn(DEV_DS);
        var prodItem = mock(QueryListItemView.class);
        when(prodItem.datasourceId()).thenReturn(PROD_DS);
        var list = invocation(queries, method(QueryRequestLookupService.class, "findForOrganization"),
                page(List.of(devItem, prodItem)), null, PageRequest.of(0, 20));
        assertThat(((PageResponse<Object>) guard.invoke(list)).content()).containsExactly(devItem);

        var prodPending = mock(PendingReviewView.class);
        when(prodPending.datasourceId()).thenReturn(PROD_DS);
        var queue = invocation(queries, method(QueryRequestLookupService.class, "findPendingForReviewer"),
                page(List.of(prodPending)), ORG, UUID.randomUUID(), List.of(), List.of(), PageRequest.of(0, 20));
        assertThat(((PageResponse<?>) guard.invoke(queue)).content()).isEmpty();
    }

    @Test
    void streamedExportsSkipRowsOutsideTheZone() throws Throwable {
        var devItem = mock(QueryListItemView.class);
        when(devItem.datasourceId()).thenReturn(DEV_DS);
        var prodItem = mock(QueryListItemView.class);
        when(prodItem.datasourceId()).thenReturn(PROD_DS);
        var received = new ArrayList<QueryListItemView>();
        Consumer<QueryListItemView> sink = received::add;
        Object[] args = {null, 10, sink};
        var inv = mock(ProxyMethodInvocation.class);
        when(inv.getThis()).thenReturn(queries);
        when(inv.getMethod()).thenReturn(method(QueryRequestLookupService.class, "streamForOrganization"));
        when(inv.getArguments()).thenReturn(args);
        when(inv.proceed()).thenAnswer(a -> {
            @SuppressWarnings("unchecked")
            var wrapped = (Consumer<QueryListItemView>) args[2];
            wrapped.accept(devItem);
            wrapped.accept(prodItem);
            return null;
        });

        guard.invoke(inv);

        verify(inv).setArguments(args);
        assertThat(received).containsExactly(devItem);
    }

    @Test
    void otherMethodsAndTargetsPassThrough() throws Throwable {
        var occurrences = invocation(queries, method(QueryRequestLookupService.class, "findCreatedAt"),
                Optional.empty(), UUID.randomUUID());
        guard.invoke(occurrences);
        verify(occurrences).proceed();

        var stranger = invocation(new Object(), Object.class.getMethod("toString"), "x");
        assertThat(guard.invoke(stranger)).isEqualTo("x");

        var contributions = invocation(permissions, method(DatasourceUserPermissionLookupService.class,
                "findContributions"), List.of(), UUID.randomUUID(), PROD_DS);
        guard.invoke(contributions);
        verify(contributions).proceed();
    }

    @Test
    void nullDatasourceIdAndMissingOrganizationAreDenied() throws Throwable {
        assertThat(guard.permits(new ActiveZone(new NetworkZoneDecision("x", null, Set.of("DEVELOPMENT")),
                ORG, request), null)).isFalse();
        var noOrg = new ActiveZone(new NetworkZoneDecision("x", null, Set.of("DEVELOPMENT")), null,
                new MockHttpServletRequest());
        assertThat(guard.permits(noOrg, DEV_DS)).isFalse();
    }

    @Test
    void lookupsMadeByTheGuardItselfAreNotGuarded() throws Throwable {
        // Re-entrant call: listForAdmin answers by calling back into the guard.
        when(datasources.listForAdmin(eq(ORG), any())).thenAnswer(a -> {
            var nested = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"),
                    view(PROD_DS, DatasourceEnvironment.PRODUCTION), PROD_DS, ORG);
            assertThat(guard.invoke(nested)).isNotNull();
            return page(List.of(view(DEV_DS, DatasourceEnvironment.DEVELOPMENT)));
        });

        assertThat(guard.permits(new ActiveZone(new NetworkZoneDecision("x", "dev", Set.of("DEVELOPMENT")),
                ORG, new MockHttpServletRequest()), DEV_DS)).isTrue();
    }

    @Test
    void multiPageEnvironmentIndexIsReadToTheEnd() {
        when(datasources.listForAdmin(eq(ORG), any())).thenAnswer(a -> {
            var req = (PageRequest) a.getArgument(1);
            var content = req.page() == 0 ? List.of(view(PROD_DS, DatasourceEnvironment.PRODUCTION))
                    : List.of(view(DEV_DS, DatasourceEnvironment.DEVELOPMENT));
            return new PageResponse<>(content, req.page(), 100, 2, 2);
        });

        assertThat(guard.permits(new ActiveZone(new NetworkZoneDecision("x", "dev", Set.of("DEVELOPMENT")),
                ORG, new MockHttpServletRequest()), DEV_DS)).isTrue();
    }

    @Test
    void nullResultsPassThrough() throws Throwable {
        var list = invocation(datasources, method(DatasourceAdminService.class, "listForAdmin"), null,
                ORG, PageRequest.of(0, 20));
        assertThat(guard.invoke(list)).isNull();
        var get = invocation(datasources, method(DatasourceAdminService.class, "getForAdmin"), null, DEV_DS, ORG);
        assertThat(guard.invoke(get)).isNull();
        var eligible = invocation(permissions, method(DatasourceUserPermissionLookupService.class,
                "findBreakGlassEligible"), null, UUID.randomUUID());
        assertThat(guard.invoke(eligible)).isNull();
    }

    private static MethodInvocation invocation(Object target, Method method, Object result, Object... args)
            throws Throwable {
        var inv = mock(MethodInvocation.class);
        when(inv.getThis()).thenReturn(target);
        when(inv.getMethod()).thenReturn(method);
        when(inv.getArguments()).thenReturn(args);
        when(inv.proceed()).thenReturn(result);
        return inv;
    }

    private static Method method(Class<?> type, String name) {
        for (var m : type.getMethods()) {
            if (m.getName().equals(name)) {
                return m;
            }
        }
        throw new IllegalArgumentException(name);
    }

    private static DatasourceView view(UUID id, DatasourceEnvironment environment) {
        var view = mock(DatasourceView.class);
        when(view.id()).thenReturn(id);
        when(view.environment()).thenReturn(environment);
        return view;
    }

    private static <T> PageResponse<T> page(List<T> content) {
        return new PageResponse<>(content, 0, 20, content.size(), 1);
    }
}
