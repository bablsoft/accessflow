package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorView;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.internal.GroupReviewPlanResolver.GroupReviewResolution;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupAnalysisRouterTest {

    @Mock private RequestGroupRepository groupRepository;
    @Mock private DatasourceLookupService datasourceLookupService;
    @Mock private ApiConnectorAdminService apiConnectorAdminService;
    @Mock private GroupReviewPlanResolver reviewPlanResolver;
    @Mock private RequestGroupStateService stateService;
    @Mock private SqlReviewFindingService sqlReviewFindingService;
    @Mock private AuditLogService auditLogService;
    @Mock private PlatformTransactionManager transactionManager;

    private GroupAnalysisRouter router;
    private RequestGroupEntity group;

    @BeforeEach
    void setUp() {
        router = new GroupAnalysisRouter(groupRepository, datasourceLookupService, apiConnectorAdminService,
                reviewPlanResolver, stateService, sqlReviewFindingService, auditLogService,
                transactionManager);
        group = new RequestGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganizationId(UUID.randomUUID());
        group.setStatus(RequestGroupStatus.PENDING_AI);
    }

    @ParameterizedTest
    @CsvSource({"true,false", "false,true"})
    void aDatasourceIsOffOnlyWhenItsFlagIs(boolean enabled, boolean expected) {
        var item = item(RequestGroupTargetKind.QUERY);
        var datasource = mock(DatasourceConnectionDescriptor.class);
        when(datasource.aiAnalysisEnabled()).thenReturn(enabled);
        when(datasourceLookupService.findById(item.getDatasourceId())).thenReturn(Optional.of(datasource));

        assertThat(router.isAiSwitchedOff(group, item)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"true,true,false", "true,false,true", "false,true,true", "false,false,true"})
    void aConnectorIsOffWithoutTheFlagOrAConfiguration(boolean enabled, boolean bound, boolean expected) {
        var item = item(RequestGroupTargetKind.API_CALL);
        var connector = mock(ApiConnectorView.class);
        when(connector.aiAnalysisEnabled()).thenReturn(enabled);
        lenient().when(connector.aiConfigId()).thenReturn(bound ? UUID.randomUUID() : null);
        when(apiConnectorAdminService.getForAdmin(item.getApiConnectorId(), group.getOrganizationId()))
                .thenReturn(connector);

        assertThat(router.isAiSwitchedOff(group, item)).isEqualTo(expected);
    }

    @Test
    void anUnknownTargetIsNotOff() {
        var query = item(RequestGroupTargetKind.QUERY);
        var api = item(RequestGroupTargetKind.API_CALL);
        when(datasourceLookupService.findById(any())).thenReturn(Optional.empty());
        when(apiConnectorAdminService.getForAdmin(any(), any())).thenThrow(new IllegalStateException("gone"));

        assertThat(router.isAiSwitchedOff(group, query)).isFalse();
        assertThat(router.isAiSwitchedOff(group, api)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "false,0,false,false,APPROVED",
            "false,0,true,false,PENDING_REVIEW",
            "true,2,false,false,PENDING_REVIEW",
            "false,0,false,true,PENDING_REVIEW"})
    void routesByPlanFailedAnalysisAndSqlReview(boolean human, int approvals, boolean failed,
                                                boolean blocked, RequestGroupStatus expected) {
        var item = item(RequestGroupTargetKind.QUERY);
        when(reviewPlanResolver.resolve(group, List.of(item)))
                .thenReturn(new GroupReviewResolution(human, approvals, Set.of(), Set.of()));
        when(sqlReviewFindingService.findByGroupItems(any())).thenReturn(blocked
                ? Map.of(item.getId(), List.of(new SqlReviewFinding("select_star",
                        SqlReviewSeverity.BLOCK, 0, 1, Map.of())))
                : Map.of());

        router.route(group, List.of(item), failed);

        verify(stateService).apply(group, expected);
        if (expected == RequestGroupStatus.PENDING_REVIEW) {
            assertThat(group.getRequiredApprovals()).isEqualTo(Math.max(1, approvals));
        }
        // Audited only when the BLOCK changed the outcome.
        verify(auditLogService, blocked ? org.mockito.Mockito.times(1) : never()).record(any());
    }

    @Test
    void anUnresolvablePlanFailsClosedToOneApproval() {
        when(reviewPlanResolver.resolve(any(), any())).thenThrow(new IllegalStateException("boom"));

        router.route(group, List.of(item(RequestGroupTargetKind.QUERY)), false);

        assertThat(group.getRequiredApprovals()).isEqualTo(1);
        verify(stateService).apply(group, RequestGroupStatus.PENDING_REVIEW);
    }

    @Test
    void callsRunWithTheCallersTransactionSuspended() {
        router.outsideTransaction().execute(status -> null);

        var definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager).getTransaction(definition.capture());
        assertThat(definition.getValue().getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    private static RequestGroupItemEntity item(RequestGroupTargetKind kind) {
        var item = new RequestGroupItemEntity();
        item.setId(UUID.randomUUID());
        item.setTargetKind(kind);
        if (kind == RequestGroupTargetKind.QUERY) {
            item.setDatasourceId(UUID.randomUUID());
        } else {
            item.setApiConnectorId(UUID.randomUUID());
        }
        return item;
    }
}
