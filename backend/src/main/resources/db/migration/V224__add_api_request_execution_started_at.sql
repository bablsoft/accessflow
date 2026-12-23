-- Execution claim for API requests, the query_requests.execution_started_at shape (#1398). Stamped in
-- its own transaction just before the first upstream call: an APPROVED request that carries it was
-- handed to a run and is never sent again. NULL on every row from before this migration.
ALTER TABLE api_requests ADD COLUMN execution_started_at TIMESTAMPTZ;

-- StrandedApiExecutionJob scans for claimed requests with no recorded outcome, and for occurrences of
-- a recurring series that were recorded but never claimed. Both indexes hold only rows still APPROVED,
-- so they stay tiny; the builds are plain (they block writes to api_requests while they read the
-- table once), like every earlier index on it.
CREATE INDEX idx_api_requests_stranded_execution
    ON api_requests (execution_started_at)
    WHERE status = 'APPROVED' AND execution_started_at IS NOT NULL;

CREATE INDEX idx_api_requests_unclaimed_occurrence
    ON api_requests (created_at)
    WHERE status = 'APPROVED' AND recurring_parent_id IS NOT NULL AND execution_started_at IS NULL;
