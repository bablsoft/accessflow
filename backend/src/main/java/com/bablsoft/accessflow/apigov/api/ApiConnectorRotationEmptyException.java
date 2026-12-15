package com.bablsoft.accessflow.apigov.api;

/** A credential rotation (#1019) carried no secret field to replace. */
public class ApiConnectorRotationEmptyException extends ApiGovException {

    public ApiConnectorRotationEmptyException() {
        super("A credential rotation must supply at least one secret field");
    }
}
