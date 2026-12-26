package com.bablsoft.accessflow.core.api;

/**
 * A system SMTP save or test names a host or port other than the stored one, signs in, and
 * carries no password. The stored password is only ever sent to the server it was saved for:
 * someone who can configure SMTP but never saw the password must not be able to have it sent to
 * a host of their choosing.
 */
public class SystemSmtpSecretRequiredException extends RuntimeException {

    public SystemSmtpSecretRequiredException() {
        super("The SMTP password must be supplied again for a changed host or port");
    }
}
