package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.AccessTargetMatch;
import com.bablsoft.accessflow.core.api.AccessTargetMatchKind;
import com.bablsoft.accessflow.core.api.ApplicableRowLimitPolicy;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionContribution;
import com.bablsoft.accessflow.core.api.DatasourcePermissionSourceKind;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.ExplainedRowSecurityPredicate;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.ResolvedColumnMask;
import com.bablsoft.accessflow.core.api.ResolvedRowSecurityPredicate;
import com.bablsoft.accessflow.core.api.RevealedColumnMask;
import com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityValueType;
import com.bablsoft.accessflow.proxy.api.RowCapSource;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.AttributedValue;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.BytesScannedLimit;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.Capability;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.CapabilityKind;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.Grant;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.RowCap;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplanation.Scope;
import com.bablsoft.accessflow.workflow.api.EffectivePermissionExplorerService;
import com.bablsoft.accessflow.workflow.api.MyAccessSource;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccess;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Entry;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Limit;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.TableRowLimit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DefaultMyAccessServiceTest {

    private static final Instant SOON = Instant.parse("2099-01-01T00:00:00Z");
    private static final Instant LATER = Instant.parse("2099-06-01T00:00:00Z");

    @Mock DatasourceUserPermissionLookupService permissionLookupService;
    @Mock DatasourceLookupService datasourceLookupService;
    @Mock RolePermissionHolderLookupService rolePermissionHolderLookupService;
    @Mock EffectivePermissionExplorerService explorerService;

    private DefaultMyAccessService service;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID otherDatasourceId = UUID.randomUUID();
    private final UUID directId = UUID.randomUUID();
    private final UUID analystsGrantId = UUID.randomUUID();
    private final UUID oncallGrantId = UUID.randomUUID();
    private final UUID analystsId = UUID.randomUUID();
    private final UUID oncallId = UUID.randomUUID();
    private final UUID foreignGroupId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new DefaultMyAccessService(permissionLookupService, datasourceLookupService,
                rolePermissionHolderLookupService, explorerService);
        when(datasourceLookupService.findActiveRefsByOrganization(organizationId)).thenReturn(List.of(
                new DatasourceRef(otherDatasourceId, "analytics", DbType.MONGODB),
                new DatasourceRef(datasourceId, "prod", DbType.POSTGRESQL)));
        when(rolePermissionHolderLookupService.findUserIdsWithPermission(organizationId,
                Permission.QUERY_ADMIN)).thenReturn(List.of());
        // The merge itself is core's; a recognisable result shows the overview takes it from there.
        when(permissionLookupService.mergeContributions(any())).thenAnswer(inv -> {
            List<DatasourcePermissionContribution> parts = inv.getArgument(0);
            return Optional.of(new DatasourceUserPermissionView(parts.get(0).sourceId(), userId,
                    parts.get(0).datasourceId(), true, true, false, true, List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), null, LATER));
        });
    }

    @Test
    void overviewListsHeldDatasourcesInNameOrderWithTheMergedValues() {
        when(permissionLookupService.findContributionsForUser(userId)).thenReturn(List.of(
                direct(datasourceId, null, null), group(otherDatasourceId, "analysts", LATER)));

        var overview = service.overview(organizationId, userId);

        assertThat(overview.queryAdmin()).isFalse();
        assertThat(overview.datasources()).extracting(MyDatasourceAccess::name)
                .containsExactly("analytics", "prod");
        var first = overview.datasources().get(0);
        assertThat(first.dbType()).isEqualTo(DbType.MONGODB);
        assertThat(first.canRead()).isTrue();
        assertThat(first.canWrite()).isTrue();
        assertThat(first.canDdl()).isFalse();
        assertThat(first.canBreakGlass()).isTrue();
        assertThat(first.expiresAt()).isEqualTo(LATER);
    }

    @Test
    void overviewKeepsEachSourcesOwnFlagsDirectFirstThenGroupsByName() {
        when(permissionLookupService.findContributionsForUser(userId)).thenReturn(List.of(
                group(datasourceId, "oncall", null), group(datasourceId, "Analysts", LATER),
                direct(datasourceId, SOON, requestId)));

        var sources = service.overview(organizationId, userId).datasources().get(0).sources();

        assertThat(sources).containsExactly(
                new MyAccessSource(DatasourcePermissionSourceKind.DIRECT, null, true, true, false,
                        false, SOON, requestId),
                new MyAccessSource(DatasourcePermissionSourceKind.GROUP, "Analysts", true, false,
                        false, false, LATER, null),
                new MyAccessSource(DatasourcePermissionSourceKind.GROUP, "oncall", true, false,
                        false, false, null, null));
    }

    @Test
    void aStandingDirectGrantIsNotJitRequestable() {
        when(permissionLookupService.findContributionsForUser(userId)).thenReturn(List.of(
                direct(datasourceId, null, null), group(datasourceId, "analysts", LATER)));

        assertThat(service.overview(organizationId, userId).datasources().get(0).jitRequestable())
                .isFalse();
    }

    @Test
    void aTimeBoxedDirectGrantOrAStandingGroupGrantIsJitRequestable() {
        when(permissionLookupService.findContributionsForUser(userId)).thenReturn(List.of(
                direct(datasourceId, SOON, null), group(datasourceId, "analysts", null),
                group(otherDatasourceId, "analysts", null)));

        assertThat(service.overview(organizationId, userId).datasources())
                .hasSize(2).allMatch(MyDatasourceAccess::jitRequestable);
    }

    @Test
    void overviewLeavesOutDatasourcesThatAreInactiveOrElsewhere() {
        when(permissionLookupService.findContributionsForUser(userId)).thenReturn(List.of(
                direct(UUID.randomUUID(), null, null)));

        assertThat(service.overview(organizationId, userId).datasources()).isEmpty();
    }

    @Test
    void overviewFlagsAQueryAdminWithoutGrants() {
        when(permissionLookupService.findContributionsForUser(userId)).thenReturn(List.of());
        when(rolePermissionHolderLookupService.findUserIdsWithPermission(organizationId,
                Permission.QUERY_ADMIN)).thenReturn(List.of(UUID.randomUUID(), userId));

        var overview = service.overview(organizationId, userId);

        assertThat(overview.queryAdmin()).isTrue();
        assertThat(overview.datasources()).isEmpty();
    }

    @Test
    void detailOfADatasourceThatIsNotActiveInTheOrganizationIsNotFound() {
        assertThatThrownBy(() -> service.datasource(organizationId, userId, UUID.randomUUID()))
                .isInstanceOf(DatasourceNotFoundException.class);
        verifyNoInteractions(explorerService);
    }

    @Test
    void detailWithoutAGrantIsNotFoundEvenForAQueryAdmin() {
        when(explorerService.explain(organizationId, userId, datasourceId))
                .thenReturn(ungranted());

        assertThatThrownBy(() -> service.datasource(organizationId, userId, datasourceId))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void detailMapsGrantIdsToSourcePositions() {
        when(explorerService.explain(organizationId, userId, datasourceId))
                .thenReturn(explanation());

        var detail = service.datasource(organizationId, userId, datasourceId);

        var access = detail.access();
        assertThat(access.name()).isEqualTo("prod");
        assertThat(access.dbType()).isEqualTo(DbType.POSTGRESQL);
        assertThat(access.canRead()).isTrue();
        assertThat(access.canWrite()).isTrue();
        assertThat(access.canDdl()).isFalse();
        assertThat(access.canBreakGlass()).isFalse();
        assertThat(access.expiresAt()).isEqualTo(LATER);
        assertThat(access.jitRequestable()).isTrue();
        assertThat(access.sources()).containsExactly(
                new MyAccessSource(DatasourcePermissionSourceKind.DIRECT, null, true, true, false,
                        false, SOON, requestId),
                new MyAccessSource(DatasourcePermissionSourceKind.GROUP, "analysts", true, false,
                        false, false, LATER, null),
                new MyAccessSource(DatasourcePermissionSourceKind.GROUP, "oncall", false, false,
                        false, false, LATER, null));
        assertThat(detail.allowedSchemas().unrestricted()).isTrue();
        assertThat(detail.allowedTables().unrestricted()).isFalse();
        assertThat(detail.allowedTables().entries())
                .containsExactly(new Entry("public.orders", List.of(0, 2)));
        assertThat(detail.deniedSchemas()).containsExactly(new Entry("hr", List.of(1)));
        assertThat(detail.deniedTables()).containsExactly(new Entry("public.salaries", List.of(1)));
        assertThat(detail.deniedColumns()).containsExactly(new Entry("users.ssn", List.of(0)));
        assertThat(detail.restrictedColumns())
                .containsExactly(new Entry("users.phone", List.of(0, 1, 2)));
        assertThat(detail.deniedShapes()).containsExactly(new Entry("CTE", List.of(2)));
        assertThat(detail.rowCap()).isEqualTo(new Limit(50, List.of(1)));
        assertThat(detail.bytesScannedLimit()).isEqualTo(new Limit(1024, List.of(0)));
    }

    @Test
    void detailListsATableOnceWithItsLowestRowLimit() {
        when(explorerService.explain(organizationId, userId, datasourceId))
                .thenReturn(explanation());

        var detail = service.datasource(organizationId, userId, datasourceId);

        assertThat(detail.tableRowLimits()).containsExactly(new TableRowLimit("public", "orders", 10),
                new TableRowLimit(null, "orders", 500));
    }

    @Test
    void detailNamesMaskedColumnsAndFilteredTablesOnceAcrossPoliciesAndLifecycleRules() {
        when(explorerService.explain(organizationId, userId, datasourceId))
                .thenReturn(explanation());

        var detail = service.datasource(organizationId, userId, datasourceId);

        assertThat(detail.maskedColumns()).containsExactly("users.email", "users.birthday");
        assertThat(detail.rowFilteredTables()).containsExactly("orders", "archive");
    }

    @Test
    void detailWithoutOverridesHasNoLimitSources() {
        when(explorerService.explain(organizationId, userId, datasourceId))
                .thenReturn(standingOnly());

        var detail = service.datasource(organizationId, userId, datasourceId);

        assertThat(detail.rowCap()).isEqualTo(new Limit(1000, List.of()));
        assertThat(detail.bytesScannedLimit()).isNull();
        assertThat(detail.access().jitRequestable()).isFalse();
        assertThat(detail.access().expiresAt()).isNull();
    }

    /** The disclosure boundary: what the admin explorer knows and the caller must not be told. */
    @Test
    void detailCarriesNoPolicyInternalsForeignGroupsOrIdentities() {
        var explanation = explanation();
        when(explorerService.explain(organizationId, userId, datasourceId)).thenReturn(explanation);

        var json = JsonMapper.builder().build()
                .writeValueAsString(service.datasource(organizationId, userId, datasourceId));

        assertThat(json).contains("users.email", "analysts");
        assertThat(json).doesNotContain(
                explanation.maskedColumns().get(0).policyId().toString(),
                explanation.revealedMasks().get(0).policyId().toString(),
                explanation.rowSecurity().get(0).predicate().policyId().toString(),
                explanation.tableRowLimits().get(0).policyId().toString(),
                explanation.retentionMasks().get(0).policyId().toString(),
                explanation.softDeleteFilters().get(0).policyId().toString());
        assertThat(json).doesNotContain(directId.toString(), analystsGrantId.toString(),
                oncallGrantId.toString(), analystsId.toString(), oncallId.toString(),
                foreignGroupId.toString(), userId.toString());
        assertThat(json).doesNotContain("HASH", "PARTIAL", "visible_suffix", "users.nickname",
                "tenant_region", "user.region", "EU-SECRET", "deleted_at", "EQUALS", "OVERRIDE",
                "finance-secret", "dana@example.com", "Dana Okonkwo");
        assertThat(json).doesNotContainIgnoringCase("matched")
                .doesNotContainIgnoringCase("revealed").doesNotContainIgnoringCase("strategy")
                .doesNotContainIgnoringCase("policy");
    }

    private DatasourcePermissionContribution direct(UUID datasource, Instant expiresAt, UUID request) {
        return new DatasourcePermissionContribution(DatasourcePermissionSourceKind.DIRECT,
                UUID.randomUUID(), userId, datasource, null, null, true, true, false, false,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null,
                expiresAt, request);
    }

    private DatasourcePermissionContribution group(UUID datasource, String name, Instant expiresAt) {
        return new DatasourcePermissionContribution(DatasourcePermissionSourceKind.GROUP,
                UUID.randomUUID(), userId, datasource, UUID.randomUUID(), name, true, false, false,
                false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                null, expiresAt, null);
    }

    private EffectivePermissionExplanation explanation() {
        var matchedBy = List.of(new AccessTargetMatch(AccessTargetMatchKind.GROUP,
                foreignGroupId.toString()));
        return new EffectivePermissionExplanation(userId, "dana@example.com", "Dana Okonkwo",
                datasourceId, "prod", DbType.POSTGRESQL, true, false, LATER,
                // Out of order on purpose: the projection sorts, and the indexes must follow.
                List.of(grant(oncallGrantId, oncallId, "oncall"),
                        new Grant(directId, DatasourcePermissionSourceKind.DIRECT, null, null, SOON,
                                null, 1024L, requestId),
                        grant(analystsGrantId, analystsId, "analysts")),
                List.of(new Capability(CapabilityKind.READ, true, List.of(directId, analystsGrantId)),
                        new Capability(CapabilityKind.WRITE, true, List.of(directId)),
                        new Capability(CapabilityKind.DDL, false, List.of()),
                        new Capability(CapabilityKind.BREAK_GLASS, false, List.of())),
                new Scope(true, List.of()),
                new Scope(false, List.of(new AttributedValue("public.orders",
                        List.of(oncallGrantId, directId)))),
                List.of(new AttributedValue("users.phone",
                        List.of(oncallGrantId, directId, analystsGrantId))),
                List.of(new AttributedValue("users.ssn", List.of(directId))),
                List.of(new AttributedValue("hr", List.of(analystsGrantId))),
                List.of(new AttributedValue("public.salaries", List.of(analystsGrantId))),
                List.of(new AttributedValue("CTE", List.of(oncallGrantId))),
                new RowCap(50, RowCapSource.OVERRIDE, 50, 1000, 10_000, List.of(analystsGrantId)),
                new BytesScannedLimit(1024L, List.of(directId)),
                List.of(rowLimit("Public", "Orders", 100, matchedBy),
                        rowLimit("public", "orders", 10, matchedBy),
                        rowLimit("public", "orders", 40, matchedBy),
                        rowLimit(null, "orders", 500, matchedBy)),
                List.of(new ResolvedColumnMask(UUID.randomUUID(), "users.email",
                        MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"))),
                List.of(new RevealedColumnMask(UUID.randomUUID(), "users.nickname",
                        MaskingStrategy.FULL, matchedBy)),
                List.of(new ExplainedRowSecurityPredicate(new ResolvedRowSecurityPredicate(
                        UUID.randomUUID(), "orders", "tenant_region", RowSecurityOperator.EQUALS,
                        List.of("EU-SECRET")), RowSecurityValueType.VARIABLE, "user.region",
                        matchedBy)),
                List.of(new ColumnMaskDirective("Users.Email", MaskingStrategy.HASH, Map.of(),
                                UUID.randomUUID()),
                        new ColumnMaskDirective("users.birthday", MaskingStrategy.HASH, Map.of(),
                                UUID.randomUUID())),
                List.of(new RowSecurityDirective(UUID.randomUUID(), "archive", "deleted_at",
                        RowSecurityOperator.IS_NULL, List.of())),
                Map.of(analystsId, "analysts", oncallId, "oncall", foreignGroupId,
                        "finance-secret"));
    }

    private static ApplicableRowLimitPolicy rowLimit(String schema, String table, int maxRows,
                                                     List<AccessTargetMatch> matchedBy) {
        return new ApplicableRowLimitPolicy(UUID.randomUUID(), schema, table, maxRows, matchedBy);
    }

    private EffectivePermissionExplanation standingOnly() {
        return minimal(true, List.of(new Grant(directId, DatasourcePermissionSourceKind.DIRECT, null,
                null, null, null, null, null)));
    }

    private EffectivePermissionExplanation ungranted() {
        return minimal(false, List.of());
    }

    private EffectivePermissionExplanation minimal(boolean hasGrant, List<Grant> grants) {
        return new EffectivePermissionExplanation(userId, "dana@example.com", "Dana Okonkwo",
                datasourceId, "prod", DbType.POSTGRESQL, hasGrant, true, null, grants, List.of(),
                new Scope(true, List.of()), new Scope(true, List.of()), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                new RowCap(1000, RowCapSource.DATASOURCE_CAP, null, 1000, 10_000, List.of()), null,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), Map.of());
    }

    private static Grant grant(UUID grantId, UUID groupId, String groupName) {
        return new Grant(grantId, DatasourcePermissionSourceKind.GROUP, groupId, groupName, LATER,
                null, null, null);
    }
}
