package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerUnsupportedEngineException;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryNotFoundException;
import com.bablsoft.accessflow.changeledger.api.DataChangeValuesForbiddenException;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesRangeInvalidException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
class ChangeLedgerExceptionHandler {

    private final MessageSource messageSource;

    @ExceptionHandler(ChangeLedgerSettingsConcurrentUpdateException.class)
    ProblemDetail handleConcurrentUpdate(ChangeLedgerSettingsConcurrentUpdateException ex) {
        return problem(HttpStatus.CONFLICT, "CHANGE_LEDGER_SETTINGS_CONCURRENT_UPDATE",
                "error.change_ledger_concurrent_update");
    }

    @ExceptionHandler(ChangeLedgerUnsupportedEngineException.class)
    ProblemDetail handleUnsupportedEngine(ChangeLedgerUnsupportedEngineException ex) {
        var pd = problem(HttpStatus.UNPROCESSABLE_CONTENT, "CHANGE_LEDGER_UNSUPPORTED_ENGINE",
                "error.change_ledger_unsupported_engine", ex.dbType().name());
        pd.setProperty("db_type", ex.dbType().name());
        return pd;
    }

    @ExceptionHandler(DataChangeValuesForbiddenException.class)
    ProblemDetail handleValuesForbidden(DataChangeValuesForbiddenException ex) {
        return problem(HttpStatus.FORBIDDEN, "DATA_CHANGE_VALUES_FORBIDDEN",
                "error.data_change.values_forbidden");
    }

    @ExceptionHandler(DataChangeEntryNotFoundException.class)
    ProblemDetail handleEntryNotFound(DataChangeEntryNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "DATA_CHANGE_NOT_FOUND",
                "error.data_change.not_found");
    }

    @ExceptionHandler(RecordedValuesRangeInvalidException.class)
    ProblemDetail handleRangeInvalid(RecordedValuesRangeInvalidException ex) {
        return problem(HttpStatus.BAD_REQUEST, "RECORDED_VALUES_RANGE_INVALID",
                "error.data_change.range_invalid");
    }

    private ProblemDetail problem(HttpStatus status, String code, String key, Object... args) {
        var pd = ProblemDetail.forStatusAndDetail(status,
                messageSource.getMessage(key, args, LocaleContextHolder.getLocale()));
        pd.setProperty("error", code);
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }
}
