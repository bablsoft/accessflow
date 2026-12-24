-- #1656: data change ledger — keep the before/after row values of a governed UPDATE or DELETE.
-- One opt-in settings row per datasource; no row means off. Nothing is recorded yet: the entries
-- table and the capture in the proxy executor follow. organization_id and datasource_id are bare
-- UUIDs, like the other modules' cross-module references; the named unique constraint is what the
-- service maps to a concurrent first save.
CREATE TABLE change_ledger_settings (
    id                  UUID        PRIMARY KEY,
    organization_id     UUID        NOT NULL,
    datasource_id       UUID        NOT NULL,
    enabled             BOOLEAN     NOT NULL DEFAULT FALSE,
    max_rows            INT         NOT NULL DEFAULT 10000,
    retention_days      INT         NOT NULL DEFAULT 365,
    reject_unrecordable BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_by          UUID,
    version             BIGINT      NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_change_ledger_settings_datasource UNIQUE (datasource_id),
    CONSTRAINT chk_change_ledger_settings_max_rows CHECK (max_rows BETWEEN 1 AND 100000),
    CONSTRAINT chk_change_ledger_settings_retention_days CHECK (retention_days BETWEEN 1 AND 3650)
);
