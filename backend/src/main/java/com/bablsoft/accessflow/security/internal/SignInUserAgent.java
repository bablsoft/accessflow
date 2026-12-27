package com.bablsoft.accessflow.security.internal;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.firewall.RequestRejectedException;

/**
 * The {@code User-Agent} of a single sign-on request, for its audit row. The HTTP firewall checks
 * a header when it is read, not when the request arrives, and throws for a value that holds a
 * control character other than a tab; Tomcat reads a header as ISO-8859-1, so every byte from
 * 0x80 to 0x9F is one: a crafted value, but also some ordinary UTF-8 text, such as an en dash.
 * Nothing on the sign-in path reads this header before the success handler does, and a read that
 * throws next to the audit write would cost the sign-in its row. A header the firewall refuses is
 * therefore reported as refused, with no value: the handler writes the row without a user agent
 * and says so in the row's metadata, so it cannot be taken for a client that sent none. The
 * refused text is not read around the firewall.
 *
 * @param value   the header, or {@code null} when there is none or it was refused
 * @param refused whether the firewall refused the header
 */
public record SignInUserAgent(String value, boolean refused) {

    /** The metadata key a sign-in's audit row carries, set to {@code true}, when {@link #refused}. */
    public static final String REFUSED_METADATA_KEY = "user_agent_refused";

    public SignInUserAgent {
        if (refused && value != null) {
            throw new IllegalArgumentException("A refused User-Agent has no value");
        }
    }

    public static SignInUserAgent of(HttpServletRequest request) {
        try {
            return new SignInUserAgent(request.getHeader(HttpHeaders.USER_AGENT), false);
        } catch (RequestRejectedException ex) {
            return new SignInUserAgent(null, true);
        }
    }
}
