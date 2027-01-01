package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryNotFoundException;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
import com.bablsoft.accessflow.changeledger.api.DataChangeRowsView;
import com.bablsoft.accessflow.changeledger.api.DataChangeValuesForbiddenException;
import com.bablsoft.accessflow.changeledger.api.DataChangeViewer;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeEntryEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.core.api.DataBudgetExhaustedException;
import com.bablsoft.accessflow.core.api.DataBudgetStatus;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.workflow.api.QueryReadAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DefaultDataChangeLedgerServiceTest {

    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");

    private final UUID organizationId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID queryId = UUID.randomUUID();
    private final UUID entryId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("192.0.2.1", "test");

    @Mock DataChangeEntryRepository entryRepository;
    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock(answer = Answers.CALLS_REAL_METHODS) QueryReadAccessService queryReadAccessService;
    @Mock DatasourceUserPermissionLookupService permissionLookupService;
    @Mock DataChangeRowStore rowStore;
    @Mock SubmitterReadAllowance allowance;
    @Mock AuditLogService auditLogService;

    private DefaultDataChangeLedgerService service;

    @BeforeEach
    void setUp() {
        service = new DefaultDataChangeLedgerService(entryRepository, rowStore, queryRequestLookupService,
                queryReadAccessService, permissionLookupService, allowance, auditLogService,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(new QueryRequestSnapshot(
                queryId, datasourceId, organizationId, submitterId, "UPDATE t SET a = 1", QueryType.UPDATE,
                false, QueryStatus.EXECUTED, null, null, null, false)));
        when(allowance.rowLimit(any(), eq("public.users"))).thenReturn(Integer.MAX_VALUE);
        when(allowance.requireBudget(any(), any())).thenReturn(DataBudgetStatus.none(datasourceId));
        when(allowance.affordable(any(), any())).thenAnswer(inv -> inv.getArgument(1));
        submitterCanRead(true);
    }

    private void submitterCanRead(boolean canRead) {
        var permission = mock(DatasourceUserPermissionView.class);
        when(permission.canRead()).thenReturn(canRead);
        when(permissionLookupService.findFor(submitterId, datasourceId)).thenReturn(Optional.of(permission));
    }

    private DataChangeEntryEntity recorded(List<DataChange.Row> rows) {
        var entry = new DataChangeEntryEntity();
        entry.setId(entryId);
        entry.setTableName("public.users");
        entry.setOperation(DataChangeOperation.UPDATE);
        entry.setRowCount(rows.size());
        entry.setColumnNames(new String[]{"id"});
        entry.setPrimaryKeyColumns(new String[]{"id"});
        entry.setAfterState(DataChangeAfterState.RECORDED);
        entry.setState(DataChangeEntryState.PENDING);
        entry.setCapturedAt(Instant.EPOCH);
        entry.setExpiresAt(NOW.plusSeconds(1));
        when(rowStore.load(eq(entryId), anyInt(), anyInt())).thenAnswer(inv ->
                rows.subList(inv.getArgument(1), inv.getArgument(2)));
        when(entryRepository.findByIdAndQueryRequestIdAndOrganizationId(entryId, queryId, organizationId))
                .thenReturn(Optional.of(entry));
        when(entryRepository.findByQueryRequestIdAndOrganizationIdOrderByCapturedAtAscStatementIndexAscIdAsc(
                queryId, organizationId)).thenReturn(List.of(entry));
        return entry;
    }

    private DataChangeEntryEntity recordedRows(int count) {
        return recorded(IntStream.range(0, count)
                .mapToObj(i -> new DataChange.Row(List.of("" + i), List.of("" + i), List.of())).toList());
    }

    private DataChangeRowsView rows(DataChangeViewer viewer, int page, int size) {
        return service.rows(queryId, entryId, viewer, page, size, auditContext);
    }

    private DataChangeViewer viewer(UUID userId, Permission... permissions) {
        return new DataChangeViewer(userId, organizationId, Set.of(permissions));
    }

    @Test
    void theSubmitterSeesTheRecordAndItsValues() {
        recordedRows(1);

        var log = service.listForQuery(queryId, viewer(submitterId));

        assertThat(log.valuesReadable()).isTrue();
        assertThat(log.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.id()).isEqualTo(entryId);
            assertThat(entry.state()).isEqualTo(DataChangeEntryState.PENDING);
            assertThat(entry.primaryKeyColumns()).containsExactly("id");
        });
        verifyNoInteractions(rowStore);
        assertThat(rows(viewer(submitterId), 0, 20).rows()).hasSize(1);
    }

    @Test
    void aSubmitterWhoMayOnlyWriteDoesNotSeeTheValues() {
        recordedRows(1);
        submitterCanRead(false);
        assertValuesHidden(viewer(submitterId));

        when(permissionLookupService.findFor(submitterId, datasourceId)).thenReturn(Optional.empty());
        assertValuesHidden(viewer(submitterId, Permission.QUERY_VIEW_ALL));
    }

    @Test
    void someoneWhoMayReadEveryQueryDoesNotSeeTheValues() {
        recordedRows(1);

        assertValuesHidden(viewer(UUID.randomUUID(), Permission.QUERY_VIEW_ALL));
    }

    private void assertValuesHidden(DataChangeViewer viewer) {
        var log = service.listForQuery(queryId, viewer);
        assertThat(log.valuesReadable()).isFalse();
        assertThat(log.entries()).hasSize(1);
        assertThatThrownBy(() -> rows(viewer, 0, 20))
                .isInstanceOf(DataChangeValuesForbiddenException.class);
        verifyNoInteractions(rowStore, allowance);
    }

    @Test
    void aQueryAdministratorSeesTheValuesWithoutAPermissionRow() {
        recordedRows(1);

        var admin = viewer(UUID.randomUUID(), Permission.QUERY_VIEW_ALL, Permission.QUERY_ADMIN);

        assertThat(service.listForQuery(queryId, admin).valuesReadable()).isTrue();
        assertThat(rows(admin, 0, 20).rows()).hasSize(1);
    }

    @Test
    void anyoneElseCannotTellTheQueryExists() {
        recordedRows(1);
        var stranger = viewer(UUID.randomUUID());
        var otherOrganization = new DataChangeViewer(submitterId, UUID.randomUUID(),
                Set.of(Permission.QUERY_VIEW_ALL, Permission.QUERY_ADMIN));

        for (var viewer : List.of(stranger, otherOrganization)) {
            assertThatThrownBy(() -> service.listForQuery(queryId, viewer))
                    .isInstanceOf(QueryRequestNotFoundException.class);
            assertThatThrownBy(() -> rows(viewer, 0, 20))
                    .isInstanceOf(QueryRequestNotFoundException.class);
        }
        assertThatThrownBy(() -> service.listForQuery(UUID.randomUUID(), viewer(submitterId)))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void anUnknownEntryIsNotFound() {
        assertThatThrownBy(() -> service.rows(queryId, UUID.randomUUID(), viewer(submitterId), 0, 20, auditContext))
                .isInstanceOf(DataChangeEntryNotFoundException.class);
    }

    @Test
    void namesTheKeyMaskedAndChangedColumns() {
        var entry = recorded(List.of(
                new DataChange.Row(List.of("1", "***", "a"), List.of("1", "***", "b"), List.of(1, 2)),
                new DataChange.Row(Arrays.asList("2", null, ""), null, List.of())));
        entry.setColumnNames(new String[]{"id", "card", "city"});
        entry.setMaskedColumns(new String[]{"card"});

        var page = rows(viewer(submitterId), 0, 20);

        assertThat(page.columns()).containsExactly(
                new DataChangeRowsView.Column("id", true, false),
                new DataChangeRowsView.Column("card", false, true),
                new DataChangeRowsView.Column("city", false, false));
        assertThat(page.rows()).containsExactly(
                new DataChangeRowsView.Row(List.of("1", "***", "a"), List.of("1", "***", "b"),
                        List.of(false, true, true)),
                new DataChangeRowsView.Row(Arrays.asList("2", null, ""), null,
                        List.of(false, false, false)));
    }

    @Test
    void aPurgedStatementKeepsItsEntryAndHasNoRows() {
        recordedRows(3).setPurgedAt(NOW.minusSeconds(5));
        var admin = viewer(UUID.randomUUID(), Permission.QUERY_VIEW_ALL, Permission.QUERY_ADMIN);

        for (var viewer : List.of(viewer(submitterId), admin)) {
            var page = rows(viewer, 0, 20);
            assertThat(page.entry().purgedAt()).isEqualTo(NOW.minusSeconds(5));
            assertThat(page.entry().rowCount()).isEqualTo(3);
            assertThat(page.rows()).isEmpty();
            assertThat(page.readableRows()).isZero();
        }
        verifyNoInteractions(rowStore, allowance, auditLogService);
    }

    @Test
    void anUnrecordedStatementHasAReasonAndNoRows() {
        var entry = recorded(List.of());
        entry.setRowCount(Integer.MAX_VALUE + 1L);
        entry.setAfterState(null);
        entry.setUnrecordedReason(DataChangeUnrecordedReason.UPSERT);
        entry.setColumnNames(new String[0]);

        var page = rows(viewer(submitterId), 0, 20);

        assertThat(page.entry().unrecordedReason()).isEqualTo(DataChangeUnrecordedReason.UPSERT);
        assertThat(page.entry().afterState()).isNull();
        assertThat(page.entry().rowCount()).isEqualTo(Integer.MAX_VALUE + 1L);
        assertThat(page.readableRows()).isZero();
        assertThat(page.rows()).isEmpty();
        verifyNoInteractions(rowStore, allowance);
    }

    @Test
    void theSubmitterReadsUpToTheirRowLimitAndPaysForEachPage() {
        recordedRows(50);
        when(allowance.rowLimit(any(), eq("public.users"))).thenReturn(30);

        var last = rows(viewer(submitterId, Permission.QUERY_ADMIN), 1, 20);

        assertThat(last.readableRows()).isEqualTo(30);
        assertThat(last.entry().rowCount()).isEqualTo(50);
        assertThat(last.rows()).hasSize(10);
        assertThat(rows(viewer(submitterId), 2, 20).rows()).isEmpty();
        verify(allowance).charge(any(), eq(last.rows().stream()
                .map(row -> new DataChange.Row(row.before(), row.after(), List.of())).toList()));
        verifyNoInteractions(auditLogService);
    }

    @Test
    void aUsedUpBudgetStopsTheSubmitterBeforeAnythingIsRead() {
        recordedRows(1);
        doThrow(new DataBudgetExhaustedException("used up", null)).when(allowance)
                .requireBudget(any(), eq("public.users"));

        assertThatThrownBy(() -> rows(viewer(submitterId), 0, 20))
                .isInstanceOf(DataBudgetExhaustedException.class);
        verifyNoInteractions(rowStore);
    }

    @Test
    void whatAnyoneElseReadsIsAuditedAndNotLimited() {
        recordedRows(3);
        var adminId = UUID.randomUUID();
        var admin = viewer(adminId, Permission.QUERY_VIEW_ALL, Permission.QUERY_ADMIN);

        assertThat(rows(admin, 0, 2).rows()).hasSize(2);

        verify(auditLogService).record(new AuditEntry(AuditAction.DATA_CHANGE_VALUES_READ,
                AuditResourceType.QUERY_REQUEST, queryId, organizationId, adminId,
                Map.of("entry_id", entryId, "datasource_id", datasourceId, "table", "public.users",
                        "page", 0, "rows", 2), "192.0.2.1", "test"));
        verifyNoInteractions(allowance);

        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());
        assertThatThrownBy(() -> rows(admin, 0, 2)).as("no audit row, no values")
                .isInstanceOf(IllegalStateException.class).hasMessage("audit down");
    }

    @Test
    void aPageEndsWhereTheBudgetDoes() {
        recordedRows(20);
        var budget = new DataBudgetStatus(datasourceId, "ds", List.of());
        when(allowance.requireBudget(any(), eq("public.users"))).thenReturn(budget);
        when(allowance.affordable(eq(budget), any())).thenAnswer(inv ->
                inv.<List<DataChange.Row>>getArgument(1).subList(0, 3));

        var page = rows(viewer(submitterId), 0, 10);

        assertThat(page.rows()).hasSize(3);
        assertThat(page.cutByBudget()).isTrue();
        assertThat(page.readableRows()).isEqualTo(20);
        verify(allowance).charge(any(), argThat(charged -> charged.size() == 3));
    }

    @Test
    void anExpiredEntryIsGoneBeforeItIsDeleted() {
        recordedRows(1).setExpiresAt(NOW);

        assertThat(service.listForQuery(queryId, viewer(submitterId)).entries()).isEmpty();
        assertThatThrownBy(() -> rows(viewer(submitterId), 0, 20))
                .isInstanceOf(DataChangeEntryNotFoundException.class);
        verifyNoInteractions(rowStore, allowance);
    }

    @Test
    void pagesAndBringsThePageIntoRange() {
        recordedRows(250);

        assertThat(rows(viewer(submitterId), 2, 100).rows()).hasSize(50)
                .first().satisfies(row -> assertThat(row.before()).containsExactly("200"));
        assertThat(rows(viewer(submitterId), 3, 100).rows()).isEmpty();
        assertThat(rows(viewer(submitterId), Integer.MAX_VALUE, 100).rows()).isEmpty();
        var clamped = rows(viewer(submitterId), -1, 5000);
        assertThat(clamped.page()).isZero();
        assertThat(clamped.size()).isEqualTo(100);
        assertThat(clamped.rows()).hasSize(100);
        assertThat(rows(viewer(submitterId), 0, 0).rows()).hasSize(1);
    }
}
