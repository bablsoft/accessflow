package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.SqlParseResult;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Whether a statement bound for an engine plugin deletes from a table under a soft-delete policy.
 * Only the JDBC path turns such a {@code DELETE} into a marker update; an engine runs what it is
 * given, so the delete would remove the rows for good. A policy can no longer be saved for an
 * engine datasource, which leaves this for one saved before that check existed.
 *
 * <p>Answers yes whenever it cannot rule the table out: no table named, a table it cannot name
 * ({@code *}), or a name that matches on its last segment only. A statement that deletes from one
 * table and writes to a protected one is refused with it.
 */
final class EngineSoftDeleteGuard {

    private static final String ANY_TABLE = "*";

    private EngineSoftDeleteGuard() {
    }

    /**
     * @param submittedType the type the caller recorded for the statement
     * @param parsed        the engine's own reading of the statement that is about to run
     */
    static boolean deletesFromProtectedTable(QueryType submittedType, SqlParseResult parsed,
                                             List<SoftDeleteDirective> softDeletes) {
        if (softDeletes.isEmpty()) {
            return false;
        }
        if (submittedType != QueryType.DELETE && parsed.type() != QueryType.DELETE) {
            return false;
        }
        Set<String> referenced = parsed.referencedTables();
        if (referenced.isEmpty() || referenced.contains(ANY_TABLE)) {
            return true;
        }
        return softDeletes.stream().map(directive -> lastSegment(directive.tableRef()))
                .anyMatch(name -> referenced.stream()
                        .anyMatch(table -> lastSegment(table).equals(name)));
    }

    private static String lastSegment(String ref) {
        var name = ref.replaceAll("[\"`\\[\\]]", "").trim().toLowerCase(Locale.ROOT);
        var dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }
}
