package com.bablsoft.accessflow.apigov.api;

/**
 * The owner already has a template with this name, ignoring case.
 */
public class ApiCallTemplateNameAlreadyExistsException extends ApiGovException {

    private final String name;

    public ApiCallTemplateNameAlreadyExistsException(String name) {
        super("API call template with this name already exists: " + name);
        this.name = name;
    }

    public String name() {
        return name;
    }
}
