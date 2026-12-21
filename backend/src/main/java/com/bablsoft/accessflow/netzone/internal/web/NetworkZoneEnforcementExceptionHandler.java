package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneEnvironmentNotReachableException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneIncompleteScopeException;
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

/** Creating or moving a datasource into an environment the caller's zone cannot reach: 403. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
class NetworkZoneEnforcementExceptionHandler {

    private final MessageSource messageSource;

    @ExceptionHandler(NetworkZoneEnvironmentNotReachableException.class)
    ProblemDetail handleEnvironmentNotReachable(NetworkZoneEnvironmentNotReachableException ex) {
        var detail = messageSource.getMessage("error.network_zone_environment_not_reachable",
                new Object[] {ex.environment()}, LocaleContextHolder.getLocale());
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail);
        pd.setProperty("error", "NETWORK_ZONE_ENVIRONMENT_NOT_REACHABLE");
        pd.setProperty("environment", ex.environment());
        pd.setProperty("timestamp", Instant.now());
        return pd;
    }

    @ExceptionHandler(NetworkZoneIncompleteScopeException.class)
    ProblemDetail handleIncompleteScope(NetworkZoneIncompleteScopeException ex) {
        var key = ex.isListTooLong() ? "error.network_zone_list_too_long" : "error.network_zone_incomplete_scope";
        var detail = messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail);
        pd.setProperty("error", "NETWORK_ZONE_INCOMPLETE_SCOPE");
        if (ex.isListTooLong()) {
            pd.setProperty("reason", "LIST_TOO_LONG");
        }
        pd.setProperty("timestamp", Instant.now());
        return pd;
    }
}
