package com.bablsoft.accessflow.audit.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.audit.internal.AuditIpAddress;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

@Component
class RequestAuditContextArgumentResolver implements HandlerMethodArgumentResolver {

    private static final Logger log = LoggerFactory.getLogger(RequestAuditContextArgumentResolver.class);

    private static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final String USER_AGENT = "User-Agent";

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return RequestAuditContext.class.equals(parameter.getParameterType());
    }

    @Override
    public RequestAuditContext resolveArgument(MethodParameter parameter,
                                               ModelAndViewContainer mavContainer,
                                               NativeWebRequest webRequest,
                                               WebDataBinderFactory binderFactory) {
        var request = webRequest.getNativeRequest(HttpServletRequest.class);
        if (request == null) {
            return new RequestAuditContext(null, null);
        }
        return new RequestAuditContext(extractIp(request), request.getHeader(USER_AGENT));
    }

    /**
     * The first {@code X-Forwarded-For} value when it is an IP address literal, else the address
     * of the connection, else nothing. Both are checked: the header is whatever the client sent,
     * and behind Tomcat's {@code RemoteIpValve} {@code getRemoteAddr()} is a value of that header
     * too. What comes back is safe for an {@code inet} column and for a row's HMAC.
     */
    private static String extractIp(HttpServletRequest request) {
        var forwarded = request.getHeader(FORWARDED_FOR);
        if (forwarded != null) {
            var first = AuditIpAddress.canonical(withoutPort(forwarded.split(",", 2)[0]));
            if (first != null) {
                return first;
            }
            log.debug("The first X-Forwarded-For value is not an IP address; using the connection's address");
        }
        return AuditIpAddress.canonical(withoutPort(request.getRemoteAddr()));
    }

    /**
     * A forwarded value without the port some load balancers add to it ({@code 203.0.113.5:8080},
     * {@code [2001:db8::1]:443}) and without the brackets. An IPv6 address written without
     * brackets is left alone: its last group cannot be told from a port.
     */
    private static String withoutPort(String value) {
        if (value == null) {
            return null;
        }
        var text = value.trim();
        if (text.startsWith("[")) {
            int close = text.indexOf(']');
            boolean bracketed = close > 0 && (close == text.length() - 1 || isPort(text, close + 1));
            return bracketed ? text.substring(1, close) : text;
        }
        int colon = text.indexOf(':');
        boolean ipv4WithPort = colon > 0 && colon == text.lastIndexOf(':') && text.indexOf('.') >= 0
                && isPort(text, colon);
        return ipv4WithPort ? text.substring(0, colon) : text;
    }

    /** A colon and one to five digits, up to the end of {@code text}. */
    private static boolean isPort(String text, int colon) {
        int digits = text.length() - colon - 1;
        if (text.charAt(colon) != ':' || digits < 1 || digits > 5) {
            return false;
        }
        for (int i = colon + 1; i < text.length(); i++) {
            if (text.charAt(i) < '0' || text.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }
}
