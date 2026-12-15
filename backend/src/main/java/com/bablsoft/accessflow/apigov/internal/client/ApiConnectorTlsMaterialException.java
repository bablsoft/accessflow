package com.bablsoft.accessflow.apigov.internal.client;

/**
 * An API connector's TLS context could not be built — an {@code MTLS} connector without usable client
 * material (#1017). Callers fail closed: the call is never sent without the certificate. The message
 * never carries key material.
 */
public class ApiConnectorTlsMaterialException extends RuntimeException {

    public ApiConnectorTlsMaterialException(String message) {
        super(message);
    }
}
