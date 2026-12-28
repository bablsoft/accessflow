package com.bablsoft.accessflow.security.internal.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.firewall.FirewalledRequest;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.web.firewall.StrictHttpFirewall;

import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The application's HTTP firewall: Spring Security's strict one, which decides what is refused,
 * with three changes to how a refusal comes about. A refusal quotes nothing of the request: the
 * strict firewall's exception quotes the value it refused, a credential when the header is
 * {@code Authorization}, and Spring prints that message at DEBUG and marks it on the request's
 * trace span, so the exception thrown here in its place names at most the header. And the headers
 * Spring MVC reads after a controller has returned are checked when the request arrives: the
 * strict firewall checks a header only when its value is taken, and a value refused that late
 * turned a request that had been carried out into an error answer. A header nothing reads is
 * still never checked. And a query string or form body Tomcat cannot read as parameters is
 * refused in the same words when they are first read: Tomcat's own exception quotes it.
 */
@Slf4j
final class ApplicationFirewall implements HttpFirewall {

    // Accept chooses the form of every answer, and is read again while an exception handler is
    // looked for. The others are taken once an answer carries an ETag, a Last-Modified or a file;
    // none does yet, and the first that does must not be what makes a refusal come too late.
    private static final List<String> READ_AFTER_A_CONTROLLER_RETURNS = List.of(HttpHeaders.ACCEPT,
            HttpHeaders.IF_MATCH, HttpHeaders.IF_NONE_MATCH, HttpHeaders.IF_MODIFIED_SINCE,
            HttpHeaders.IF_UNMODIFIED_SINCE, HttpHeaders.IF_RANGE, HttpHeaders.RANGE);
    private static final Supplier<String> ON_ARRIVAL = () -> "its method, host or URL";
    private static final Supplier<String> HEADER_NAME = () -> "a header name";
    private static final Supplier<String> PARAMETER = () -> "a parameter";
    private static final Supplier<String> UNREAD = () -> "a query string or form body that cannot be read as parameters";
    private static final int LONGEST_NAME_NAMED = 64;

    private final HttpFirewall strict = new StrictHttpFirewall();

    @Override
    public FirewalledRequest getFirewalledRequest(HttpServletRequest request) {
        var firewalled = new UnquotingRequest(unquoted(() -> strict.getFirewalledRequest(request), ON_ARRIVAL));
        for (var name : READ_AFTER_A_CONTROLLER_RETURNS) {
            var values = firewalled.getHeaders(name);
            while (values.hasMoreElements()) {
                values.nextElement();
            }
        }
        return firewalled;
    }

    @Override
    public HttpServletResponse getFirewalledResponse(HttpServletResponse response) {
        return strict.getFirewalledResponse(response);
    }

    /**
     * What {@code read} returns; a refusal is thrown again as one that says only what was refused.
     * That much is also logged, at DEBUG: the answer a client gets does not say which header it was.
     */
    private static <T> T unquoted(Supplier<T> read, Supplier<String> refused) {
        try {
            return read.get();
        } catch (RequestRejectedException ex) {
            throw refusal(refused);
        }
    }

    // The exception caught is not chained as the cause: its message is the text this leaves out.
    private static RequestRejectedException refusal(Supplier<String> refused) {
        var what = refused.get();
        log.debug("Refused by the HTTP firewall: {} is not allowed", what);
        return new RequestRejectedException("The request was rejected: " + what + " is not allowed");
    }

    /**
     * A read of the parameters. Tomcat parses them at the first one and throws for what it cannot
     * take (an escape it cannot decode, more parameters than it allows, a form body it could not
     * read), quoting the request, line breaks included; that becomes a refusal too. A body it
     * found too large is not one, and that exception is left for the 413 it stands for.
     */
    private static <T> T unquotedParameters(Supplier<T> read) {
        try {
            return unquoted(read, PARAMETER);
        } catch (InvalidParameterException ex) {
            if (ex.getErrorCode() != HttpServletResponse.SC_BAD_REQUEST) {
                throw ex;
            }
            throw refusal(UNREAD);
        }
    }

    /** The strict firewall checks each element as it is taken, so that is where a refusal is caught. */
    private static Enumeration<String> unquotedElements(Enumeration<String> elements, Supplier<String> refused) {
        return new Enumeration<>() {
            @Override
            public boolean hasMoreElements() {
                return elements.hasMoreElements();
            }

            @Override
            public String nextElement() {
                return unquoted(elements::nextElement, refused);
            }
        };
    }

    /**
     * Names the header when its name is an ordinary one: at most 64 letters, digits, hyphens and
     * underscores. A name like that passes the firewall, so it is the value that was refused, and
     * the name is no secret. Worked out only for a refusal: every header read comes through here.
     */
    private static Supplier<String> valueOfHeader(String name) {
        return () -> {
            boolean ordinary = name != null && !name.isEmpty() && name.length() <= LONGEST_NAME_NAMED
                    && name.chars().allMatch(c -> c < 128 && (Character.isLetterOrDigit(c) || c == '-' || c == '_'));
            return ordinary ? "the value of the " + name + " header" : "a header";
        };
    }

    /** The strict firewall's request, with each of the reads it checks made through {@link #unquoted}. */
    private static final class UnquotingRequest extends FirewalledRequest {

        private final FirewalledRequest strict;

        private UnquotingRequest(FirewalledRequest strict) {
            super(strict);
            this.strict = strict;
        }

        @Override
        public void reset() {
            strict.reset();
        }

        @Override
        public String getHeader(String name) {
            return unquoted(() -> super.getHeader(name), valueOfHeader(name));
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            var refused = valueOfHeader(name);
            return unquotedElements(unquoted(() -> super.getHeaders(name), refused), refused);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            return unquotedElements(unquoted(() -> super.getHeaderNames(), HEADER_NAME), HEADER_NAME);
        }

        @Override
        public long getDateHeader(String name) {
            return unquoted(() -> super.getDateHeader(name), valueOfHeader(name));
        }

        @Override
        public int getIntHeader(String name) {
            return unquoted(() -> super.getIntHeader(name), valueOfHeader(name));
        }

        @Override
        public String getParameter(String name) {
            return unquotedParameters(() -> super.getParameter(name));
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            return unquotedParameters(() -> super.getParameterMap());
        }

        @Override
        public Enumeration<String> getParameterNames() {
            return unquotedElements(unquotedParameters(() -> super.getParameterNames()), PARAMETER);
        }

        @Override
        public String[] getParameterValues(String name) {
            return unquotedParameters(() -> super.getParameterValues(name));
        }
    }
}
