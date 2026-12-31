-- #1490: groups every newly created person joins, once, at creation. Existing users are not touched.
ALTER TABLE user_groups
    ADD COLUMN default_for_new_users BOOLEAN NOT NULL DEFAULT FALSE;
