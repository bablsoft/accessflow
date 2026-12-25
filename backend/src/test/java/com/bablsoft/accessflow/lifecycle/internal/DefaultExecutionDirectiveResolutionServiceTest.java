package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingPolicyResolutionService;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResolvedColumnMask;
import com.bablsoft.accessflow.core.api.ResolvedRowSecurityPredicate;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityResolutionService;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.lifecycle.api.LifecycleDirectiveResolutionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultExecutionDirectiveResolutionServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DS = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();

    @Mock
    private MaskingPolicyResolutionService maskingPolicyResolutionService;
    @Mock
    private RowSecurityResolutionService rowSecurityResolutionService;
    @Mock
    private LifecycleDirectiveResolutionService lifecycleDirectiveResolutionService;
    @InjectMocks
    private DefaultExecutionDirectiveResolutionService service;

    @Test
    void mergesTheUsersPolicyDirectivesWithTheDatasourcesLifecycleOnes() {
        var maskPolicy = UUID.randomUUID();
        var rowPolicy = UUID.randomUUID();
        var pseudonymize = new ColumnMaskDirective("users.email", MaskingStrategy.HASH,
                Map.of("salt", "s"), UUID.randomUUID());
        var softDeleteFilter = new RowSecurityDirective(UUID.randomUUID(), "orders", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());
        var softDelete = new SoftDeleteDirective(UUID.randomUUID(), "orders", "deleted_at");
        when(maskingPolicyResolutionService.resolveApplicable(ORG, DS, USER)).thenReturn(List.of(
                new ResolvedColumnMask(maskPolicy, "users.ssn", MaskingStrategy.PARTIAL,
                        Map.of("visible_suffix", "4"))));
        when(rowSecurityResolutionService.resolveApplicable(ORG, DS, USER)).thenReturn(List.of(
                new ResolvedRowSecurityPredicate(rowPolicy, "orders", "region",
                        RowSecurityOperator.EQUALS, List.of("EU"))));
        when(lifecycleDirectiveResolutionService.resolveColumnMasks(ORG, DS))
                .thenReturn(List.of(pseudonymize));
        when(lifecycleDirectiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of(softDeleteFilter));
        when(lifecycleDirectiveResolutionService.resolveSoftDeletes(ORG, DS))
                .thenReturn(List.of(softDelete));

        var directives = service.resolve(ORG, DS, USER);

        assertThat(directives.columnMasks()).containsExactly(
                new ColumnMaskDirective("users.ssn", MaskingStrategy.PARTIAL,
                        Map.of("visible_suffix", "4"), maskPolicy),
                pseudonymize);
        assertThat(directives.rowSecurityPredicates()).containsExactly(
                new RowSecurityDirective(rowPolicy, "orders", "region", RowSecurityOperator.EQUALS,
                        List.of("EU")),
                softDeleteFilter);
        assertThat(directives.softDeletes()).containsExactly(softDelete);
    }

    @Test
    void nothingConfiguredResolvesToNoDirectives() {
        when(maskingPolicyResolutionService.resolveApplicable(ORG, DS, USER)).thenReturn(List.of());
        when(rowSecurityResolutionService.resolveApplicable(ORG, DS, USER)).thenReturn(List.of());
        when(lifecycleDirectiveResolutionService.resolveColumnMasks(ORG, DS)).thenReturn(List.of());
        when(lifecycleDirectiveResolutionService.resolveSoftDeleteFilters(ORG, DS))
                .thenReturn(List.of());
        when(lifecycleDirectiveResolutionService.resolveSoftDeletes(ORG, DS)).thenReturn(List.of());

        var directives = service.resolve(ORG, DS, USER);

        assertThat(directives.columnMasks()).isEmpty();
        assertThat(directives.rowSecurityPredicates()).isEmpty();
        assertThat(directives.softDeletes()).isEmpty();
    }
}
