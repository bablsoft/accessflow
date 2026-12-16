-- #1330: API routing policies become editable through the admin API. updated_at records the last
-- edit and version backs optimistic locking, so two admins saving the same policy cannot silently
-- overwrite each other.
ALTER TABLE api_routing_policies
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN version    BIGINT      NOT NULL DEFAULT 0;
