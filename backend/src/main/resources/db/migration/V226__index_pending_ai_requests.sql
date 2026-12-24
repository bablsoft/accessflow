-- #580: StrandedQueryAnalysisJob and StrandedApiAnalysisJob scan for requests still PENDING_AI long
-- after submission, and no index on either table leads with the status. Only requests under analysis
-- match, so the partial indexes stay tiny. The builds are plain: each blocks writes to its table while
-- it reads it once, like every earlier index on it.
CREATE INDEX idx_query_requests_pending_ai
    ON query_requests (created_at)
    WHERE status = 'PENDING_AI';

CREATE INDEX idx_api_requests_pending_ai
    ON api_requests (created_at)
    WHERE status = 'PENDING_AI';
