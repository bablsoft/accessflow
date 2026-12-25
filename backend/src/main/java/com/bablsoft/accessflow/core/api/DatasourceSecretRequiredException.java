package com.bablsoft.accessflow.core.api;

/**
 * A datasource update would send a stored secret somewhere it has not been sent before, without
 * supplying that secret again. A stored secret only ever goes to the target it was saved for:
 * someone who can edit the datasource but never saw the secret must not be able to point it at a
 * host of their choosing. Names the field to supply — never a value.
 */
public final class DatasourceSecretRequiredException extends DatasourceAdminException {

    /** Which stored secret the update would have moved. */
    public enum Secret {
        /** The datasource password, after its host, port, database name or URL changed. */
        PASSWORD,
        /** The datasource API key, after the same change. */
        API_KEY,
        /** A read replica's own password, after that replica's URL changed. */
        REPLICA_PASSWORD,
        /** The datasource password, which a replica would now use at a URL that has not had it. */
        REPLICA_PRIMARY_PASSWORD
    }

    private final Secret secret;
    private final String field;
    private final int replicaNumber;

    public DatasourceSecretRequiredException(Secret secret, String field) {
        this(secret, field, 0);
    }

    public DatasourceSecretRequiredException(Secret secret, String field, int replicaNumber) {
        super(field + " must be supplied again");
        this.secret = secret;
        this.field = field;
        this.replicaNumber = replicaNumber;
    }

    public Secret secret() {
        return secret;
    }

    public String field() {
        return field;
    }

    /** One-based position of the replica in the submitted list; zero when no replica is involved. */
    public int replicaNumber() {
        return replicaNumber;
    }
}
