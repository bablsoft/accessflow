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
     * {@link #parse(String)} for a known dialect (#1246). The two differ only over the MySQL /
     * MariaDB metadata statements ({@code SHOW TABLES}, {@code SHOW COLUMNS}, {@code SHOW INDEX},
     * {@code SHOW CREATE TABLE}, {@code DESCRIBE}): this overload reads them as
     * {@link com.bablsoft.accessflow.core.api.QueryType#SELECT} only for a dialect that has them,
     * so the same text keeps its previous classification everywhere else. The dialect-less
     * overload always recognises them: it exists to re-read a statement that was already admitted
     * for its datasource, where it must report the same tables this one did. Admit a statement —
     * decide whether it may be submitted or run — with this overload, never with that one.
     *
     * @throws InvalidSqlException as {@link #parse(String)}
     */
    SqlParseResult parse(String sql, DbType dbType);

    /**
     * Whether {@code sql} is one of the metadata statements {@code dbType} has. Such a statement
     * has no JSqlParser syntax tree, so a caller that walks one must skip it.
     */
    boolean isMetadataStatement(String sql, DbType dbType);
}
