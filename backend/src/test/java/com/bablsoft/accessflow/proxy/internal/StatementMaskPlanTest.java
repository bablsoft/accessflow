package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnRefKeys;
import com.bablsoft.accessflow.proxy.internal.StatementMaskAnalyzer.MaskRef;
import com.bablsoft.accessflow.proxy.internal.StatementMaskAnalyzer.Taint;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class StatementMaskPlanTest {

    private static final MaskRef SSN = new MaskRef(ColumnRefKeys.parse("users.ssn"), null);
    private static final MaskRef PAY = new MaskRef(ColumnRefKeys.parse("users.salary"), null);

    @Test
    void noneLeavesEveryColumnToTheMetadata() {
        assertThat(StatementMaskPlan.NONE.resolve(new String[0])).isEmpty();
        assertThat(StatementMaskPlan.NONE.resolve(new String[] {"a", null})).containsOnly(Taint.NONE);
    }

    @Test
    void maskingAllPutsEveryMaskUnderEveryColumnAsADerivedValue() {
        var taints = StatementMaskPlan.maskingAll(List.of(SSN, PAY, SSN)).resolve(new String[] {"a", "b"});

        assertThat(taints).hasSize(2);
        assertThat(taints).allSatisfy(taint -> {
            assertThat(taint.derived()).isTrue();
            assertThat(taint.masks()).containsExactlyInAnyOrder(SSN, PAY);
        });
    }

    @Test
    void taintsCombineTheirMasksAndStayDerivedOnceEitherIs() {
        var own = Taint.of(Set.of(SSN), false);
        var computed = Taint.of(Set.of(PAY), true);

        assertThat(Taint.of(Set.of(), true)).isSameAs(Taint.NONE);
        assertThat(own.plus(Taint.NONE)).isSameAs(own);
        assertThat(Taint.NONE.plus(own)).isSameAs(own);
        assertThat(own.plus(computed).masks()).containsExactlyInAnyOrder(SSN, PAY);
        assertThat(own.plus(computed).derived()).isTrue();
        assertThat(own.plus(own).derived()).isFalse();
        assertThat(own.asDerived().derived()).isTrue();
        assertThat(computed.asDerived()).isSameAs(computed);
        assertThat(Taint.NONE.asDerived()).isSameAs(Taint.NONE);
    }
}
