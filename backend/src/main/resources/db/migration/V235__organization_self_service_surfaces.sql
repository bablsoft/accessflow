-- Self-service surfaces an organization offers its users: the just-in-time "Request access" flow
-- (AF-378 / #582) and the "Request erasure" flow (AF-499 / AF-519). Like the #926 governance-domain
-- flags these are visibility only — they decide which navigation entries and dashboard widgets the
-- SPA offers and never gate a route, permission, endpoint or submission. Default true, so every
-- existing organization keeps offering both exactly as before; no backfill needed.

ALTER TABLE organizations
    ADD COLUMN offers_access_requests BOOLEAN NOT NULL DEFAULT true,
    ADD COLUMN offers_erasure_requests BOOLEAN NOT NULL DEFAULT true;
