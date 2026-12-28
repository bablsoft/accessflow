package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/**
 * Lightweight cross-module DTO carrying a datasource's id, display name and engine. Used when other
 * modules need to surface datasource references in error responses (e.g. an AI config delete
 * blocked because datasources still bind to it) without depending on {@code core.internal}.
 *
 * @param dbType the engine; {@code null} only on a reference built from an id and name alone
 */
public record DatasourceRef(UUID id, String name, DbType dbType) {

    /** A reference whose engine is unknown or irrelevant to the caller. */
    public DatasourceRef(UUID id, String name) {
        this(id, name, null);
    }
}
