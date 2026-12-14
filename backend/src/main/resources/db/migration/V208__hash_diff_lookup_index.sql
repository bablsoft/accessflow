-- #1382: idx_query_requests_diff_lookup (V47) held the full canonical SQL text in a btree, whose
-- rows are capped at 2704 bytes. A longer statement executed on the target, then its EXECUTED
-- write failed on this index. Index a fixed-size hash of the text instead; the lookup still
-- compares the full text, so a hash collision can never link the wrong run.
DROP INDEX IF EXISTS idx_query_requests_diff_lookup;

CREATE INDEX idx_query_requests_diff_lookup
    ON query_requests (submitted_by, datasource_id, md5(canonical_sql), execution_completed_at DESC)
    WHERE status = 'EXECUTED' AND canonical_sql IS NOT NULL;
