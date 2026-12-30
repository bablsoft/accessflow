-- #1656: data change ledger — one row per UPDATE / DELETE statement that ran while the ledger was
-- on. The row values live only in data_change_row_chunks, encrypted (AES-256-GCM) a few rows at a
-- time so that a page decrypts what it shows, and masked before they get here. A statement that ran
-- without being recorded has an entry with the reason and no values. Cross-module references are
-- bare UUIDs. An entry belongs to a query or to a request-group member, never both; the values of
-- group members are not recorded yet.
CREATE TYPE data_change_operation AS ENUM ('UPDATE', 'DELETE');
CREATE TYPE data_change_after_state AS ENUM
    ('RECORDED', 'NO_PRIMARY_KEY', 'PRIMARY_KEY_CHANGED', 'DELETED');
CREATE TYPE data_change_unrecorded_reason AS ENUM
    ('UNSUPPORTED_STATEMENT', 'UNSTABLE_ROWS', 'NO_TRANSACTIONS', 'UPSERT', 'REQUEST_GROUP',
     'TOO_MANY_ROWS', 'TOO_LARGE', 'ROWS_DIFFER', 'READ_FAILED');
CREATE TYPE data_change_entry_state AS ENUM ('PENDING', 'COMMITTED');

CREATE TABLE data_change_entries (
    id                    UUID                          PRIMARY KEY,
    change_set_id         UUID                          NOT NULL,
    organization_id       UUID                          NOT NULL,
    datasource_id         UUID                          NOT NULL,
    db_type               db_type                       NOT NULL,
    query_request_id      UUID,
    request_group_item_id UUID,
    statement_index       INT                           NOT NULL,
    table_name            TEXT                          NOT NULL,
    operation             data_change_operation         NOT NULL,
    row_count             BIGINT                        NOT NULL,
    after_state           data_change_after_state,
    unrecorded_reason     data_change_unrecorded_reason,
    column_names          TEXT[]                        NOT NULL,
    primary_key_columns   TEXT[]                        NOT NULL,
    masked_columns        TEXT[]                        NOT NULL,
    state                 data_change_entry_state       NOT NULL DEFAULT 'PENDING',
    captured_at           TIMESTAMPTZ                   NOT NULL,
    expires_at            TIMESTAMPTZ                   NOT NULL,
    CONSTRAINT uq_data_change_entries_statement UNIQUE (change_set_id, statement_index),
    CONSTRAINT chk_data_change_entries_origin
        CHECK (num_nonnulls(query_request_id, request_group_item_id) = 1),
    CONSTRAINT chk_data_change_entries_recorded
        CHECK (num_nonnulls(after_state, unrecorded_reason) = 1)
);

CREATE INDEX idx_data_change_entries_query
    ON data_change_entries (query_request_id, statement_index) WHERE query_request_id IS NOT NULL;
CREATE INDEX idx_data_change_entries_group_item
    ON data_change_entries (request_group_item_id, statement_index) WHERE request_group_item_id IS NOT NULL;
CREATE INDEX idx_data_change_entries_expires ON data_change_entries (expires_at);

CREATE TABLE data_change_row_chunks (
    id             UUID PRIMARY KEY,
    entry_id       UUID NOT NULL REFERENCES data_change_entries (id) ON DELETE CASCADE,
    first_row      INT  NOT NULL,
    row_count      INT  NOT NULL,
    rows_encrypted TEXT NOT NULL,
    CONSTRAINT uq_data_change_row_chunks_first_row UNIQUE (entry_id, first_row)
);
