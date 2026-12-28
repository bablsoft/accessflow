package com.bablsoft.accessflow.audit.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.MethodParameter;
import org.springframework.web.context.request.NativeWebRequest;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RequestAuditContextArgumentResolverTest {

    private RequestAuditContextArgumentResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new RequestAuditContextArgumentResolver();
    }

    @Test
    void supportsParameterMatchesAuditContextOnly() throws NoSuchMethodException {
        assertThat(resolver.supportsParameter(parameterFor("withContext"))).isTrue();
        assertThat(resolver.supportsParameter(parameterFor("withString"))).isFalse();
    }

    @Test
    void returnsNullPairWhenNoServletRequest() throws Exception {
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(null);

        var result = resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);

        assertThat(result.ipAddress()).isNull();
        assertThat(result.userAgent()).isNull();
    }

    @Test
    void usesRemoteAddrWhenNoForwardedHeader() throws Exception {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Forwarded-For")).thenReturn(null);
        when(request.getHeader("User-Agent")).thenReturn("ua/1");
        when(request.getRemoteAddr()).thenReturn("10.0.0.5");
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(request);

        var result = resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);

        assertThat(result.ipAddress()).isEqualTo("10.0.0.5");
        assertThat(result.userAgent()).isEqualTo("ua/1");
    }

    @Test
    void prefersFirstHopFromForwardedHeader() throws Exception {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Forwarded-For")).thenReturn("203.0.113.5, 10.0.0.1");
        when(request.getHeader("User-Agent")).thenReturn(null);
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(request);

        var result = resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);

        assertThat(result.ipAddress()).isEqualTo("203.0.113.5");
        assertThat(result.userAgent()).isNull();
    }

    @Test
    void singleHopForwardedIsTrimmed() throws Exception {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Forwarded-For")).thenReturn("  203.0.113.5  ");
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(request);

        var result = resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);

        assertThat(result.ipAddress()).isEqualTo("203.0.113.5");
    }

    @Test
    void blankForwardedFallsBackToRemoteAddr() throws Exception {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Forwarded-For")).thenReturn("   ");
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(request);

        var result = resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);

        assertThat(result.ipAddress()).isEqualTo("127.0.0.1");
    }

    @Test
    void emptyFirstHopFallsBackToRemoteAddr() throws Exception {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Forwarded-For")).thenReturn(", 10.0.0.1");
        when(request.getRemoteAddr()).thenReturn("198.51.100.7");
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(request);

        var result = resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);

        assertThat(result.ipAddress()).isEqualTo("198.51.100.7");
    }

    // The value goes into an inet column and a row's HMAC: only an address may come out of here.
    @ParameterizedTest
    @ValueSource(strings = {"x", "unknown", "example.com", "example.com:8080", "203.0.113.5/32",
            "010.001.002.003", "1.2.3", "203.0.113.5:", "203.0.113.5:123456", "203.0.113.5:80a",
            "[2001:db8::1", "[2001:db8::1]x", "[2001:db8::1]:", "[]"})
    void aForwardedValueThatIsNotAnAddressFallsBackToRemoteAddr(String forwarded) throws Exception {
        var result = resolve(forwarded, "198.51.100.7");

        assertThat(result.ipAddress()).isEqualTo("198.51.100.7");
    }

    @Test
    void onlyTheFirstForwardedValueIsRead() throws Exception {
        assertThat(resolve("x, 203.0.113.5", "198.51.100.7").ipAddress()).isEqualTo("198.51.100.7");
        assertThat(resolve("2001:db8::1, x", "198.51.100.7").ipAddress()).isEqualTo("2001:db8::1");
    }

    @ParameterizedTest
    @CsvSource({
            "2001:DB8:0:0:0:0:0:1, 2001:db8::1",
            "::FFFF:203.0.113.5, ::ffff:203.0.113.5",
            "fe80::1%eth0, fe80::1"})
    void aForwardedAddressComesOutTheWayPostgresqlPrintsIt(String forwarded, String printed)
            throws Exception {
        assertThat(resolve(forwarded, "198.51.100.7").ipAddress()).isEqualTo(printed);
    }

    // Some load balancers write the client's port after its address. Without brackets an IPv6
    // address keeps its last group: nothing tells it from a port.
    @ParameterizedTest
    @CsvSource({
            "203.0.113.5:8080, 203.0.113.5",
            "[2001:DB8::1]:443, 2001:db8::1",
            "[2001:db8::1], 2001:db8::1",
            "[fe80::1%eth0]:443, fe80::1",
            "2001:db8::1:8080, 2001:db8::1:8080"})
    void aPortAndBracketsAreNotPartOfAForwardedAddress(String forwarded, String printed) throws Exception {
        assertThat(resolve(forwarded, "198.51.100.7").ipAddress()).isEqualTo(printed);
        // behind RemoteIpValve the same text arrives as the connection's address
        assertThat(resolve(null, forwarded).ipAddress()).isEqualTo(printed);
    }

    // Tomcat reports an IPv6 peer the way java.net prints it, zone included.
    @ParameterizedTest
    @CsvSource({
            "0:0:0:0:0:0:0:1, ::1",
            "2001:db8:0:0:0:0:0:1, 2001:db8::1",
            "fe80:0:0:0:0:0:0:1%en0, fe80::1"})
    void remoteAddrComesOutTheWayPostgresqlPrintsIt(String remoteAddr, String printed) throws Exception {
        assertThat(resolve(null, remoteAddr).ipAddress()).isEqualTo(printed);
    }

    // Behind Tomcat's RemoteIpValve getRemoteAddr() is itself a value of the forwarded header.
    @Test
    void thereIsNoAddressWhenNeitherTheHeaderNorRemoteAddrIsOne() throws Exception {
        assertThat(resolve("x", "unknown").ipAddress()).isNull();
        assertThat(resolve(null, "unknown").ipAddress()).isNull();
        assertThat(resolve(null, null).ipAddress()).isNull();
    }

    @Test
    void theUserAgentIsPassedOnWhateverTheAddressIs() throws Exception {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Forwarded-For")).thenReturn("x");
        when(request.getHeader("User-Agent")).thenReturn("ua/1");
        when(request.getRemoteAddr()).thenReturn("unknown");
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(request);

        var result = resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);

        assertThat(result.ipAddress()).isNull();
        assertThat(result.userAgent()).isEqualTo("ua/1");
    }

    private RequestAuditContext resolve(String forwardedFor, String remoteAddr) throws Exception {
        var request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Forwarded-For")).thenReturn(forwardedFor);
        when(request.getRemoteAddr()).thenReturn(remoteAddr);
        var webRequest = mock(NativeWebRequest.class);
        when(webRequest.getNativeRequest(HttpServletRequest.class)).thenReturn(request);
        return resolver.resolveArgument(parameterFor("withContext"), null, webRequest, null);
    }

    private static MethodParameter parameterFor(String methodName) throws NoSuchMethodException {
        Method method = SampleHandler.class.getDeclaredMethod(methodName, methodName.equals("withContext")
                ? RequestAuditContext.class : String.class);
        return new MethodParameter(method, 0);
    }

    @SuppressWarnings("unused")
    private static final class SampleHandler {
        void withContext(RequestAuditContext context) {}
        void withString(String value) {}
    }
}
