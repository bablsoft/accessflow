-- #977 (epic #976): saved API call templates, recurring API requests and paginated fetch —
-- persistence foundation only. Nothing reads these tables and columns yet; the template service
-- (#978), the recurring run job (#979) and the pagination follower (#980) come next.

-- Own enum types rather than the query_template_* ones: the two features evolve separately, and
-- apigov cannot import workflow's Java enums (workflow already depends on apigov).
CREATE TYPE api_call_template_visibility AS ENUM ('PRIVATE', 'TEAM');
CREATE TYPE api_call_template_change_type AS ENUM ('CREATED', 'UPDATED', 'RESTORED');

-- The query_templates shape (V51) around the composition columns of api_requests (V101, V104).
-- Composition only: variable overrides, justification, schedule and recurrence are never stored.
CREATE TABLE api_call_templates (
    id                   UUID                         PRIMARY KEY,
    organization_id      UUID                         NOT NULL REFERENCES organizations(id)  ON DELETE CASCADE,
    owner_id             UUID                         NOT NULL REFERENCES users(id)          ON DELETE CASCADE,
    connector_id         UUID                                  REFERENCES api_connectors(id) ON DELETE SET NULL,
    name                 VARCHAR(128)                 NOT NULL,
    description          VARCHAR(1000),
    tags                 TEXT[]                       NOT NULL DEFAULT ARRAY[]::TEXT[],
    visibility           api_call_template_visibility NOT NULL,
    operation_id         TEXT,
    verb                 VARCHAR(16)                  NOT NULL,
    request_path         TEXT                         NOT NULL,
    request_headers      JSONB                        NOT NULL DEFAULT '{}',
    query_params         JSONB                        NOT NULL DEFAULT '{}',
    body_type            api_body_type                NOT NULL DEFAULT 'RAW',
    request_content_type TEXT,
    request_body         TEXT,
    form_fields          JSONB                        NOT NULL DEFAULT '[]',
    binary_filename      TEXT,
    version              BIGINT                       NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ                  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMPTZ                  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX uq_api_call_templates_org_owner_name_ci
    ON api_call_templates (organization_id, owner_id, LOWER(name));

CREATE INDEX idx_api_call_templates_org_owner
    ON api_call_templates (organization_id, owner_id);

CREATE INDEX idx_api_call_templates_org_visibility
    ON api_call_templates (organization_id, visibility);

CREATE INDEX idx_api_call_templates_org_connector
    ON api_call_templates (organization_id, connector_id)
    WHERE connector_id IS NOT NULL;

CREATE INDEX idx_api_call_templates_tags_gin
    ON api_call_templates USING GIN (tags);

-- INSERT-only snapshots, the query_template_versions shape (V83).
CREATE TABLE api_call_template_versions (
    id                   UUID                          PRIMARY KEY,
    template_id          UUID                          NOT NULL REFERENCES api_call_templates(id) ON DELETE CASCADE,
    organization_id      UUID                          NOT NULL,
    version_number       INTEGER                       NOT NULL,
    connector_id         UUID,
    name                 VARCHAR(128)                  NOT NULL,
    description          VARCHAR(1000),
    tags                 TEXT[]                        NOT NULL DEFAULT ARRAY[]::TEXT[],
    visibility           api_call_template_visibility  NOT NULL,
    operation_id         TEXT,
    verb                 VARCHAR(16)                   NOT NULL,
    request_path         TEXT                          NOT NULL,
    request_headers      JSONB                         NOT NULL DEFAULT '{}',
    query_params         JSONB                         NOT NULL DEFAULT '{}',
    body_type            api_body_type                 NOT NULL DEFAULT 'RAW',
    request_content_type TEXT,
    request_body         TEXT,
    form_fields          JSONB                         NOT NULL DEFAULT '[]',
    binary_filename      TEXT,
    change_type          api_call_template_change_type NOT NULL,
    -- No FK on author_id (or connector_id): an immutable row must not be mutated or erased when the
    -- author or the connector is deleted.
    author_id            UUID                          NOT NULL,
    created_at           TIMESTAMPTZ                   NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Race safety-net for the read-then-increment (max + 1) version numbering.
CREATE UNIQUE INDEX uq_api_call_template_versions_template_number
    ON api_call_template_versions (template_id, version_number);

-- Recurring series, column for column the query_requests shape (V132). The parent stays APPROVED;
-- each occurrence is a child row pointing back at it.
ALTER TABLE api_requests
    ADD COLUMN recurrence_rule          TEXT,
    ADD COLUMN recurrence_until         TIMESTAMPTZ,
    ADD COLUMN recurrence_next_run_at   TIMESTAMPTZ,
    ADD COLUMN recurrence_halted_reason TEXT,
    ADD COLUMN recurring_parent_id      UUID REFERENCES api_requests(id),
    -- Paginated fetch: NULL = the request ran as a single call.
    ADD COLUMN pages_fetched            INTEGER,
    ADD COLUMN pagination_stop_reason   TEXT;

CREATE INDEX idx_api_requests_recurrence_due
    ON api_requests (recurrence_next_run_at)
    WHERE recurrence_next_run_at IS NOT NULL;

CREATE INDEX idx_api_requests_recurring_parent
    ON api_requests (recurring_parent_id, created_at DESC)
    WHERE recurring_parent_id IS NOT NULL;

-- Keyed by operation in its own table, not inside api_schemas.parsed_operations: an upload adds a
-- new api_schemas row that becomes the catalog, and accepting a revision overwrites the column, so a
-- config stored there would be lost either way.
CREATE TABLE api_operation_pagination (
    id           UUID        PRIMARY KEY,
    connector_id UUID        NOT NULL REFERENCES api_connectors(id) ON DELETE CASCADE,
    operation_id TEXT        NOT NULL,
    config       JSONB       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_api_operation_pagination_connector_operation UNIQUE (connector_id, operation_id)
);

-- Fallback for operations without their own row; NULL = no default strategy.
ALTER TABLE api_connectors
    ADD COLUMN pagination_defaults JSONB;
