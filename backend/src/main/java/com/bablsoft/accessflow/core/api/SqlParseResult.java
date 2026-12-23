package com.bablsoft.accessflow.core.api;


import java.util.List;
import java.util.Set;

/**
 * Result of parsing a query submission. For single-statement input, {@code transactional} is
 * {@code false} and {@code statements} contains the original SQL verbatim. For
 * {@code BEGIN; INSERT…; INSERT…; COMMIT;} batches, {@code transactional} is {@code true},
 * {@code type} is the representative type (the first inner statement), and {@code statements}
 * holds the inner statement SQL slices (in submission order) so the executor can re-issue them
 * inside a single JDBC transaction.
 *
 * <p>An engine plugin that accepts several operations in one submission fills the same fields by
 * its own rules. The MongoDB engine reports the strongest write of a batch as {@code type}
 * (DELETE over UPDATE over INSERT), sets {@code transactional} only for a transaction envelope,
 * and sets {@code hasWhereClause} only when every update and delete of the batch is filtered.
 *
 * <p>{@code referencedTables} is the union of tables touched by every parsed statement, walked
 * from the JSqlParser AST. Identifiers are normalized to lowercase, quotes stripped, and
 * formatted as {@code "schema.table"} when a schema qualifier is present or {@code "table"}
 * otherwise. CTE aliases are excluded. The set may be empty (e.g. {@code SELECT 1} or DDL
 * statements that JSqlParser cannot deparse) — callers must treat an empty set as "no tables
 * detected", not "allow everything".
 *
 * <p>{@code hasWhereClause} / {@code hasLimitClause} report whether any parsed statement carries a
 * WHERE clause or a LIMIT clause respectively (OR-ed across a transactional batch). They feed the
 * routing-policy engine's {@code has_where} / {@code has_limit} conditions; LIMIT is only
 * meaningful for SELECT.
 *
 * <p>For an UPDATE or DELETE, an engine plugin whose language can address records without a WHERE
 * also sets {@code hasWhereClause} when the statement does so: a Redis command naming its exact
 * keys, a Couchbase {@code USE KEYS}, a Neo4j property map or inline WHERE in every pattern. The flag means "not a
 * blanket write" there; for reads and inserts it stays the literal presence of a WHERE.
 *
 * <p>{@code referencedColumns} lists every column a data statement references, resolved to its
 * candidate tables (#935). It is populated only by the JSqlParser path, which then sets
 * {@code columnsAnalyzed}; engine plugins leave both empty/{@code false}, and a column-level gate
 * must fail closed over an unanalyzed parse rather than read the empty set as "no columns".
 *
 * <p>{@code shapes} lists the structural features of the query (#940), unioned across a
 * transactional batch. Like the columns it is populated only by the JSqlParser path, which then sets
 * {@code shapesAnalyzed}; an unanalyzed parse must never be read as "no join".
 */
public record SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                             Set<String> referencedTables, boolean hasWhereClause,
                             boolean hasLimitClause, Set<ColumnReference> referencedColumns,
                             boolean columnsAnalyzed, Set<QueryShape> shapes,
                             boolean shapesAnalyzed) {

    public SqlParseResult {
        if (statements == null || statements.isEmpty()) {
            throw new IllegalArgumentException("statements must not be empty");
        }
        statements = List.copyOf(statements);
        referencedTables = referencedTables == null ? Set.of() : Set.copyOf(referencedTables);
        referencedColumns = referencedColumns == null ? Set.of() : Set.copyOf(referencedColumns);
        shapes = shapes == null ? Set.of() : Set.copyOf(shapes);
    }

    public SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                          Set<String> referencedTables, boolean hasWhereClause,
                          boolean hasLimitClause, Set<ColumnReference> referencedColumns,
                          boolean columnsAnalyzed) {
        this(type, transactional, statements, referencedTables, hasWhereClause, hasLimitClause,
                referencedColumns, columnsAnalyzed, Set.of(), false);
    }

    public SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                          Set<String> referencedTables, boolean hasWhereClause,
                          boolean hasLimitClause) {
        this(type, transactional, statements, referencedTables, hasWhereClause, hasLimitClause,
                Set.of(), false);
    }

    public SqlParseResult(QueryType type, String sql) {
        this(type, false, List.of(sql), Set.of(), false, false);
    }

    public SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                          Set<String> referencedTables) {
        this(type, transactional, statements, referencedTables, false, false);
    }
}
