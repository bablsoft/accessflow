package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TableAccessScopeTest {

    @Test
    void unrestrictedPermitsEveryNamedTable() {
        var scope = TableAccessScope.unrestricted();

        assertThat(scope.isUnrestricted()).isTrue();
        assertThat(scope.permits("orders")).isTrue();
        assertThat(scope.permits("shop.orders")).isTrue();
    }

    @Test
    void blankReferenceIsNeverPermitted() {
        assertThat(TableAccessScope.unrestricted().permits(null)).isFalse();
        assertThat(TableAccessScope.unrestricted().permits("  ")).isFalse();
        assertThat(TableAccessScope.unrestricted().permits("``")).isFalse();
    }

    @Test
    void listsAreNormalizedOnConstruction() {
        var scope = new TableAccessScope(List.of(" `Shop` "), List.of("\"HR\".[People]", " "),
                List.of("Audit", "audit"), null);

        assertThat(scope.allowedSchemas()).containsExactly("shop");
        assertThat(scope.allowedTables()).containsExactly("hr.people");
        assertThat(scope.deniedSchemas()).containsExactly("audit");
        assertThat(scope.deniedTables()).isEmpty();
        assertThat(scope.isUnrestricted()).isFalse();
    }

    @Test
    void anAllowedSchemaCoversItsQualifiedTablesOnly() {
        var scope = new TableAccessScope(List.of("shop"), List.of(), List.of(), List.of());

        assertThat(scope.permits("shop.orders")).isTrue();
        assertThat(scope.permits("`Shop`.`Orders`")).isTrue();
        assertThat(scope.permits("hr.people")).isFalse();
        // A bare reference carries no schema, so a schema entry cannot cover it.
        assertThat(scope.permits("orders")).isFalse();
    }

    @Test
    void anAllowedTableCoversExactlyTheSpellingItNames() {
        var scope = new TableAccessScope(List.of(), List.of("shop.orders", "customers"), List.of(),
                List.of());

        assertThat(scope.permits("shop.orders")).isTrue();
        assertThat(scope.permits("orders")).isFalse();
        assertThat(scope.permits("customers")).isTrue();
        assertThat(scope.permits("shop.customers")).isFalse();
    }

    @Test
    void aDenialBeatsTheAllowList() {
        var scope = new TableAccessScope(List.of("shop"), List.of(), List.of(), List.of("salaries"));

        assertThat(scope.permits("shop.orders")).isTrue();
        assertThat(scope.permits("shop.salaries")).isFalse();
    }

    @Test
    void aDeniedSchemaRefusesItsTablesAndEveryBareReference() {
        var scope = new TableAccessScope(List.of(), List.of(), List.of("hr"), List.of());

        assertThat(scope.isUnrestricted()).isFalse();
        assertThat(scope.permits("hr.people")).isFalse();
        assertThat(scope.permits("shop.orders")).isTrue();
        // Unqualified: the gate cannot tell which schema the name resolves to.
        assertThat(scope.permits("orders")).isFalse();
    }

    @Test
    void ofCopiesTheFourTableListsOfAPermission() {
        var permission = new DatasourceUserPermissionView(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), true, false, false, false, List.of("shop"), List.of("hr.people"),
                List.of("shop.orders.card"), List.of("shop.orders.cvv"), List.of("audit"),
                List.of("shop.salaries"), List.of(), null, null);

        var scope = TableAccessScope.of(permission);

        assertThat(scope.allowedSchemas()).containsExactly("shop");
        assertThat(scope.allowedTables()).containsExactly("hr.people");
        assertThat(scope.deniedSchemas()).containsExactly("audit");
        assertThat(scope.deniedTables()).containsExactly("shop.salaries");
    }
}
