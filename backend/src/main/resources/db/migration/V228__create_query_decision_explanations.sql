-- AF-1449: why a query was approved, rejected or sent to review, recorded at the moment it was
-- decided in a form its submitter may read. One row per query decided by the review state machine;
-- both columns hold only values of the closed enums QueryDecisionCause / QueryDecisionFactor.
-- VARCHAR / TEXT[] rather than PG enums, so a new decision kind needs no ALTER TYPE ... ADD VALUE.
CREATE TABLE query_decision_explanations (
    id               UUID         PRIMARY KEY,
    query_request_id UUID         NOT NULL UNIQUE REFERENCES query_requests(id) ON DELETE CASCADE,
    cause            VARCHAR(64)  NOT NULL,
    factors          TEXT[]       NOT NULL DEFAULT '{}',
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
