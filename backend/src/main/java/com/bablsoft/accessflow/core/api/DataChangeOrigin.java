package com.bablsoft.accessflow.core.api;

import java.util.Objects;
import java.util.UUID;

/**
 * The governed request an execution belongs to, for the data change ledger (#1656): the row values
 * an UPDATE or DELETE changes are recorded against it. Only an execution that carries an origin can
 * be recorded — data-lifecycle erasure and retention runs never set one, so the values they remove
 * are never kept.
 */
public record DataChangeOrigin(UUID organizationId, Kind kind, UUID id) {

    public enum Kind {
        /** {@code id} is a {@code query_requests} id. */
        QUERY_REQUEST,
        /** {@code id} is a {@code request_group_items} id. */
        REQUEST_GROUP_ITEM
    }

    public DataChangeOrigin {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(id, "id");
    }
}
