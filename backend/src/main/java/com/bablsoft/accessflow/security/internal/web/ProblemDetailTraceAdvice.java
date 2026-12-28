package com.bablsoft.accessflow.security.internal.web;

import org.slf4j.MDC;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * Puts the request's trace id on every ProblemDetail answer. Asked for every answer and decided
 * by the body: a handler that returns its ProblemDetail inside a ResponseEntity, to set a status
 * or a header, is seen here with that as its return type.
 */
@RestControllerAdvice
class ProblemDetailTraceAdvice implements ResponseBodyAdvice<Object> {

    static final String TRACE_ID_PROPERTY = "traceId";
    static final String MDC_TRACE_ID_KEY = "traceId";

    @Override
    public boolean supports(MethodParameter returnType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body,
                                  MethodParameter returnType,
                                  MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request,
                                  ServerHttpResponse response) {
        if (body instanceof ProblemDetail problem) {
            var traceId = MDC.get(MDC_TRACE_ID_KEY);
            if (traceId != null && !traceId.isBlank()) {
                problem.setProperty(TRACE_ID_PROPERTY, traceId);
            }
        }
        return body;
    }
}
