-- #1019: connector credential age. credentials_rotated_at is a stamp (not a history) moved whenever a
-- secret is set; secret_stale_notified_at makes the stale warning fire once per episode (the
-- release_notified_at precedent). Existing connectors with an auth method get created_at as an honest
-- baseline instead of a NULL that would read as "never set".
ALTER TABLE api_connectors
    ADD COLUMN credentials_rotated_at TIMESTAMPTZ,
    ADD COLUMN secret_stale_notified_at TIMESTAMPTZ;

UPDATE api_connectors SET credentials_rotated_at = created_at WHERE auth_method <> 'NONE';
