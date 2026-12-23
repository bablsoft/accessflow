package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetNotFoundException;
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

// Higher precedence than the security module's GlobalExceptionHandler, whose Exception catch-all
// would otherwise turn this into a 500. Conflicts are mapped by the modules that own the objects.
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
class GovernancePresetExceptionHandler {

    private final MessageSource messageSource;

    @ExceptionHandler(GovernancePresetNotFoundException.class)
    ProblemDetail handleNotFound(GovernancePresetNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, messageSource.getMessage(
                "error.governance_preset_not_found", null, LocaleContextHolder.getLocale()));
        pd.setProperty("error", "GOVERNANCE_PRESET_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }
}
