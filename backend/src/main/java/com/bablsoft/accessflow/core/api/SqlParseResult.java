package com.bablsoft.accessflow.core.api;


import java.util.Collection;
import java.util.EnumSet;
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
 *
 * <p>{@code statementTypes} is the type of every statement in the submission. {@code type} is one
 * value and a batch can mix kinds of write, so anything that decides by type — a routing policy
 * above all — reads this set: {@code BEGIN; INSERT …; DELETE …; COMMIT;} is an INSERT by its
 * representative type and holds a DELETE. It always contains {@code type}, and is just that for a
 * single statement or a parser that reports nothing more.
 *
 * <p>{@code filteredWriteTypes} lists the kinds of write in {@code statementTypes} that reach only
 * the rows the submission singles out without a WHERE of its own: the UPDATE an upsert makes on the
 * rows its keys collide with, the UPDATE and DELETE branches of a {@code MERGE}, which its
 * {@code ON} condition narrows. {@code hasWhereClause} is one flag and says nothing about them, so
 * a reader that takes the submission as one of these kinds counts it as filtered. A write that
 * replaces everything ({@code INSERT OVERWRITE}) is never listed.
 */
public record SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                             Set<String> referencedTables, boolean hasWhereClause,
                             boolean hasLimitClause, Set<ColumnReference> referencedColumns,
                             boolean columnsAnalyzed, Set<QueryShape> shapes,
                             boolean shapesAnalyzed, Set<QueryType> statementTypes,
                             Set<QueryType> filteredWriteTypes) {

    /**
     * Carried among {@code referencedTables} when the statement reaches data it does not name: a
     * function that runs SQL text, a graph pattern with no label, a collection given as a value.
     * It is not a table. A reader that looks a table up in the set has to take it as <em>any</em>
     * table, or it reads "this statement touches nothing I care about" off a statement that may
     * touch everything.
     */
    public static final String UNNAMED_TABLE = "*";

    public SqlParseResult {
        if (statements == null || statements.isEmpty()) {
            throw new IllegalArgumentException("statements must not be empty");
        }
        statements = List.copyOf(statements);
        referencedTables = referencedTables == null ? Set.of() : Set.copyOf(referencedTables);
        referencedColumns = referencedColumns == null ? Set.of() : Set.copyOf(referencedColumns);
        shapes = shapes == null ? Set.of() : Set.copyOf(shapes);
        statementTypes = withRepresentative(type, statementTypes);
        filteredWriteTypes = filteredWriteTypes == null ? Set.of() : Set.copyOf(filteredWriteTypes);
    }

    private static Set<QueryType> withRepresentative(QueryType type, Set<QueryType> statementTypes) {
        var types = EnumSet.noneOf(QueryType.class);
        if (statementTypes != null) {
            types.addAll(statementTypes);
        }
        if (type != null) {
            types.add(type);
        }
        return Set.copyOf(types);
    }

    /** Without {@code filteredWriteTypes}: only {@code hasWhereClause} says what is filtered. */
    public SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                          Set<String> referencedTables, boolean hasWhereClause,
                          boolean hasLimitClause, Set<ColumnReference> referencedColumns,
                          boolean columnsAnalyzed, Set<QueryShape> shapes,
                          boolean shapesAnalyzed, Set<QueryType> statementTypes) {
        this(type, transactional, statements, referencedTables, hasWhereClause, hasLimitClause,
                referencedColumns, columnsAnalyzed, shapes, shapesAnalyzed, statementTypes, null);
    }

    /** Without {@code statementTypes}: the submission is read as the one {@code type}. */
    public SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                          Set<String> referencedTables, boolean hasWhereClause,
                          boolean hasLimitClause, Set<ColumnReference> referencedColumns,
                          boolean columnsAnalyzed, Set<QueryShape> shapes,
                          boolean shapesAnalyzed) {
        this(type, transactional, statements, referencedTables, hasWhereClause, hasLimitClause,
                referencedColumns, columnsAnalyzed, shapes, shapesAnalyzed, null);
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

    /** Whether a set of referenced tables says the statement may reach a table it does not name. */
    public static boolean reachesUnnamedData(Collection<String> referencedTables) {
        return referencedTables != null && referencedTables.contains(UNNAMED_TABLE);
    }

    public SqlParseResult(QueryType type, boolean transactional, List<String> statements,
                          Set<String> referencedTables) {
        this(type, transactional, statements, referencedTables, false, false);
    }
}
