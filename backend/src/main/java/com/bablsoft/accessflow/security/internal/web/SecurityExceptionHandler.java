package com.bablsoft.accessflow.security.internal.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;

/**
 * What Spring Security's filters answer, as the ProblemDetail the controllers use: 401 for a
 * request that is not authenticated, 403 for one that is not allowed, 400 for one the HTTP
 * firewall refuses. Being the {@link RequestRejectedHandler} bean replaces Spring Security's own,
 * which answers through the container's error page: that page needs authentication here, so a
 * refused request was told 401.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SecurityExceptionHandler
        implements AuthenticationEntryPoint, AccessDeniedHandler, RequestRejectedHandler {

    private final ObjectMapper objectMapper;
    private final MessageSource messageSource;

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        writeProblemDetail(response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                messageSource.getMessage("error.unauthorized", null, request.getLocale()));
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        writeProblemDetail(response, HttpStatus.FORBIDDEN, "FORBIDDEN",
                messageSource.getMessage("error.forbidden", null, request.getLocale()));
    }

    // The same answer whatever was refused: nothing of the exception is logged or returned. Once
    // part of an answer has gone out there is no saying so in it, and returning would let the
    // container end a cut answer as if it were whole: thrown instead, it ends the connection.
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       RequestRejectedException requestRejectedException) throws IOException {
        log.debug("A request was refused by the HTTP firewall");
        if (response.isCommitted()) {
            throw new IllegalStateException("The HTTP firewall refused a request after its answer had begun");
        }
        response.resetBuffer();
        writeProblemDetail(response, HttpStatus.BAD_REQUEST, "REQUEST_REJECTED",
                messageSource.getMessage("error.request_rejected", null, request.getLocale()));
    }

    private void writeProblemDetail(HttpServletResponse response, HttpStatus status,
                                    String errorCode, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        var pd = ProblemDetail.forStatusAndDetail(status, message);
        pd.setProperty("error", errorCode);
        pd.setProperty("timestamp", Instant.now().toString());
        var traceId = MDC.get("traceId");
        if (traceId != null && !traceId.isBlank()) {
            pd.setProperty("traceId", traceId);
        }
        objectMapper.writeValue(response.getOutputStream(), pd);
    }
}
