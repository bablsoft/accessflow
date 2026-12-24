package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerUnsupportedEngineException;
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

    private ProblemDetail problem(HttpStatus status, String code, String key, Object... args) {
        var pd = ProblemDetail.forStatusAndDetail(status,
                messageSource.getMessage(key, args, LocaleContextHolder.getLocale()));
        pd.setProperty("error", code);
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }
}
