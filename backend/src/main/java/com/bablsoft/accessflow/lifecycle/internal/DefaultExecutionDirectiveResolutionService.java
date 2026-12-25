package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ExecutionDirectiveResolutionService;
import com.bablsoft.accessflow.core.api.ExecutionDirectives;
import com.bablsoft.accessflow.core.api.MaskingPolicyResolutionService;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityResolutionService;
import com.bablsoft.accessflow.lifecycle.api.LifecycleDirectiveResolutionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultExecutionDirectiveResolutionService implements ExecutionDirectiveResolutionService {

    private final MaskingPolicyResolutionService maskingPolicyResolutionService;
    private final RowSecurityResolutionService rowSecurityResolutionService;
    private final LifecycleDirectiveResolutionService lifecycleDirectiveResolutionService;

    @Override
    public ExecutionDirectives resolve(UUID organizationId, UUID datasourceId, UUID userId) {
        var columnMasks = new ArrayList<ColumnMaskDirective>();
        for (var mask : maskingPolicyResolutionService
                .resolveApplicable(organizationId, datasourceId, userId)) {
            columnMasks.add(new ColumnMaskDirective(mask.columnRef(), mask.strategy(), mask.params(),
                    mask.policyId()));
        }
        // Read-time pseudonymization (AF-499), applied post-fetch by the same masker.
        columnMasks.addAll(lifecycleDirectiveResolutionService
                .resolveColumnMasks(organizationId, datasourceId));

        var rowSecurityPredicates = new ArrayList<RowSecurityDirective>();
        for (var predicate : rowSecurityResolutionService
                .resolveApplicable(organizationId, datasourceId, userId)) {
            rowSecurityPredicates.add(new RowSecurityDirective(predicate.policyId(),
                    predicate.tableRef(), predicate.columnName(), predicate.operator(),
                    predicate.values()));
        }
        // Soft-delete (AF-499): the marker IS NULL read filters join the row-security predicates.
        rowSecurityPredicates.addAll(lifecycleDirectiveResolutionService
                .resolveSoftDeleteFilters(organizationId, datasourceId));

        return new ExecutionDirectives(columnMasks, rowSecurityPredicates,
                lifecycleDirectiveResolutionService.resolveSoftDeletes(organizationId, datasourceId));
    }
}
