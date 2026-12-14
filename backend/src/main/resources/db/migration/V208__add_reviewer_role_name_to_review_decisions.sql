-- #1368: record the role a reviewer held when deciding. Until now the role shown next to a
-- decision was read from the user at display time, so it changed whenever the reviewer's role did.
-- Nullable with no backfill: NULL means the decision predates this column, and readers fall back
-- to the reviewer's current role. Sized like roles.name.

ALTER TABLE review_decisions            ADD COLUMN reviewer_role_name VARCHAR(100);
ALTER TABLE api_review_decisions        ADD COLUMN reviewer_role_name VARCHAR(100);
ALTER TABLE group_review_decisions      ADD COLUMN reviewer_role_name VARCHAR(100);
ALTER TABLE deployment_review_decisions ADD COLUMN reviewer_role_name VARCHAR(100);
