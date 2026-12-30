package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QueryListFilterTest {

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();

    @Test
    void shorterConstructorsLeaveTheDatasourceRestrictionOff() {
        assertThat(new QueryListFilter(null, null, null, null, null, null, null, "app").datasourceIds()).isNull();
        assertThat(new QueryListFilter(null, null, null, null, null, null, null).datasourceIds()).isNull();
    }

    @Test
    void shorterConstructorsKeepTheRunsOfRecurringSeries() {
        assertThat(new QueryListFilter(null, null, null, null, null, null, null, "app").excludeOccurrences()).isFalse();
        assertThat(new QueryListFilter(null, null, null, null, null, null, null).excludeOccurrences()).isFalse();
    }

    @Test
    void restrictingKeepsTheOccurrenceExclusion() {
        var filter = new QueryListFilter(null, null, null, null, null, null, null, null, null, true);

        assertThat(filter.restrictedTo(Set.of(A)).excludeOccurrences()).isTrue();
    }

    @Test
    void restrictingAnUnrestrictedFilterTakesTheAllowedSet() {
        var filter = new QueryListFilter(UUID.randomUUID(), null, A, null, null, null, null, "app");

        var restricted = filter.restrictedTo(Set.of(A, B));

        assertThat(restricted.datasourceIds()).containsExactlyInAnyOrder(A, B);
        assertThat(restricted.datasourceId()).isEqualTo(A);
        assertThat(restricted.applicationName()).isEqualTo("app");
    }

    @Test
    void restrictingARestrictedFilterIntersects() {
        var filter = new QueryListFilter(null, null, null, null, null, null, null, null, Set.of(A, B),
                false);

        assertThat(filter.restrictedTo(Set.of(B)).datasourceIds()).containsExactly(B);
        assertThat(filter.restrictedTo(Set.of()).datasourceIds()).isEmpty();
    }

    @Test
    void theRestrictionIsCopied() {
        var ids = new HashSet<>(Set.of(A));
        var filter = new QueryListFilter(null, null, null, null, null, null, null, null, ids, false);
        ids.add(B);

        assertThat(filter.datasourceIds()).containsExactly(A);
    }
}
