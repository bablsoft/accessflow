package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.AppliedRowLimit;
import com.bablsoft.accessflow.core.api.DataBudgetBreachAction;
import com.bablsoft.accessflow.core.api.DataBudgetConsumption;
import com.bablsoft.accessflow.core.api.DataBudgetExhaustedException;
import com.bablsoft.accessflow.core.api.DataBudgetStatus;
import com.bablsoft.accessflow.core.api.DataBudgetStatusService;
import com.bablsoft.accessflow.core.api.DataBudgetUsageRecord;
import com.bablsoft.accessflow.core.api.DataBudgetUsageService;
import com.bablsoft.accessflow.core.api.DataBudgetUsageSource;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowLimitPolicyResolutionService;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.EffectiveRowCap;
import com.bablsoft.accessflow.proxy.api.RowCapResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SubmitterReadAllowanceTest {

    private static final int GLOBAL_CEILING = 5_000;

    private final QueryRequestSnapshot query = new QueryRequestSnapshot(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), "DELETE FROM users", QueryType.DELETE, false,
            QueryStatus.EXECUTED, null, null, null, false);

    @Mock DatasourceLookupService datasourceLookupService;
    @Mock DatasourceUserPermissionLookupService permissionLookupService;
    @Mock RowLimitPolicyResolutionService rowLimitPolicyResolutionService;
    @Mock RowCapResolver rowCapResolver;
    @Mock DataBudgetStatusService dataBudgetStatusService;
    @Mock DataBudgetUsageService dataBudgetUsageService;
    @Mock AuditLogService auditLogService;
    @Mock MessageSource messageSource;
    @InjectMocks SubmitterReadAllowance allowance;

    @BeforeEach
    void setUp() {
        when(rowCapResolver.globalCeiling()).thenReturn(GLOBAL_CEILING);
        when(rowCapResolver.resolve(any(), anyInt())).thenAnswer(inv ->
                EffectiveRowCap.of(inv.getArgument(0), inv.getArgument(1), GLOBAL_CEILING));
        var datasource = mock(DatasourceConnectionDescriptor.class);
        when(datasource.maxRowsPerQuery()).thenReturn(1_000);
        when(datasourceLookupService.findById(query.datasourceId())).thenReturn(Optional.of(datasource));
    }

    private void permissionLimit(Integer limit) {
        var permission = mock(DatasourceUserPermissionView.class);
        when(permission.rowLimitOverride()).thenReturn(limit);
        when(permissionLookupService.findFor(query.submittedByUserId(), query.datasourceId()))
                .thenReturn(Optional.of(permission));
    }

    private DataBudgetConsumption budget(long usedRows) {
        return new DataBudgetConsumption(UUID.randomUUID(), "Daily", 10L, null, 60,
                DataBudgetBreachAction.REJECT, null, usedRows, 0);
    }

    private void standing(DataBudgetConsumption... budgets) {
        when(dataBudgetStatusService.statusFor(query.datasourceId(), query.submittedByUserId()))
                .thenReturn(new DataBudgetStatus(query.datasourceId(), "ds", List.of(budgets)));
    }

    @Test
    void theLowestOfThePermissionThePolicyAndTheDatasourceLimitsTheRows() {
        assertThat(allowance.rowLimit(query, "Public.\"Users\"")).isEqualTo(1_000);

        permissionLimit(200);
        assertThat(allowance.rowLimit(query, "Public.\"Users\"")).isEqualTo(200);

        when(rowLimitPolicyResolutionService.resolve(eq(query.organizationId()), eq(query.datasourceId()),
                eq(query.submittedByUserId()), eq(Set.of("public.users"))))
                .thenReturn(Optional.of(new AppliedRowLimit(50, Set.of())));
        assertThat(allowance.rowLimit(query, "Public.\"Users\"")).isEqualTo(50);
        assertThat(allowance.rowLimit(query, "orders")).isEqualTo(200);
    }

    @Test
    void withoutTheDatasourceTheGlobalCeilingRemains() {
        when(datasourceLookupService.findById(query.datasourceId())).thenReturn(Optional.empty());

        assertThat(allowance.rowLimit(query, "users")).isEqualTo(GLOBAL_CEILING);
    }

    @Test
    void aUsedUpBudgetRefusesAndIsAudited() {
        standing(budget(9));
        assertThat(allowance.requireBudget(query, "users").remainingRows()).isEqualTo(1);

        standing(budget(10));
        when(messageSource.getMessage(eq("error.data_budget.exhausted"), any(), any())).thenReturn("used up");
        assertThatThrownBy(() -> allowance.requireBudget(query, "users"))
                .isInstanceOf(DataBudgetExhaustedException.class).hasMessage("used up");

        var entry = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entry.capture());
        assertThat(entry.getValue().action()).isEqualTo(AuditAction.QUERY_DATA_BUDGET_ENFORCED);
        assertThat(entry.getValue().resourceId()).isEqualTo(query.id());
        assertThat(entry.getValue().metadata()).containsEntry("stage", "data_change_values")
                .containsEntry("used_rows", 10L);

        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());
        assertThatThrownBy(() -> allowance.requireBudget(query, "users"))
                .isInstanceOf(DataBudgetExhaustedException.class);
    }

    @Test
    void whatIsLeftOfTheBudgetCutsAPage() {
        var rows = List.of(new DataChange.Row(List.of("1234"), List.of("12"), List.of(0)),
                new DataChange.Row(List.of("12345"), null, List.of()),
                new DataChange.Row(List.of("1"), null, List.of()));

        assertThat(allowance.affordable(DataBudgetStatus.none(query.datasourceId()), rows)).isEqualTo(rows);
        assertThat(allowance.affordable(left(2L, null), rows)).isEqualTo(rows.subList(0, 2));
        assertThat(allowance.affordable(left(null, 11L), rows)).isEqualTo(rows.subList(0, 2));
        assertThat(allowance.affordable(left(3L, 10L), rows)).isEqualTo(rows.subList(0, 1));
        assertThat(allowance.affordable(left(null, 5L), rows)).isEmpty();
    }

    private DataBudgetStatus left(Long rows, Long bytes) {
        return new DataBudgetStatus(query.datasourceId(), "ds", List.of(new DataBudgetConsumption(
                UUID.randomUUID(), "Daily", rows, bytes, 60, DataBudgetBreachAction.REJECT, null, 0, 0)));
    }

    @Test
    void aPageIsChargedWithItsRowsAndBothSidesOfTheirValues() {
        var rows = List.of(new DataChange.Row(Arrays.asList("1", null), List.of("1", "é"), List.of(1)),
                new DataChange.Row(List.of("2", "ab"), null, List.of()));

        allowance.charge(query, rows);

        verify(dataBudgetUsageService).record(new DataBudgetUsageRecord(query.submittedByUserId(),
                query.datasourceId(), 2, 7, DataBudgetUsageSource.QUERY, query.id(), null));

        doThrow(new IllegalStateException("db down")).when(dataBudgetUsageService).record(any());
        assertThatCode(() -> allowance.charge(query, rows)).doesNotThrowAnyException();
    }
}
