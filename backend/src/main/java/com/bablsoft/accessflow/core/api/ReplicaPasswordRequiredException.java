package com.bablsoft.accessflow.core.api;

/**
 * A read-replica connection test named a URL other than the endpoint's stored one without a
 * password. The stored password is only ever sent to the stored URL: someone who can edit the
 * datasource but never saw the secret must not be able to point it at a host of their choosing.
 */
public final class ReplicaPasswordRequiredException extends DatasourceAdminException {

    public ReplicaPasswordRequiredException() {
        super("A password is required to test a replica URL other than the stored one");
    }
}
