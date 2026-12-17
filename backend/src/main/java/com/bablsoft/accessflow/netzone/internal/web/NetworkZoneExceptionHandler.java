package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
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
import java.util.Locale;

/**
 * Rejected settings answer 422 with a stable {@code reason} code and the offending {@code value},
 * so the admin page can point at the field that failed.
 */
@RestControllerAdvice(assignableTypes = AdminNetworkZoneController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
class NetworkZoneExceptionHandler {

    private final MessageSource messageSource;

    @ExceptionHandler(NetworkZoneSettingsInvalidException.class)
    ProblemDetail handleInvalid(NetworkZoneSettingsInvalidException ex) {
        var key = "error.network_zone." + ex.code().toLowerCase(Locale.ROOT);
        var detail = messageSource.getMessage(key, new Object[] {ex.value()}, LocaleContextHolder.getLocale());
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, detail);
        pd.setProperty("error", "NETWORK_ZONE_SETTINGS_INVALID");
        pd.setProperty("reason", ex.code());
        pd.setProperty("value", ex.value());
        pd.setProperty("timestamp", Instant.now());
        return pd;
    }

    @ExceptionHandler(NetworkZoneSettingsConcurrentUpdateException.class)
    ProblemDetail handleConcurrentUpdate(NetworkZoneSettingsConcurrentUpdateException ex) {
        var detail = messageSource.getMessage("error.network_zone_concurrent_update", null,
                LocaleContextHolder.getLocale());
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        pd.setProperty("error", "NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE");
        pd.setProperty("timestamp", Instant.now());
        return pd;
    }
}
