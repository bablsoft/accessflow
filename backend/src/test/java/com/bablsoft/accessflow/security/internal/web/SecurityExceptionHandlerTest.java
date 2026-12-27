package com.bablsoft.accessflow.security.internal.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.firewall.RequestRejectedException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SecurityExceptionHandlerTest {

    @Mock MessageSource messageSource;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private SecurityExceptionHandler handler;
    private Logger handlerLog;
    private ListAppender<ILoggingEvent> handlerAppender;

    @BeforeEach
    void setUp() {
        lenient().when(messageSource.getMessage(anyString(), any(), any(Locale.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        handler = new SecurityExceptionHandler(objectMapper, messageSource);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @AfterEach
    void releaseLog() {
        if (handlerLog != null) {
            handlerLog.detachAppender(handlerAppender);
            handlerLog.setLevel(null);
        }
    }

    @Test
    void commenceWritesUnauthorizedProblemDetail() throws Exception {
        var sink = new ServletOutputStreamSink();
        var response = stubbedResponse(sink);

        handler.commence(stubbedRequest(), response,
                new AuthenticationException("bad creds") { });

        verify(response).setStatus(HttpStatus.UNAUTHORIZED.value());
        verify(response).setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        var root = objectMapper.readTree(new String(sink.toByteArray()));
        assertThat(root.get("status").asInt()).isEqualTo(401);
        assertThat(root.get("detail").asString()).isEqualTo("error.unauthorized");
        var props = root.get("properties");
        assertThat(props.get("error").asString()).isEqualTo("UNAUTHORIZED");
        assertThat(hasField(props, "traceId")).isFalse();
    }

    @Test
    void handleWritesForbiddenProblemDetail() throws Exception {
        var sink = new ServletOutputStreamSink();
        var response = stubbedResponse(sink);

        handler.handle(stubbedRequest(), response, new AccessDeniedException("nope"));

        verify(response).setStatus(HttpStatus.FORBIDDEN.value());
        var root = objectMapper.readTree(new String(sink.toByteArray()));
        assertThat(root.get("status").asInt()).isEqualTo(403);
        var props = root.get("properties");
        assertThat(props.get("error").asString()).isEqualTo("FORBIDDEN");
    }

    @Test
    void aRequestTheFirewallRefusesIsAnswered400WithNothingOfItsText() throws Exception {
        var sink = new ServletOutputStreamSink();
        var response = stubbedResponse(sink);
        var logged = captureLog();

        handler.handle(stubbedRequest(), response, refusal());

        verify(response).resetBuffer();
        verify(response).setStatus(HttpStatus.BAD_REQUEST.value());
        verify(response).setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        var body = new String(sink.toByteArray());
        var root = objectMapper.readTree(body);
        assertThat(root.get("status").asInt()).isEqualTo(400);
        assertThat(root.get("detail").asString()).isEqualTo("error.request_rejected");
        assertThat(root.get("properties").get("error").asString()).isEqualTo("REQUEST_REJECTED");
        assertThat(body).doesNotContain("secret-marker");
        assertThat(logged.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage()).doesNotContain("secret-marker");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    // Nothing more can be said in an answer that has begun, and returning would let the container
    // close it as if it were whole. The exception thrown instead is not the firewall's, whose
    // message the container would log.
    @Test
    void aRefusalAfterTheAnswerHasBegunIsThrownOnWithoutItsText() throws Exception {
        var response = mock(HttpServletResponse.class);
        when(response.isCommitted()).thenReturn(true);

        assertThatThrownBy(() -> handler.handle(mock(HttpServletRequest.class), response, refusal()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The HTTP firewall refused a request after its answer had begun")
                .hasNoCause();

        verify(response, never()).resetBuffer();
        verify(response, never()).setStatus(HttpStatus.BAD_REQUEST.value());
        verify(response, never()).getOutputStream();
    }

    @Test
    void includesTraceIdFromMdcOnUnauthorizedResponse() throws Exception {
        MDC.put("traceId", "trace-abc-123");
        var sink = new ServletOutputStreamSink();

        handler.commence(stubbedRequest(), stubbedResponse(sink),
                new AuthenticationException("bad creds") { });

        var props = objectMapper.readTree(new String(sink.toByteArray())).get("properties");
        assertThat(props.get("traceId").asString()).isEqualTo("trace-abc-123");
    }

    @Test
    void includesTraceIdFromMdcOnForbiddenResponse() throws Exception {
        MDC.put("traceId", "trace-xyz-789");
        var sink = new ServletOutputStreamSink();

        handler.handle(stubbedRequest(), stubbedResponse(sink),
                new AccessDeniedException("nope"));

        var props = objectMapper.readTree(new String(sink.toByteArray())).get("properties");
        assertThat(props.get("traceId").asString()).isEqualTo("trace-xyz-789");
    }

    @Test
    void omitsTraceIdWhenMdcValueIsBlank() throws Exception {
        MDC.put("traceId", "  ");
        var sink = new ServletOutputStreamSink();

        handler.commence(stubbedRequest(), stubbedResponse(sink),
                new AuthenticationException("bad creds") { });

        var props = objectMapper.readTree(new String(sink.toByteArray())).get("properties");
        assertThat(hasField(props, "traceId")).isFalse();
    }

    private static RequestRejectedException refusal() {
        return new RequestRejectedException("The request was rejected because the header: "
                + "\"Authorization \" has a value \"Bearer secret-marker\" that is not allowed.");
    }

    // At DEBUG, the level the one line is written at: the suite's own level would hide it.
    private ListAppender<ILoggingEvent> captureLog() {
        var logger = (Logger) LoggerFactory.getLogger(SecurityExceptionHandler.class);
        logger.setLevel(Level.DEBUG);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        handlerLog = logger;
        handlerAppender = appender;
        return appender;
    }

    private HttpServletRequest stubbedRequest() {
        var request = mock(HttpServletRequest.class);
        when(request.getLocale()).thenReturn(Locale.ENGLISH);
        return request;
    }

    private HttpServletResponse stubbedResponse(ServletOutputStreamSink sink) throws java.io.IOException {
        var response = mock(HttpServletResponse.class);
        when(response.getOutputStream()).thenReturn(sink);
        return response;
    }

    private static boolean hasField(JsonNode node, String field) {
        return node != null && node.has(field) && !node.get(field).isNull();
    }

    private static final class ServletOutputStreamSink extends jakarta.servlet.ServletOutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        @Override
        public void write(int b) {
            buffer.write(b);
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(jakarta.servlet.WriteListener writeListener) {
        }

        byte[] toByteArray() {
            return buffer.toByteArray();
        }
    }
}
