package com.bablsoft.accessflow.netzone.internal;

/** What a guarded id points at; each kind resolves to the datasources it touches. */
enum ReferenceKind {
    DATASOURCE,
    QUERY_REQUEST,
    REQUEST_GROUP,
    RETENTION_POLICY,
    ERASURE_REQUEST,
    ACCESS_REQUEST,
    BREAK_GLASS_EVENT,
    DEPLOYMENT_ENVIRONMENT,
    SCHEMA_DRIFT_FINDING,
    SCHEMA_CHANGE_PROMOTION
}
