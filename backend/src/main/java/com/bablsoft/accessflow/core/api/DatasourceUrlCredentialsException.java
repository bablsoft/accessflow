package com.bablsoft.accessflow.core.api;

/**
 * A datasource connection URL carries a credential (#1520). Names the offending field
 * ({@code jdbc_url_override}, {@code read_replicas[n].jdbc_url}) — never the value.
 */
public final class DatasourceUrlCredentialsException extends DatasourceAdminException {

    private final String field;

    public DatasourceUrlCredentialsException(String field) {
        super(field + " must not contain credentials");
        this.field = field;
    }

    public String field() {
        return field;
    }
}
