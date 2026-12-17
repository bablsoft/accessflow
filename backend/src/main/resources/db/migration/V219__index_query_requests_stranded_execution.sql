-- #1398: an APPROVED query with execution_started_at set was sent to the target and has no recorded
-- outcome. StrandedQueryExecutionJob scans for these; the partial index keeps that scan cheap.
CREATE INDEX idx_query_requests_stranded_execution
    ON query_requests (execution_started_at)
    WHERE status = 'APPROVED' AND execution_started_at IS NOT NULL;
