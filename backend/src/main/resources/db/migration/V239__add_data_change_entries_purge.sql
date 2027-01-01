-- #1680: an administrator can remove recorded values before they expire. The row chunks are deleted;
-- the entry stays until its own expiry and says when its values were removed and by whom (a bare
-- UUID, like the other references of this table). Both columns are NULL for every existing row.
-- The index serves the purge, its preview and the erasure report, which all start from a datasource.
-- It is built without CONCURRENTLY on purpose: the table is locked until this migration commits, but
-- the ledger is opt-in and holds one row per recorded statement, so the build is short.
ALTER TABLE data_change_entries
    ADD COLUMN purged_at TIMESTAMPTZ,
    ADD COLUMN purged_by UUID;

CREATE INDEX idx_data_change_entries_datasource
    ON data_change_entries (datasource_id, captured_at);
