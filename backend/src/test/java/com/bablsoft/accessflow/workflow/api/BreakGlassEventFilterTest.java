package com.bablsoft.accessflow.workflow.api;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BreakGlassEventFilterTest {

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();

    @Test
    void theShortConstructorAndEmptyCarryNoRestriction() {
        assertThat(new BreakGlassEventFilter(null, A, null, null, null).datasourceIds()).isNull();
        assertThat(BreakGlassEventFilter.empty().datasourceIds()).isNull();
    }

    @Test
    void anUnrestrictedFilterTakesTheAllowedSet() {
        var filter = new BreakGlassEventFilter(BreakGlassStatus.PENDING_REVIEW, A, null, null, null)
                .restrictedTo(Set.of(B));

        assertThat(filter.datasourceIds()).containsExactly(B);
        assertThat(filter.status()).isEqualTo(BreakGlassStatus.PENDING_REVIEW);
        assertThat(filter.datasourceId()).isEqualTo(A);
    }

    @Test
    void aRestrictedFilterKeepsOnlyTheIntersection() {
        var filter = new BreakGlassEventFilter(null, null, null, null, null, Set.of(A, B))
                .restrictedTo(Set.of(B));

        assertThat(filter.datasourceIds()).containsExactly(B);
    }

    @Test
    void theRestrictionIsCopied() {
        var ids = new HashSet<>(Set.of(A));
        var filter = new BreakGlassEventFilter(null, null, null, null, null, ids);
        ids.add(B);

        assertThat(filter.datasourceIds()).containsExactly(A);
    }
}
