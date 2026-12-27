package com.bablsoft.accessflow.proxy.internal;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class SqlTextFunctionsTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "query_to_xml", "QUERY_TO_XML", "pg_catalog.query_to_xml", "\"query_to_xml\"",
        "query_to_xml_and_xmlschema", "table_to_xml", "schema_to_xml", "database_to_xml",
        "cursor_to_xml", "ts_stat", "ts_rewrite", "xpath_table", "connectby",
        "dblink", "dblink_exec", "public.dblink_fetch", "crosstab", "crosstab4",
        "lo_get", "lo_import", "lo_export", "loread", "pg_read_file", "pg_read_binary_file",
        "pg_ls_dir", "pg_ls_logdir", "pg_stat_file", "pg_logical_slot_peek_changes",
        "load_file", "LOAD_FILE",
        "OPENROWSET", "OPENQUERY", "opendatasource", "sys.fn_dblog", "[sys].[fn_get_audit_file]",
        "fn_xe_file_target_read_file", "fn_trace_gettable",
        "DBMS_XMLGEN.GETXML", "SYS.DBMS_XMLGEN.GETXMLTYPE", "dbms_xmlquery.getxml",
        "DBMS_SQL.EXECUTE", "UTL_HTTP.REQUEST", "utl_inaddr.get_host_address", "DBMS_LDAP.INIT",
        "UTL_FILE.FOPEN", "DBURITYPE", "HTTPURITYPE", "sys.xdburitype"})
    void aFunctionThatReachesDataItDoesNotNameIsRecognised(String name) {
        assertThat(SqlTextFunctions.reads(name)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "lower", "count", "log", "locate", "localtime", "to_json", "row_to_json", "xmlelement",
        "xmlagg", "xpath", "coalesce", "json_build_object", "pg_typeof", "pg_size_pretty",
        "current_setting", "open", "load", "table_to_string", "my_schema.format_name",
        "dbms_output.put_line", "dbms_random.value", "utl_raw.cast_to_raw", "fn_my_helper",
        "blink", "ts_rank", "to_tsvector"})
    void anOrdinaryFunctionIsNot(String name) {
        assertThat(SqlTextFunctions.reads(name)).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "."})
    void aMissingNameIsNot(String name) {
        assertThat(SqlTextFunctions.reads(name)).isFalse();
    }
}
