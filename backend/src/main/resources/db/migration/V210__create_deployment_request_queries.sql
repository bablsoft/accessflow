-- #1030 (epic #1029): linked deployment changes — the governed query requests a deployment request
-- ships, in the order the trigger listed them. Storage only: nothing writes the table yet.
-- query_request_id and organization_id are bare UUIDs with no FK (the V149 cross-module
-- convention). The table deliberately stores no query status and no SQL copy: readers resolve
-- those live, so a gate can never act on a stale status.

CREATE TABLE deployment_request_queries (
    id                     UUID        PRIMARY KEY,
    deployment_request_id  UUID        NOT NULL REFERENCES deployment_requests(id) ON DELETE CASCADE,
    query_request_id       UUID        NOT NULL,
    organization_id        UUID        NOT NULL,
    sequence_order         INTEGER     NOT NULL,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_deployment_request_queries_pair
        UNIQUE (deployment_request_id, query_request_id),
    CONSTRAINT uq_deployment_request_queries_seq
        UNIQUE (deployment_request_id, sequence_order)
);

-- The "ships in" lookup from the query side; the pair constraint already indexes the other side.
CREATE INDEX idx_deployment_request_queries_query
    ON deployment_request_queries (query_request_id);
