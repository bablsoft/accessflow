package com.bablsoft.accessflow.security.internal.oauth2;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.AuthenticationException;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class OAuth2LoginFailureHandlerTest {

    @Test
    void redirectsToFrontendCallbackWithErrorParam() throws Exception {
        var props = new OAuth2RedirectProperties("http://localhost:5173/auth/oauth/callback",
                Duration.ofMinutes(1));
        var handler = new OAuth2LoginFailureHandler(props);
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);

        handler.onAuthenticationFailure(request, response, new TestAuthException("boom"));

        verify(response).sendRedirect(
                "http://localhost:5173/auth/oauth/callback?error=OAUTH2_LOGIN_FAILED");
    }

    // The message is the provider's error and description as the callback's query carried them,
    // and %0A in a query arrives as a line feed.
    @Test
    void logsTheProvidersErrorOnOneLine() throws Exception {
        var handler = new OAuth2LoginFailureHandler(new OAuth2RedirectProperties(
                "http://localhost:5173/auth/oauth/callback", Duration.ofMinutes(1)));
        var logger = (Logger) LoggerFactory.getLogger(OAuth2LoginFailureHandler.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            handler.onAuthenticationFailure(mock(HttpServletRequest.class), mock(HttpServletResponse.class),
                    new TestAuthException("[x] a\nforged-line-marker"));

            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("OAuth2 login failed: [x] a?forged-line-marker");
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static class TestAuthException extends AuthenticationException {
        TestAuthException(String msg) {
            super(msg);
        }
    }
}
