package com.bablsoft.accessflow.proxy.internal;

import java.util.Locale;
import java.util.Set;

/**
 * The built-in functions that reach data without naming it in the statement: they run SQL handed to
 * them as text, read a relation or a schema given by name, query another database, or read a file
 * or a large object on the server. {@code SELECT query_to_xml('select * from payroll.salaries', …)}
 * names no table, so the allow-list, the deny-lists, a row policy and a column mask would each have
 * nothing to act on.
 *
 * <p>A statement that calls one reports the marker {@code *} among its tables — "a table that
 * cannot be named" — which every check built on the referenced tables already refuses.
 *
 * <p>This is a list of known built-ins and common extensions, not a defence against every
 * function: a user-defined function, a view, or a built-in missing here is still invisible to the
 * syntax tree. Names are compared whatever the dialect, so a user-defined function that shares one
 * is refused too — that fails closed.
 */
final class SqlTextFunctions {

    /** Matched against the last segment of the name ({@code pg_catalog.query_to_xml}). */
    private static final Set<String> NAMES = Set.of(
            // PostgreSQL: run a query, or read a relation / schema / database given by name.
            "query_to_xml", "query_to_xmlschema", "query_to_xml_and_xmlschema",
            "cursor_to_xml", "cursor_to_xmlschema",
            "table_to_xml", "table_to_xmlschema", "table_to_xml_and_xmlschema",
            "schema_to_xml", "schema_to_xmlschema", "schema_to_xml_and_xmlschema",
            "database_to_xml", "database_to_xmlschema", "database_to_xml_and_xmlschema",
            "ts_stat", "ts_rewrite",
            // PostgreSQL extensions: tablefunc and xml2 take their query, or a table name, as text.
            "connectby", "xpath_table",
            // PostgreSQL: files on the server.
            "pg_read_file", "pg_read_binary_file", "pg_stat_file", "loread", "lowrite",
            // MySQL / MariaDB: a file on the server.
            "load_file",
            // SQL Server: another data source, a query sent to it, or a log / trace / audit file.
            "openrowset", "openquery", "opendatasource", "fn_dblog", "fn_dump_dblog",
            "fn_get_audit_file", "fn_xe_file_target_read_file", "fn_trace_gettable",
            // Oracle: object types that fetch a table or a URL.
            "dburitype", "xdburitype", "httpuritype");

    /** Families named by a prefix of the last segment. */
    private static final Set<String> PREFIXES = Set.of(
            "dblink",            // dblink, dblink_exec, dblink_fetch, …
            "crosstab",          // tablefunc: crosstab, crosstab2 … crosstabN
            "lo_",               // large objects: lo_get, lo_import, lo_export, …
            "pg_ls_",            // directory listings on the server
            "pg_logical_slot_"); // every change decoded from the write-ahead log

    /** Oracle packages, matched against any segment ({@code SYS.DBMS_XMLGEN.GETXML}). */
    private static final Set<String> PACKAGES = Set.of("dbms_xmlgen", "dbms_xmlquery",
            "dbms_xmlstore", "dbms_sql", "dbms_utility", "dbms_java", "dbms_scheduler", "dbms_ldap",
            "utl_http", "utl_file", "utl_tcp", "utl_smtp", "utl_inaddr");

    private SqlTextFunctions() {
    }

    /** Whether a call to {@code functionName}, qualified or quoted as written, is one of them. */
    static boolean reads(String functionName) {
        if (functionName == null || functionName.isBlank()) {
            return false;
        }
        var segments = SqlParserServiceImpl.normalizeIdentifier(functionName)
                .toLowerCase(Locale.ROOT).split("\\.");
        if (segments.length == 0) {
            return false;
        }
        for (var segment : segments) {
            if (PACKAGES.contains(segment.strip())) {
                return true;
            }
        }
        var name = segments[segments.length - 1].strip();
        if (NAMES.contains(name)) {
            return true;
        }
        for (var prefix : PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
