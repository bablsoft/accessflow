-- #1482 (epic #1481): storage for personal notification preferences. A missing row means the behaviour
-- every user has today, so nothing is backfilled and every setting has a default. The tables are domain
-- data of the notifications module rather than keys in user_preferences: the dispatcher and a scheduled
-- job query them. Preferences filter delivery to one user, never who may review.

CREATE TYPE notification_category AS ENUM ('REVIEW_REQUESTS', 'REVIEW_REMINDERS', 'MY_REQUESTS',
    'ACCESS_AND_LIMITS', 'OPERATIONAL_ALERTS', 'SECURITY_ALERTS');
CREATE TYPE notification_email_mode AS ENUM ('IMMEDIATE', 'DAILY_DIGEST', 'OFF');

CREATE TABLE user_notification_preferences (
    user_id           UUID        PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    organization_id   UUID        NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
    -- IANA zone id; NULL = UTC.
    timezone          VARCHAR(64),
    -- Local times in that zone. The window may wrap midnight.
    quiet_hours_start TIME,
    quiet_hours_end   TIME,
    digest_hour       SMALLINT    NOT NULL DEFAULT 8,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    version           BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT chk_user_notification_preferences_digest_hour CHECK (digest_hour BETWEEN 0 AND 23),
    CONSTRAINT chk_user_notification_preferences_quiet_hours
        CHECK (num_nonnulls(quiet_hours_start, quiet_hours_end) IN (0, 2))
);

CREATE INDEX idx_user_notification_preferences_organization
    ON user_notification_preferences (organization_id);

CREATE TABLE user_notification_category_preferences (
    user_id    UUID                    NOT NULL
                   REFERENCES user_notification_preferences(user_id) ON DELETE CASCADE,
    category   notification_category   NOT NULL,
    in_app     BOOLEAN                 NOT NULL DEFAULT TRUE,
    email_mode notification_email_mode NOT NULL DEFAULT 'IMMEDIATE',
    push       BOOLEAN                 NOT NULL DEFAULT TRUE,
    slack_dm   BOOLEAN                 NOT NULL DEFAULT FALSE,
    PRIMARY KEY (user_id, category),
    -- The bell and email cannot both be off. This checks the settings only: some event types never
    -- send an email.
    CONSTRAINT chk_user_notification_category_preferences_reachable
        CHECK (in_app OR email_mode <> 'OFF')
);

-- Emails held for a daily digest or until quiet hours end. Written and drained by #1485.
CREATE TABLE notification_digest_items (
    id              UUID                  PRIMARY KEY,
    user_id         UUID                  NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    organization_id UUID                  NOT NULL,
    event_type      VARCHAR(64)           NOT NULL,
    category        notification_category NOT NULL,
    subject         TEXT                  NOT NULL,
    link_url        TEXT,
    deliver_after   TIMESTAMPTZ           NOT NULL,
    created_at      TIMESTAMPTZ           NOT NULL DEFAULT now()
);

CREATE INDEX idx_notification_digest_items_deliver_after ON notification_digest_items (deliver_after);
CREATE INDEX idx_notification_digest_items_user ON notification_digest_items (user_id);
