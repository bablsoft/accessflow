-- #1503 (epic #1502): one small JSON document of UI preferences per user, so that theme, layout and
-- similar state can follow the user across browsers. A table of its own rather than a column on
-- users: that row is read on every authenticated request and written by SCIM, admin and login paths.
-- The document is opaque UI state. It never holds secrets, SQL or result data, and nothing outside
-- /me/preferences reads it. The language stays in users.preferred_language.

CREATE TABLE user_preferences (
    user_id    UUID        PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    document   JSONB       NOT NULL DEFAULT '{}'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
