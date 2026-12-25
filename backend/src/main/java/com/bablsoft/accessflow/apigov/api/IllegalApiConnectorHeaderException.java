package com.bablsoft.accessflow.apigov.api;

/**
 * A connector's default headers name a header that carries a credential. Default headers are stored
 * unencrypted and shown to everyone who can use the connector, so a credential belongs in the
 * connector's authentication settings. {@link #header()} is the header as it was sent, never a value.
 */
public class IllegalApiConnectorHeaderException extends ApiGovException {

    private final String header;

    public IllegalApiConnectorHeaderException(String header) {
        super("Default header " + header + " carries a credential");
        this.header = header;
    }

    public String header() {
        return header;
    }
}
