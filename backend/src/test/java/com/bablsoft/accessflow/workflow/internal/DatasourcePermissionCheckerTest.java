package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.QueryShape;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DatasourcePermissionCheckerTest {

    @Test
    void hasCapabilityMapsQueryTypeToFlag() {
        assertThat(DatasourcePermissionChecker.hasCapability(
                perm(true, false, false), QueryType.SELECT)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(
                perm(false, true, false), QueryType.INSERT)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(
                perm(false, true, false), QueryType.UPDATE)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(
                perm(false, true, false), QueryType.DELETE)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(
                perm(false, false, true), QueryType.DDL)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(
                perm(true, true, true), QueryType.OTHER)).isFalse();
        assertThat(DatasourcePermissionChecker.hasCapability(
                perm(false, true, true), QueryType.SELECT)).isFalse();
    }

    @Test
    void noAllowListMeansEverythingAllowed() {
        var rejected = DatasourcePermissionChecker.rejectedTables(
                perm(List.of(), List.of()), Set.of("orders", "users"));
        assertThat(rejected).isEmpty();
    }

    @Test
    void emptyReferencedTablesNeverRejected() {
        var rejected = DatasourcePermissionChecker.rejectedTables(
                perm(List.of("public"), List.of("orders")), Set.of());
        assertThat(rejected).isEmpty();
    }

    @Test
    void tableAllowListAdmitsListedTablesOnly() {
        var rejected = DatasourcePermissionChecker.rejectedTables(
                perm(List.of(), List.of("orders")), Set.of("orders", "secrets"));
        assertThat(rejected).containsExactly("secrets");
    }

    /** An engine with case-sensitive names reports the table as written. */
    @Test
    void anAllowListEntryCoversAReferenceInAnotherCase() {
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of(), List.of("Users"),
                Set.of("Users", "\"Orders\""))).containsExactly("\"Orders\"");
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of(), List.of("users"),
                Set.of("USERS"))).isEmpty();
    }

    /** The marker an engine reports when it cannot name a table: no entry covers it. */
    @Test
    void theAnyTableMarkerIsNeverCoveredByAnAllowList() {
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of("public"),
                List.of("users", "public.orders"), Set.of("users", "*"))).containsExactly("*");
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of(), List.of(), Set.of("*")))
                .isEmpty();
    }

    @Test
    void schemaAllowListAdmitsSchemaQualifiedTables() {
        var rejected = DatasourcePermissionChecker.rejectedTables(
                perm(List.of("public"), List.of()), Set.of("public.orders", "private.secrets"));
        assertThat(rejected).containsExactly("private.secrets");
    }

    @Test
    void normalizeStripsQuotesAndLowercases() {
        assertThat(DatasourcePermissionChecker.normalizeList(List.of("\"Public\"", "`Orders`", "[x]")))
                .containsExactly("public", "orders", "x");
        assertThat(DatasourcePermissionChecker.normalizeList(null)).isEmpty();
        assertThat(DatasourcePermissionChecker.normalizeList(java.util.Arrays.asList((String) null)))
                .isEmpty();
    }

    @Test
    void primitiveHasCapabilityOverloadMatchesViewOverload() {
        assertThat(DatasourcePermissionChecker.hasCapability(true, false, false,
                QueryType.SELECT)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(false, true, false,
                QueryType.DELETE)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(false, false, true,
                QueryType.DDL)).isTrue();
        assertThat(DatasourcePermissionChecker.hasCapability(true, false, false,
                QueryType.UPDATE)).isFalse();
        assertThat(DatasourcePermissionChecker.hasCapability(true, true, true,
                QueryType.OTHER)).isFalse();
    }

    @Test
    void listRejectedTablesOverloadMatchesViewOverload() {
        assertThat(DatasourcePermissionChecker.rejectedTables(null, null, Set.of("orders")))
                .isEmpty();
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of("public"), List.of("orders"),
                Set.of("orders", "public.users", "private.secrets")))
                .containsExactly("private.secrets");
    }

    private DatasourceUserPermissionView perm(boolean canRead, boolean canWrite, boolean canDdl) {
        return new DatasourceUserPermissionView(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), canRead, canWrite, canDdl, false,
                List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(), null, null);
    }

    private DatasourceUserPermissionView perm(List<String> allowedSchemas, List<String> allowedTables) {
        return new DatasourceUserPermissionView(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), true, true, true, true,
                allowedSchemas, allowedTables, List.of(), null, List.of(), List.of(), List.of(), null, null);
    }

    @Test
    void rejectedShapesReadsTheMergedDenyListAndShapeNamesAreOrdered() {
        var permission = new DatasourceUserPermissionView(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), true, false, false, false, List.of(), List.of(), List.of(), null,
                List.of(), List.of(), List.of(QueryShape.SUBQUERY, QueryShape.JOIN), null, null);
        var parsed = new SqlParseResult(QueryType.SELECT, false, List.of("sql"), Set.of(), false,
                false, Set.of(), true, Set.of(QueryShape.SUBQUERY, QueryShape.JOIN, QueryShape.CTE), true);

        var rejected = DatasourcePermissionChecker.rejectedShapes(permission, parsed);

        assertThat(DatasourcePermissionChecker.shapeNames(rejected)).containsExactly("JOIN", "SUBQUERY");
    }

    @Test
    void coveringEntryNamesTheTableEntryThatMatched() {
        assertThat(DatasourcePermissionChecker.coveringEntry(List.of(), List.of("public.payments"),
                "public.payments")).isEqualTo("public.payments");
    }

    @Test
    void coveringEntryNamesTheSchemaWhenOnlyTheSchemaIsListed() {
        assertThat(DatasourcePermissionChecker.coveringEntry(List.of("public"), List.of(),
                "public.payments")).isEqualTo("public");
    }

    @Test
    void coveringEntryIsNullWhenNothingCoversTheTable() {
        assertThat(DatasourcePermissionChecker.coveringEntry(List.of("reporting"),
                List.of("orders"), "public.payments")).isNull();
    }

    @Test
    void coveringEntryDoesNotTreatABareTableAsSchemaQualified() {
        assertThat(DatasourcePermissionChecker.coveringEntry(List.of("payments"), List.of(),
                "payments")).isNull();
    }

    @Test
    void coveringEntryAgreesWithRejectedTables() {
        var schemas = List.of("public");
        var tables = List.of("reporting.summary");
        for (var table : List.of("public.payments", "reporting.summary", "audit.trail")) {
            boolean covered = DatasourcePermissionChecker.coveringEntry(schemas, tables, table)
                    != null;
            boolean allowed = DatasourcePermissionChecker
                    .rejectedTables(schemas, tables, Set.of(table)).isEmpty();
            assertThat(covered).as(table).isEqualTo(allowed);
        }
    }

    @Test
    void rejectedColumnsReadsThePermissionDenyList() {
        var permission = new com.bablsoft.accessflow.core.api.DatasourceUserPermissionView(
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
                java.util.UUID.randomUUID(), true, false, false, false, null, null, null,
                List.of("users.ssn"), List.of(), List.of(), List.of(), null, null);
        var parsed = new com.bablsoft.accessflow.core.api.SqlParseResult(
                com.bablsoft.accessflow.core.api.QueryType.SELECT, false, List.of("sql"),
                Set.of("users"), false, false, Set.of(
                        com.bablsoft.accessflow.core.api.ColumnReference.wildcard(Set.of("users"))),
                true);

        assertThat(DatasourcePermissionChecker.rejectedColumns(permission, parsed))
                .containsExactly("users.ssn");
    }

    @Test
    void deniedTableCarvesAnExceptionOutOfASchemaAllowList() {
        var permission = denying(List.of("crm"), List.of(), List.of(), List.of("crm.salary"));

        assertThat(DatasourcePermissionChecker.blockedTables(permission, Set.of("crm.customer")))
                .isEmpty();
        assertThat(DatasourcePermissionChecker.blockedTables(permission, Set.of("crm.salary")))
                .containsExactly("crm.salary");
        assertThat(DatasourcePermissionChecker.deniedTables(permission,
                Set.of("crm.customer", "crm.salary"))).containsExactly("crm.salary");
    }

    @Test
    void tableAddedLaterUnderAnAllowedSchemaIsPermitted() {
        var permission = denying(List.of("crm"), List.of(), List.of(), List.of("crm.salary"));

        assertThat(DatasourcePermissionChecker.blockedTables(permission, Set.of("crm.new_table")))
                .isEmpty();
    }

    @Test
    void denialAppliesWithoutAnyAllowList() {
        var permission = denying(List.of(), List.of(), List.of(), List.of("crm.salary"));

        assertThat(DatasourcePermissionChecker.rejectedTables(permission, Set.of("crm.salary")))
                .isEmpty();
        assertThat(DatasourcePermissionChecker.deniedTables(permission, Set.of("crm.salary")))
                .containsExactly("crm.salary");
        assertThat(DatasourcePermissionChecker.blockedTables(permission,
                Set.of("crm.salary", "crm.customer"))).containsExactly("crm.salary");
    }

    @Test
    void deniedSchemaRejectsEveryTableInIt() {
        var permission = denying(List.of(), List.of(), List.of("hr"), List.of());

        assertThat(DatasourcePermissionChecker.deniedTables(permission,
                Set.of("hr.salary", "crm.customer"))).containsExactly("hr.salary");
    }

    @Test
    void blockedTablesUnionsTheAllowListAndTheDenyList() {
        var permission = denying(List.of("crm"), List.of(), List.of(), List.of("crm.salary"));

        assertThat(DatasourcePermissionChecker.blockedTables(permission,
                Set.of("crm.salary", "hr.payroll", "crm.customer")))
                .containsExactly("crm.salary", "hr.payroll");
    }

    @Test
    void noDenyListDeniesNothing() {
        var permission = denying(List.of(), List.of(), null, null);

        assertThat(DatasourcePermissionChecker.deniedTables(permission, Set.of("crm.salary")))
                .isEmpty();
    }

    private DatasourceUserPermissionView denying(List<String> allowedSchemas,
                                                 List<String> allowedTables,
                                                 List<String> deniedSchemas,
                                                 List<String> deniedTables) {
        return new DatasourceUserPermissionView(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), true, true, true, false, allowedSchemas, allowedTables,
                List.of(), null, deniedSchemas, deniedTables, List.of(), null, null);
    }

    /** What the relational parser reports for a function that runs SQL text ("*"). */
    @Test
    void aTableThatCannotBeNamedIsRefusedUnderAnAllowListAndUnderADenyList() {
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of("public"), List.of(),
                Set.of("*"))).containsExactly("*");
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of(), List.of("public.orders"),
                Set.of("public.orders", "*"))).containsExactly("*");
        assertThat(DatasourcePermissionChecker.rejectedTables(List.of(), List.of(), Set.of("*")))
                .isEmpty();

        var denyingATable = denying(List.of(), List.of(), List.of(), List.of("crm.salary"));
        assertThat(DatasourcePermissionChecker.deniedTables(denyingATable, Set.of("*")))
                .containsExactly("*");
        var denyingASchema = denying(List.of(), List.of(), List.of("payroll"), List.of());
        assertThat(DatasourcePermissionChecker.deniedTables(denyingASchema, Set.of("*")))
                .containsExactly("*");
    }
}
