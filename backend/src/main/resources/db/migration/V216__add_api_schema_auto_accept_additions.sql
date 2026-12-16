-- #1329: opt-in auto-accept of a refreshed revision whose only change is added read operations.
-- Off by default: an auto-accepted operation is callable at once by every grant with no operation list.
ALTER TABLE api_schemas
    ADD COLUMN auto_accept_additions BOOLEAN NOT NULL DEFAULT FALSE;
