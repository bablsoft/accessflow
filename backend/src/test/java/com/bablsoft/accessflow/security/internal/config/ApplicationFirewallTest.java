package com.bablsoft.accessflow.security.internal.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.StrictHttpFirewall;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApplicationFirewallTest {

    // U+0085, what Tomcat makes of byte 0x85 in a header: a control character the firewall refuses.
    private static final String REFUSED = "\u0085";
    private static final String MARKER = "secret-marker";

    private final ApplicationFirewall firewall = new ApplicationFirewall();

    // What Spring MVC reads after a controller has returned: Accept for every answer, the others
    // once an answer carries an ETag, a Last-Modified or a file.
    @ParameterizedTest
    @ValueSource(strings = {HttpHeaders.ACCEPT, HttpHeaders.IF_MATCH, HttpHeaders.IF_NONE_MATCH,
        HttpHeaders.IF_MODIFIED_SINCE, HttpHeaders.IF_UNMODIFIED_SINCE, HttpHeaders.IF_RANGE, HttpHeaders.RANGE})
    void aRefusedHeaderThatIsReadAfterAControllerReturnsIsRefusedWhenTheRequestArrives(String header) {
        var request = request();
        request.addHeader(header, "x=" + MARKER + REFUSED);

        assertRefusedQuietly(() -> firewall.getFirewalledRequest(request),
                "The request was rejected: the value of the " + header + " header is not allowed");
    }

    @Test
    void everyAcceptHeaderIsChecked() {
        var request = request();
        request.addHeader(HttpHeaders.ACCEPT, "application/json");
        request.addHeader(HttpHeaders.ACCEPT, "text/plain;x=" + MARKER + REFUSED);

        assertRefusedQuietly(() -> firewall.getFirewalledRequest(request),
                "The request was rejected: the value of the Accept header is not allowed");
    }

    @Test
    void aRequestWithoutAcceptPasses() {
        assertThatCode(() -> firewall.getFirewalledRequest(request())).doesNotThrowAnyException();
    }

    // Only those are checked early: a refused header nothing reads must not refuse the request.
    // One that is read is refused then, as the strict firewall alone would, without its value.
    @Test
    void anotherRefusedHeaderIsRefusedOnlyWhenItIsRead() {
        var request = request();
        request.addHeader(HttpHeaders.USER_AGENT, MARKER + REFUSED);

        var firewalled = firewall.getFirewalledRequest(request);

        var refusal = "The request was rejected: the value of the User-Agent header is not allowed";
        assertRefusedQuietly(() -> firewalled.getHeader(HttpHeaders.USER_AGENT), refusal);
        assertRefusedQuietly(() -> Collections.list(firewalled.getHeaders(HttpHeaders.USER_AGENT)), refusal);
    }

    // As with the strict firewall alone: asking for a header's values refuses nothing, taking
    // one does. Code that only asks whether a header is there must not be refused for its value.
    @Test
    void aHeadersValueIsRefusedWhenItIsTakenNotWhenItIsAskedFor() {
        var request = request();
        request.addHeader(HttpHeaders.USER_AGENT, MARKER + REFUSED);
        var firewalled = firewall.getFirewalledRequest(request);

        var values = firewalled.getHeaders(HttpHeaders.USER_AGENT);

        assertThat(values.hasMoreElements()).isTrue();
        assertRefusedQuietly(values::nextElement,
                "The request was rejected: the value of the User-Agent header is not allowed");
    }

    // The answer to a refused request does not say which header it was. At DEBUG the log does,
    // in the exception's words, so without the value.
    @Test
    void atDebugWhatWasRefusedIsLoggedWithoutItsValue() {
        var request = request();
        request.addHeader(HttpHeaders.USER_AGENT, MARKER + REFUSED);
        var firewalled = firewall.getFirewalledRequest(request);
        var logger = (Logger) LoggerFactory.getLogger(ApplicationFirewall.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try {
            assertThatThrownBy(() -> firewalled.getHeader(HttpHeaders.USER_AGENT))
                    .isInstanceOf(RequestRejectedException.class);

            assertThat(appender.list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
                assertThat(event.getFormattedMessage()).isEqualTo(
                        "Refused by the HTTP firewall: the value of the User-Agent header is not allowed");
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally {
            logger.setLevel(null);
            logger.detachAppender(appender);
        }
    }

    @Test
    void aHeaderNameThatIsNotAnOrdinaryOneIsNotRepeated() {
        var request = request();
        request.addHeader("X-" + MARKER + REFUSED, "value");
        request.addHeader("X " + MARKER, MARKER + REFUSED);

        var firewalled = firewall.getFirewalledRequest(request);

        assertRefusedQuietly(() -> Collections.list(firewalled.getHeaderNames()),
                "The request was rejected: a header name is not allowed");
        for (ThrowingCallable read : List.<ThrowingCallable>of(
                () -> firewalled.getHeader("X-" + MARKER + REFUSED),
                () -> firewalled.getHeaders("X-" + MARKER + REFUSED),
                () -> firewalled.getIntHeader("X-" + MARKER + REFUSED),
                () -> firewalled.getDateHeader("X-" + MARKER + REFUSED),
                () -> firewalled.getHeader("X " + MARKER))) {
            assertRefusedQuietly(read, "The request was rejected: a header is not allowed");
        }
    }

    @Test
    void aRefusedParameterNameIsRefusedWithoutIt() {
        var request = request();
        request.addParameter(MARKER + REFUSED, "value");

        var firewalled = firewall.getFirewalledRequest(request);

        for (ThrowingCallable read : List.<ThrowingCallable>of(
                () -> firewalled.getParameter(MARKER + REFUSED),
                () -> firewalled.getParameterValues(MARKER + REFUSED),
                firewalled::getParameterMap,
                () -> Collections.list(firewalled.getParameterNames()))) {
            assertRefusedQuietly(read, "The request was rejected: a parameter is not allowed");
        }
    }

    // Tomcat parses the parameters at the first read of one and throws for a query string or a
    // form body it cannot take, quoting it, line breaks included.
    @Test
    void parametersTomcatCannotReadAreRefusedWithoutThem() {
        var firewalled = firewall.getFirewalledRequest(new UndecodableParameters(
                new InvalidParameterException("Invalid chunk with a value of [=x\r\n" + MARKER + "] ignored")));

        for (ThrowingCallable read : List.<ThrowingCallable>of(
                () -> firewalled.getParameter("page"),
                () -> firewalled.getParameterValues("page"),
                firewalled::getParameterMap,
                firewalled::getParameterNames)) {
            assertRefusedQuietly(read, "The request was rejected: a query string or form body that cannot be "
                    + "read as parameters is not allowed");
        }
    }

    // That is the client asking for more than the server reads, not a request to refuse, and
    // Tomcat's message for it quotes nothing: it is left for the 413 it stands for.
    @Test
    void aBodyTomcatFindsTooLargeIsNotARefusal() {
        var tooLarge = new InvalidParameterException("too large", HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        var firewalled = firewall.getFirewalledRequest(new UndecodableParameters(tooLarge));

        assertThatThrownBy(firewalled::getParameterMap).isSameAs(tooLarge);
    }

    @Test
    void whatTheStrictFirewallRefusesOnArrivalIsRefusedWithoutIt() {
        var semicolon = new MockHttpServletRequest("GET", "/api/v1/auth/setup-status;" + MARKER + "=1");
        var method = new MockHttpServletRequest(MARKER.toUpperCase(), "/api/v1/auth/setup-status");

        for (var request : List.of(semicolon, method)) {
            assertThatThrownBy(() -> firewall.getFirewalledRequest(request))
                    .isInstanceOf(RequestRejectedException.class)
                    .hasMessage("The request was rejected: its method, host or URL is not allowed")
                    .hasNoCause();
        }
    }

    @Test
    void whatTheFirewallAllowsIsReadAsItCame() {
        var request = request();
        request.addHeader(HttpHeaders.ACCEPT, "application/json, text/plain;q=0.5");
        request.addHeader(HttpHeaders.USER_AGENT, "curl/8");
        request.addHeader("X-Count", "42");
        request.addHeader(HttpHeaders.IF_MODIFIED_SINCE, "Sat, 26 Dec 2026 10:00:00 GMT");
        request.addParameter("page", "1", "2");

        var firewalled = firewall.getFirewalledRequest(request);

        assertThat(firewalled.getHeader(HttpHeaders.USER_AGENT)).isEqualTo("curl/8");
        assertThat(Collections.list(firewalled.getHeaders(HttpHeaders.ACCEPT)))
                .containsExactly("application/json, text/plain;q=0.5");
        assertThat(Collections.list(firewalled.getHeaderNames()))
                .containsExactlyElementsOf(Collections.list(request.getHeaderNames()));
        assertThat(firewalled.getIntHeader("X-Count")).isEqualTo(42);
        assertThat(firewalled.getDateHeader(HttpHeaders.IF_MODIFIED_SINCE))
                .isEqualTo(request.getDateHeader(HttpHeaders.IF_MODIFIED_SINCE));
        assertThat(firewalled.getParameter("page")).isEqualTo("1");
        assertThat(firewalled.getParameterValues("page")).containsExactly("1", "2");
        assertThat(firewalled.getParameterMap()).containsOnlyKeys("page");
        assertThat(Collections.list(firewalled.getParameterNames())).containsExactly("page");
        assertThatCode(firewalled::reset).doesNotThrowAnyException();
    }

    // The strict firewall's request overrides the reads it checks, and each of them can throw with
    // the request's text in the message. One added by a later Spring Security has to be made
    // through this class's request too, or its refusal quotes the request again.
    @Test
    void everyReadTheStrictFirewallChecksIsMadeUnquoted() {
        var checked = publicMethods(new StrictHttpFirewall().getFirewalledRequest(request()).getClass());
        var unquoted = publicMethods(firewall.getFirewalledRequest(request()).getClass());

        assertThat(checked).isNotEmpty();
        assertThat(unquoted).containsAll(checked);
    }

    @Test
    void theResponseIsTheStrictFirewallsOwn() {
        var firewalled = firewall.getFirewalledResponse(new MockHttpServletResponse());

        assertThatThrownBy(() -> firewalled.setHeader("X-Test", "one\r\ntwo"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertRefusedQuietly(ThrowingCallable read, String message) {
        assertThatThrownBy(read)
                .isInstanceOf(RequestRejectedException.class)
                .hasMessage(message)
                .hasNoCause();
    }

    private static List<String> publicMethods(Class<? extends HttpServletRequest> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
                .map(ApplicationFirewallTest::signature)
                .sorted()
                .toList();
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }

    private static MockHttpServletRequest request() {
        return new MockHttpServletRequest("POST", "/api/v1/auth/login");
    }

    /**
     * A request whose parameters fail to parse. Tomcat throws at the first read of them and, for
     * an escape it cannot decode, at that one only; here every read throws, to try each accessor.
     */
    private static final class UndecodableParameters extends MockHttpServletRequest {

        private final InvalidParameterException failure;

        private UndecodableParameters(InvalidParameterException failure) {
            super("POST", "/api/v1/integrations/slack/commands");
            this.failure = failure;
        }

        @Override
        public String getParameter(String name) {
            throw failure;
        }

        @Override
        public String[] getParameterValues(String name) {
            throw failure;
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            throw failure;
        }

        @Override
        public Enumeration<String> getParameterNames() {
            throw failure;
        }
    }
}
