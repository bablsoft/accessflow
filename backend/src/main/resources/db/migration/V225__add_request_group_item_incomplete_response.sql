-- An API member of a request group records whether its stored response is incomplete, the same way
-- an api_requests row does (V101 response_truncated, V222 pages_fetched / pagination_stop_reason).
-- Members that ran before this migration keep the default: whether they were cut was never recorded.
-- No rewrite and no scan: two nullable columns and one with a constant default.
ALTER TABLE request_group_items
    ADD COLUMN response_truncated     BOOLEAN NOT NULL DEFAULT FALSE,
    -- Paginated fetch: NULL = the member ran as a single call.
    ADD COLUMN pages_fetched          INTEGER,
    ADD COLUMN pagination_stop_reason TEXT;
