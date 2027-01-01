package com.bablsoft.accessflow.core.api;

/**
 * The system SMTP server could not be reached, stopped answering or refused the login, so no other message would get
 * through either (#1492). A server that refuses one message is a plain
 * {@link SystemSmtpDeliveryException}.
 */
public class SystemSmtpUnavailableException extends SystemSmtpDeliveryException {

    public SystemSmtpUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
