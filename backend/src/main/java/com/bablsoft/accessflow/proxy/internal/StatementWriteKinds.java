package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.QueryType;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.insert.ConflictActionType;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.merge.MergeDelete;
import net.sf.jsqlparser.statement.merge.MergeInsert;
import net.sf.jsqlparser.statement.merge.MergeUpdate;
import net.sf.jsqlparser.statement.upsert.Upsert;

import java.util.EnumSet;
import java.util.Set;

/**
 * Every kind of write one statement makes, beside the single {@link QueryType} it is classified
 * as. An upsert is an {@code INSERT} that updates the rows already there, {@code INSERT OVERWRITE}
 * and {@code REPLACE} remove rows first, and a {@code MERGE} — classified {@code OTHER} — inserts,
 * updates and deletes by its branches. A routing policy on updates or deletes has to see them, so
 * the parser reports these kinds as {@code SqlParseResult.statementTypes}.
 */
final class StatementWriteKinds {

    private StatementWriteKinds() {
    }

    /** The statement's own {@code type} plus each further kind of write it makes. */
    static Set<QueryType> of(Statement statement, QueryType type) {
        var kinds = EnumSet.of(type);
        switch (statement) {
            case Insert insert -> addInsertKinds(insert, kinds);
            case Upsert upsert -> addUpsertKinds(upsert, kinds);
            case Merge merge -> addMergeKinds(merge, kinds);
            default -> { /* one kind of write, or none */ }
        }
        return kinds;
    }

    private static void addInsertKinds(Insert insert, Set<QueryType> kinds) {
        if (insert.isOverwrite()) {
            kinds.add(QueryType.DELETE);
        }
        var conflict = insert.getConflictAction();
        boolean updatesOnConflict = conflict != null
                && conflict.getConflictActionType() == ConflictActionType.DO_UPDATE;
        if (updatesOnConflict || insert.isUseDuplicate() || insert.getDuplicateAction() != null) {
            kinds.add(QueryType.UPDATE);
        }
    }

    /** {@code REPLACE} deletes the row in the way and inserts; every other form inserts or updates. */
    private static void addUpsertKinds(Upsert upsert, Set<QueryType> kinds) {
        kinds.add(QueryType.INSERT);
        switch (upsert.getUpsertType()) {
            case REPLACE, REPLACE_SET, INSERT_OR_REPLACE -> kinds.add(QueryType.DELETE);
            case UPSERT -> kinds.add(QueryType.UPDATE);
            default -> { /* INSERT OR ABORT / FAIL / IGNORE / ROLLBACK only ever insert */ }
        }
        if (upsert.getDuplicateAction() != null || upsert.getDuplicateUpdateSets() != null) {
            kinds.add(QueryType.UPDATE);
        }
    }

    private static void addMergeKinds(Merge merge, Set<QueryType> kinds) {
        var operations = merge.getOperations();
        if (operations == null || operations.isEmpty()) {
            // Branches the parser did not keep: a MERGE can make any of the three.
            kinds.addAll(Set.of(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE));
            return;
        }
        for (var operation : operations) {
            switch (operation) {
                case MergeInsert ignored -> kinds.add(QueryType.INSERT);
                case MergeDelete ignored -> kinds.add(QueryType.DELETE);
                case MergeUpdate update -> {
                    kinds.add(QueryType.UPDATE);
                    if (update.getDeleteWhereCondition() != null) {
                        kinds.add(QueryType.DELETE); // Oracle: UPDATE … DELETE WHERE …
                    }
                }
                default -> kinds.addAll(
                        Set.of(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE));
            }
        }
    }
}
