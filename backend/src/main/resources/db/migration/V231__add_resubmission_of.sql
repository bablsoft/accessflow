-- #1456: links a new query or API request to the declined one it replaces. Display data for the
-- submitter's inbox and the detail reads; nothing decides on it.
-- Locks: a new nullable column without a default needs no foreign-key validation scan. Each index
-- is built in place and blocks writes to its table for one read of it; it starts out empty.
ALTER TABLE query_requests
    ADD COLUMN resubmission_of_id UUID REFERENCES query_requests(id) ON DELETE SET NULL;

CREATE INDEX idx_query_requests_resubmission_of
    ON query_requests (resubmission_of_id, created_at DESC)
    WHERE resubmission_of_id IS NOT NULL;

ALTER TABLE api_requests
    ADD COLUMN resubmission_of_id UUID REFERENCES api_requests(id) ON DELETE SET NULL;

CREATE INDEX idx_api_requests_resubmission_of
    ON api_requests (resubmission_of_id, created_at DESC)
    WHERE resubmission_of_id IS NOT NULL;
