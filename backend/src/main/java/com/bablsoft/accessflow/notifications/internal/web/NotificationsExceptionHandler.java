package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.notifications.api.NotificationChannelConfigException;
import com.bablsoft.accessflow.notifications.api.NotificationChannelNotFoundException;
import com.bablsoft.accessflow.notifications.api.NotificationChannelSecretRequiredException;
import com.bablsoft.accessflow.notifications.api.NotificationDeliveryException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceConcurrentUpdateException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceInvalidException;
import com.bablsoft.accessflow.notifications.api.SlackAppConfigNotFoundException;
import com.bablsoft.accessflow.notifications.api.SlackAppConfigValidationException;
import com.bablsoft.accessflow.notifications.api.UserNotificationNotFoundException;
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

@RestControllerAdvice(basePackageClasses = NotificationsExceptionHandler.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
class NotificationsExceptionHandler {

    private final MessageSource messageSource;

    private String msg(String key) {
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    @ExceptionHandler(NotificationChannelNotFoundException.class)
    ProblemDetail handleNotFound(NotificationChannelNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.notification_channel_not_found"));
        pd.setProperty("error", "NOTIFICATION_CHANNEL_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(NotificationChannelSecretRequiredException.class)
    ProblemDetail handleSecretRequired(NotificationChannelSecretRequiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                messageSource.getMessage("error.notification_channel_secret_required",
                        new Object[]{ex.field()}, LocaleContextHolder.getLocale()));
        pd.setProperty("error", "NOTIFICATION_CHANNEL_SECRET_REQUIRED");
        pd.setProperty("field", ex.field());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(NotificationChannelConfigException.class)
    ProblemDetail handleConfig(NotificationChannelConfigException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, msg("error.notification_channel_config_invalid"));
        pd.setProperty("error", "NOTIFICATION_CHANNEL_CONFIG_INVALID");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(NotificationDeliveryException.class)
    ProblemDetail handleDelivery(NotificationDeliveryException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, msg("error.notification_delivery_failed"));
        pd.setProperty("error", "NOTIFICATION_DELIVERY_FAILED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UserNotificationNotFoundException.class)
    ProblemDetail handleUserNotificationNotFound(UserNotificationNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.user_notification_not_found"));
        pd.setProperty("error", "USER_NOTIFICATION_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SlackAppConfigNotFoundException.class)
    ProblemDetail handleSlackAppConfigNotFound(SlackAppConfigNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.slack_app_config_not_found"));
        pd.setProperty("error", "SLACK_APP_CONFIG_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SlackAppConfigValidationException.class)
    ProblemDetail handleSlackAppConfigValidation(SlackAppConfigValidationException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, msg("error.slack_app_config_invalid"));
        pd.setProperty("error", "SLACK_APP_CONFIG_INVALID");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(NotificationPreferenceInvalidException.class)
    ProblemDetail handlePreferencesInvalid(NotificationPreferenceInvalidException ex) {
        var detailKey = switch (ex.reason()) {
            case UNKNOWN_TIMEZONE -> "error.notification_preferences.unknown_timezone";
            case QUIET_HOURS_INCOMPLETE -> "error.notification_preferences.quiet_hours_incomplete";
            case QUIET_HOURS_EMPTY -> "error.notification_preferences.quiet_hours_empty";
            case DUPLICATE_CATEGORY -> "error.notification_preferences.duplicate_category";
            case LOCKED_CATEGORY -> "error.notification_preferences.locked_category";
            case DIGEST_NOT_ALLOWED -> "error.notification_preferences.digest_not_allowed";
            case NO_DELIVERY_PATH -> "error.notification_preferences.no_delivery_path";
        };
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, msg(detailKey));
        pd.setProperty("error", "NOTIFICATION_PREFERENCES_INVALID");
        pd.setProperty("reason", ex.reason().name().toLowerCase(Locale.ROOT));
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(NotificationPreferenceConcurrentUpdateException.class)
    ProblemDetail handlePreferencesConcurrentUpdate(NotificationPreferenceConcurrentUpdateException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.notification_preferences.concurrent_update"));
        pd.setProperty("error", "NOTIFICATION_PREFERENCES_CONCURRENT_UPDATE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }
}
