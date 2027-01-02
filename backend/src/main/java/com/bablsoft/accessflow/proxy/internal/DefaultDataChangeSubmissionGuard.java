package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DataLifecycleDirectiveService;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.proxy.api.DataChangePolicy;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeSubmissionGuard;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordableException;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
class DefaultDataChangeSubmissionGuard implements DataChangeSubmissionGuard {

    private final DataChangeRecorder recorder;
    private final DataLifecycleDirectiveService lifecycleDirectiveService;
    private final RowSecurityRewriter rowSecurityRewriter;
    private final MessageSource messageSource;

    @Override
    public Optional<DataChangeUnrecordedReason> findRefusal(UUID organizationId, UUID datasourceId,
                                                            DataChangeOrigin.Kind kind,
                                                            Supplier<SqlParseResult> parsed) {
        if (recorder.policyFor(datasourceId).filter(DataChangePolicy::rejectUnrecordable).isEmpty()) {
            return Optional.empty();
        }
        var submitted = parsed.get();
        if (!DataChangePlan.writes(submitted.type(), submitted.transactional())) {
            return Optional.empty();
        }
        var softDeletes = lifecycleDirectiveService.resolveSoftDeletes(organizationId, datasourceId);
        return submitted.statements().stream()
                .map(sql -> DataChangePlan.of(asExecuted(sql, softDeletes), kind))
                .filter(DataChangePlan.Unrecordable.class::isInstance)
                .map(plan -> ((DataChangePlan.Unrecordable) plan).reason())
                .findFirst();
    }

    @Override
    public void requireRecordable(UUID organizationId, UUID datasourceId,
                                  DataChangeOrigin.Kind kind, Supplier<SqlParseResult> parsed) {
        findRefusal(organizationId, datasourceId, kind, parsed).ifPresent(reason -> {
            throw new DataChangeUnrecordableException(reason, messageSource.getMessage(
                    DataChangeRefusalMessages.key(reason), null, LocaleContextHolder.getLocale()));
        });
    }

    /**
     * A soft delete runs as an UPDATE, which can be recordable where the DELETE as written is not
     * ({@code DELETE t FROM t WHERE …}). Row security is left out: it only adds to the WHERE.
     */
    private String asExecuted(String sql, List<SoftDeleteDirective> softDeletes) {
        try {
            return rowSecurityRewriter.rewrite(sql, List.of(), softDeletes).sql();
        } catch (UnrewritableRowSecurityException _) {
            // The executor refuses it for that reason; here only its own shape is looked at.
            return sql;
        }
    }
}
