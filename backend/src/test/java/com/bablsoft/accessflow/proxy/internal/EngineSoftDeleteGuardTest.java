package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EngineSoftDeleteGuardTest {

    private static final List<SoftDeleteDirective> ORDERS = List.of(
            new SoftDeleteDirective(UUID.randomUUID(), "orders", "deleted_at"));

    private static SqlParseResult parsed(QueryType type, Set<String> tables) {
        return new SqlParseResult(type, false, List.of("statement"), tables, true, false,
                Set.of(), false);
    }

    private static boolean refused(QueryType submitted, QueryType parsedType, Set<String> tables,
                                   List<SoftDeleteDirective> softDeletes) {
        return EngineSoftDeleteGuard.deletesFromProtectedTable(submitted,
                parsed(parsedType, tables), softDeletes);
    }

    @Test
    void aDeleteFromTheProtectedTableIsRefused() {
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("orders"), ORDERS)).isTrue();
    }

    @Test
    void aDeleteFromAnotherTableIsLeftAlone() {
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("invoices"), ORDERS))
                .isFalse();
    }

    @Test
    void nothingIsRefusedWithoutASoftDeletePolicy() {
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("orders"), List.of()))
                .isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = QueryType.class, names = "DELETE", mode = EnumSource.Mode.EXCLUDE)
    void aStatementThatDeletesNothingIsLeftAlone(QueryType type) {
        assertThat(refused(type, type, Set.of("orders"), ORDERS)).isFalse();
    }

    /** Either reading is enough: the caller's label may be stale, the engine's is of the text. */
    @Test
    void aDeleteByEitherReadingIsRefused() {
        assertThat(refused(QueryType.UPDATE, QueryType.DELETE, Set.of("orders"), ORDERS)).isTrue();
        assertThat(refused(QueryType.DELETE, QueryType.UPDATE, Set.of("orders"), ORDERS)).isTrue();
    }

    @Test
    void aDeleteThatNamesNoTableIsRefused() {
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of(), ORDERS)).isTrue();
    }

    @Test
    void aDeleteFromATableTheEngineCannotNameIsRefused() {
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("*"), ORDERS)).isTrue();
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("invoices", "*"), ORDERS))
                .isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "orders, ORDERS",
            "orders, sales.orders",
            "sales.orders, orders",
            "sales.orders, db.sales.orders",
            "sales.orders, other.orders",
            "orders, `orders`",
            "orders, \"Orders\"",
            "orders, [sales].[orders]",
    })
    void theTableIsMatchedOnItsLastSegmentWhateverItsCaseOrQuoting(String policyTable,
                                                                   String referenced) {
        var softDeletes = List.of(
                new SoftDeleteDirective(UUID.randomUUID(), policyTable, "deleted_at"));

        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of(referenced), softDeletes))
                .isTrue();
    }

    /** A statement that deletes from one table and writes to a protected one is refused whole. */
    @Test
    void aMixedStatementThatTouchesTheProtectedTableIsRefused() {
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("invoices", "orders"),
                ORDERS)).isTrue();
    }

    @Test
    void anyOneOfSeveralPoliciesIsEnough() {
        var softDeletes = List.of(
                new SoftDeleteDirective(UUID.randomUUID(), "customers", "deleted_at"),
                new SoftDeleteDirective(UUID.randomUUID(), "orders", "removed_at"));

        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("orders"), softDeletes))
                .isTrue();
        assertThat(refused(QueryType.DELETE, QueryType.DELETE, Set.of("invoices"), softDeletes))
                .isFalse();
    }
}
