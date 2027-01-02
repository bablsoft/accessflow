package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.ResubmissionSourceNotFoundException;
import com.bablsoft.accessflow.core.api.ResubmissionSourceInvalidException;
import com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException;
import com.bablsoft.accessflow.core.api.ReviewNudgeNotPendingException;
import com.bablsoft.accessflow.core.api.ConnectionFailureReason;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DatasourceNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionAlreadyExistsException;
import com.bablsoft.accessflow.core.api.DatasourcePermissionNotFoundException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DriverResolutionException;
import com.bablsoft.accessflow.core.api.EmailAlreadyExistsException;
import com.bablsoft.accessflow.core.api.IllegalDatasourcePermissionException;
import com.bablsoft.accessflow.core.api.InvalidSecretReferenceException;
import com.bablsoft.accessflow.core.api.SecretProviderDisabledException;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.api.IllegalUserOperationException;
import com.bablsoft.accessflow.core.api.ReviewPlanNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.UserIsServiceAccountException;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.SavedViewInvalidException;
import com.bablsoft.accessflow.core.api.SavedViewLimitExceededException;
import com.bablsoft.accessflow.core.api.SavedViewNameConflictException;
import com.bablsoft.accessflow.core.api.SavedViewNotFoundException;
import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException;
import com.bablsoft.accessflow.core.api.UserGroupMembershipNotFoundException;
import com.bablsoft.accessflow.core.api.UserGroupNameAlreadyExistsException;
import com.bablsoft.accessflow.core.api.UserGroupNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceReviewerNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceReviewerAlreadyExistsException;
import com.bablsoft.accessflow.core.api.IllegalDatasourceReviewerException;
import com.bablsoft.accessflow.proxy.api.DatasourceUnavailableException;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.proxy.api.PoolInitializationException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.bablsoft.accessflow.security.api.ServiceAccountSignInException;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.apache.catalina.connector.ClientAbortException;
import org.apache.coyote.BadRequestException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.apache.tomcat.util.http.fileupload.MultipartStream.MalformedStreamException;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingPathVariableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.exc.ValueInstantiationException;

import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.UnsupportedCharsetException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GlobalExceptionHandlerTest {

    @Mock MessageSource messageSource;

    private GlobalExceptionHandler handler;
    private Logger handlerLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        lenient().when(messageSource.getMessage(anyString(), any(), any(Locale.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        handler = new GlobalExceptionHandler(messageSource);
        handlerLogger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        handlerLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        handlerLogger.detachAppender(logAppender);
        handlerLogger.setLevel(null);
        logAppender.stop();
    }

    // The firewall's message quotes what the client sent, control characters included. The
    // handler's one line is written at DEBUG, so that is the level it is read at here: at the
    // suite's own level there would be no line to look at.
    @Test
    void requestTheFirewallRefusesReturns400AndLogsNothingOfIt() {
        handlerLogger.setLevel(Level.DEBUG);
        var ex = new RequestRejectedException("The request was rejected because the header: "
                + "\"User-Agent \" has a value \"probe-marker\u0085\" that is not allowed.");

        var pd = handler.handleRequestRejected(ex);

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getDetail()).isEqualTo("error.request_rejected");
        assertThat(pd.getProperties()).containsEntry("error", "REQUEST_REJECTED").containsKey("timestamp");
        assertThat(pd.toString()).doesNotContain("probe-marker");
        assertThat(logAppender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage()).doesNotContain("probe-marker");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    @Test
    void validationErrorReturns400WithFieldErrors() throws Exception {
        var binding = new BeanPropertyBindingResult(new Object(), "request");
        binding.addError(new FieldError("request", "email", "must not be blank"));
        var ex = new MethodArgumentNotValidException(stubMethodParameter(), binding);

        var pd = handler.handleValidation(ex);

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties()).containsEntry("error", "VALIDATION_ERROR");
        @SuppressWarnings("unchecked")
        var fields = (Map<String, String>) pd.getProperties().get("fields");
        assertThat(fields).containsEntry("email", "must not be blank");
    }

    @Test
    void validationErrorWithDuplicateFieldKeepsFirstMessage() throws Exception {
        var binding = new BeanPropertyBindingResult(new Object(), "request");
        binding.addError(new FieldError("request", "email", "first message"));
        binding.addError(new FieldError("request", "email", "second message"));
        var ex = new MethodArgumentNotValidException(stubMethodParameter(), binding);

        var pd = handler.handleValidation(ex);

        @SuppressWarnings("unchecked")
        var fields = (Map<String, String>) pd.getProperties().get("fields");
        assertThat(fields).containsEntry("email", "first message");
    }

    @Test
    void serviceAccountSignInReturns401WithDistinctCode() {
        var pd = handler.handleServiceAccountSignIn(new ServiceAccountSignInException());

        assertThat(pd.getStatus()).isEqualTo(401);
        assertThat(pd.getDetail()).isEqualTo("error.service_account_sign_in_blocked");
        assertThat(pd.getProperties()).containsEntry("error", "SERVICE_ACCOUNT_SIGN_IN_BLOCKED");
    }

    @Test
    void authenticationExceptionReturns401() {
        var pd = handler.handleAuthentication(new AuthenticationException("bad creds") {
        });

        assertThat(pd.getStatus()).isEqualTo(401);
        assertThat(pd.getProperties()).containsEntry("error", "UNAUTHORIZED");
    }

    @Test
    void accessDeniedReturns403() {
        var pd = handler.handleAccessDenied(new AccessDeniedException("forbidden"));

        assertThat(pd.getStatus()).isEqualTo(403);
        assertThat(pd.getProperties()).containsEntry("error", "FORBIDDEN");
    }

    @Test
    void emailAlreadyExistsReturns409() {
        var pd = handler.handleEmailAlreadyExists(new EmailAlreadyExistsException("x@y.z"));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error", "EMAIL_ALREADY_EXISTS");
    }

    @Test
    void userNotFoundReturns404() {
        var pd = handler.handleUserNotFound(new UserNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "USER_NOT_FOUND");
    }

    @Test
    void userIsServiceAccountReturns409WithTheServiceAccountPath() {
        var id = UUID.randomUUID();
        var pd = handler.handleUserIsServiceAccount(new UserIsServiceAccountException(id));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties())
                .containsEntry("error", "USER_IS_SERVICE_ACCOUNT")
                .containsEntry("service_account_path", "/api/v1/admin/service-accounts/" + id)
                .containsKey("timestamp");
    }

    @Test
    void illegalUserOperationReturns422() {
        var pd = handler.handleIllegalUserOperation(new IllegalUserOperationException("nope"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "ILLEGAL_USER_OPERATION");
    }

    @Test
    void datasourceNotFoundReturns404() {
        var pd = handler.handleDatasourceNotFound(new DatasourceNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "DATASOURCE_NOT_FOUND");
    }

    @Test
    void datasourceNameAlreadyExistsReturns409() {
        var pd = handler.handleDatasourceNameAlreadyExists(
                new DatasourceNameAlreadyExistsException("dup"));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_NAME_ALREADY_EXISTS");
    }

    @Test
    void datasourcePermissionAlreadyExistsReturns409() {
        var pd = handler.handleDatasourcePermissionAlreadyExists(
                new DatasourcePermissionAlreadyExistsException(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_PERMISSION_ALREADY_EXISTS");
    }

    @Test
    void reviewPlanNameAlreadyExistsReturns409() {
        var pd = handler.handleReviewPlanNameAlreadyExists(
                new ReviewPlanNameAlreadyExistsException("Default"));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties())
                .containsEntry("error", "REVIEW_PLAN_NAME_ALREADY_EXISTS");
    }

    @Test
    void datasourcePermissionNotFoundReturns404() {
        var pd = handler.handleDatasourcePermissionNotFound(
                new DatasourcePermissionNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_PERMISSION_NOT_FOUND");
    }

    @Test
    void datasourceConnectionTestReturns422() {
        var pd = handler.handleDatasourceConnectionTest(
                new DatasourceConnectionTestException("can't connect"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_CONNECTION_TEST_FAILED")
                .containsEntry("reason", "UNKNOWN");
        assertThat(pd.getDetail()).isEqualTo("error.datasource_connection_test_failed");
    }

    @Test
    void datasourceConnectionTestNamesTheClassifiedReasonAndNeverTheDriverMessage() {
        for (var reason : ConnectionFailureReason.values()) {
            if (reason == ConnectionFailureReason.UNKNOWN) {
                continue;
            }
            var pd = handler.handleDatasourceConnectionTest(
                    new DatasourceConnectionTestException("FATAL: role \"svc\" at 10.0.0.5", reason));

            assertThat(pd.getStatus()).isEqualTo(422);
            assertThat(pd.getDetail()).isEqualTo(
                    "error.datasource_connection_test_failed." + reason.name().toLowerCase());
            assertThat(pd.getDetail()).doesNotContain("10.0.0.5");
            assertThat(pd.getProperties()).containsEntry("reason", reason.name());
        }
    }

    @Test
    void datasourceConnectionTestTellsAnUnknownHostNameFromAnUnreachableHost() {
        var pd = handler.handleDatasourceConnectionTest(new DatasourceConnectionTestException(
                "nope.invalid", ConnectionFailureReason.HOST_NOT_FOUND));

        assertThat(pd.getDetail())
                .isEqualTo("error.datasource_connection_test_failed.host_not_found");
        assertThat(pd.getProperties()).containsEntry("reason", "HOST_NOT_FOUND");
    }

    @Test
    void datasourceConnectionTestExceptionDefaultsANullReasonToUnknown() {
        assertThat(new DatasourceConnectionTestException("x", null).reason())
                .isEqualTo(ConnectionFailureReason.UNKNOWN);
    }

    @Test
    void invalidSecretReferenceReturns400() {
        var pd = handler.handleInvalidSecretReference(
                new InvalidSecretReferenceException("vault:broken"));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getDetail()).isEqualTo("error.invalid_secret_reference");
        assertThat(pd.getProperties()).containsEntry("error", "INVALID_SECRET_REFERENCE");
    }

    @Test
    void secretProviderDisabledReturns400WithProvider() {
        var pd = handler.handleSecretProviderDisabled(
                new SecretProviderDisabledException("azure"));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties())
                .containsEntry("error", "SECRET_PROVIDER_DISABLED")
                .containsEntry("provider", "azure");
    }

    @Test
    void secretResolutionFailureReturns502WithThrowSiteMessage() {
        var pd = handler.handleSecretResolution(new SecretResolutionException(
                "vault", "vault:secret/prod/db#password", "resolved-at-throw-site"));

        assertThat(pd.getStatus()).isEqualTo(502);
        assertThat(pd.getDetail()).isEqualTo("resolved-at-throw-site");
        assertThat(pd.getProperties())
                .containsEntry("error", "SECRET_RESOLUTION_FAILED")
                .containsEntry("provider", "vault");
    }

    @Test
    void driverResolutionReturns422WithReasonAndDbType() {
        var ex = new DriverResolutionException(DbType.MYSQL,
                DriverResolutionException.Reason.OFFLINE_CACHE_MISS,
                "missing in cache");

        var pd = handler.handleDriverResolution(ex);

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("missing in cache");
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_DRIVER_UNAVAILABLE")
                .containsEntry("dbType", "MYSQL")
                .containsEntry("reason", "OFFLINE_CACHE_MISS");
    }

    @Test
    void illegalAiConfigBindingReturns422WithoutNamingTheConfiguration() {
        var aiConfigId = java.util.UUID.randomUUID();

        var pd = handler.handleIllegalAiConfigBinding(
                new com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException(aiConfigId));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("error.ai_config.illegal_binding");
        // Nothing but the code and the time: an unknown id and another organization's read alike.
        assertThat(pd.getProperties()).containsOnlyKeys("error", "timestamp")
                .containsEntry("error", "ILLEGAL_AI_CONFIG_BINDING");
        assertThat(pd.toString()).doesNotContain(aiConfigId.toString());
    }

    @Test
    void illegalDatasourcePermissionReturns422() {
        var pd = handler.handleIllegalDatasourcePermission(
                new IllegalDatasourcePermissionException("bad"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties())
                .containsEntry("error", "ILLEGAL_DATASOURCE_PERMISSION");
    }

    @Test
    void datasourceUrlCredentialsReturns422WithTheFieldAndNoValue() {
        var pd = handler.handleDatasourceUrlCredentials(
                new com.bablsoft.accessflow.core.api.DatasourceUrlCredentialsException(
                        "jdbc_url_override"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_URL_CONTAINS_CREDENTIALS")
                .containsEntry("field", "jdbc_url_override");
    }

    @Test
    void deniedColumnsNotSupportedReturns422() {
        var pd = handler.handleDeniedColumnsNotSupported(
                new com.bablsoft.accessflow.core.api.DeniedColumnsNotSupportedException(
                        com.bablsoft.accessflow.core.api.DbType.MONGODB));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties())
                .containsEntry("error", "DENIED_COLUMNS_NOT_SUPPORTED")
                .containsEntry("dbType", "MONGODB");
    }

    @Test
    void deniedShapesNotSupportedReturns422() {
        var pd = handler.handleDeniedShapesNotSupported(
                new com.bablsoft.accessflow.core.api.DeniedShapesNotSupportedException(
                        com.bablsoft.accessflow.core.api.DbType.REDIS));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties())
                .containsEntry("error", "DENIED_SHAPES_NOT_SUPPORTED")
                .containsEntry("dbType", "REDIS");
    }

    @Test
    void bytesScannedCapNotSupportedReturns422() {
        var pd = handler.handleBytesScannedCapNotSupported(
                new com.bablsoft.accessflow.core.api.BytesScannedCapNotSupportedException(
                        com.bablsoft.accessflow.core.api.DbType.POSTGRESQL));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties())
                .containsEntry("error", "BYTES_SCANNED_CAP_NOT_SUPPORTED")
                .containsEntry("dbType", "POSTGRESQL");
    }

    @Test
    void invalidRowLimitOverrideReturns400() {
        var pd = handler.handleInvalidRowLimitOverride(
                new com.bablsoft.accessflow.core.api.InvalidRowLimitOverrideException(0));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getDetail()).isNotBlank();
        assertThat(pd.getProperties()).containsEntry("error", "INVALID_ROW_LIMIT_OVERRIDE");
    }

    @Test
    void invalidSqlReturns422() {
        var pd = handler.handleInvalidSql(new InvalidSqlException("nope"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "INVALID_SQL");
    }

    @Test
    void queryExecutionTimeoutReturns504WithTimeoutMetadata() {
        var ex = new QueryExecutionTimeoutException(
                "timed out", Duration.ofSeconds(7), new RuntimeException());

        var pd = handler.handleQueryExecutionTimeout(ex);

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT.value());
        assertThat(pd.getProperties()).containsEntry("error", "QUERY_EXECUTION_TIMEOUT");
        assertThat(pd.getProperties()).containsEntry("timeoutSeconds", 7L);
    }

    @Test
    void queryExecutionFailedReturns422WithSqlStateAndVendorCode() {
        var ex = new QueryExecutionFailedException("relation missing",
                "ERROR: relation \"x\" does not exist", "42P01", 7,
                new RuntimeException());

        var pd = handler.handleQueryExecutionFailed(ex);

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "QUERY_EXECUTION_FAILED");
        assertThat(pd.getProperties()).containsEntry("sqlState", "42P01");
        assertThat(pd.getProperties()).containsEntry("vendorCode", 7);
    }

    @Test
    void queryExecutionFailedWithoutSqlStateOmitsTheProperty() {
        var ex = new QueryExecutionFailedException("oops", "oops detail", null, 0,
                new RuntimeException());

        var pd = handler.handleQueryExecutionFailed(ex);

        assertThat(pd.getProperties()).doesNotContainKey("sqlState");
        assertThat(pd.getProperties()).containsEntry("vendorCode", 0);
    }

    @Test
    void datasourceUnavailableReturns422() {
        var pd = handler.handleDatasourceUnavailable(
                new DatasourceUnavailableException("inactive"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "DATASOURCE_UNAVAILABLE");
    }

    @Test
    void poolInitializationFailedReturns503() {
        var pd = handler.handlePoolInitialization(
                new PoolInitializationException("bad creds", new RuntimeException()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(pd.getProperties()).containsEntry("error", "POOL_INITIALIZATION_FAILED");
    }

    @Test
    void queryConcurrencyLimitExceededReturns503() {
        var pd = handler.handleQueryConcurrencyLimitExceeded(
                new com.bablsoft.accessflow.proxy.api.QueryConcurrencyLimitExceededException(
                        "too many in flight"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(pd.getProperties()).containsEntry("error", "QUERY_CONCURRENCY_LIMIT");
        assertThat(pd.getDetail()).isEqualTo("too many in flight");
    }

    // The JSON parser's message quotes what it could not read, with the line break an escape
    // stood for. Read at TRACE: the handler must not write it at any level.
    @Test
    void anUnreadableBodyReturns400AndLogsNothingOfIt() {
        handlerLogger.setLevel(Level.TRACE);
        var ex = new HttpMessageNotReadableException("JSON parse error: Cannot deserialize value of type "
                + "`java.lang.Boolean` from String \"x\nforged-line-marker\"", new MockHttpInputMessage(new byte[0]));

        var pd = handler.handleUnreadableBody(ex);

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getDetail()).isEqualTo("error.request_body_unreadable");
        assertThat(pd.getProperties()).containsEntry("error", "VALIDATION_ERROR").containsKey("timestamp");
        assertThat(pd.toString()).doesNotContain("forged-line-marker");
        assertThat(logAppender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage()).isEqualTo("A request body could not be read: "
                    + "org.springframework.http.converter.HttpMessageNotReadableException");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    // Not an ErrorResponse, and its cause quotes the part's headers: a charset name holding a
    // line feed. Which exceptions is logged at DEBUG, never what they say.
    @Test
    void aMultipartBodyThatCannotBeParsedReturns400AndLogsNothingOfIt() {
        handlerLogger.setLevel(Level.TRACE);
        var ex = new MultipartException("Failed to parse multipart servlet request",
                new IllegalCharsetNameException("x\nforged-line-marker"));

        var answer = handler.handleUnhandled(ex);

        assertThat(answer.getStatusCode().value()).isEqualTo(400);
        assertThat(answer.getBody().getDetail()).isEqualTo("error.request_body_unreadable");
        assertThat(answer.getBody().getProperties()).containsEntry("error", "VALIDATION_ERROR");
        assertThat(logAppender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage()).isEqualTo("A request body could not be read: "
                    + "org.springframework.web.multipart.MultipartException <- "
                    + "java.nio.charset.IllegalCharsetNameException");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    // Reached only where the parameters are not read through the firewall, which refuses these.
    @Test
    void parametersTomcatCouldNotReadAreAnsweredAsTheFirewallAnswersThem() {
        handlerLogger.setLevel(Level.TRACE);

        var answer = handler.handleUnhandled(new InvalidParameterException("Parameter [forged-line-marker] ignored"));

        assertThat(answer.getStatusCode().value()).isEqualTo(400);
        assertThat(answer.getBody().getDetail()).isEqualTo("error.request_rejected");
        assertThat(answer.getBody().getProperties()).containsEntry("error", "REQUEST_REJECTED");
        assertThat(logAppender.list).extracting(ILoggingEvent::getFormattedMessage)
                .containsExactly("A request was refused while it was being handled");
    }

    // What Spring itself classes as the client's error keeps its status and the headers it
    // prescribes; its message, which can name what was sent, is neither returned nor logged.
    @ParameterizedTest
    @MethodSource("clientErrors")
    void anExceptionSpringClassesAsTheClientsErrorKeepsItsStatus(Exception ex, int status, String error,
                                                                String detail) {
        handlerLogger.setLevel(Level.TRACE);

        var answer = handler.handleUnhandled(ex);

        assertThat(answer.getStatusCode().value()).isEqualTo(status);
        assertThat(answer.getBody().getStatus()).isEqualTo(status);
        assertThat(answer.getBody().getDetail()).isEqualTo(detail);
        assertThat(answer.getBody().getProperties()).containsEntry("error", error).containsKey("timestamp");
        assertThat(answer.getBody().toString()).doesNotContain("zq-marker");
        assertThat(logAppender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage()).doesNotContain("zq-marker")
                    .isEqualTo("Answering " + status + " for " + ex.getClass().getName());
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    // Tomcat's own exception for a form body over its limit: its message quotes nothing.
    @Test
    void aFormBodyTomcatFoundTooLargeIsA413() {
        handlerLogger.setLevel(Level.TRACE);

        var answer = handler.handleUnhandled(new InvalidParameterException("too large", 413));

        assertThat(answer.getStatusCode().value()).isEqualTo(413);
        assertThat(answer.getBody().getProperties()).containsEntry("error", "CONTENT_TOO_LARGE");
        assertThat(logAppender.list).isEmpty();
    }

    static Stream<Arguments> clientErrors() {
        return Stream.of(
                Arguments.of(new HttpRequestMethodNotSupportedException("zq-marker", List.of("POST")), 405,
                        "METHOD_NOT_ALLOWED", "error.method_not_allowed"),
                Arguments.of(new HttpMediaTypeNotSupportedException(new MediaType("text", "zq-marker"),
                        List.of(MediaType.APPLICATION_JSON)), 415, "UNSUPPORTED_MEDIA_TYPE",
                        "error.unsupported_media_type"),
                Arguments.of(new HttpMediaTypeNotAcceptableException(List.of(MediaType.APPLICATION_JSON)), 406,
                        "NOT_ACCEPTABLE", "error.not_acceptable"),
                Arguments.of(new MissingServletRequestParameterException("zq-marker", "String"), 400,
                        "VALIDATION_ERROR", "error.validation_failed"),
                Arguments.of(new MaxUploadSizeExceededException(10), 413, "CONTENT_TOO_LARGE",
                        "error.content_too_large"),
                Arguments.of(new ResponseStatusException(HttpStatus.GONE, "zq-marker"), 410, "HTTP_410",
                        "error.request_not_servable"));
    }

    // The same exceptions carry faults that are not the client's: a request record whose
    // constructor throws, an upload directory that is gone. Still a 400, because the handler
    // cannot tell for sure, but logged where it is seen, and still without any message.
    @ParameterizedTest
    @MethodSource("bodiesThatFailedForMoreThanWhatTheyHeld")
    void aBodyThatFailedForMoreThanWhatItHeldIsLoggedAtWarnWithoutItsText(Exception ex, String kinds) {
        handlerLogger.setLevel(Level.TRACE);

        var answer = ex instanceof HttpMessageNotReadableException unreadable
                ? handler.handleUnreadableBody(unreadable) : handler.handleUnhandled(ex).getBody();

        assertThat(answer.getStatus()).isEqualTo(400);
        assertThat(logAppender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .isEqualTo("A request body could not be read, and not only for what it held: " + kinds);
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    static Stream<Arguments> bodiesThatFailedForMoreThanWhatTheyHeld() {
        return Stream.of(
                Arguments.of(new MultipartException("Failed to parse multipart servlet request",
                                new IOException("The temporary upload location [/zq-marker] is not valid")),
                        "org.springframework.web.multipart.MultipartException <- java.io.IOException"),
                Arguments.of(new HttpMessageNotReadableException("JSON parse error: zq-marker",
                                new IllegalStateException("a constructor threw: zq-marker"),
                                new MockHttpInputMessage(new byte[0])),
                        "org.springframework.http.converter.HttpMessageNotReadableException <- "
                                + "java.lang.IllegalStateException"));
    }

    // A parser's verdict on the body, or the client going away, is the client's whatever the
    // exception is wrapped in.
    @ParameterizedTest
    @MethodSource("causesThatAreTheInputsOwn")
    void aBodyTheParserRefusedIsLoggedAtDebug(Throwable cause) {
        handlerLogger.setLevel(Level.TRACE);

        handler.handleUnhandled(new MultipartException("Failed to parse multipart servlet request", cause));

        assertThat(logAppender.list).singleElement()
                .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
    }

    static Stream<Throwable> causesThatAreTheInputsOwn() {
        return Stream.of(new IllegalCharsetNameException("x"), new UnsupportedCharsetException("x"),
                new EOFException("cut"), new SocketTimeoutException("slow"), new SocketException("reset"),
                new MalformedStreamException("Stream ended unexpectedly"),
                new BadRequestException("Invalid chunk header"),
                new ClientAbortException(new SocketException("Connection reset")),
                mock(JacksonException.class),
                whatJacksonThrowsFor("{\"at\":\"tomorrow\"}", Scheduled.class),
                whatJacksonThrowsFor("{\"at\":\"2026-12-28T10:00:00Z\",\"where\":\"http://a b\"}", Scheduled.class),
                whatJacksonThrowsFor("{\"at\":", Scheduled.class));
    }

    record Scheduled(Instant at, URI where) {
    }

    // The parser hangs the JDK's own exception under its verdict: a date or an address that does
    // not parse is a DateTimeParseException or a URISyntaxException two causes down.
    private static Throwable whatJacksonThrowsFor(String json, Class<?> type) {
        try {
            JsonMapper.builder().build().readValue(json, type);
            throw new AssertionError("expected " + json + " to be refused");
        } catch (JacksonException refused) {
            return refused;
        }
    }

    @Test
    void theChainOfABadDateIsTheOneThisTestIsAbout() {
        var refused = whatJacksonThrowsFor("{\"at\":\"tomorrow\"}", Scheduled.class);

        assertThat(refused.getCause()).isInstanceOf(DateTimeParseException.class);
    }

    // A read that failed is judged by what failed it: the client's connection, or something else.
    @Test
    void aReadThatFailedForNoReasonOfTheClientsIsLoggedAtWarn() {
        handlerLogger.setLevel(Level.TRACE);
        var read = mock(JacksonIOException.class);
        when(read.getCause()).thenReturn(new IOException("No space left on device"));

        handler.handleUnhandled(new MultipartException("x", read));

        assertThat(logAppender.list).singleElement()
                .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
    }

    @Test
    void aBodyWhoseRecordThrewInItsConstructorIsLoggedAtWarn() {
        handlerLogger.setLevel(Level.TRACE);

        handler.handleUnhandled(new MultipartException("x", mock(ValueInstantiationException.class)));

        assertThat(logAppender.list).singleElement()
                .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
    }

    @Test
    void aMethodTheEndpointDoesNotHaveIsAnsweredWithTheOnesItHas() {
        var answer = handler.handleUnhandled(new HttpRequestMethodNotSupportedException("DELETE", List.of("POST")));

        assertThat(answer.getHeaders().getAllow()).containsExactly(HttpMethod.POST);
    }

    // Spring classes a path variable the mapping does not supply as the server's error, and it is.
    @Test
    void anExceptionSpringClassesAsTheServersErrorIsStillA500AndLogged() throws Exception {
        var parameter = new MethodParameter(Object.class.getMethod("equals", Object.class), 0);

        var answer = handler.handleUnhandled(new MissingPathVariableException("id", parameter));

        assertThat(answer.getStatusCode().value()).isEqualTo(500);
        assertThat(answer.getBody().getProperties()).containsEntry("error", "INTERNAL_SERVER_ERROR");
        assertThat(logAppender.list).singleElement()
                .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.ERROR));
    }

    @Test
    void anythingElseUnhandledIsA500AndLogged() {
        var answer = handler.handleUnhandled(new IllegalStateException("boom"));

        assertThat(answer.getStatusCode().value()).isEqualTo(500);
        assertThat(answer.getBody().getProperties()).containsEntry("error", "INTERNAL_SERVER_ERROR");
        assertThat(logAppender.list).singleElement()
                .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.ERROR));
    }

    @Test
    void uncaughtExceptionReturns500() {
        var pd = handler.handleGeneral(new RuntimeException("boom"));

        assertThat(pd.getStatus()).isEqualTo(500);
        assertThat(pd.getProperties()).containsEntry("error", "INTERNAL_SERVER_ERROR");
    }

    @Test
    void uncaughtExceptionLogsStackTraceAtErrorLevel() {
        var cause = new RuntimeException("boom");

        handler.handleGeneral(cause);

        assertThat(logAppender.list)
                .anySatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                    assertThat(event.getThrowableProxy()).isNotNull();
                    assertThat(event.getThrowableProxy().getClassName())
                            .isEqualTo(RuntimeException.class.getName());
                    assertThat(event.getThrowableProxy().getMessage()).isEqualTo("boom");
                });
    }

    @Test
    void userGroupNotFoundReturns404() {
        var pd = handler.handleUserGroupNotFound(new UserGroupNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "USER_GROUP_NOT_FOUND");
    }

    @Test
    void userGroupNameAlreadyExistsReturns409() {
        var pd = handler.handleUserGroupNameAlreadyExists(
                new UserGroupNameAlreadyExistsException("Eng"));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error", "USER_GROUP_NAME_ALREADY_EXISTS");
    }

    @Test
    void userGroupMembershipNotFoundReturns404() {
        var pd = handler.handleUserGroupMembershipNotFound(
                new UserGroupMembershipNotFoundException(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "USER_GROUP_MEMBERSHIP_NOT_FOUND");
    }

    @Test
    void datasourceReviewerNotFoundReturns404() {
        var pd = handler.handleDatasourceReviewerNotFound(
                new DatasourceReviewerNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "DATASOURCE_REVIEWER_NOT_FOUND");
    }

    @Test
    void datasourceReviewerAlreadyExistsReturns409() {
        var pd = handler.handleDatasourceReviewerAlreadyExists(
                new DatasourceReviewerAlreadyExistsException("dup"));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error",
                "DATASOURCE_REVIEWER_ALREADY_EXISTS");
    }

    @Test
    void illegalDatasourceReviewerReturns422() {
        var pd = handler.handleIllegalDatasourceReviewer(
                new IllegalDatasourceReviewerException("xor"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "ILLEGAL_DATASOURCE_REVIEWER");
    }

    @Test
    void aStatementTheLedgerCannotRecordReturns422WithItsReason() {
        var pd = handler.handleDataChangeUnrecordable(
                new com.bablsoft.accessflow.proxy.api.DataChangeUnrecordableException(
                        com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason.UPSERT, "no upsert"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "DATA_CHANGE_UNRECORDABLE")
                .containsEntry("reason", "UPSERT").containsKey("timestamp");
        assertThat(pd.getDetail()).isEqualTo("no upsert");
    }

    @Test
    void unrewritableRowSecurityReturns422() {
        var pd = handler.handleUnrewritableRowSecurity(
                new com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException("cte"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "ROW_SECURITY_UNREWRITABLE");
        assertThat(pd.getDetail()).isEqualTo("cte");
    }

    @Test
    void illegalQueryStatusTransitionReturns409WithActualAndExpected() {
        var pd = handler.handleIllegalQueryStatusTransition(
                new com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException(
                        UUID.randomUUID(),
                        com.bablsoft.accessflow.core.api.QueryStatus.PENDING_AI,
                        com.bablsoft.accessflow.core.api.QueryStatus.APPROVED));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error", "ILLEGAL_STATUS_TRANSITION")
                .containsEntry("actual", "PENDING_AI")
                .containsEntry("expected", "APPROVED");
    }

    @Test
    void unsupportedLanguageReturns400WithLanguageProperty() {
        var pd = handler.handleUnsupportedLanguage(
                new com.bablsoft.accessflow.core.api.UnsupportedLanguageException("xx"));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties()).containsEntry("error", "UNSUPPORTED_LANGUAGE")
                .containsEntry("language", "xx");
    }

    @Test
    void unsupportedLanguageWithNullCodeOmitsLanguageProperty() {
        var pd = handler.handleUnsupportedLanguage(
                new com.bablsoft.accessflow.core.api.UnsupportedLanguageException(null));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties()).doesNotContainKey("language");
    }

    @Test
    void languageNotInAllowedListReturns400WithLanguageProperty() {
        var pd = handler.handleLanguageNotInAllowedList(
                new com.bablsoft.accessflow.core.api.LanguageNotInAllowedListException("fr"));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties()).containsEntry("error", "LANGUAGE_NOT_IN_ALLOWED_LIST")
                .containsEntry("language", "fr");
    }

    @Test
    void languageNotInAllowedListWithNullCodeOmitsLanguageProperty() {
        var pd = handler.handleLanguageNotInAllowedList(
                new com.bablsoft.accessflow.core.api.LanguageNotInAllowedListException(null));

        assertThat(pd.getProperties()).doesNotContainKey("language");
    }

    @ParameterizedTest
    @EnumSource(UserPreferenceInvalidException.Reason.class)
    void userPreferenceInvalidReturns400WithReasonAndKey(UserPreferenceInvalidException.Reason reason) {
        var pd = handler.handleUserPreferenceInvalid(new UserPreferenceInvalidException(reason, "ui.theme"));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties()).containsEntry("error", "USER_PREFERENCE_INVALID")
                .containsEntry("reason", reason.name().toLowerCase(Locale.ROOT))
                .containsEntry("key", "ui.theme")
                .containsKey("timestamp");
    }

    @Test
    void userPreferenceInvalidWithoutAKeyOmitsTheKeyProperty() {
        var pd = handler.handleUserPreferenceInvalid(new UserPreferenceInvalidException(
                UserPreferenceInvalidException.Reason.DOCUMENT_TOO_LARGE, null));

        assertThat(pd.getProperties()).doesNotContainKey("key");
    }

    @Test
    void userPreferenceInvalidCutsALongKeyAndReplacesAnUnpairedSurrogate() {
        var pd = handler.handleUserPreferenceInvalid(new UserPreferenceInvalidException(
                UserPreferenceInvalidException.Reason.KEY_INVALID, "a".repeat(99) + "\uD83D\uDE00" + "b".repeat(500)));

        assertThat(pd.getProperties()).containsEntry("key", "a".repeat(99) + "?");
    }

    @Test
    void savedViewNotFoundReturns404WithoutTheId() {
        var id = UUID.randomUUID();
        var pd = handler.handleSavedViewNotFound(new SavedViewNotFoundException(id));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "SAVED_VIEW_NOT_FOUND").containsKey("timestamp");
        assertThat(pd.toString()).doesNotContain(id.toString());
    }

    @Test
    void savedViewNameConflictReturns409() {
        var pd = handler.handleSavedViewNameConflict(new SavedViewNameConflictException());

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error", "SAVED_VIEW_NAME_CONFLICT").containsKey("timestamp");
    }

    @Test
    void savedViewLimitExceededReturns409WithTheLimit() {
        var pd = handler.handleSavedViewLimitExceeded(new SavedViewLimitExceededException(20));

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error", "SAVED_VIEW_LIMIT_REACHED")
                .containsEntry("limit", 20).containsKey("timestamp");
    }

    @ParameterizedTest
    @EnumSource(SavedViewInvalidException.Reason.class)
    void savedViewInvalidReturns400WithReason(SavedViewInvalidException.Reason reason) {
        var pd = handler.handleSavedViewInvalid(new SavedViewInvalidException(reason));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties()).containsEntry("error", "SAVED_VIEW_INVALID")
                .containsEntry("reason", reason.name().toLowerCase(Locale.ROOT)).containsKey("timestamp");
    }

    @Test
    void illegalLocalizationConfigReturns400() {
        var pd = handler.handleIllegalLocalizationConfig(
                new com.bablsoft.accessflow.core.api.IllegalLocalizationConfigException("empty"));

        assertThat(pd.getStatus()).isEqualTo(400);
        assertThat(pd.getProperties()).containsEntry("error", "ILLEGAL_LOCALIZATION_CONFIG");
        assertThat(pd.getDetail()).isEqualTo("empty");
    }

    @Test
    void customDriverTooLargeReturns413WithMaxBytes() {
        var pd = handler.handleCustomDriverTooLarge(
                new com.bablsoft.accessflow.core.api.CustomDriverTooLargeException(100, 50));

        assertThat(pd.getStatus()).isEqualTo(413);
        assertThat(pd.getProperties()).containsEntry("error", "CUSTOM_DRIVER_TOO_LARGE")
                .containsEntry("maxBytes", 50L);
    }

    @Test
    void customDriverInvalidJarReturns422WithDriverClass() {
        var pd = handler.handleCustomDriverInvalidJar(
                new com.bablsoft.accessflow.core.api.CustomDriverInvalidJarException(
                        "com.acme.Driver", "not a driver"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "CUSTOM_DRIVER_INVALID_JAR")
                .containsEntry("driverClass", "com.acme.Driver");
    }

    @Test
    void replicaPasswordRequiredReturns422() {
        var pd = handler.handleReplicaPasswordRequired(
                new com.bablsoft.accessflow.core.api.ReplicaPasswordRequiredException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("error.replica_password_required");
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_REPLICA_PASSWORD_REQUIRED");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "PASSWORD, password, error.datasource_password_required",
            "API_KEY, api_key, error.datasource_api_key_required",
            "REPLICA_PASSWORD, read_replicas[1].password, error.datasource_replica_password_required",
            "REPLICA_PRIMARY_PASSWORD, read_replicas[1].password,"
                    + " error.datasource_replica_primary_password_required"})
    void datasourceSecretRequiredReturns422NamingTheFieldToSupply(
            com.bablsoft.accessflow.core.api.DatasourceSecretRequiredException.Secret secret,
            String field, String messageKey) {
        var pd = handler.handleDatasourceSecretRequired(
                new com.bablsoft.accessflow.core.api.DatasourceSecretRequiredException(
                        secret, field, 2));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo(messageKey);
        assertThat(pd.getProperties())
                .containsEntry("error", "DATASOURCE_SECRET_REQUIRED")
                .containsEntry("field", field);
    }

    @Test
    void systemSmtpSecretRequiredReturns422NamingThePasswordField() {
        var pd = handler.handleSystemSmtpSecretRequired(
                new com.bablsoft.accessflow.core.api.SystemSmtpSecretRequiredException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("error.system_smtp_secret_required");
        assertThat(pd.getProperties())
                .containsEntry("error", "SYSTEM_SMTP_SECRET_REQUIRED")
                .containsEntry("field", "smtp_password");
    }

    @Test
    void samlConfigInvalidReturns422WithTheResolvedMessage() {
        var pd = handler.handleSamlConfigInvalid(
                new com.bablsoft.accessflow.security.api.SamlConfigInvalidException("resolved"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("resolved");
        assertThat(pd.getProperties()).containsEntry("error", "SAML_CONFIG_INVALID");
    }

    @Test
    void systemSmtpNotConfiguredReturns422() {
        var pd = handler.handleSystemSmtpNotConfigured(
                new com.bablsoft.accessflow.core.api.SystemSmtpNotConfiguredException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "SYSTEM_SMTP_NOT_CONFIGURED");
    }

    @Test
    void systemSmtpDeliveryReturns502() {
        var pd = handler.handleSystemSmtpDelivery(
                new com.bablsoft.accessflow.core.api.SystemSmtpDeliveryException(
                        "smtp down", new RuntimeException("io")));

        assertThat(pd.getStatus()).isEqualTo(502);
        assertThat(pd.getProperties()).containsEntry("error", "SYSTEM_SMTP_DELIVERY_FAILED");
    }

    @Test
    void systemSmtpNotConfiguredForInviteReturns422() {
        var pd = handler.handleSystemSmtpNotConfiguredForInvite(
                new com.bablsoft.accessflow.security.api.SystemSmtpNotConfiguredForInviteException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties())
                .containsEntry("error", "SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE");
    }

    @Test
    void invitationNotFoundReturns404() {
        var pd = handler.handleInvitationNotFound(
                new com.bablsoft.accessflow.security.api.InvitationNotFoundException());

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "INVITATION_NOT_FOUND");
    }

    @Test
    void invitationExpiredReturns422() {
        var pd = handler.handleInvitationExpired(
                new com.bablsoft.accessflow.security.api.InvitationExpiredException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "INVITATION_EXPIRED");
    }

    @Test
    void invitationAlreadyAcceptedReturns422() {
        var pd = handler.handleInvitationAlreadyAccepted(
                new com.bablsoft.accessflow.security.api.InvitationAlreadyAcceptedException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "INVITATION_ALREADY_ACCEPTED");
    }

    @Test
    void invitationRevokedReturns422() {
        var pd = handler.handleInvitationRevoked(
                new com.bablsoft.accessflow.security.api.InvitationRevokedException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "INVITATION_REVOKED");
    }

    @Test
    void duplicatePendingInvitationReturns409() {
        var pd = handler.handleDuplicatePendingInvitation(
                new com.bablsoft.accessflow.security.api.DuplicatePendingInvitationException());

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error", "DUPLICATE_PENDING_INVITATION");
    }

    @Test
    void invitationEmailAlreadyMemberReturns409() {
        var pd = handler.handleInvitationEmailAlreadyMember(
                new com.bablsoft.accessflow.security.api.InvitationEmailAlreadyMemberException());

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getProperties()).containsEntry("error", "INVITATION_EMAIL_ALREADY_MEMBER");
    }

    @Test
    void invitationGroupsForbiddenReturns403() {
        var pd = handler.handleInvitationGroupsForbidden(
                new com.bablsoft.accessflow.security.api.InvitationGroupsForbiddenException());

        assertThat(pd.getStatus()).isEqualTo(403);
        assertThat(pd.getProperties()).containsEntry("error", "INVITATION_GROUPS_FORBIDDEN");
    }

    @Test
    void passwordResetNotFoundReturns404() {
        var pd = handler.handlePasswordResetNotFound(
                new com.bablsoft.accessflow.security.api.PasswordResetTokenNotFoundException());

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "PASSWORD_RESET_NOT_FOUND");
    }

    @Test
    void passwordResetExpiredReturns422() {
        var pd = handler.handlePasswordResetExpired(
                new com.bablsoft.accessflow.security.api.PasswordResetTokenExpiredException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "PASSWORD_RESET_EXPIRED");
    }

    @Test
    void passwordResetAlreadyUsedReturns422() {
        var pd = handler.handlePasswordResetAlreadyUsed(
                new com.bablsoft.accessflow.security.api.PasswordResetTokenAlreadyUsedException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "PASSWORD_RESET_ALREADY_USED");
    }

    @Test
    void passwordResetRevokedReturns422() {
        var pd = handler.handlePasswordResetRevoked(
                new com.bablsoft.accessflow.security.api.PasswordResetTokenRevokedException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getProperties()).containsEntry("error", "PASSWORD_RESET_REVOKED");
    }

    @Test
    void noResourceFoundReturns404() {
        var pd = handler.handleNoResourceFound(
                new org.springframework.web.servlet.resource.NoResourceFoundException(
                        org.springframework.http.HttpMethod.GET, "/nope", "/nope"));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getProperties()).containsEntry("error", "NOT_FOUND");
    }

    private static org.springframework.core.MethodParameter stubMethodParameter() throws Exception {
        Method method = StubController.class.getDeclaredMethod("stub", String.class);
        return new org.springframework.core.MethodParameter(method, 0);
    }

    @SuppressWarnings("unused")
    private static final class StubController {
        void stub(String body) {
        }
    }

    @Test
    void reviewNudgeNotPendingReturns409() {
        var pd = handler.handleReviewNudgeNotPending(new ReviewNudgeNotPendingException());

        assertThat(pd.getStatus()).isEqualTo(409);
        assertThat(pd.getDetail()).isEqualTo("error.review_nudge_not_pending");
        assertThat(pd.getProperties()).containsEntry("error", "REVIEW_NUDGE_NOT_PENDING");
    }

    @Test
    void reviewNudgeTooSoonReturns429WithRetryAfterAndTheInstant() {
        var availableAt = Instant.parse("2026-12-01T12:00:00Z");

        var response = handler.handleReviewNudgeTooSoon(new ReviewNudgeTooSoonException(availableAt, 91));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("91");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getDetail()).isEqualTo("error.review_nudge_too_soon");
        assertThat(response.getBody().getProperties()).containsEntry("error", "REVIEW_NUDGE_TOO_SOON")
                .containsEntry("nudge_available_at", "2026-12-01T12:00:00Z");
    }

    @Test
    void resubmissionSourceNotFoundReturns404WithoutTheId() {
        var id = java.util.UUID.randomUUID();

        var pd = handler.handleResubmissionSourceNotFound(new ResubmissionSourceNotFoundException(id));

        assertThat(pd.getStatus()).isEqualTo(404);
        assertThat(pd.getDetail()).isEqualTo("error.resubmission_source_not_found");
        assertThat(pd.getProperties()).containsEntry("error", "RESUBMISSION_SOURCE_NOT_FOUND")
                .containsOnlyKeys("error", "timestamp");
    }

    @Test
    void resubmissionSourceInvalidReturns422WithTheReason() {
        var pd = handler.handleResubmissionSourceInvalid(
                new ResubmissionSourceInvalidException("PENDING_REVIEW"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("error.resubmission_source_invalid");
        assertThat(pd.getProperties()).containsEntry("error", "RESUBMISSION_SOURCE_INVALID")
                .containsEntry("reason", "PENDING_REVIEW");
    }
}
