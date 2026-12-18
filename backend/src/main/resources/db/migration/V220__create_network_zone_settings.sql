-- #1423: network zones — restrict which datasources a request may see or act on by the client's
-- network. One settings row per organization; the zones themselves are a small JSON document
-- (name, CIDRs, reachable datasource environments) that is always read and replaced whole.
-- trusted_proxies are the CIDRs whose X-Forwarded-For is believed; unmatched_environments are the
-- environments reachable from an address no zone covers (empty = nothing). Off by default.
-- organization_id is a bare UUID, like the other modules' cross-module references; the named
-- unique constraint is what the service maps to a concurrent first save.
CREATE TABLE network_zone_settings (
    id                     UUID        PRIMARY KEY,
    organization_id        UUID        NOT NULL,
    enabled                BOOLEAN     NOT NULL DEFAULT FALSE,
    restrict_admins        BOOLEAN     NOT NULL DEFAULT TRUE,
    trusted_proxies        TEXT[]      NOT NULL DEFAULT '{}',
    zones                  JSONB       NOT NULL DEFAULT '[]',
    unmatched_environments TEXT[]      NOT NULL DEFAULT '{}',
    updated_by             UUID,
    version                BIGINT      NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_network_zone_settings_organization UNIQUE (organization_id)
);
