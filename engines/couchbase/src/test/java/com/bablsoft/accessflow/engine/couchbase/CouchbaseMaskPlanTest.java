package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.couchbase.CouchbaseMaskPlan.Mask;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CouchbaseMaskPlanTest {

    @Test
    void noPlanLeavesTheMapperAsItWas() {
        var none = CouchbaseMaskPlan.NONE;
        assertThat(none.active()).isFalse();
        assertThat(none.unwrap()).isTrue();
        assertThat(none.maskAll()).isFalse();
        assertThat(none.relocated()).isFalse();
        assertThat(none.columns()).isEmpty();
        assertThat(none.names()).isEmpty();
        assertThat(none.fields()).isEmpty();
    }

    @Test
    void aWholeMaskKeepsFieldNamesAndAnOpaqueOneDoesNot() {
        var id = UUID.randomUUID();
        var whole = CouchbaseMaskPlan.maskingAll(Set.of(id));
        assertThat(whole.active()).isTrue();
        assertThat(whole.maskAll()).isTrue();
        assertThat(whole.opaque()).isFalse();
        assertThat(whole.unwrap()).isFalse();
        assertThat(whole.policyIds()).containsExactly(id);

        var opaque = CouchbaseMaskPlan.opaque(Set.of(id));
        assertThat(opaque.maskAll()).isTrue();
        assertThat(opaque.opaque()).isTrue();
        assertThat(opaque.policyIds()).containsExactly(id);
    }

    @Test
    void aPlanDoesNotChangeWithTheMapsItWasBuiltFrom() {
        var columns = new HashMap<String, Mask>();
        columns.put("x", Mask.full(Set.of()));
        var plan = new CouchbaseMaskPlan(true, false, false, false, true, false, false, columns,
                Map.of(), Map.of(), Set.of());
        columns.clear();
        assertThat(plan.columns()).containsOnlyKeys("x");
    }

    @Test
    void masksRenderAlikeWhenStrategyAndParametersMatch() {
        var a = new Mask(MaskingStrategy.PARTIAL, Map.of("visible_suffix", "2"),
                Set.of(UUID.randomUUID()));
        var b = new Mask(MaskingStrategy.PARTIAL, Map.of("visible_suffix", "2"), Set.of());
        var c = new Mask(MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"), Set.of());
        assertThat(a.rendersLike(b)).isTrue();
        assertThat(a.rendersLike(c)).isFalse();
        assertThat(a.rendersLike(Mask.full(Set.of()))).isFalse();
        assertThat(Mask.full(Set.of()).strategy()).isEqualTo(MaskingStrategy.FULL);
    }
}
