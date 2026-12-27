-- Every kind of statement the executed submission made, as query_type names. query_type holds one
-- kind only: a BEGIN … COMMIT batch stores its first statement's, and an engine statement that
-- writes in two ways stores one of them, so a report that selected on it missed the DELETE in
-- "INSERT …; DELETE …". NULL on rows written before this migration, where only query_type is known.
ALTER TABLE query_snapshots ADD COLUMN statement_types VARCHAR(16)[];
