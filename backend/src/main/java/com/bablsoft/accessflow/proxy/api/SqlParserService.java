package com.bablsoft.accessflow.proxy.api;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.SqlParseResult;

/**
 * Parses user-submitted SQL with JSqlParser and classifies it by {@link
 * com.bablsoft.accessflow.core.api.QueryType}. This is the first defence layer of the proxy
 * engine: queries that fail to parse — including stacked / multi-statement input — are rejected
 * with {@link InvalidSqlException}, which the global handler maps to HTTP 422.
 */
public interface SqlParserService {

    /**
     * Parse {@code sql} and return its {@link SqlParseResult}.
     *
     * @throws InvalidSqlException if {@code sql} is null, blank, contains multiple statements, or
     *         is otherwise unparseable.
     */
    SqlParseResult parse(String sql);

    /**
     * {@link #parse(String)} for a known dialect. The two differ in two ways.
     *
     * <p>This overload refuses a statement whose comments or string literals the dialect's server
     * could read differently from this parser — a MySQL {@code /*! … *}{@code /} comment, a
     * {@code --} with no whitespace after it, a backslash-escaped quote, and the like — because
     * the submitted text is what runs, and the tables this parser reports must be the tables the
     * server runs. A recognised metadata statement (below) is exempt: it is re-rendered from its
     * parsed form before it runs. The dialect-less overload performs no such check.
     *
     * <p>It also reads the MySQL / MariaDB metadata statements ({@code SHOW TABLES},
     * {@code SHOW COLUMNS}, {@code SHOW INDEX}, {@code SHOW CREATE TABLE}, {@code DESCRIBE}, #1246)
     * as {@link com.bablsoft.accessflow.core.api.QueryType#SELECT} only for a dialect that has
     * them, so the same text keeps its previous classification everywhere else. The dialect-less
     * overload always recognises them: it exists to re-read a statement that was already admitted
     * for its datasource, where it must report the same tables this one did.
     *
     * <p>Admit a statement — decide whether it may be submitted or run — with this overload, never
     * with that one.
     *
     * @throws InvalidSqlException as {@link #parse(String)}, or when the text is lexically
     *         ambiguous for {@code dbType}
     */
    SqlParseResult parse(String sql, DbType dbType);

    /**
     * Whether {@code sql} is one of the metadata statements {@code dbType} has. Such a statement
     * has no JSqlParser syntax tree, so a caller that walks one must skip it.
     */
    boolean isMetadataStatement(String sql, DbType dbType);
}
