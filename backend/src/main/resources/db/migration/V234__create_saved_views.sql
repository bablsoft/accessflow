-- #1505 (epic #1502): a user's named views of a list (filters, sort, hidden columns). A table of its
-- own rather than a key in user_preferences: a view has an identity, a unique name and a default flag.
-- state is opaque UI state owned by the frontend. It never holds secrets, SQL or result data, and
-- nothing outside /me/saved-views reads it. list_key is a VARCHAR, not a PG enum, so that a new list
-- needs no ALTER TYPE migration.

CREATE TABLE saved_views (
    id         UUID        PRIMARY KEY,
    user_id    UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    list_key   VARCHAR(64) NOT NULL,
    name       VARCHAR(80) NOT NULL,
    state      JSONB       NOT NULL,
    is_default BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_saved_views_user_list_name ON saved_views (user_id, list_key, lower(name));

CREATE UNIQUE INDEX uq_saved_views_user_list_default ON saved_views (user_id, list_key) WHERE is_default;
