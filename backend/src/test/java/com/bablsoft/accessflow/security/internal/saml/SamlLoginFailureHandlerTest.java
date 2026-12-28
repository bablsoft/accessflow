package com.bablsoft.accessflow.security.internal.saml;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.saml2.core.Saml2Error;
import org.springframework.security.saml2.core.Saml2ErrorCodes;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticationException;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SamlLoginFailureHandlerTest {

    private SamlLoginFailureHandler handler;

    @BeforeEach
    void setUp() {
        var properties = new SamlRedirectProperties("http://frontend/auth/saml/callback", Duration.ofMinutes(1));
        handler = new SamlLoginFailureHandler(properties);
    }

    @Test
    void mapsInvalidSignatureToSpecificCode() throws Exception {
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);
        var ex = new Saml2AuthenticationException(new Saml2Error(Saml2ErrorCodes.INVALID_SIGNATURE, "bad"));

        handler.onAuthenticationFailure(request, response, ex);

        assertThat(lastRedirect(response)).contains("error=SAML_SIGNATURE_INVALID");
    }

    @Test
    void mapsRelyingPartyMissingToNotConfigured() throws Exception {
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);
        var ex = new Saml2AuthenticationException(
                new Saml2Error(Saml2ErrorCodes.RELYING_PARTY_REGISTRATION_NOT_FOUND, "missing"));

        handler.onAuthenticationFailure(request, response, ex);

        assertThat(lastRedirect(response)).contains("error=SAML_NOT_CONFIGURED");
    }

    @Test
    void mapsMalformedResponseToAssertionInvalid() throws Exception {
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);
        var ex = new Saml2AuthenticationException(
                new Saml2Error(Saml2ErrorCodes.MALFORMED_RESPONSE_DATA, "bad XML"));

        handler.onAuthenticationFailure(request, response, ex);

        assertThat(lastRedirect(response)).contains("error=SAML_ASSERTION_INVALID");
    }

    @Test
    void mapsUnknownSaml2ErrorCodeToGenericFailure() throws Exception {
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);
        var ex = new Saml2AuthenticationException(new Saml2Error("WHATEVER_ELSE", "novel"));

        handler.onAuthenticationFailure(request, response, ex);

        assertThat(lastRedirect(response)).contains("error=SAML_LOGIN_FAILED");
    }

    @Test
    void mapsNonSamlAuthenticationExceptionToGenericFailure() throws Exception {
        var request = mock(HttpServletRequest.class);
        var response = mock(HttpServletResponse.class);
        var ex = new BadCredentialsException("nope");

        handler.onAuthenticationFailure(request, response, ex);

        assertThat(lastRedirect(response)).contains("error=SAML_LOGIN_FAILED");
    }

    // The provider's messages quote the posted response: its issuer, its destination.
    @Test
    void logsTheFailureOnOneLine() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger(SamlLoginFailureHandler.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            handler.onAuthenticationFailure(mock(HttpServletRequest.class), mock(HttpServletResponse.class),
                    new BadCredentialsException("Invalid issuer [x\nforged-line-marker]"));

            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("SAML login failed: Invalid issuer [x?forged-line-marker]");
        } finally {
            logger.detachAppender(appender);
        }
    }

    private String lastRedirect(HttpServletResponse response) throws Exception {
        var captor = ArgumentCaptor.forClass(String.class);
        verify(response).sendRedirect(captor.capture());
        return captor.getValue();
    }
}
