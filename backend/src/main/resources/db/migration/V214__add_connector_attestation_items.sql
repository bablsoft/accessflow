-- #1328: connector-grant attestation items. A campaign item attests exactly one kind of grant — a
-- datasource_user_permissions row or an api_connector_user_permissions row — so the datasource columns
-- become nullable and a CHECK keeps exactly one of datasource_id / connector_id set (the V172
-- precedent). connector_id / connector_name are bare snapshots like their datasource counterparts: the
-- item is a frozen evidence record that outlives the connector and the grant.
ALTER TABLE attestation_campaign ADD COLUMN connector_id UUID;

ALTER TABLE attestation_item ALTER COLUMN datasource_id DROP NOT NULL;
ALTER TABLE attestation_item ALTER COLUMN datasource_name DROP NOT NULL;

ALTER TABLE attestation_item
    ADD COLUMN connector_id           UUID,
    ADD COLUMN connector_name         TEXT,
    ADD COLUMN can_override_variables BOOLEAN NOT NULL DEFAULT FALSE,
    -- The grant's allowed operation ids at campaign open (empty = every operation).
    ADD COLUMN allowed_operations     TEXT[],
    -- The subset of allowed_operations missing from the governed catalog at campaign open. Frozen with
    -- the rest of the snapshot; always empty when the catalog was empty (no schema = no validation).
    ADD COLUMN removed_operations     TEXT[];

ALTER TABLE attestation_item ADD CONSTRAINT chk_attestation_item_target
    CHECK (num_nonnulls(datasource_id, connector_id) = 1);
