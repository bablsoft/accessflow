package com.bablsoft.accessflow.core.api;

import java.util.List;

/**
 * Every directive one user's statement on one datasource runs under, as
 * {@link ExecutionDirectiveResolutionService} resolved it. {@code columnMasks} and
 * {@code rowSecurityPredicates} hold the user's policy directives first and the datasource's
 * lifecycle ones (pseudonymization masks, soft-delete read filters) after them;
 * {@code softDeletes} drive the {@code DELETE} to {@code UPDATE} rewrite.
 */
public record ExecutionDirectives(List<ColumnMaskDirective> columnMasks,
                                  List<RowSecurityDirective> rowSecurityPredicates,
                                  List<SoftDeleteDirective> softDeletes) {

    public ExecutionDirectives {
        columnMasks = columnMasks == null ? List.of() : List.copyOf(columnMasks);
        rowSecurityPredicates = rowSecurityPredicates == null
                ? List.of() : List.copyOf(rowSecurityPredicates);
        softDeletes = softDeletes == null ? List.of() : List.copyOf(softDeletes);
    }
}
