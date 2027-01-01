-- #1491: the user groups an invited person joins when they accept. Bare ids, no foreign key: a group
-- deleted before the invitation is accepted is skipped then.
ALTER TABLE user_invitations
    ADD COLUMN group_ids UUID[] NOT NULL DEFAULT '{}';
