package com.bablsoft.accessflow.scim.internal.web.scim;

import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.scim.internal.protocol.ScimError;
import com.bablsoft.accessflow.scim.internal.protocol.ScimProtocolException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Renders every failure of a {@code /scim/v2/**} controller as the SCIM error envelope (#621) —
 * never RFC 9457 ProblemDetail. Scoped by {@code assignableTypes}, so the rest of the application
 * keeps its ProblemDetail contract. Detail strings are intentionally not localized (IdP
 * consumer). One answer on these paths is not this class's: a request the HTTP firewall refuses
 * before a SCIM controller is reached gets {@code SecurityExceptionHandler}'s ProblemDetail.
 */
@RestControllerAdvice(assignableTypes = {
        ScimUserController.class, ScimGroupController.class, ScimDiscoveryController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
class ScimErrorHandler {

    @ExceptionHandler(ScimProtocolException.class)
    ResponseEntity<ScimError> handleProtocol(ScimProtocolException ex) {
        return ResponseEntity.status(ex.status())
                .contentType(ScimMediaTypes.SCIM_JSON)
                .body(ScimError.of(ex.status(), ex.scimType(), ex.getMessage()));
    }

    /** Malformed JSON from the IdP — RFC 7644 wants 400 invalidSyntax, never a 500. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ScimError> handleUnreadable(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(ScimMediaTypes.SCIM_JSON)
                .body(ScimError.of(400, "invalidSyntax", "Malformed request body"));
    }

    /** A non-UUID {id} path segment — the resource cannot exist. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ScimError> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(ScimMediaTypes.SCIM_JSON)
                .body(ScimError.of(400, "invalidValue", "Invalid resource id"));
    }

    @ExceptionHandler(QuotaExceededException.class)
    ResponseEntity<ScimError> handleQuota(QuotaExceededException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .contentType(ScimMediaTypes.SCIM_JSON)
                .body(ScimError.of(403, null, "Organization user quota exceeded"));
    }

    /**
     * The HTTP firewall throws when a header it refuses is read, here by the audit context
     * resolved before a controller runs. The client's error, so a 400; nothing of the exception
     * is logged or returned.
     */
    @ExceptionHandler(RequestRejectedException.class)
    ResponseEntity<ScimError> handleRequestRejected(RequestRejectedException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(ScimMediaTypes.SCIM_JSON)
                .body(ScimError.of(400, null,
                        "Request rejected: a header or parameter holds a character that is not allowed"));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ScimError> handleUnexpected(RuntimeException ex) {
        log.error("Unexpected error handling SCIM request", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(ScimMediaTypes.SCIM_JSON)
                .body(ScimError.of(500, null, "Internal error"));
    }
}
