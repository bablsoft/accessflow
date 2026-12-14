-- #1382: idx_query_requests_diff_lookup (V47) held the full canonical SQL text in a btree, whose
-- rows are capped at 2704 bytes. A longer statement executed on the target, then its EXECUTED
-- write failed on this index. Index a fixed-size SHA-256 of the text instead, stored in its own
-- column and computed in Java on write (md5() is refused on FIPS-mode servers). The lookup still
-- compares the full text, so a hash collision can never link the wrong run.
ALTER TABLE query_requests ADD COLUMN canonical_sql_hash CHAR(64);

-- Dropped before the backfill, so the UPDATE does not maintain the full-text index it replaces.
DROP INDEX IF EXISTS idx_query_requests_diff_lookup;

UPDATE query_requests
   SET canonical_sql_hash = encode(sha256(convert_to(canonical_sql, 'UTF8')), 'hex')
 WHERE canonical_sql IS NOT NULL;

CREATE INDEX idx_query_requests_diff_lookup
    ON query_requests (submitted_by, datasource_id, canonical_sql_hash, execution_completed_at DESC)
    WHERE status = 'EXECUTED' AND canonical_sql IS NOT NULL;
