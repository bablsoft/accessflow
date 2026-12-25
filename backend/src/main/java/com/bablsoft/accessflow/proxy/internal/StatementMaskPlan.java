package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.proxy.internal.StatementMaskAnalyzer.MaskRef;
import com.bablsoft.accessflow.proxy.internal.StatementMaskAnalyzer.Taint;

import java.util.Arrays;
import java.util.Collection;
import java.util.Set;

/**
 * What a statement says about its own result, decided before it runs and applied once the result's
 * columns are known: per column, the masks that reach it.
 */
@FunctionalInterface
interface StatementMaskPlan {

    /** The statement adds nothing: no mask applies to it, or it is not a query. */
    StatementMaskPlan NONE = labels -> filled(labels.length, Taint.NONE);

    /**
     * @param labels the result's column labels in order, lower-cased; {@code null} where unknown
     * @return one entry per column, never null
     */
    Taint[] resolve(String[] labels);

    /** Every column of the result carries {@code masks}, as a derived value. */
    static StatementMaskPlan maskingAll(Collection<MaskRef> masks) {
        var taint = Taint.of(Set.copyOf(masks), true);
        return labels -> filled(labels.length, taint);
    }

    private static Taint[] filled(int length, Taint taint) {
        var out = new Taint[length];
        Arrays.fill(out, taint);
        return out;
    }
}
