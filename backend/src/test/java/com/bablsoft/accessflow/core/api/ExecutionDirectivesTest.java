package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExecutionDirectivesTest {

    @Test
    void nullListsBecomeEmpty() {
        var directives = new ExecutionDirectives(null, null, null);

        assertThat(directives.columnMasks()).isEmpty();
        assertThat(directives.rowSecurityPredicates()).isEmpty();
        assertThat(directives.softDeletes()).isEmpty();
    }

    @Test
    void listsAreCopiedAndUnmodifiable() {
        var masks = new ArrayList<>(List.of(new ColumnMaskDirective("users.email",
                MaskingStrategy.EMAIL, Map.of(), UUID.randomUUID())));
        var softDelete = new SoftDeleteDirective(UUID.randomUUID(), "orders", "deleted_at");

        var directives = new ExecutionDirectives(masks, List.of(), List.of(softDelete));
        masks.clear();

        assertThat(directives.columnMasks()).hasSize(1);
        assertThat(directives.softDeletes()).containsExactly(softDelete);
        assertThatThrownBy(() -> directives.softDeletes().add(softDelete))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
