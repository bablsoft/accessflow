-- #580: StrandedQueryAnalysisJob scans for queries still PENDING_AI long after submission, and no
-- index on query_requests leads with the status. Only queries under analysis match, so the partial
-- index stays tiny. The build is plain: it blocks writes to query_requests while it reads the table
-- once, like every earlier index on it.
CREATE INDEX idx_query_requests_pending_ai
    ON query_requests (created_at)
    WHERE status = 'PENDING_AI';
