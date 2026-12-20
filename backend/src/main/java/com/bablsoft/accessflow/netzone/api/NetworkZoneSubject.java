package com.bablsoft.accessflow.netzone.api;

import java.util.Objects;
import java.util.UUID;

/**
 * A datasource-scoped record a message is about, decided against a connection's zone by
 * {@link NetworkZoneConnectionService#reaches}. Each kind resolves to the datasources it touches
 * exactly as the guard resolves the same id on a request.
 */
public record NetworkZoneSubject(Kind kind, UUID id) {

    public enum Kind {
        DATASOURCE,
        QUERY_REQUEST,
        REQUEST_GROUP,
        ACCESS_REQUEST,
        SCHEMA_CHANGE_PROMOTION
    }

    public NetworkZoneSubject {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(id, "id");
    }

    public static NetworkZoneSubject datasource(UUID id) {
        return new NetworkZoneSubject(Kind.DATASOURCE, id);
    }

    public static NetworkZoneSubject query(UUID id) {
        return new NetworkZoneSubject(Kind.QUERY_REQUEST, id);
    }

    public static NetworkZoneSubject requestGroup(UUID id) {
        return new NetworkZoneSubject(Kind.REQUEST_GROUP, id);
    }

    public static NetworkZoneSubject accessRequest(UUID id) {
        return new NetworkZoneSubject(Kind.ACCESS_REQUEST, id);
    }

    public static NetworkZoneSubject schemaChangePromotion(UUID id) {
        return new NetworkZoneSubject(Kind.SCHEMA_CHANGE_PROMOTION, id);
    }
}
