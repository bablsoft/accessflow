package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.access.api.AccessRequestLookupService;
import com.bablsoft.accessflow.access.api.AccessRequestNotFoundException;
import com.bablsoft.accessflow.access.api.AccessRequestView;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceScope;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.lifecycle.api.DeletionRequestNotFoundException;
import com.bablsoft.accessflow.lifecycle.api.ErasureRequestZoneLookupService;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyNotFoundException;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyService;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyView;
import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.netzone.api.NetworkZoneEnvironmentNotReachableException;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneAccess.Denial;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemView;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupNotFoundException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupView;
import com.bablsoft.accessflow.schemachange.api.SchemaChangeEnvironmentNotFoundException;
import com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionNotFoundException;
import com.bablsoft.accessflow.schemachange.api.SchemaChangeZoneLookupService;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftFindingNotFoundException;
import com.bablsoft.accessflow.workflow.api.BreakGlassAdminService;
import com.bablsoft.accessflow.workflow.api.BreakGlassEventNotFoundException;
import com.bablsoft.accessflow.workflow.api.BreakGlassEventView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneAccessTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID DEV_DS = UUID.randomUUID();
    private static final UUID PROD_DS = UUID.randomUUID();
    private static final UUID FOREIGN_DS = UUID.randomUUID();

    private final DatasourceLookupService datasources = mock(DatasourceLookupService.class);
    private final QueryRequestLookupService queries = mock(QueryRequestLookupService.class);
    private final RequestGroupService groups = mock(RequestGroupService.class);
    private final RetentionPolicyService retention = mock(RetentionPolicyService.class);
    private final ErasureRequestZoneLookupService erasure = mock(ErasureRequestZoneLookupService.class);
    private final AccessRequestLookupService accessRequests = mock(AccessRequestLookupService.class);
    private final BreakGlassAdminService breakGlass = mock(BreakGlassAdminService.class);
    private final SchemaChangeZoneLookupService schemaChanges = mock(SchemaChangeZoneLookupService.class);
    private NetworkZoneAccess access;
    private ActiveZone zone;

    @BeforeEach
    void setUp() {
        access = new NetworkZoneAccess(provider(datasources), provider(queries), provider(groups),
                provider(retention), provider(erasure), provider(accessRequests), provider(breakGlass),
                provider(schemaChanges));
        zone = new ActiveZone(new NetworkZoneDecision("172.20.0.1", "dev", Set.of("DEVELOPMENT")), ORG, USER,
                new HashMap<>());
        when(datasources.findScope(DEV_DS)).thenReturn(Optional.of(
                new DatasourceScope(DEV_DS, ORG, DatasourceEnvironment.DEVELOPMENT)));
        when(datasources.findScope(PROD_DS)).thenReturn(Optional.of(
                new DatasourceScope(PROD_DS, ORG, DatasourceEnvironment.PRODUCTION)));
        when(datasources.findScope(FOREIGN_DS)).thenReturn(Optional.of(
                new DatasourceScope(FOREIGN_DS, UUID.randomUUID(), DatasourceEnvironment.DEVELOPMENT)));
    }

    @Test
    void datasourcesAreDecidedByEnvironmentAndOrganizationAndCachedPerRequest() {
        assertThat(access.allowsDatasource(zone, DEV_DS)).isTrue();
        assertThat(access.allowsDatasource(zone, DEV_DS)).isTrue();
        assertThat(access.allowsDatasource(zone, PROD_DS)).isFalse();
        assertThat(access.allowsDatasource(zone, FOREIGN_DS)).isFalse();
        assertThat(access.allowsDatasource(zone, UUID.randomUUID())).isFalse();
        verify(datasources, times(1)).findScope(DEV_DS);
    }

    @Test
    void eachServiceIsLookedUpOnceAcrossRequests() {
        ObjectProvider<DatasourceLookupService> counting = provider(datasources);
        var memoised = new NetworkZoneAccess(counting, provider(queries), provider(groups), provider(retention),
                provider(erasure), provider(accessRequests), provider(breakGlass), provider(schemaChanges));

        for (int i = 0; i < 3; i++) {
            var request = new ActiveZone(zone.decision(), ORG, USER, new HashMap<>());
            memoised.allowsDatasource(request, DEV_DS);
            memoised.allowsDatasource(request, PROD_DS);
        }

        verify(counting, times(1)).getObject();
    }

    @Test
    void aLazyBeanIsNotResolvedUntilFirstUse() {
        ObjectProvider<DatasourceLookupService> counting = provider(datasources);
        var lazy = new NetworkZoneAccess.Lazy<>(counting);

        verify(counting, never()).getObject();
        assertThat(lazy.get()).isSameAs(datasources);
        assertThat(lazy.get()).isSameAs(datasources);
        verify(counting, times(1)).getObject();
    }

    @Test
    void reachableDatasourcesComeFromOneOrganizationScan() {
        when(datasources.findScopesByOrganization(ORG)).thenReturn(List.of(
                new DatasourceScope(DEV_DS, ORG, DatasourceEnvironment.DEVELOPMENT),
                new DatasourceScope(PROD_DS, ORG, DatasourceEnvironment.PRODUCTION)));

        assertThat(access.reachableDatasourceIds(zone)).containsExactly(DEV_DS);
        assertThat(access.reachableDatasourceIds(zone)).containsExactly(DEV_DS);
        assertThat(access.allowsDatasource(zone, PROD_DS)).isFalse();
        verify(datasources, times(1)).findScopesByOrganization(ORG);
        verify(datasources, times(0)).findScope(any());
    }

    @Test
    void queriesResolveToTheirDatasource() {
        var queryId = UUID.randomUUID();
        var snapshot = mock(com.bablsoft.accessflow.core.api.QueryRequestSnapshot.class);
        when(snapshot.datasourceId()).thenReturn(PROD_DS);
        when(queries.findById(queryId)).thenReturn(Optional.of(snapshot));

        var denial = access.firstDenial(zone, refs(ReferenceKind.QUERY_REQUEST, queryId));

        assertThat(denial).isEqualTo(new Denial(ReferenceKind.QUERY_REQUEST, queryId, null));
        assertThat(denial.toException()).isInstanceOf(QueryRequestNotFoundException.class);
        assertThat(access.firstDenial(zone, refs(ReferenceKind.QUERY_REQUEST, UUID.randomUUID()))).isNotNull();
    }

    @Test
    void aGroupIsReachableOnlyWhenEveryQueryMemberIs() {
        var devGroup = UUID.randomUUID();
        var mixedGroup = UUID.randomUUID();
        var apiGroup = UUID.randomUUID();
        var dev = group(DEV_DS, null);
        var mixed = group(DEV_DS, PROD_DS);
        var api = group((UUID) null);
        when(groups.get(devGroup, ORG, USER, true)).thenReturn(dev);
        when(groups.get(mixedGroup, ORG, USER, true)).thenReturn(mixed);
        when(groups.get(apiGroup, ORG, USER, true)).thenReturn(api);
        var missing = UUID.randomUUID();
        when(groups.get(missing, ORG, USER, true)).thenThrow(new RequestGroupNotFoundException(missing));

        assertThat(access.allows(zone, refs(ReferenceKind.REQUEST_GROUP, devGroup))).isTrue();
        assertThat(access.allows(zone, refs(ReferenceKind.REQUEST_GROUP, apiGroup))).isTrue();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.REQUEST_GROUP, mixedGroup)).toException())
                .isInstanceOf(RequestGroupNotFoundException.class);
        assertThat(access.allows(zone, refs(ReferenceKind.REQUEST_GROUP, missing))).isFalse();
    }

    @Test
    void lifecycleRecordsResolveToTheirDatasource() {
        var policy = UUID.randomUUID();
        var policyView = mock(RetentionPolicyView.class);
        when(policyView.datasourceId()).thenReturn(DEV_DS);
        when(retention.get(policy, ORG)).thenReturn(policyView);
        var missingPolicy = UUID.randomUUID();
        when(retention.get(missingPolicy, ORG)).thenThrow(new RetentionPolicyNotFoundException(missingPolicy));
        var request = UUID.randomUUID();
        when(erasure.findDatasourceId(request, ORG)).thenReturn(Optional.of(PROD_DS));
        var devRequest = UUID.randomUUID();
        when(erasure.findDatasourceId(devRequest, ORG)).thenReturn(Optional.of(DEV_DS));
        var missingRequest = UUID.randomUUID();
        when(erasure.findDatasourceId(missingRequest, ORG)).thenReturn(Optional.empty());

        assertThat(access.allows(zone, refs(ReferenceKind.RETENTION_POLICY, policy))).isTrue();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.RETENTION_POLICY, missingPolicy)).toException())
                .isInstanceOf(RetentionPolicyNotFoundException.class);
        assertThat(access.firstDenial(zone, refs(ReferenceKind.ERASURE_REQUEST, request)).toException())
                .isInstanceOf(DeletionRequestNotFoundException.class);
        assertThat(access.allows(zone, refs(ReferenceKind.ERASURE_REQUEST, devRequest))).isTrue();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.ERASURE_REQUEST, missingRequest)).toException())
                .isInstanceOf(DeletionRequestNotFoundException.class);
    }

    @Test
    void accessRequestsResolveWithinTheOrganization() {
        var datasourceRequest = accessRequest(ORG, PROD_DS);
        var connectorRequest = accessRequest(ORG, null);
        var foreignRequest = accessRequest(UUID.randomUUID(), DEV_DS);

        assertThat(access.firstDenial(zone, refs(ReferenceKind.ACCESS_REQUEST, datasourceRequest)).toException())
                .isInstanceOf(AccessRequestNotFoundException.class);
        assertThat(access.allows(zone, refs(ReferenceKind.ACCESS_REQUEST, connectorRequest))).isTrue();
        assertThat(access.allows(zone, refs(ReferenceKind.ACCESS_REQUEST, foreignRequest))).isFalse();
    }

    @Test
    void environmentsAreDecidedBeforeReferences() {
        var references = new References();
        references.addEnvironment(DatasourceEnvironment.PRODUCTION);
        assertThat(access.firstDenial(zone, references).toException())
                .isInstanceOf(NetworkZoneEnvironmentNotReachableException.class);

        var unset = new References();
        unset.addEnvironment(null);
        assertThat(access.firstDenial(zone, unset)).isEqualTo(Denial.environment(NetworkZoneDecision.UNSET));

        var allowed = new References();
        allowed.addEnvironment(DatasourceEnvironment.DEVELOPMENT);
        allowed.add(ReferenceKind.DATASOURCE, DEV_DS);
        assertThat(access.firstDenial(zone, allowed)).isNull();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.DATASOURCE, PROD_DS)).toException())
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    private UUID accessRequest(UUID organizationId, UUID datasourceId) {
        var id = UUID.randomUUID();
        var view = mock(AccessRequestView.class);
        when(view.organizationId()).thenReturn(organizationId);
        when(view.datasourceId()).thenReturn(datasourceId);
        when(accessRequests.findById(id)).thenReturn(Optional.of(view));
        return id;
    }

    private static RequestGroupView group(UUID... datasourceIds) {
        var items = new java.util.ArrayList<RequestGroupItemView>();
        for (var id : datasourceIds) {
            var item = mock(RequestGroupItemView.class);
            when(item.datasourceId()).thenReturn(id);
            items.add(item);
        }
        var view = mock(RequestGroupView.class);
        when(view.items()).thenReturn(items);
        return view;
    }

    @Test
    void breakGlassEventsResolveToTheirDatasource() {
        var prodEvent = UUID.randomUUID();
        var apiEvent = UUID.randomUUID();
        var missing = UUID.randomUUID();
        var prod = mock(BreakGlassEventView.class);
        when(prod.datasourceId()).thenReturn(PROD_DS);
        when(breakGlass.get(ORG, prodEvent)).thenReturn(prod);
        when(breakGlass.get(ORG, apiEvent)).thenReturn(mock(BreakGlassEventView.class));
        when(breakGlass.get(ORG, missing)).thenThrow(new BreakGlassEventNotFoundException(missing));

        var denial = access.firstDenial(zone, refs(ReferenceKind.BREAK_GLASS_EVENT, prodEvent));

        assertThat(denial).isEqualTo(new Denial(ReferenceKind.BREAK_GLASS_EVENT, prodEvent, null));
        assertThat(denial.toException()).isInstanceOf(BreakGlassEventNotFoundException.class);
        assertThat(access.firstDenial(zone, refs(ReferenceKind.BREAK_GLASS_EVENT, apiEvent))).isNull();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.BREAK_GLASS_EVENT, missing))).isNotNull();
    }

    @Test
    void deploymentEnvironmentsResolveToTheDatasourceTheyBind() {
        var prodEnvironment = UUID.randomUUID();
        var devEnvironment = UUID.randomUUID();
        var unbound = UUID.randomUUID();
        var missing = UUID.randomUUID();
        when(schemaChanges.findEnvironmentDatasources(ORG, prodEnvironment)).thenReturn(Optional.of(Set.of(PROD_DS)));
        when(schemaChanges.findEnvironmentDatasources(ORG, devEnvironment)).thenReturn(Optional.of(Set.of(DEV_DS)));
        when(schemaChanges.findEnvironmentDatasources(ORG, unbound)).thenReturn(Optional.of(Set.of()));
        when(schemaChanges.findEnvironmentDatasources(ORG, missing)).thenReturn(Optional.empty());

        var denial = access.firstDenial(zone, refs(ReferenceKind.DEPLOYMENT_ENVIRONMENT, prodEnvironment));

        assertThat(denial).isEqualTo(new Denial(ReferenceKind.DEPLOYMENT_ENVIRONMENT, prodEnvironment, null));
        assertThat(denial.toException()).isInstanceOf(SchemaChangeEnvironmentNotFoundException.class);
        assertThat(access.firstDenial(zone, refs(ReferenceKind.DEPLOYMENT_ENVIRONMENT, devEnvironment))).isNull();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.DEPLOYMENT_ENVIRONMENT, unbound))).isNull();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.DEPLOYMENT_ENVIRONMENT, missing))).isNotNull();
    }

    @Test
    void driftFindingsResolveToTheDatasourceOfTheirScan() {
        var prodFinding = UUID.randomUUID();
        var devFinding = UUID.randomUUID();
        var missing = UUID.randomUUID();
        when(schemaChanges.findDriftFindingDatasources(ORG, prodFinding)).thenReturn(Optional.of(Set.of(PROD_DS)));
        when(schemaChanges.findDriftFindingDatasources(ORG, devFinding)).thenReturn(Optional.of(Set.of(DEV_DS)));
        when(schemaChanges.findDriftFindingDatasources(ORG, missing)).thenReturn(Optional.empty());

        var denial = access.firstDenial(zone, refs(ReferenceKind.SCHEMA_DRIFT_FINDING, prodFinding));

        assertThat(denial.toException()).isInstanceOf(SchemaDriftFindingNotFoundException.class);
        assertThat(access.firstDenial(zone, refs(ReferenceKind.SCHEMA_DRIFT_FINDING, devFinding))).isNull();
        assertThat(access.firstDenial(zone, refs(ReferenceKind.SCHEMA_DRIFT_FINDING, missing))).isNotNull();
    }

    @Test
    void promotionsResolveToTheirTargetDatasource() {
        var prodPromotion = UUID.randomUUID();
        var devPromotion = UUID.randomUUID();
        when(schemaChanges.findPromotionDatasources(ORG, prodPromotion)).thenReturn(Optional.of(Set.of(PROD_DS)));
        when(schemaChanges.findPromotionDatasources(ORG, devPromotion)).thenReturn(Optional.of(Set.of(DEV_DS)));

        var denial = access.firstDenial(zone, refs(ReferenceKind.SCHEMA_CHANGE_PROMOTION, prodPromotion));

        assertThat(denial.toException()).isInstanceOf(SchemaChangePromotionNotFoundException.class);
        assertThat(access.firstDenial(zone, refs(ReferenceKind.SCHEMA_CHANGE_PROMOTION, devPromotion))).isNull();
    }

    private static References refs(ReferenceKind kind, UUID id) {
        var references = new References();
        references.add(kind, id);
        return references;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(bean);
        return provider;
    }
}
