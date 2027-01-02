package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.ConnectorNotFoundException;
import com.bablsoft.accessflow.core.api.CustomDriverChecksumMismatchException;
import com.bablsoft.accessflow.core.api.CustomDriverDuplicateException;
import com.bablsoft.accessflow.core.api.CustomDriverInUseException;
import com.bablsoft.accessflow.core.api.CustomDriverInvalidJarException;
import com.bablsoft.accessflow.core.api.CustomDriverNotFoundException;
import com.bablsoft.accessflow.core.api.CustomDriverTooLargeException;
import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DatasourceNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourceGroupPermissionAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionNotFoundException;
import com.bablsoft.accessflow.core.api.DriverResolutionException;
import com.bablsoft.accessflow.core.api.InvalidSecretReferenceException;
import com.bablsoft.accessflow.core.api.SecretProviderDisabledException;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.EmailAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DeniedColumnsNotSupportedException;
import com.bablsoft.accessflow.core.api.DeniedShapesNotSupportedException;
import com.bablsoft.accessflow.core.api.BytesScannedCapNotSupportedException;
import com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException;
import com.bablsoft.accessflow.core.api.IllegalDatasourcePermissionException;
import com.bablsoft.accessflow.core.api.DatasourceSecretRequiredException;
import com.bablsoft.accessflow.core.api.DatasourceUrlCredentialsException;
import com.bablsoft.accessflow.core.api.ReplicaPasswordRequiredException;
import com.bablsoft.accessflow.core.api.InvalidRowLimitOverrideException;
import com.bablsoft.accessflow.core.api.DataClassificationTagNotFoundException;
import com.bablsoft.accessflow.core.api.IllegalDataClassificationTagException;
import com.bablsoft.accessflow.core.api.IllegalMaskingPolicyException;
import com.bablsoft.accessflow.core.api.ExportPolicyNotFoundException;
import com.bablsoft.accessflow.core.api.IllegalExportPolicyException;
import com.bablsoft.accessflow.core.api.IllegalRowLimitPolicyException;
import com.bablsoft.accessflow.core.api.DataBudgetExhaustedException;
import com.bablsoft.accessflow.core.api.DataBudgetNotFoundException;
import com.bablsoft.accessflow.core.api.IllegalDataBudgetException;
import com.bablsoft.accessflow.core.api.IllegalRowSecurityPolicyException;
import com.bablsoft.accessflow.core.api.InvalidSimulationPeriodException;
import com.bablsoft.accessflow.core.api.MaskingPolicyNotFoundException;
import com.bablsoft.accessflow.core.api.RowLimitPolicyNotFoundException;
import com.bablsoft.accessflow.core.api.RowSecurityPolicyNotFoundException;
import com.bablsoft.accessflow.core.api.TableNotFoundException;
import com.bablsoft.accessflow.core.api.MissingAiConfigForDatasourceException;
import com.bablsoft.accessflow.core.api.OrganizationNotFoundException;
import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.IllegalLocalizationConfigException;
import com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException;
import com.bablsoft.accessflow.core.api.IllegalReviewPlanException;
import com.bablsoft.accessflow.core.api.IllegalUserOperationException;
import com.bablsoft.accessflow.core.api.LanguageNotInAllowedListException;
import com.bablsoft.accessflow.core.api.PasswordChangeNotAllowedException;
import com.bablsoft.accessflow.core.api.PasswordIncorrectException;
import com.bablsoft.accessflow.core.api.TotpAlreadyEnabledException;
import com.bablsoft.accessflow.core.api.TotpInvalidCodeException;
import com.bablsoft.accessflow.core.api.TotpNotEnabledException;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.RoleInUseException;
import com.bablsoft.accessflow.core.api.RoleNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.RoleNotFoundException;
import com.bablsoft.accessflow.core.api.SystemRoleImmutableException;
import com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException;
import com.bablsoft.accessflow.core.api.ResubmissionSourceInvalidException;
import com.bablsoft.accessflow.core.api.ResubmissionSourceNotFoundException;
import com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException;
import com.bablsoft.accessflow.core.api.ReviewPlanInUseException;
import com.bablsoft.accessflow.core.api.ReviewPlanNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.IllegalReviewDelegationException;
import com.bablsoft.accessflow.core.api.ReviewDelegationNotFoundException;
import com.bablsoft.accessflow.core.api.ReviewPlanNotFoundException;
import com.bablsoft.accessflow.core.api.SetupAlreadyCompletedException;
import com.bablsoft.accessflow.core.api.SystemSmtpDeliveryException;
import com.bablsoft.accessflow.core.api.SystemSmtpNotConfiguredException;
import com.bablsoft.accessflow.core.api.SystemSmtpSecretRequiredException;
import com.bablsoft.accessflow.core.api.SavedViewInvalidException;
import com.bablsoft.accessflow.core.api.SavedViewLimitExceededException;
import com.bablsoft.accessflow.core.api.SavedViewNameConflictException;
import com.bablsoft.accessflow.core.api.SavedViewNotFoundException;
import com.bablsoft.accessflow.core.api.UnsupportedLanguageException;
import com.bablsoft.accessflow.core.api.UserIsServiceAccountException;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException;
import com.bablsoft.accessflow.core.api.UserGroupDefaultScimManagedException;
import com.bablsoft.accessflow.core.api.UserGroupMembershipNotFoundException;
import com.bablsoft.accessflow.core.api.UserGroupNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.UserGroupNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceReviewerNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceReviewerAlreadyExistsException;
import com.bablsoft.accessflow.core.api.IllegalDatasourceReviewerException;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.security.api.DuplicatePendingInvitationException;
import com.bablsoft.accessflow.security.api.InvitationAlreadyAcceptedException;
import com.bablsoft.accessflow.security.api.InvitationEmailAlreadyMemberException;
import com.bablsoft.accessflow.security.api.InvitationExpiredException;
import com.bablsoft.accessflow.security.api.InvitationGroupsForbiddenException;
import com.bablsoft.accessflow.security.api.InvitationNotFoundException;
import com.bablsoft.accessflow.security.api.InvitationRevokedException;
import com.bablsoft.accessflow.security.api.PasswordResetTokenAlreadyUsedException;
import com.bablsoft.accessflow.security.api.PasswordResetTokenExpiredException;
import com.bablsoft.accessflow.security.api.PasswordResetTokenNotFoundException;
import com.bablsoft.accessflow.security.api.PasswordResetTokenRevokedException;
import com.bablsoft.accessflow.security.api.OAuth2ConfigInvalidException;
import com.bablsoft.accessflow.security.api.OAuth2ConfigNotFoundException;
import com.bablsoft.accessflow.security.api.SamlConfigInvalidException;
import com.bablsoft.accessflow.security.api.ServiceAccountSignInException;
import com.bablsoft.accessflow.security.api.SystemSmtpNotConfiguredForInviteException;
import com.bablsoft.accessflow.security.api.StepUpRequiredException;
import com.bablsoft.accessflow.security.api.StepUpVerificationException;
import com.bablsoft.accessflow.security.api.TotpAuthenticationException;
import com.bablsoft.accessflow.security.api.TotpRequiredException;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordableException;
import com.bablsoft.accessflow.proxy.api.PoolInitializationException;
import com.bablsoft.accessflow.proxy.api.QueryConcurrencyLimitExceededException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.coyote.BadRequestException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MultipartException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.databind.exc.ValueInstantiationException;

import java.io.EOFException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.time.Instant;
import java.util.Locale;
import java.util.stream.Collectors;

@RestControllerAdvice
@RequiredArgsConstructor
@Slf4j
class GlobalExceptionHandler {

    private final MessageSource messageSource;

    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, args, LocaleContextHolder.getLocale());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        var fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.toMap(FieldError::getField, FieldError::getDefaultMessage,
                        (a, b) -> a));
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, msg("error.validation_failed"));
        pd.setProperty("error", "VALIDATION_ERROR");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("fields", fieldErrors);
        return pd;
    }

    @ExceptionHandler({HandlerMethodValidationException.class, ConstraintViolationException.class,
            MethodArgumentTypeMismatchException.class})
    ProblemDetail handleParameterValidation(Exception ex) {
        // Bean Validation constraints on controller method parameters (e.g. @Min/@Max on a
        // @RequestParam under @Validated) — map to 400 rather than the catch-all 500. The AOP
        // @Validated path throws ConstraintViolationException; the web-native path throws
        // HandlerMethodValidationException. An unconvertible query value (an unknown enum
        // literal such as ?principal_type=ROBOT, a malformed UUID) is the same client error.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, msg("error.validation_failed"));
        pd.setProperty("error", "VALIDATION_ERROR");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ServiceAccountSignInException.class)
    ProblemDetail handleServiceAccountSignIn(ServiceAccountSignInException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
                msg("error.service_account_sign_in_blocked"));
        pd.setProperty("error", "SERVICE_ACCOUNT_SIGN_IN_BLOCKED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(TotpRequiredException.class)
    ProblemDetail handleTotpRequired(TotpRequiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, msg("error.totp_required"));
        pd.setProperty("error", "TOTP_REQUIRED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(TotpAuthenticationException.class)
    ProblemDetail handleTotpAuthentication(TotpAuthenticationException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, msg("error.totp_invalid"));
        pd.setProperty("error", "TOTP_INVALID");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(StepUpVerificationException.class)
    ProblemDetail handleStepUpVerification(StepUpVerificationException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, msg("error.step_up_failed"));
        pd.setProperty("error", "STEP_UP_FAILED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(StepUpRequiredException.class)
    ProblemDetail handleStepUpRequired(StepUpRequiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, msg("error.step_up_required"));
        pd.setProperty("error", "STEP_UP_REQUIRED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(AuthenticationException.class)
    ProblemDetail handleAuthentication(AuthenticationException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, msg("error.unauthorized"));
        pd.setProperty("error", "UNAUTHORIZED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(PasswordIncorrectException.class)
    ProblemDetail handlePasswordIncorrect(PasswordIncorrectException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.password_incorrect"));
        pd.setProperty("error", "PASSWORD_INCORRECT");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(PasswordChangeNotAllowedException.class)
    ProblemDetail handlePasswordChangeNotAllowed(PasswordChangeNotAllowedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.password_change_not_allowed"));
        pd.setProperty("error", "PASSWORD_CHANGE_NOT_ALLOWED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(TotpNotEnabledException.class)
    ProblemDetail handleTotpNotEnabled(TotpNotEnabledException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.totp_not_enabled"));
        pd.setProperty("error", "TOTP_NOT_ENABLED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(TotpAlreadyEnabledException.class)
    ProblemDetail handleTotpAlreadyEnabled(TotpAlreadyEnabledException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.totp_already_enabled"));
        pd.setProperty("error", "TOTP_ALREADY_ENABLED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(TotpInvalidCodeException.class)
    ProblemDetail handleTotpInvalidCode(TotpInvalidCodeException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.totp_invalid_code"));
        pd.setProperty("error", "TOTP_INVALID_CODE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail handleAccessDenied(AccessDeniedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, msg("error.forbidden"));
        pd.setProperty("error", "FORBIDDEN");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(EmailAlreadyExistsException.class)
    ProblemDetail handleEmailAlreadyExists(EmailAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.email_already_exists"));
        pd.setProperty("error", "EMAIL_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(QuotaExceededException.class)
    ProblemDetail handleQuotaExceeded(QuotaExceededException ex) {
        var key = switch (ex.quotaType()) {
            case DATASOURCE -> "error.quota_exceeded_datasources";
            case USER -> "error.quota_exceeded_users";
            case QUERIES_PER_DAY -> "error.quota_exceeded_queries_per_day";
        };
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg(key, ex.limit()));
        pd.setProperty("error", "QUOTA_EXCEEDED");
        pd.setProperty("quotaType", ex.quotaType().name());
        pd.setProperty("limit", ex.limit());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(OrganizationNotFoundException.class)
    ProblemDetail handleOrganizationNotFound(OrganizationNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.organization_not_found"));
        pd.setProperty("error", "ORGANIZATION_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SetupAlreadyCompletedException.class)
    ProblemDetail handleSetupAlreadyCompleted(SetupAlreadyCompletedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.setup_already_completed"));
        pd.setProperty("error", "SETUP_ALREADY_COMPLETED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UserNotFoundException.class)
    ProblemDetail handleUserNotFound(UserNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.user_not_found"));
        pd.setProperty("error", "USER_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UserIsServiceAccountException.class)
    ProblemDetail handleUserIsServiceAccount(UserIsServiceAccountException ex) {
        var path = "/api/v1/admin/service-accounts/" + ex.userId();
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.user_is_service_account"));
        pd.setProperty("error", "USER_IS_SERVICE_ACCOUNT");
        pd.setProperty("service_account_path", path);
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalUserOperationException.class)
    ProblemDetail handleIllegalUserOperation(IllegalUserOperationException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, msg("error.illegal_user_operation"));
        pd.setProperty("error", "ILLEGAL_USER_OPERATION");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceNotFoundException.class)
    ProblemDetail handleDatasourceNotFound(DatasourceNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.datasource_not_found"));
        pd.setProperty("error", "DATASOURCE_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(TableNotFoundException.class)
    ProblemDetail handleTableNotFound(TableNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.table_not_found"));
        pd.setProperty("error", "TABLE_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceNameAlreadyExistsException.class)
    ProblemDetail handleDatasourceNameAlreadyExists(DatasourceNameAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.datasource_name_already_exists"));
        pd.setProperty("error", "DATASOURCE_NAME_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourcePermissionAlreadyExistsException.class)
    ProblemDetail handleDatasourcePermissionAlreadyExists(
            DatasourcePermissionAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.datasource_permission_already_exists"));
        pd.setProperty("error", "DATASOURCE_PERMISSION_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourcePermissionNotFoundException.class)
    ProblemDetail handleDatasourcePermissionNotFound(DatasourcePermissionNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.datasource_permission_not_found"));
        pd.setProperty("error", "DATASOURCE_PERMISSION_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceGroupPermissionAlreadyExistsException.class)
    ProblemDetail handleDatasourceGroupPermissionAlreadyExists(
            DatasourceGroupPermissionAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.datasource_group_permission_already_exists"));
        pd.setProperty("error", "DATASOURCE_GROUP_PERMISSION_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceConnectionTestException.class)
    ProblemDetail handleDatasourceConnectionTest(DatasourceConnectionTestException ex) {
        // The driver's own message names hosts, users and server versions, so it is logged where
        // it is raised and never returned; the classified reason picks the wording instead.
        var reason = ex.reason();
        var key = reason == ConnectionFailureReason.UNKNOWN
                ? "error.datasource_connection_test_failed"
                : "error.datasource_connection_test_failed." + reason.name().toLowerCase(Locale.ROOT);
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, msg(key));
        pd.setProperty("error", "DATASOURCE_CONNECTION_TEST_FAILED");
        pd.setProperty("reason", reason.name());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvalidSecretReferenceException.class)
    ProblemDetail handleInvalidSecretReference(InvalidSecretReferenceException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                msg("error.invalid_secret_reference", ex.reference()));
        pd.setProperty("error", "INVALID_SECRET_REFERENCE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SecretProviderDisabledException.class)
    ProblemDetail handleSecretProviderDisabled(SecretProviderDisabledException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                msg("error.secret_provider_disabled", ex.provider()));
        pd.setProperty("error", "SECRET_PROVIDER_DISABLED");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("provider", ex.provider());
        return pd;
    }

    @ExceptionHandler(SecretResolutionException.class)
    ProblemDetail handleSecretResolution(SecretResolutionException ex) {
        // Message resolved at throw site via MessageSource — see DefaultSecretResolutionService.
        // 502: the external secret store failed, not the user's input.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.getMessage());
        pd.setProperty("error", "SECRET_RESOLUTION_FAILED");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("provider", ex.provider());
        return pd;
    }

    @ExceptionHandler(DriverResolutionException.class)
    ProblemDetail handleDriverResolution(DriverResolutionException ex) {
        // Message is resolved at throw site via MessageSource — see DefaultDriverCatalogService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "DATASOURCE_DRIVER_UNAVAILABLE");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("dbType", ex.dbType().name());
        pd.setProperty("reason", ex.reason().name());
        return pd;
    }

    @ExceptionHandler(IllegalDatasourcePermissionException.class)
    ProblemDetail handleIllegalDatasourcePermission(IllegalDatasourcePermissionException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, msg("error.illegal_datasource_permission"));
        pd.setProperty("error", "ILLEGAL_DATASOURCE_PERMISSION");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ReplicaPasswordRequiredException.class)
    ProblemDetail handleReplicaPasswordRequired(ReplicaPasswordRequiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.replica_password_required"));
        pd.setProperty("error", "DATASOURCE_REPLICA_PASSWORD_REQUIRED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceSecretRequiredException.class)
    ProblemDetail handleDatasourceSecretRequired(DatasourceSecretRequiredException ex) {
        var detail = switch (ex.secret()) {
            case PASSWORD -> msg("error.datasource_password_required");
            case API_KEY -> msg("error.datasource_api_key_required");
            case REPLICA_PASSWORD -> msg("error.datasource_replica_password_required",
                    ex.replicaNumber());
            case REPLICA_PRIMARY_PASSWORD -> msg("error.datasource_replica_primary_password_required",
                    ex.replicaNumber());
        };
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, detail);
        pd.setProperty("error", "DATASOURCE_SECRET_REQUIRED");
        pd.setProperty("field", ex.field());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceUrlCredentialsException.class)
    ProblemDetail handleDatasourceUrlCredentials(DatasourceUrlCredentialsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.datasource_url_contains_credentials", ex.field()));
        pd.setProperty("error", "DATASOURCE_URL_CONTAINS_CREDENTIALS");
        pd.setProperty("field", ex.field());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DeniedColumnsNotSupportedException.class)
    ProblemDetail handleDeniedColumnsNotSupported(DeniedColumnsNotSupportedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.denied_columns_not_supported", ex.dbType().name()));
        pd.setProperty("error", "DENIED_COLUMNS_NOT_SUPPORTED");
        pd.setProperty("dbType", ex.dbType().name());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DeniedShapesNotSupportedException.class)
    ProblemDetail handleDeniedShapesNotSupported(DeniedShapesNotSupportedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.denied_shapes_not_supported", ex.dbType().name()));
        pd.setProperty("error", "DENIED_SHAPES_NOT_SUPPORTED");
        pd.setProperty("dbType", ex.dbType().name());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(BytesScannedCapNotSupportedException.class)
    ProblemDetail handleBytesScannedCapNotSupported(BytesScannedCapNotSupportedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.bytes_scanned_cap_not_supported", ex.dbType().name()));
        pd.setProperty("error", "BYTES_SCANNED_CAP_NOT_SUPPORTED");
        pd.setProperty("dbType", ex.dbType().name());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvalidRowLimitOverrideException.class)
    ProblemDetail handleInvalidRowLimitOverride(InvalidRowLimitOverrideException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                msg("error.row_limit_override_invalid"));
        pd.setProperty("error", "INVALID_ROW_LIMIT_OVERRIDE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(MaskingPolicyNotFoundException.class)
    ProblemDetail handleMaskingPolicyNotFound(MaskingPolicyNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.masking_policy_not_found"));
        pd.setProperty("error", "MASKING_POLICY_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalMaskingPolicyException.class)
    ProblemDetail handleIllegalMaskingPolicy(IllegalMaskingPolicyException ex) {
        // Message is resolved at the throw site via MessageSource — see DefaultMaskingPolicyAdminService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_MASKING_POLICY");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DataClassificationTagNotFoundException.class)
    ProblemDetail handleDataClassificationTagNotFound(DataClassificationTagNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.data_classification_tag_not_found"));
        pd.setProperty("error", "DATA_CLASSIFICATION_TAG_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalDataClassificationTagException.class)
    ProblemDetail handleIllegalDataClassificationTag(IllegalDataClassificationTagException ex) {
        // Message is resolved at the throw site via MessageSource — see DefaultDataClassificationService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_DATA_CLASSIFICATION_TAG");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(RoleNotFoundException.class)
    ProblemDetail handleRoleNotFound(RoleNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.role_not_found"));
        pd.setProperty("error", "ROLE_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(RoleNameAlreadyExistsException.class)
    ProblemDetail handleRoleNameAlreadyExists(RoleNameAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.role_name_already_exists"));
        pd.setProperty("error", "ROLE_NAME_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SystemRoleImmutableException.class)
    ProblemDetail handleSystemRoleImmutable(SystemRoleImmutableException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.role_system_immutable"));
        pd.setProperty("error", "ROLE_SYSTEM_IMMUTABLE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(RoleInUseException.class)
    ProblemDetail handleRoleInUse(RoleInUseException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.role_in_use"));
        pd.setProperty("error", "ROLE_IN_USE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ReviewDelegationNotFoundException.class)
    ProblemDetail handleReviewDelegationNotFound(ReviewDelegationNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.review_delegation_not_found"));
        pd.setProperty("error", "REVIEW_DELEGATION_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalReviewDelegationException.class)
    ProblemDetail handleIllegalReviewDelegation(IllegalReviewDelegationException ex) {
        // The message is already localized by the service, which builds it from the specific rule
        // that failed — echoing it is more useful than a generic "invalid delegation".
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_REVIEW_DELEGATION");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ReviewPlanNotFoundException.class)
    ProblemDetail handleReviewPlanNotFound(ReviewPlanNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.review_plan_not_found"));
        pd.setProperty("error", "REVIEW_PLAN_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ReviewPlanInUseException.class)
    ProblemDetail handleReviewPlanInUse(ReviewPlanInUseException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.review_plan_in_use"));
        pd.setProperty("error", "REVIEW_PLAN_IN_USE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ReviewPlanNameAlreadyExistsException.class)
    ProblemDetail handleReviewPlanNameAlreadyExists(ReviewPlanNameAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.review_plan_name_already_exists"));
        pd.setProperty("error", "REVIEW_PLAN_NAME_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalReviewPlanException.class)
    ProblemDetail handleIllegalReviewPlan(IllegalReviewPlanException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.illegal_review_plan"));
        pd.setProperty("error", "ILLEGAL_REVIEW_PLAN");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvalidSqlException.class)
    ProblemDetail handleInvalidSql(InvalidSqlException ex) {
        // Message resolved at throw site via MessageSource
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "INVALID_SQL");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DataChangeUnrecordableException.class)
    ProblemDetail handleDataChangeUnrecordable(DataChangeUnrecordableException ex) {
        // Message resolved at throw site via MessageSource, the same text the executor fails with.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "DATA_CHANGE_UNRECORDABLE");
        pd.setProperty("reason", ex.reason().name());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UnrewritableRowSecurityException.class)
    ProblemDetail handleUnrewritableRowSecurity(UnrewritableRowSecurityException ex) {
        // Message resolved at throw site via MessageSource — see RowSecurityRewriter.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ROW_SECURITY_UNREWRITABLE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(RowSecurityPolicyNotFoundException.class)
    ProblemDetail handleRowSecurityPolicyNotFound(RowSecurityPolicyNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.row_security_policy_not_found"));
        pd.setProperty("error", "ROW_SECURITY_POLICY_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvalidSimulationPeriodException.class)
    ProblemDetail handleInvalidSimulationPeriod(InvalidSimulationPeriodException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                messageSource.getMessage("error.invalid_simulation_period", null,
                        LocaleContextHolder.getLocale()));
        pd.setProperty("error", "INVALID_SIMULATION_PERIOD");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalRowSecurityPolicyException.class)
    ProblemDetail handleIllegalRowSecurityPolicy(IllegalRowSecurityPolicyException ex) {
        // Message is resolved at the throw site via MessageSource — see DefaultRowSecurityPolicyAdminService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_ROW_SECURITY_POLICY");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ExportPolicyNotFoundException.class)
    ProblemDetail handleExportPolicyNotFound(ExportPolicyNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.export_policy_not_found"));
        pd.setProperty("error", "EXPORT_POLICY_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalExportPolicyException.class)
    ProblemDetail handleIllegalExportPolicy(IllegalExportPolicyException ex) {
        // Message is resolved at the throw site via MessageSource — see DefaultExportPolicyAdminService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_EXPORT_POLICY");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(RowLimitPolicyNotFoundException.class)
    ProblemDetail handleRowLimitPolicyNotFound(RowLimitPolicyNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.row_limit_policy_not_found"));
        pd.setProperty("error", "ROW_LIMIT_POLICY_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalRowLimitPolicyException.class)
    ProblemDetail handleIllegalRowLimitPolicy(IllegalRowLimitPolicyException ex) {
        // Message is resolved at the throw site via MessageSource — see DefaultRowLimitPolicyAdminService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_ROW_LIMIT_POLICY");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DataBudgetNotFoundException.class)
    ProblemDetail handleDataBudgetNotFound(DataBudgetNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.data_budget.not_found"));
        pd.setProperty("error", "DATA_BUDGET_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalDataBudgetException.class)
    ProblemDetail handleIllegalDataBudget(IllegalDataBudgetException ex) {
        // Message is resolved at the throw site via MessageSource — see DefaultDataBudgetAdminService.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_DATA_BUDGET");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DataBudgetExhaustedException.class)
    ProblemDetail handleDataBudgetExhausted(DataBudgetExhaustedException ex) {
        // Message is resolved at the throw site — it names the exhausted budget.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        pd.setProperty("error", "DATA_BUDGET_EXHAUSTED");
        var budget = ex.budget();
        if (budget != null) {
            pd.setProperty("budgetId", budget.budgetId());
            pd.setProperty("maxRows", budget.maxRows());
            pd.setProperty("maxBytes", budget.maxBytes());
            pd.setProperty("windowMinutes", budget.windowMinutes());
        }
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(QueryExecutionTimeoutException.class)
    ProblemDetail handleQueryExecutionTimeout(QueryExecutionTimeoutException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT,
                msg("error.query_execution_timeout", ex.timeout().toSeconds()));
        pd.setProperty("error", "QUERY_EXECUTION_TIMEOUT");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("timeoutSeconds", ex.timeout().toSeconds());
        return pd;
    }

    @ExceptionHandler(QueryExecutionFailedException.class)
    ProblemDetail handleQueryExecutionFailed(QueryExecutionFailedException ex) {
        // Message resolved at throw site via MessageSource
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "QUERY_EXECUTION_FAILED");
        pd.setProperty("timestamp", Instant.now().toString());
        if (ex.sqlState() != null) {
            pd.setProperty("sqlState", ex.sqlState());
        }
        pd.setProperty("vendorCode", ex.vendorCode());
        return pd;
    }

    @ExceptionHandler(DatasourceUnavailableException.class)
    ProblemDetail handleDatasourceUnavailable(DatasourceUnavailableException ex) {
        // Message resolved at throw site via MessageSource
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "DATASOURCE_UNAVAILABLE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(PoolInitializationException.class)
    ProblemDetail handlePoolInitialization(PoolInitializationException ex) {
        // Message resolved at throw site via MessageSource
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        pd.setProperty("error", "POOL_INITIALIZATION_FAILED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(QueryConcurrencyLimitExceededException.class)
    ProblemDetail handleQueryConcurrencyLimitExceeded(QueryConcurrencyLimitExceededException ex) {
        // Message resolved at throw site via MessageSource
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        pd.setProperty("error", "QUERY_CONCURRENCY_LIMIT");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(QueryRequestNotFoundException.class)
    ProblemDetail handleQueryRequestNotFound(QueryRequestNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.query_request_not_found"));
        pd.setProperty("error", "QUERY_REQUEST_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    // One mapping for a resubmitted query or API request (#1456).
    @ExceptionHandler(ResubmissionSourceNotFoundException.class)
    ProblemDetail handleResubmissionSourceNotFound(ResubmissionSourceNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.resubmission_source_not_found"));
        pd.setProperty("error", "RESUBMISSION_SOURCE_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ResubmissionSourceInvalidException.class)
    ProblemDetail handleResubmissionSourceInvalid(ResubmissionSourceInvalidException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.resubmission_source_invalid"));
        pd.setProperty("error", "RESUBMISSION_SOURCE_INVALID");
        pd.setProperty("reason", ex.reason());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    // One mapping for the manual nudge of queries, API requests and deployments (#1455).
    @ExceptionHandler(ReviewNudgeNotPendingException.class)
    ProblemDetail handleReviewNudgeNotPending(ReviewNudgeNotPendingException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.review_nudge_not_pending"));
        pd.setProperty("error", "REVIEW_NUDGE_NOT_PENDING");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(ReviewNudgeTooSoonException.class)
    ResponseEntity<ProblemDetail> handleReviewNudgeTooSoon(ReviewNudgeTooSoonException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                msg("error.review_nudge_too_soon"));
        pd.setProperty("error", "REVIEW_NUDGE_TOO_SOON");
        pd.setProperty("nudge_available_at", ex.availableAt().toString());
        pd.setProperty("timestamp", Instant.now().toString());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.retryAfterSeconds()))
                .body(pd);
    }

    @ExceptionHandler(IllegalQueryStatusTransitionException.class)
    ProblemDetail handleIllegalQueryStatusTransition(IllegalQueryStatusTransitionException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.illegal_status_transition"));
        pd.setProperty("error", "ILLEGAL_STATUS_TRANSITION");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("actual", ex.actual().name());
        pd.setProperty("expected", ex.expected().name());
        return pd;
    }

    @ExceptionHandler(UnsupportedLanguageException.class)
    ProblemDetail handleUnsupportedLanguage(UnsupportedLanguageException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                msg("error.unsupported_language"));
        pd.setProperty("error", "UNSUPPORTED_LANGUAGE");
        pd.setProperty("timestamp", Instant.now().toString());
        if (ex.code() != null) {
            pd.setProperty("language", ex.code());
        }
        return pd;
    }

    @ExceptionHandler(LanguageNotInAllowedListException.class)
    ProblemDetail handleLanguageNotInAllowedList(LanguageNotInAllowedListException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                msg("error.language_not_in_allowed_list"));
        pd.setProperty("error", "LANGUAGE_NOT_IN_ALLOWED_LIST");
        pd.setProperty("timestamp", Instant.now().toString());
        if (ex.code() != null) {
            pd.setProperty("language", ex.code());
        }
        return pd;
    }

    @ExceptionHandler(UserPreferenceInvalidException.class)
    ProblemDetail handleUserPreferenceInvalid(UserPreferenceInvalidException ex) {
        var detailKey = switch (ex.reason()) {
            case KEY_INVALID -> "error.user_preference.key_invalid";
            case NAMESPACE_UNKNOWN -> "error.user_preference.namespace_unknown";
            case VALUE_INVALID -> "error.user_preference.value_invalid";
            case VALUE_TOO_LARGE -> "error.user_preference.value_too_large";
            case DOCUMENT_TOO_LARGE -> "error.user_preference.document_too_large";
        };
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, msg(detailKey));
        pd.setProperty("error", "USER_PREFERENCE_INVALID");
        pd.setProperty("reason", ex.reason().name().toLowerCase(Locale.ROOT));
        pd.setProperty("timestamp", Instant.now().toString());
        if (ex.key() != null) {
            // A refused key can be any text of any length. The round trip replaces an unpaired
            // surrogate, which the JSON writer would fail on.
            var key = ex.key().substring(0, Math.min(ex.key().length(), 100));
            pd.setProperty("key", new String(key.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        }
        return pd;
    }

    @ExceptionHandler(SavedViewNotFoundException.class)
    ProblemDetail handleSavedViewNotFound(SavedViewNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.saved_view.not_found"));
        pd.setProperty("error", "SAVED_VIEW_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SavedViewNameConflictException.class)
    ProblemDetail handleSavedViewNameConflict(SavedViewNameConflictException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.saved_view.name_conflict"));
        pd.setProperty("error", "SAVED_VIEW_NAME_CONFLICT");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SavedViewLimitExceededException.class)
    ProblemDetail handleSavedViewLimitExceeded(SavedViewLimitExceededException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.saved_view.limit_reached", ex.limit()));
        pd.setProperty("error", "SAVED_VIEW_LIMIT_REACHED");
        pd.setProperty("limit", ex.limit());
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SavedViewInvalidException.class)
    ProblemDetail handleSavedViewInvalid(SavedViewInvalidException ex) {
        var detailKey = switch (ex.reason()) {
            case LIST_UNKNOWN -> "error.saved_view.list_unknown";
            case NAME_INVALID -> "error.saved_view.name_invalid";
            case STATE_INVALID -> "error.saved_view.state_invalid";
            case STATE_TOO_LARGE -> "error.saved_view.state_too_large";
        };
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, msg(detailKey));
        pd.setProperty("error", "SAVED_VIEW_INVALID");
        pd.setProperty("reason", ex.reason().name().toLowerCase(Locale.ROOT));
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalLocalizationConfigException.class)
    ProblemDetail handleIllegalLocalizationConfig(IllegalLocalizationConfigException ex) {
        // Message resolved at throw site via MessageSource
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        pd.setProperty("error", "ILLEGAL_LOCALIZATION_CONFIG");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(MissingAiConfigForDatasourceException.class)
    ProblemDetail handleMissingAiConfigForDatasource(MissingAiConfigForDatasourceException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.datasource.ai_config_required"));
        pd.setProperty("error", "AI_CONFIG_REQUIRED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    /**
     * One answer for an unknown id and for a configuration of another organization: the body carries
     * nothing that tells them apart, so it never confirms that an id exists elsewhere.
     */
    @ExceptionHandler(IllegalAiConfigBindingException.class)
    ProblemDetail handleIllegalAiConfigBinding(IllegalAiConfigBindingException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.ai_config.illegal_binding"));
        pd.setProperty("error", "ILLEGAL_AI_CONFIG_BINDING");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(CustomDriverNotFoundException.class)
    ProblemDetail handleCustomDriverNotFound(CustomDriverNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.custom_driver.not_found"));
        pd.setProperty("error", "CUSTOM_DRIVER_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("driverId", ex.driverId().toString());
        return pd;
    }

    @ExceptionHandler(ConnectorNotFoundException.class)
    ProblemDetail handleConnectorNotFound(ConnectorNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.connector.not_found"));
        pd.setProperty("error", "CONNECTOR_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("connectorId", ex.connectorId());
        return pd;
    }

    @ExceptionHandler(CustomDriverDuplicateException.class)
    ProblemDetail handleCustomDriverDuplicate(CustomDriverDuplicateException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.custom_driver.duplicate"));
        pd.setProperty("error", "CUSTOM_DRIVER_DUPLICATE");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("existingDriverId", ex.existingDriverId().toString());
        return pd;
    }

    @ExceptionHandler(CustomDriverInUseException.class)
    ProblemDetail handleCustomDriverInUse(CustomDriverInUseException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.custom_driver.in_use"));
        pd.setProperty("error", "CUSTOM_DRIVER_IN_USE");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("referencedBy", ex.referencedBy().stream().map(Object::toString).toList());
        return pd;
    }

    @ExceptionHandler(CustomDriverChecksumMismatchException.class)
    ProblemDetail handleCustomDriverChecksumMismatch(CustomDriverChecksumMismatchException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.custom_driver.checksum_mismatch", ex.expectedSha256(), ex.actualSha256()));
        pd.setProperty("error", "CUSTOM_DRIVER_CHECKSUM_MISMATCH");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("expectedSha256", ex.expectedSha256());
        pd.setProperty("actualSha256", ex.actualSha256());
        return pd;
    }

    @ExceptionHandler(CustomDriverTooLargeException.class)
    ProblemDetail handleCustomDriverTooLarge(CustomDriverTooLargeException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE,
                msg("error.custom_driver.too_large", ex.maxBytes()));
        pd.setProperty("error", "CUSTOM_DRIVER_TOO_LARGE");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("maxBytes", ex.maxBytes());
        return pd;
    }

    @ExceptionHandler(CustomDriverInvalidJarException.class)
    ProblemDetail handleCustomDriverInvalidJar(CustomDriverInvalidJarException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.custom_driver.invalid_jar", ex.driverClass()));
        pd.setProperty("error", "CUSTOM_DRIVER_INVALID_JAR");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("driverClass", ex.driverClass());
        return pd;
    }

    @ExceptionHandler(OAuth2ConfigNotFoundException.class)
    ProblemDetail handleOAuth2ConfigNotFound(OAuth2ConfigNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.oauth2.config_not_found"));
        pd.setProperty("error", "OAUTH2_CONFIG_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        pd.setProperty("provider", ex.provider().name());
        return pd;
    }

    @ExceptionHandler(OAuth2ConfigInvalidException.class)
    ProblemDetail handleOAuth2ConfigInvalid(OAuth2ConfigInvalidException ex) {
        // Message resolved at throw site via MessageSource.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "OAUTH2_CONFIG_INVALID");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SamlConfigInvalidException.class)
    ProblemDetail handleSamlConfigInvalid(SamlConfigInvalidException ex) {
        // Message resolved at throw site via MessageSource.
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        pd.setProperty("error", "SAML_CONFIG_INVALID");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SystemSmtpNotConfiguredException.class)
    ProblemDetail handleSystemSmtpNotConfigured(SystemSmtpNotConfiguredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.system_smtp.not_configured"));
        pd.setProperty("error", "SYSTEM_SMTP_NOT_CONFIGURED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SystemSmtpSecretRequiredException.class)
    ProblemDetail handleSystemSmtpSecretRequired(SystemSmtpSecretRequiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.system_smtp_secret_required"));
        pd.setProperty("error", "SYSTEM_SMTP_SECRET_REQUIRED");
        pd.setProperty("field", "smtp_password");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SystemSmtpDeliveryException.class)
    ProblemDetail handleSystemSmtpDelivery(SystemSmtpDeliveryException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                msg("error.notification_delivery_failed"));
        pd.setProperty("error", "SYSTEM_SMTP_DELIVERY_FAILED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(SystemSmtpNotConfiguredForInviteException.class)
    ProblemDetail handleSystemSmtpNotConfiguredForInvite(SystemSmtpNotConfiguredForInviteException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.system_smtp.not_configured_for_invite"));
        pd.setProperty("error", "SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvitationNotFoundException.class)
    ProblemDetail handleInvitationNotFound(InvitationNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.invitation.not_found"));
        pd.setProperty("error", "INVITATION_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvitationExpiredException.class)
    ProblemDetail handleInvitationExpired(InvitationExpiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.invitation.expired"));
        pd.setProperty("error", "INVITATION_EXPIRED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvitationAlreadyAcceptedException.class)
    ProblemDetail handleInvitationAlreadyAccepted(InvitationAlreadyAcceptedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.invitation.already_accepted"));
        pd.setProperty("error", "INVITATION_ALREADY_ACCEPTED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvitationRevokedException.class)
    ProblemDetail handleInvitationRevoked(InvitationRevokedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.invitation.revoked"));
        pd.setProperty("error", "INVITATION_REVOKED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DuplicatePendingInvitationException.class)
    ProblemDetail handleDuplicatePendingInvitation(DuplicatePendingInvitationException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.invitation.duplicate_pending"));
        pd.setProperty("error", "DUPLICATE_PENDING_INVITATION");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvitationEmailAlreadyMemberException.class)
    ProblemDetail handleInvitationEmailAlreadyMember(InvitationEmailAlreadyMemberException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.invitation.email_already_member"));
        pd.setProperty("error", "INVITATION_EMAIL_ALREADY_MEMBER");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(InvitationGroupsForbiddenException.class)
    ProblemDetail handleInvitationGroupsForbidden(InvitationGroupsForbiddenException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
                msg("error.invitation.groups_forbidden"));
        pd.setProperty("error", "INVITATION_GROUPS_FORBIDDEN");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(PasswordResetTokenNotFoundException.class)
    ProblemDetail handlePasswordResetNotFound(PasswordResetTokenNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                msg("error.password_reset.not_found"));
        pd.setProperty("error", "PASSWORD_RESET_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(PasswordResetTokenExpiredException.class)
    ProblemDetail handlePasswordResetExpired(PasswordResetTokenExpiredException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.password_reset.expired"));
        pd.setProperty("error", "PASSWORD_RESET_EXPIRED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(PasswordResetTokenAlreadyUsedException.class)
    ProblemDetail handlePasswordResetAlreadyUsed(PasswordResetTokenAlreadyUsedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.password_reset.already_used"));
        pd.setProperty("error", "PASSWORD_RESET_ALREADY_USED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(PasswordResetTokenRevokedException.class)
    ProblemDetail handlePasswordResetRevoked(PasswordResetTokenRevokedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                msg("error.password_reset.revoked"));
        pd.setProperty("error", "PASSWORD_RESET_REVOKED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UserGroupNotFoundException.class)
    ProblemDetail handleUserGroupNotFound(UserGroupNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.user_group_not_found"));
        pd.setProperty("error", "USER_GROUP_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UserGroupNameAlreadyExistsException.class)
    ProblemDetail handleUserGroupNameAlreadyExists(UserGroupNameAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.user_group_name_already_exists"));
        pd.setProperty("error", "USER_GROUP_NAME_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UserGroupDefaultScimManagedException.class)
    ProblemDetail handleUserGroupDefaultScimManaged(UserGroupDefaultScimManagedException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                msg("error.user_group_default_scim_managed"));
        pd.setProperty("error", "USER_GROUP_DEFAULT_SCIM_MANAGED");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(UserGroupMembershipNotFoundException.class)
    ProblemDetail handleUserGroupMembershipNotFound(UserGroupMembershipNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.user_group_membership_not_found"));
        pd.setProperty("error", "USER_GROUP_MEMBERSHIP_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceReviewerNotFoundException.class)
    ProblemDetail handleDatasourceReviewerNotFound(DatasourceReviewerNotFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, msg("error.datasource_reviewer_not_found"));
        pd.setProperty("error", "DATASOURCE_REVIEWER_NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(DatasourceReviewerAlreadyExistsException.class)
    ProblemDetail handleDatasourceReviewerAlreadyExists(DatasourceReviewerAlreadyExistsException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, msg("error.datasource_reviewer_already_exists"));
        pd.setProperty("error", "DATASOURCE_REVIEWER_ALREADY_EXISTS");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(IllegalDatasourceReviewerException.class)
    ProblemDetail handleIllegalDatasourceReviewer(IllegalDatasourceReviewerException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, msg("error.illegal_datasource_reviewer"));
        pd.setProperty("error", "ILLEGAL_DATASOURCE_REVIEWER");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ProblemDetail handleNoResourceFound(NoResourceFoundException ex) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        pd.setProperty("error", "NOT_FOUND");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    /**
     * Spring Security's firewall checks a header's value, a header's name and a parameter's name
     * when it is read, and throws from wherever that is: an argument resolver, a controller, a
     * service. That is the client's error, so it is the 400 that {@link SecurityExceptionHandler}
     * answers when the firewall refuses a request on arrival or in a filter, not the catch-all's
     * 500. Neither the message nor the exception is logged or returned, whichever firewall worded
     * it: as Spring Security words it, the message quotes what the client sent, control
     * characters included.
     */
    @ExceptionHandler(RequestRejectedException.class)
    ProblemDetail handleRequestRejected(RequestRejectedException ex) {
        return requestRejected();
    }

    private ProblemDetail requestRejected() {
        log.debug("A request was refused while it was being handled");
        return clientError("REQUEST_REJECTED", HttpStatus.BAD_REQUEST, "error.request_rejected");
    }

    /**
     * A body the message converter could not read: no JSON at all, or a value of the wrong kind.
     * The client's error. The parser's message quotes what it could not read, line breaks
     * included, so neither it nor the exception is logged or returned.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        return unreadableBody(ex);
    }

    /**
     * Whatever nothing above handles. What the framework itself classes as the client's error is
     * answered as one: an exception Spring gives a 4xx status (a method or a content type the
     * endpoint does not have, an answer format it cannot write, a missing parameter), a multipart
     * body that cannot be parsed, a body Tomcat found too large or could not read as parameters.
     * Their messages can quote the request, so none is logged or returned; at most the
     * exception's class is logged, at DEBUG. Everything else is the server's error.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnhandled(Exception ex) {
        if (ex instanceof ErrorResponse refused && refused.getStatusCode().is4xxClientError()) {
            log.debug("Answering {} for {}", refused.getStatusCode().value(), ex.getClass().getName());
            return ResponseEntity.status(refused.getStatusCode()).headers(refused.getHeaders())
                    .body(clientError(refused.getStatusCode()));
        }
        if (ex instanceof MultipartException) {
            return ResponseEntity.badRequest().body(unreadableBody(ex));
        }
        if (ex instanceof InvalidParameterException unread) {
            // The firewall refuses the 400 kind where the parameters are read through it.
            return unread.getErrorCode() == HttpStatus.CONTENT_TOO_LARGE.value()
                    ? ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(clientError(HttpStatus.CONTENT_TOO_LARGE))
                    : ResponseEntity.badRequest().body(requestRejected());
        }
        return ResponseEntity.internalServerError().body(handleGeneral(ex));
    }

    // Which exceptions, never what they say. A parser's verdict on the input, or the client going
    // away, is the client's and is logged at DEBUG. Anything else may be a fault of the server's
    // own that lands in the same exception (a request record whose constructor throws, an upload
    // directory that is gone), and is logged where it is seen.
    private ProblemDetail unreadableBody(Exception ex) {
        var kinds = new StringBuilder(ex.getClass().getName());
        var fault = Fault.UNDECIDED;
        int depth = 0;
        for (Throwable cause = ex.getCause(); cause != null && depth++ < 16; cause = cause.getCause()) {
            if (kinds.length() < 300) {
                kinds.append(" <- ").append(cause.getClass().getName());
            }
            if (fault == Fault.UNDECIDED) {
                fault = faultOf(cause);
            }
        }
        if (fault == Fault.THE_SERVERS) {
            log.warn("A request body could not be read, and not only for what it held: {}", kinds);
        } else {
            log.debug("A request body could not be read: {}", kinds);
        }
        return clientError("VALIDATION_ERROR", HttpStatus.BAD_REQUEST, "error.request_body_unreadable");
    }

    private enum Fault { THE_INPUTS, THE_SERVERS, UNDECIDED }

    // A parser's verdict settles it: what lies under one is its reason (a date that does not
    // parse), not a fault. So does the connection ending. A read that failed is judged by its cause.
    private static Fault faultOf(Throwable cause) {
        if (cause instanceof ValueInstantiationException) {
            return Fault.THE_SERVERS;
        }
        if (cause instanceof JacksonIOException || cause instanceof IllegalCharsetNameException
                || cause instanceof UnsupportedCharsetException || cause instanceof EOFException
                || cause instanceof SocketTimeoutException || cause instanceof SocketException
                || cause.getClass().getName().startsWith("org.apache.tomcat.util.http.fileupload.")) {
            return Fault.UNDECIDED;
        }
        // Tomcat's exception for a body it cannot take, and for a client that went away.
        return cause instanceof JacksonException || cause instanceof BadRequestException
                ? Fault.THE_INPUTS : Fault.THE_SERVERS;
    }

    private ProblemDetail clientError(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> clientError("VALIDATION_ERROR", status, "error.validation_failed");
            case 405 -> clientError("METHOD_NOT_ALLOWED", status, "error.method_not_allowed");
            case 406 -> clientError("NOT_ACCEPTABLE", status, "error.not_acceptable");
            case 413 -> clientError("CONTENT_TOO_LARGE", status, "error.content_too_large");
            case 415 -> clientError("UNSUPPORTED_MEDIA_TYPE", status, "error.unsupported_media_type");
            default -> clientError("HTTP_" + status.value(), status, "error.request_not_servable");
        };
    }

    private ProblemDetail clientError(String error, HttpStatusCode status, String messageKey) {
        var pd = ProblemDetail.forStatusAndDetail(status, msg(messageKey));
        pd.setProperty("error", error);
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }

    ProblemDetail handleGeneral(Exception ex) {
        log.error("Unhandled exception bubbled to GlobalExceptionHandler", ex);
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, msg("error.internal"));
        pd.setProperty("error", "INTERNAL_SERVER_ERROR");
        pd.setProperty("timestamp", Instant.now().toString());
        return pd;
    }
}
