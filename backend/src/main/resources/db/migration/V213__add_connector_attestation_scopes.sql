-- #1328: attestation campaigns can recertify standing API connector grants. CONNECTOR snapshots one
-- connector's user grants; ORGANIZATION_CONNECTORS snapshots every active connector's. ORGANIZATION
-- stays datasource-only so existing scheduled org-wide campaigns keep their item count on upgrade.
ALTER TYPE attestation_campaign_scope ADD VALUE IF NOT EXISTS 'CONNECTOR';
ALTER TYPE attestation_campaign_scope ADD VALUE IF NOT EXISTS 'ORGANIZATION_CONNECTORS';
