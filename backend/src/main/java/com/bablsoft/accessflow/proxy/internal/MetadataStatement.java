package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnReference;
import com.bablsoft.accessflow.core.api.DbType;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One MySQL / MariaDB metadata statement, as recognised by {@link MetadataStatementParser} (#1246).
 * The identifiers keep the case they were written in, because the database may be case-sensitive;
 * the references handed to the permission gates are lowercased like every other parsed table.
 *
 * <p>{@link #render()} is what the proxy executes — never the submitted text — so the statement
 * that runs is exactly the one that was authorized.
 *
 * @param schema the database named by {@code FROM db} or a {@code db.tbl} qualifier, or {@code null}
 * @param table the table, or {@code null} for {@link Kind#SHOW_TABLES}
 * @param likePattern the {@code LIKE} pattern, or {@code null}
 * @param full whether {@code FULL} was given ({@code SHOW FULL TABLES} / {@code SHOW FULL COLUMNS})
 */
record MetadataStatement(Kind kind, String schema, String table, String likePattern, boolean full) {

    enum Kind {
        SHOW_TABLES,
        SHOW_COLUMNS,
        SHOW_INDEX,
        SHOW_CREATE_TABLE,
        DESCRIBE
    }

    /** Whether the statement lists a whole database rather than describing one table. */
    boolean listsTables() {
        return kind == Kind.SHOW_TABLES;
    }

    /**
     * The table the statement describes, normalized for the allow/deny gates. A listing references
     * no table: it is narrowed row by row at execution instead.
     */
    Set<String> referencedTables() {
        if (listsTables()) {
            return Set.of();
        }
        var bare = table.toLowerCase(Locale.ROOT);
        return Set.of(schema == null ? bare : schema.toLowerCase(Locale.ROOT) + "." + bare);
    }

    /**
     * Describing a table exposes every column of it, so it answers to a column deny-list exactly
     * like {@code SELECT *}.
     */
    Set<ColumnReference> referencedColumns() {
        return listsTables() ? Set.of() : Set.of(ColumnReference.wildcard(referencedTables()));
    }

    /** The canonical statement, with the {@code LIKE} pattern left as a {@code ?} placeholder. */
    String render() {
        var sql = new StringBuilder();
        switch (kind) {
            case SHOW_TABLES -> {
                sql.append(full ? "SHOW FULL TABLES" : "SHOW TABLES");
                if (schema != null) {
                    sql.append(" FROM ").append(quote(schema));
                }
            }
            case SHOW_COLUMNS -> sql.append(full ? "SHOW FULL COLUMNS FROM " : "SHOW COLUMNS FROM ")
                    .append(qualifiedTable());
            case SHOW_INDEX -> sql.append("SHOW INDEX FROM ").append(qualifiedTable());
            case SHOW_CREATE_TABLE -> sql.append("SHOW CREATE TABLE ").append(qualifiedTable());
            case DESCRIBE -> sql.append("DESCRIBE ").append(qualifiedTable());
        }
        if (likePattern != null) {
            sql.append(" LIKE ?");
        }
        return sql.toString();
    }

    /** The values for the placeholders of {@link #render()}, in order. */
    List<Object> binds() {
        return likePattern == null ? List.of() : List.of(likePattern);
    }

    private String qualifiedTable() {
        return schema == null ? quote(table) : quote(schema) + "." + quote(table);
    }

    private static String quote(String identifier) {
        // MySQL and MariaDB quote identically; the parser admits these statements for no other dialect.
        return IdentifierQuoter.quote(DbType.MYSQL, identifier);
    }
}
